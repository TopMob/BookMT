package com.TopMob.bookmt.data.parser

import android.util.Xml
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.parser.BookMetadata
import com.TopMob.bookmt.domain.parser.BookParseException
import com.TopMob.bookmt.domain.parser.BookParser
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * FictionBook 2 (.fb2) parser. FB2 is an XML format; we stream it with [XmlPullParser] (no full DOM
 * in memory) extracting:
 *  - book metadata from `description/title-info` (book-title, author),
 *  - chapters from each `<section>` in `<body>`, using the section's `<title>` for the chapter name
 *    and section nesting depth for TOC level.
 *
 * [parse] retains revision-1 text for migration. [parseTo] is the reader path and preserves inline
 * formatting, nested headings, links and embedded illustrations through [StructuredFb2].
 */
class Fb2BookParser(
    private val dispatchers: DispatcherProvider,
) : BookParser {

    override val format: BookFormat = BookFormat.FB2

    override fun canParse(fileName: String, mimeType: String?): Boolean =
        BookFormat.fromFileName(fileName) == BookFormat.FB2 ||
            BookFormat.fromMimeType(mimeType) == BookFormat.FB2

    override suspend fun parseMetadata(input: InputStream, fileName: String): BookMetadata =
        withContext(dispatchers.io) {
            openFb2Stream(input, context = currentCoroutineContext()).use { Fb2MetadataReader.parse(it, fileName) }
        }

    override suspend fun parse(input: InputStream, fileName: String): BookContent =
        withContext(dispatchers.io) {
            val parsed = openFb2Stream(input, context = currentCoroutineContext()).use { parseInternal(it, metadataOnly = false) }
            assembleContent(
                title = parsed.title.ifBlank { stripFb2Extension(fileName) },
                author = parsed.author,
                rawChapters = parsed.chapters.ifEmpty {
                    listOf(RawChapter("Body", parsed.fallbackBody.toString()))
                },
            )
        }

    override suspend fun parseTo(input: InputStream, fileName: String, destination: com.TopMob.bookmt.domain.parser.BookContentDestination): BookContent =
        withContext(dispatchers.io) {
            openFb2Stream(input, context = currentCoroutineContext()).use { StructuredFb2.parse(it, fileName, destination) }
        }

    private suspend fun parseInternal(input: InputStream, metadataOnly: Boolean): Parsed {
        return try {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(input, null)
        }

        var title = ""
        var firstName = ""
        var lastName = ""
        val chapters = mutableListOf<RawChapter>()
        val fallbackBody = StringBuilder()

        var inDescription = false
        var inTitleInfo = false
        var inAuthor = false
        var inBody = false
        var sectionDepth = 0
        var inSectionTitle = false

        var pendingChapterTitle: String? = null
        val sectionText = StringBuilder()
        var capturedTag: String? = null // which simple text tag we're currently inside

        fun flushSection() {
            if (sectionText.isNotBlank()) {
                chapters += RawChapter(
                    title = pendingChapterTitle?.takeIf { it.isNotBlank() } ?: "Section ${chapters.size + 1}",
                    text = sectionText.toString().trim() + "\n",
                    level = (sectionDepth - 1).coerceAtLeast(0),
                )
            }
            sectionText.clear()
            pendingChapterTitle = null
        }

        var event = parser.eventType
        var events = 0
        while (event != XmlPullParser.END_DOCUMENT) {
            if (++events % 256 == 0) currentCoroutineContext().ensureActive()
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name.lowercase()) {
                    "description" -> inDescription = true
                    "title-info" -> inTitleInfo = inDescription
                    "author" -> inAuthor = inTitleInfo
                    "book-title" -> if (inTitleInfo) capturedTag = "book-title"
                    "first-name" -> if (inAuthor) capturedTag = "first-name"
                    "last-name" -> if (inAuthor) capturedTag = "last-name"
                    "body" -> inBody = true
                    "section" -> if (inBody) {
                        if (sectionDepth == 0) flushSection() // start of a top-level chapter
                        sectionDepth++
                    }
                    "title" -> if (inBody && sectionDepth > 0) inSectionTitle = true
                }

                XmlPullParser.TEXT -> {
                    val text = parser.text ?: ""
                    when {
                        capturedTag == "book-title" -> title += text
                        capturedTag == "first-name" -> firstName += text.trim()
                        capturedTag == "last-name" -> lastName += text.trim()
                        !metadataOnly && inSectionTitle -> pendingChapterTitle =
                            (pendingChapterTitle ?: "") + text
                        !metadataOnly && inBody && sectionDepth > 0 -> {
                            sectionText.append(text)
                            // A non-empty section is already emitted as a chapter; do not duplicate the book in memory.
                        }
                    }
                }

                XmlPullParser.END_TAG -> when (parser.name.lowercase()) {
                    "description" -> {
                        inDescription = false
                        if (metadataOnly) return Parsed(title.trim(), fullName(firstName, lastName), emptyList(), fallbackBody)
                    }
                    "title-info" -> inTitleInfo = false
                    "author" -> inAuthor = false
                    "book-title", "first-name", "last-name" -> capturedTag = null
                    "title" -> inSectionTitle = false
                    "p" -> if (!metadataOnly && inBody) sectionText.append('\n')
                    "section" -> if (inBody) {
                        sectionDepth--
                        if (sectionDepth == 0) flushSection()
                    }
                    "body" -> {
                        inBody = false
                        if (metadataOnly) return Parsed(
                            title, fullName(firstName, lastName), emptyList(), fallbackBody,
                        )
                    }
                }
            }
            event = parser.next()
        }
        flushSection()
        Parsed(title.trim(), fullName(firstName, lastName), chapters, fallbackBody)
        } catch (t: Exception) {
            if (t is CancellationException) throw t
            throw BookParseException("Failed to parse FB2 file", t)
        }
    }

    private fun fullName(first: String, last: String): String? =
        listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }

    private data class Parsed(
        val title: String,
        val author: String?,
        val chapters: List<RawChapter>,
        val fallbackBody: StringBuilder,
    )
}

