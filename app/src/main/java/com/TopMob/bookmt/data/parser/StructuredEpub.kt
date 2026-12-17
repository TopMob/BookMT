package com.TopMob.bookmt.data.parser

import android.util.Xml
import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.parser.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream

internal object StructuredEpub {
    private data class Item(val path: String, val media: String, val properties: String)
    private data class Package(val title: String, val author: String?, val spine: List<String>, val items: Map<String, Item>, val cover: String?, val ncx: String?)

    suspend fun metadata(input: InputStream, name: String, directory: File?): BookMetadata = LocalZipBook.copy(input, directory).use { book ->
        val (_, pkg) = packageFile(book)
        val bytes = pkg.cover?.let { book.open(it, 20L * 1024 * 1024)?.use(InputStream::readBytes) }
        BookMetadata(pkg.title.ifBlank { name.substringBeforeLast('.') }, pkg.author, bytes)
    }

    suspend fun parse(input: InputStream, name: String, destination: BookContentDestination, directory: File?): BookContent =
        LocalZipBook.copy(input, directory).use { book ->
            val (_, pkg) = packageFile(book)
            val builder = StructuredBookBuilder(destination)
            val referencedImages = linkedSetOf<String>()
            val job = currentCoroutineContext()
            val spine = pkg.spine.ifEmpty { book.zip.entries().asSequence().filter { it.name.endsWith(".xhtml", true) || it.name.endsWith(".html", true) }.map { it.name }.toList() }
            val queue = java.util.ArrayDeque<Pair<String, Boolean>>()
            spine.forEach { queue.addLast(it to false) }
            val scheduled = spine.toMutableSet()
            val htmlItems = pkg.items.values.filter { it.media.contains("html") }.map { it.path }.toSet()
            var documentIndex = 0
            while (queue.isNotEmpty()) {
                val (path, auxiliary) = queue.removeFirst()
                val index = documentIndex++
                job.ensureActive()
                val stream = book.open(path) ?: if (auxiliary) continue else throw BookParseException("EPUB reading document is missing: $path")
                builder.beginSource(path, "Section ${index + 1}", auxiliary)
                builder.anchor(path)
                var hidden = 0
                var inBody = false
                var headingLevel: Int? = null
                var headingOffset = 0
                val headingText = StringBuilder()
                val lists = mutableListOf<Int?>()
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    HtmlBookEvents.parse(reader, { job.ensureActive() }, { tag ->
                        val n = tag.name
                        if (n in HIDDEN_TAGS) { if (tag.closing) hidden = (hidden - 1).coerceAtLeast(0) else hidden++; return@parse }
                        if (n == "body") { inBody = !tag.closing; return@parse }
                        if (hidden > 0 || !inBody) return@parse
                        if (!tag.closing) {
                            if (n in BLOCKS) builder.newline()
                            tag.attrs["id"]?.let { builder.anchor("$path#$it") }
                            tag.attrs["name"]?.let { builder.anchor("$path#$it") }
                            style(n)?.let { builder.startStyle(n, it) }
                            val css = tag.attrs["style"].orEmpty().lowercase()
                            if ("font-weight" in css && ("bold" in css || "700" in css)) builder.startStyle(n, ContentStyle.BOLD)
                            if ("font-style" in css && "italic" in css) builder.startStyle(n, ContentStyle.ITALIC)
                            if (HEADING_TAG.matches(n)) {
                                headingLevel = n.drop(1).toInt(); headingOffset = builder.position; headingText.clear()
                                builder.startStyle(n, ContentStyle.HEADING, headingLevel!!)
                            }
                            if (n == "a") tag.attrs["href"]?.let { href ->
                                val target = link(path, href)
                                builder.startLink(n, target)
                                val document = target.substringBefore('#')
                                if (document in htmlItems && scheduled.add(document)) queue.addLast(document to true)
                            }
                            if (n == "ol") lists.add(tag.attrs["start"]?.toIntOrNull() ?: 1)
                            if (n == "ul") lists.add(null)
                            if (n == "li") {
                                val number = lists.lastOrNull()
                                builder.append(if (number == null) "• " else "$number. ")
                                if (number != null) lists[lists.lastIndex] = number + 1
                            }
                            if (n == "td" || n == "th") builder.append("  ")
                            if (n == "br" || n == "hr") builder.newline()
                            if (n == "img" || n == "image") {
                                val href = tag.attrs["src"] ?: tag.attrs["href"]
                                if (href != null && !href.contains(':')) {
                                    val resource = LocalZipBook.resolve(path.substringBeforeLast('/', ""), href)
                                    referencedImages += resource
                                    builder.image(resource, tag.attrs["alt"].orEmpty(), tag.attrs["width"]?.toIntOrNull() ?: 0, tag.attrs["height"]?.toIntOrNull() ?: 0)
                                }
                            }
                        } else {
                            builder.endStyle(n); if (n == "a") builder.endLink(n)
                            if (n in LIST_TAGS && lists.isNotEmpty()) lists.removeAt(lists.lastIndex)
                            if (HEADING_TAG.matches(n)) {
                                if (builder.toc.isEmpty() || headingOffset == destination.length) builder.setTitle(headingText.toString())
                                builder.heading(headingText.toString(), headingOffset, (headingLevel ?: 1) - 1); headingLevel = null
                            }
                            if (n in BLOCKS) builder.newline()
                        }
                    }, { text ->
                        if (hidden == 0 && inBody) {
                            if (headingLevel != null && headingText.length < 300) headingText.append(text.take(300 - headingText.length))
                            builder.append(text, collapseWhitespace = true)
                        }
                    })
                }
                builder.newline(); builder.flush()
            }
            for (image in referencedImages) {
                job.ensureActive()
                book.open(image, 20L * 1024 * 1024)?.use { destination.resource(image, it) }
            }
            val preferredToc = navigation(book, pkg)
            val toc = preferredToc.mapNotNull { (label, target, level) -> destination.targetOffset(target)?.let { TocEntry(label, it, level) } }
                .sortedWith(compareBy<TocEntry> { it.offset }.thenBy { it.level }).ifEmpty { builder.toc }
            destination.finish(pkg.title.ifBlank { name.substringBeforeLast('.') }, pkg.author, TableOfContents(toc))
        }

    private suspend fun packageFile(book: LocalZipBook): Pair<String, Package> {
        val container = book.open("META-INF/container.xml", 1024 * 1024)?.use { stream ->
            val parser = parser(stream); var found: String? = null
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                currentCoroutineContext().ensureActive()
                if (parser.eventType == XmlPullParser.START_TAG && parser.xmlLocalName() == "rootfile") found = parser.xmlAttr("full-path")
                parser.next()
            }; found
        } ?: throw BookParseException("EPUB has no package file")
        val path = LocalZipBook.resolve("", container)
        val pkg = book.open(path, 4L * 1024 * 1024)?.use { stream ->
            val parser = parser(stream); val items = linkedMapOf<String, Item>(); val spine = mutableListOf<String>()
            var title = ""; val creators = linkedSetOf<String>()
            var capture: String? = null; val captureText = StringBuilder(); var coverId: String? = null; var ncxId: String? = null
            val base = path.substringBeforeLast('/', "")
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                currentCoroutineContext().ensureActive()
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.xmlLocalName()) {
                        "title", "creator" -> { capture = parser.xmlLocalName(); captureText.clear() }
                        "item" -> {
                            val id = parser.xmlAttr("id"); val href = parser.xmlAttr("href")
                            if (id != null && href != null && !href.contains(':')) items[id] = Item(LocalZipBook.resolve(base, href), parser.xmlAttr("media-type").orEmpty(), parser.xmlAttr("properties").orEmpty())
                        }
                        "itemref" -> if (parser.xmlAttr("linear") != "no") parser.xmlAttr("idref")?.let(spine::add)
                        "meta" -> if (parser.xmlAttr("name") == "cover") coverId = parser.xmlAttr("content")
                        "spine" -> ncxId = parser.xmlAttr("toc")
                    }
                    XmlPullParser.TEXT -> if (capture != null && captureText.length < 4096) captureText.append(parser.text.orEmpty().take(4096 - captureText.length))
                    XmlPullParser.END_TAG -> if (parser.xmlLocalName() == capture) {
                        val value = captureText.toString().trim()
                        if (value.isNotEmpty()) when (capture) {
                            "title" -> if (title.isEmpty()) title = value
                            "creator" -> if (creators.size < 100) creators += value.take(1024)
                        }
                        captureText.clear(); capture = null
                    }
                }; parser.next()
            }
            Package(title, creators.joinToString(", ").ifBlank { null }, spine.mapNotNull { items[it]?.path }, items,
                items.values.firstOrNull { "cover-image" in it.properties.split(' ') }?.path ?: items[coverId]?.path, items[ncxId]?.path)
        } ?: throw BookParseException("EPUB package is missing")
        return path to pkg
    }

    private suspend fun navigation(book: LocalZipBook, pkg: Package): List<Triple<String, String, Int>> {
        val result = mutableListOf<Triple<String, String, Int>>()
        val nav = pkg.items.values.firstOrNull { "nav" in it.properties.split(' ') }?.path
        if (nav != null) {
            val job = currentCoroutineContext(); var navDepth = 0; var activeNavDepth: Int? = null; var listDepth = 0
            var href: String? = null; val label = StringBuilder()
            book.open(nav, 4L * 1024 * 1024)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                HtmlBookEvents.parse(reader, { job.ensureActive() }, { tag ->
                    val active = activeNavDepth != null && navDepth == activeNavDepth
                    when (tag.name) {
                        "nav" -> if (!tag.closing) {
                            navDepth++
                            if (activeNavDepth == null && (tag.attrs["type"]?.split(' ')?.contains("toc") == true || tag.attrs["role"] == "doc-toc")) {
                                activeNavDepth = navDepth
                            }
                        } else {
                            if (activeNavDepth == navDepth) activeNavDepth = null
                            navDepth = (navDepth - 1).coerceAtLeast(0)
                        }
                        "ol", "ul" -> if (active) listDepth += if (tag.closing) -1 else 1
                        "a" -> if (active) {
                            if (!tag.closing) { href = tag.attrs["href"]; label.clear() }
                            else { href?.let { if (label.isNotBlank()) result += Triple(label.toString().trim(), link(nav, it), (listDepth - 1).coerceAtLeast(0)) }; href = null }
                        }
                    }
                }, { if (activeNavDepth != null && navDepth == activeNavDepth && href != null && label.length < 300) label.append(it.take(300 - label.length)) })
            }
        }
        if (result.isEmpty() && pkg.ncx != null) book.open(pkg.ncx, 4L * 1024 * 1024)?.use { stream ->
            val parser = parser(stream); var depth = -1; var capture = false
            val labels = mutableListOf<StringBuilder>(); val targets = mutableListOf<String?>(); val levels = mutableListOf<Int>()
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                currentCoroutineContext().ensureActive()
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.xmlLocalName()) {
                        "navPoint" -> { depth++; labels += StringBuilder(); targets += null; levels += depth }
                        "text" -> capture = true
                        "content" -> if (targets.isNotEmpty()) targets[targets.lastIndex] = parser.xmlAttr("src")?.let { link(pkg.ncx, it) }
                    }
                    XmlPullParser.TEXT -> if (capture && labels.isNotEmpty()) labels.last().append(parser.text)
                    XmlPullParser.END_TAG -> when (parser.xmlLocalName()) {
                        "text" -> capture = false
                        "navPoint" -> {
                            if (targets.isNotEmpty() && labels.isNotEmpty() && levels.isNotEmpty()) {
                                val t = targets.removeAt(targets.lastIndex)
                                val l = labels.removeAt(labels.lastIndex).toString().trim()
                                val level = levels.removeAt(levels.lastIndex)
                                if (t != null && l.isNotBlank()) result += Triple(l, t, level)
                            }
                            if (depth > 0) depth--
                        }
                    }
                }; parser.next()
            }
            // NCX events close children first; reading offsets supply deterministic order later.
        }
        return result
    }
    private fun link(path: String, href: String): String {
        if (URI_SCHEME.containsMatchIn(href)) return href
        val file = if (href.startsWith('#')) path else LocalZipBook.resolve(path.substringBeforeLast('/', ""), href)
        return file + if ('#' in href) "#" + java.net.URLDecoder.decode(href.substringAfter('#').replace("+", "%2B"), "UTF-8") else ""
    }
    private fun parser(input: InputStream) = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false); setInput(input, null) }
    private fun style(name: String) = when (name) {
        "b", "strong", "th" -> ContentStyle.BOLD; "i", "em" -> ContentStyle.ITALIC; "u" -> ContentStyle.UNDERLINE
        "s", "strike", "del" -> ContentStyle.STRIKE; "code", "pre" -> ContentStyle.CODE; "blockquote" -> ContentStyle.QUOTE
        "sub" -> ContentStyle.SUBSCRIPT; "sup" -> ContentStyle.SUPERSCRIPT; else -> null
    }
    private val HIDDEN_TAGS = setOf("head", "script", "style")
    private val LIST_TAGS = setOf("ol", "ul")
    private val HEADING_TAG = Regex("h[1-6]")
    private val URI_SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val BLOCKS = setOf("p", "div", "section", "article", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "pre", "tr")
}
