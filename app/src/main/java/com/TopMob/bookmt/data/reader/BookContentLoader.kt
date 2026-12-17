package com.TopMob.bookmt.data.reader

import android.net.Uri
import com.TopMob.bookmt.data.local.BookMTDatabase
import com.TopMob.bookmt.data.local.dao.BookmarkDao
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.parser.BookParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream

/**
 * Loads parsed [BookContent] with in-memory + disk caching and relocates legacy anchors when
 * content revisions advance.
 */
internal class BookContentLoader(
    private val cacheDir: File?,
    private val bookmarkDao: BookmarkDao?,
    private val database: BookMTDatabase?,
) {
    private data class ContentKey(
        val uri: String,
        val bytes: Long,
        val modified: Long,
        val title: String,
        val format: BookFormat,
    )

    private data class CachedContent(val key: ContentKey, val content: BookContent)

    @Volatile private var cachedContent: CachedContent? = null
    private val contentMutex = Mutex()

    suspend fun load(
        book: Book,
        parser: BookParser,
        openStream: (String) -> InputStream,
    ): BookContent {
        val source = Uri.parse(book.uri)
        val file = if (source.scheme == "file") source.path?.let { File(it) } else null
        val key = file?.takeIf { it.isFile }?.let {
            ContentKey(book.uri, it.length(), it.lastModified(), book.title, book.format)
        }
        cachedContent?.takeIf { key != null && it.key == key }?.let { return it.content }

        return contentMutex.withLock {
            cachedContent?.takeIf { key != null && it.key == key }?.let { return@withLock it.content }
            val disk = cacheDir?.let { DiskBookCache(it) }
            val diskKey = file?.let { disk?.key(it, book.format) }
            var content = diskKey?.let { disk?.read(it) }
            if (content == null) {
                content = if (disk != null && diskKey != null) {
                    disk.writer(diskKey).use { destination ->
                        openStream(book.uri).use { parser.parseTo(it, book.title, destination) }
                    }
                } else {
                    openStream(book.uri).use { parser.parse(it, book.title) }
                }
            }
            val parsed = checkNotNull(content)
            val oldMarks = bookmarkDao?.getForBook(book.id).orEmpty()
            val needsMigration = (book.contentRevision != parsed.revision ||
                oldMarks.any { it.contentRevision != parsed.revision }) &&
                database != null && bookmarkDao != null
            val repaired = if (needsMigration) {
                val needsLegacy = (book.contentRevision != parsed.revision &&
                    ((book.positionAnchor == null && book.lastReadPosition > 0) ||
                        (book.listeningAnchor == null && book.listeningPosition > 0))) ||
                    oldMarks.any { it.contentRevision != parsed.revision && (it.startAnchor == null || it.endAnchor == null) }
                // TXT preserves the original character offsets. Reuse its disk-backed text.
                val legacy = if (needsLegacy && book.format == BookFormat.TXT) parsed else if (needsLegacy) {
                    try { openStream(book.uri).use { parser.parse(it, book.title) } }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { null }
                } else null
                PositionMigration(checkNotNull(database)).relocate(book, oldMarks, legacy, parsed)
            } else {
                parsed
            }
            cachedContent = if (key != null) CachedContent(key, repaired) else null
            disk?.pin(repaired)
            if (diskKey != null) disk?.prune(diskKey)
            repaired
        }
    }

    fun cacheDirectoryFor(book: Book): File? {
        val dir = cacheDir ?: return null
        val uri = Uri.parse(book.uri)
        val source = if (uri.scheme == "file") uri.path?.let { File(it) } else null
        return source?.takeIf { it.isFile }?.let { File(dir, DiskBookCache(dir).key(it, book.format)) }
    }

    suspend fun invalidate(book: Book?, precomputedCacheDir: File? = null) {
        contentMutex.withLock {
            cachedContent = null
            val target = precomputedCacheDir ?: book?.let(::cacheDirectoryFor) ?: return@withLock
            target.deleteRecursively()
        }
    }

    fun clearMemoryIfMatches(uri: String) {
        if (cachedContent?.key?.uri == uri) cachedContent = null
    }
}
