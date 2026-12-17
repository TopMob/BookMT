package com.TopMob.bookmt.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.TopMob.bookmt.domain.parser.BookMetadata
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File

data class PdfTocEntry(
    val title: String,
    val pageIndex: Int,
    val level: Int,
)

data class PdfSearchResult(
    val pageIndex: Int,
    val snippet: String,
    val matchIndexInPage: Int,
)

sealed interface PdfOpenResult {
    data class Opened(val session: PdfDocumentSession) : PdfOpenResult
    data class PasswordRequired(val wrongPassword: Boolean) : PdfOpenResult
    data class Error(val message: String) : PdfOpenResult
}

/**
 * Wraps an open [PDDocument] for offline PDF outline navigation, per-page text extraction,
 * and password decryption into a temporary file for platform [PdfRenderer].
 */
class PdfDocumentSession(private val document: PDDocument) : Closeable {
    private companion object {
        const val MAX_OUTLINE_NODES = 10_000
    }

    val pageCount: Int
        get() = document.numberOfPages

    fun extractOutline(maxDepth: Int = 8, maxEntries: Int = 2000): List<PdfTocEntry> {
        val root = document.documentCatalog?.documentOutline ?: return emptyList()
        val entries = ArrayList<PdfTocEntry>()
        val visited = HashSet<COSDictionary>()

        fun visit(node: PDOutlineNode, level: Int) {
            if (level > maxDepth || entries.size >= maxEntries) return
            var child: PDOutlineItem? = node.firstChild
            while (child != null && entries.size < maxEntries && visited.size < MAX_OUTLINE_NODES) {
                // A repeated node leads back into a sibling chain we already traversed.
                // Count even nodes without a title or a page so malformed trees are bounded.
                if (!visited.add(child.cosObject)) break
                val title = child.title?.trim().orEmpty()
                val page = runCatching { child.findDestinationPage(document) }.getOrNull()
                val pageIndex = if (page != null) document.pages.indexOf(page) else -1
                if (title.isNotBlank() && pageIndex >= 0) {
                    entries += PdfTocEntry(title = title, pageIndex = pageIndex, level = level)
                }
                visit(child, level + 1)
                child = child.nextSibling
            }
        }

        visit(root, 0)
        return entries
    }

    fun extractPageText(pageIndex: Int): String {
        if (pageIndex !in 0 until pageCount) return ""
        return PDFTextStripper().apply {
            startPage = pageIndex + 1
            endPage = pageIndex + 1
            sortByPosition = true
        }.getText(document).trim()
    }

    fun saveDecryptedCopy(targetFile: File) {
        document.isAllSecurityToBeRemoved = true
        document.save(targetFile)
    }

    override fun close() {
        runCatching { document.close() }
    }
}

/**
 * Pure and Android helpers for offline PDF metadata, password handling, TOC, text layer, and search.
 */
object PdfDocumentHelper {
    const val MAX_SEARCH_RESULTS = 200