internal fun stripFb2Extension(fileName: String): String {
    val lower = fileName.lowercase()
    return when {
        lower.endsWith(".fb2.zip") -> fileName.dropLast(8)
        else -> fileName.substringBeforeLast('.')
    }
}

/**
 * Transparently unwraps `.fb2.zip` archives (detected by ZIP magic bytes `PK\x03\x04`) to the
 * inner `.fb2` entry stream; plain XML `.fb2` streams are passed through unchanged.
 */
internal fun openFb2Stream(
    input: InputStream,
    maxExpandedBytes: Long = 512L * 1024 * 1024,
    context: kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
): InputStream {
    val buffered = if (input.markSupported()) input else BufferedInputStream(input)
    buffered.mark(4)
    val header = ByteArray(4)
    var read = 0
    while (read < header.size) {
        val count = buffered.read(header, read, header.size - read)
        if (count <= 0) break
        read += count
    }
    buffered.reset()
    val isZip = read == 4 &&
        header[0] == 0x50.toByte() &&
        header[1] == 0x4B.toByte() &&
        header[2] == 0x03.toByte() &&
        header[3] == 0x04.toByte()
    if (!isZip) return buffered

    val zip = object : ZipInputStream(buffered) {
        private var expanded = 0L

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            context.ensureActive()
            val count = super.read(buffer, offset, length)
            if (count > 0) {
                expanded += count
                if (expanded > maxExpandedBytes) throw BookParseException("Expanded FB2 exceeds limit")
            }
            return count
        }
    }
    try {
        val discard = ByteArray(32 * 1024)
        var entries = 0
        while (true) {
            context.ensureActive()
            val entry = zip.nextEntry ?: break
            if (++entries > 20_000) throw BookParseException("Too many FB2 ZIP entries")
            val name = entry.name
            if (!entry.isDirectory && !name.startsWith("__MACOSX/") && name.lowercase().endsWith(".fb2")) {
                return zip
            }
            // Account for skipped entries too, without relying on nextEntry's implicit skip.
            while (zip.read(discard) >= 0) Unit
        }
        throw BookParseException("ZIP archive does not contain an FB2 file")
    } catch (e: Exception) {
        runCatching { zip.close() }
        if (e is CancellationException || e is BookParseException) throw e
        throw BookParseException("Failed to open FB2 ZIP archive", e)
    }
}
