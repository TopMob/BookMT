package com.TopMob.bookmt.data.repository

import android.content.ContentResolver
import android.net.Uri
import com.TopMob.bookmt.data.importing.OwnedBookStorage
import com.TopMob.bookmt.data.local.dao.BookDao
import com.TopMob.bookmt.data.mapper.toDomain
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.parser.BookParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Manages owned local book files and cover images on disk, keeping file cleanup synchronized
 * with Room metadata references.
 */
internal class BookAssetStorage(
    private val storageDir: File?,
    private val contentResolver: ContentResolver,
    private val bookDao: BookDao,
) {
    private val assetMutex = Mutex()
    private val offlineMutex = Mutex()
    private val checkedFb2Covers = mutableSetOf<String>()

    suspend fun copyBookToStorage(sourceUri: String, format: BookFormat): String {
        val directory = storageDir ?: return sourceUri
        return OwnedBookStorage.copy(
            contentResolver,
            Uri.parse(sourceUri),
            directory,
            format.name.lowercase(),
        ).toString()
    }

    suspend fun ensureOwnedCopy(book: Book): Book {
        val directory = storageDir ?: return book
        return offlineMutex.withLock {
            val current = bookDao.getById(book.id)?.toDomain() ?: error("Book not found")
            val source = Uri.parse(current.uri)
            val owned = source.scheme == "file" && source.path?.let {
                File(it).canonicalFile.parentFile == directory.canonicalFile
            } == true
            if (owned) {
                check(File(checkNotNull(source.path)).isFile) { "Local book file is missing" }
                return@withLock current
            }
            var local = OwnedBookStorage.copy(
                contentResolver,
                source,
                directory,
                current.format.name.lowercase(),
            )
            val duplicate = bookDao.getByUri(local.toString())
            if (duplicate != null && duplicate.id != current.id) {
                // Keep both legacy records and their annotations when identical files were imported earlier.
                val distinct = File(directory, "legacy-${current.id}.${current.format.name.lowercase()}")
                File(checkNotNull(local.path)).copyTo(distinct, overwrite = true)
                local = Uri.fromFile(distinct)
            }
            val size = File(checkNotNull(local.path)).length()
            bookDao.updateSource(current.id, local.toString(), size)
            current.copy(uri = local.toString(), fileSizeBytes = size)
        }
    }

    /** Repairs the historical FB2 import omission without replacing user metadata or anchors. */
    suspend fun repairMissingFb2Cover(
        book: Book,
        parser: BookParser,
        openStream: (String) -> InputStream,
    ) {
        if (book.format != BookFormat.FB2 || !book.coverImagePath.isNullOrBlank() || storageDir == null) return
        assetMutex.withLock {
            val current = bookDao.getById(book.id) ?: return@withLock
            if (!current.coverImagePath.isNullOrBlank()) return@withLock
            val file = Uri.parse(book.uri).path?.let { File(it) }
            val key = "${book.id}/${book.uri}/${file?.length()}/${file?.lastModified()}"
            if (key in checkedFb2Covers) return@withLock
            var cover: String? = null
            try {
                val metadata = openStream(book.uri).use { parser.parseMetadata(it, book.title) }
                cover = saveCoverImage(metadata.coverImageBytes)
                if (cover != null && bookDao.setCoverIfMissing(book.id, cover) == 0) deleteUnreferencedCover(cover)
                checkedFb2Covers += key
            } catch (error: CancellationException) {
                cover?.let { deleteUnreferencedCover(it) }
                throw error
            } catch (_: Exception) {
                cover?.let { deleteUnreferencedCover(it) } // Cover failure cannot prevent reading.
            }
        }
    }

    suspend fun <T> withAssetLock(block: suspend () -> T): T = assetMutex.withLock { block() }

    suspend fun deleteOwnedBookIfUnreferenced(uri: String) {
        val owned = storageDir?.canonicalFile ?: return
        if (bookDao.getByUri(uri) != null) return
        val parsed = Uri.parse(uri)
        if (parsed.scheme == "file") {
            val file = parsed.path?.let { File(it).canonicalFile }
            if (file?.parentFile == owned) file.delete()
        }
    }

    suspend fun deleteUnreferencedCover(path: String?) {
        if (path == null) return
        val parent = storageDir?.parentFile ?: return
        // Cleanup is best effort after the metadata transaction has succeeded.
        try {
            if (bookDao.countByCoverPath(path) > 0) return
            val directory = File(parent, "covers").canonicalFile
            val cover = File(path).canonicalFile
            if (cover.isFile && cover.parentFile == directory) cover.delete()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Retain the old file if reference checks are unavailable.
        }
    }

    fun saveCoverImage(bytes: ByteArray?): String? {
        val nonNullBytes = bytes?.takeIf { it.isNotEmpty() } ?: return null
        val parent = storageDir?.parentFile ?: return null
        val coversDir = File(parent, "covers").apply { mkdirs() }
        val file = File(coversDir, "${UUID.randomUUID()}.jpg")
        return try {
            file.writeBytes(nonNullBytes)
            file.absolutePath
        } catch (_: Exception) {
            null
        }
    }
}