    fun ensureInitialized(context: Context) {
        if (!PDFBoxResourceLoader.isReady()) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    fun buildBookMetadata(
        rawTitle: String?,
        rawAuthor: String?,
        rawSubject: String?,
        fallbackTitle: String,
        coverImageBytes: ByteArray? = null,
    ): BookMetadata = BookMetadata(
        title = rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackTitle.ifBlank { "PDF" },
        author = rawAuthor?.trim()?.takeIf { it.isNotEmpty() },
        description = rawSubject?.trim()?.takeIf { it.isNotEmpty() },
        coverImageBytes = coverImageBytes,
    )

    fun extractSnippet(
        pageText: String,
        matchStart: Int,
        queryLength: Int,
        radius: Int = 60,
    ): String {
        if (pageText.isEmpty()) return ""
        val safeStart = matchStart.coerceIn(0, pageText.length)
        val safeEnd = (safeStart + queryLength.coerceAtLeast(1)).coerceIn(safeStart, pageText.length)
        val from = (safeStart - radius).coerceAtLeast(0)
        val to = (safeEnd + radius).coerceAtMost(pageText.length)
        val normalized = pageText.substring(from, to).replace(Regex("\\s+"), " ").trim()
        val prefix = if (from > 0) "…" else ""
        val suffix = if (to < pageText.length) "…" else ""
        return "$prefix$normalized$suffix"
    }

    suspend fun searchPages(
        pageCount: Int,
        query: String,
        maxResults: Int = MAX_SEARCH_RESULTS,
        pageTextProvider: suspend (Int) -> String,
    ): List<PdfSearchResult> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || pageCount <= 0 || maxResults <= 0) return emptyList()
        val results = ArrayList<PdfSearchResult>()
        val step = trimmed.length.coerceAtLeast(1)
        for (pageIndex in 0 until pageCount) {
            currentCoroutineContext().ensureActive()
            val text = pageTextProvider(pageIndex)
            if (text.isEmpty()) continue
            var startIndex = 0
            var matchIndexInPage = 0
            while (startIndex < text.length && results.size < maxResults) {
                val found = text.indexOf(trimmed, startIndex = startIndex, ignoreCase = true)
                if (found < 0) break
                results += PdfSearchResult(
                    pageIndex = pageIndex,
                    snippet = extractSnippet(text, found, trimmed.length),
                    matchIndexInPage = matchIndexInPage++,
                )
                startIndex = found + step
            }
            if (results.size >= maxResults) break
        }
        return results
    }

    private fun loadPdf(file: File, password: String): PDDocument = try {
        PDDocument.load(file, password, MemoryUsageSetting.setupTempFileOnly())
    } catch (error: NoClassDefFoundError) {
        // Some runtimes resolve optional public-key classes before PDFBox can reject the document.
        if (error.message?.replace('/', '.')?.contains("org.bouncycastle.") != true) throw error
        throw java.io.IOException("Certificate-encrypted PDFs are unsupported", error)
    }

    fun openDocument(context: Context, file: File, password: String? = null): PdfOpenResult {
        ensureInitialized(context)
        return try {
            val document = loadPdf(file, password.orEmpty())
            PdfOpenResult.Opened(PdfDocumentSession(document))
        } catch (_: InvalidPasswordException) {
            PdfOpenResult.PasswordRequired(wrongPassword = password != null)
        } catch (e: Exception) {
            PdfOpenResult.Error(e.message ?: "Cannot open PDF")
        }
    }

    fun extractMetadata(context: Context?, file: File, fallbackTitle: String): BookMetadata {
        if (context != null) {
            ensureInitialized(context)
        }
        val coverBytes = runCatching { renderCoverThumbnail(file) }.getOrNull()
        return try {
            loadPdf(file, "").use { doc ->
                val info = doc.documentInformation
                buildBookMetadata(
                    rawTitle = info?.title,
                    rawAuthor = info?.author,
                    rawSubject = info?.subject,
                    fallbackTitle = fallbackTitle,
                    coverImageBytes = coverBytes,
                )
            }
        } catch (_: InvalidPasswordException) {
            BookMetadata(title = fallbackTitle.ifBlank { "PDF" }, coverImageBytes = coverBytes)
        } catch (_: Exception) {
            BookMetadata(title = fallbackTitle.ifBlank { "PDF" }, coverImageBytes = coverBytes)
        }
    }

    private fun renderCoverThumbnail(file: File): ByteArray? {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount <= 0) return@use null
                renderer.openPage(0).use { page ->
                    val maxDimension = maxOf(page.width, page.height).coerceAtLeast(1)
                    val scale = 512f / maxDimension
                    val width = (page.width * scale).toInt().coerceAtLeast(1)
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = createBitmap(width, height)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        ByteArrayOutputStream().use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                            out.toByteArray()
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }
}
