package com.TopMob.bookmt.data.repository

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.core.common.Resource
import com.TopMob.bookmt.data.local.BookMTDatabase
import com.TopMob.bookmt.data.local.dao.BookDao
import com.TopMob.bookmt.data.local.dao.BookmarkDao
import com.TopMob.bookmt.data.mapper.toDomain
import com.TopMob.bookmt.data.mapper.toEntity
import com.TopMob.bookmt.data.parser.BookParserFactory
import com.TopMob.bookmt.data.reader.BookContentLoader
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.repository.BookRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Default [BookRepository]. Bridges Room (library metadata), [BookAssetStorage] (owned files and
 * covers), and [BookContentLoader] (parsed content caching and anchor migration).
 *
 * Time is injected as a lambda so the repository is unit-testable without touching the system clock.
 */
class BookRepositoryImpl(
    private val bookDao: BookDao,
    private val parserFactory: BookParserFactory,
    private val contentResolver: ContentResolver,
    private val dispatchers: DispatcherProvider,
    private val now: () -> Long = System::currentTimeMillis,
    storageDir: File? = null,
    cacheDir: File? = null,
    bookmarkDao: BookmarkDao? = null,
    database: BookMTDatabase? = null,
) : BookRepository {

    private val assets = BookAssetStorage(storageDir, contentResolver, bookDao)
    private val contentLoader = BookContentLoader(cacheDir, bookmarkDao, database)

    override fun observeBooks(): Flow<List<Book>> =
        bookDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeBook(bookId: Long): Flow<Book?> =
        bookDao.observeById(bookId).map { it?.toDomain() }

    override suspend fun getBook(bookId: Long): Book? =
        withContext(dispatchers.io) { bookDao.getById(bookId)?.toDomain() }

    override suspend fun importBook(
        uri: String,
        fileName: String,
        mimeType: String?,
    ): Resource<Book> = withContext(dispatchers.io) {
        // A content-addressed file can also belong to a concurrent import or deletion.
        // Keep publication, Room insertion and failure cleanup in the same critical section.
        assets.withAssetLock {
            var newStoredUri: String? = null
            var newCover: String? = null
            try {
                // Avoid duplicates: a book already imported from this URI is returned as-is.
                bookDao.getByUri(uri)?.let { return@withAssetLock Resource.Success(it.toDomain()) }

                val parser = parserFactory.parserFor(fileName, mimeType)
                    ?: return@withAssetLock Resource.Error(
                        IllegalArgumentException("Unsupported format for $fileName"),
                    )

                val storedUri = assets.copyBookToStorage(uri, parser.format)
                bookDao.getByUri(storedUri)?.let { return@withAssetLock Resource.Success(it.toDomain()) }
                newStoredUri = storedUri
                val metadata = openStream(storedUri).use { parser.parseMetadata(it, fileName) }
                val cover = assets.saveCoverImage(metadata.coverImageBytes)
                newCover = cover

                val entity = Book(
                    uri = storedUri,
                    coverImagePath = cover,
                    title = metadata.title,
                    description = metadata.description,
                    author = metadata.author,
                    series = metadata.series,
                    seriesNumber = metadata.seriesNumber,
                    format = parser.format.takeIf { it != BookFormat.UNKNOWN }
                        ?: BookFormat.fromFileName(fileName),
                    addedTimestamp = now(),
                    fileSizeBytes = if (storedUri.startsWith("file:")) {
                        Uri.parse(storedUri).path?.let { File(it).length() } ?: 0L
                    } else {
                        fileSizeOf(uri)
                    },
                ).toEntity()

                val id = bookDao.insert(entity)
                if (id == -1L) assets.deleteUnreferencedCover(newCover)
                val saved = bookDao.getByUri(storedUri)?.toDomain() ?: error("Insert failed")
                Resource.Success(saved)
            } catch (t: Throwable) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    assets.deleteUnreferencedCover(newCover)
                    newStoredUri?.let { assets.deleteOwnedBookIfUnreferenced(it) }
                }
                if (t is CancellationException) throw t
                Resource.Error(t)
            }
        }
    }

    override suspend fun loadContent(book: Book): Resource<BookContent> =
        withContext(dispatchers.io) {
            try {
                val parser = parserFactory.parserFor(book.format)
                    ?: parserFactory.parserFor(book.uri, null)
                    ?: return@withContext Resource.Error(
                        IllegalStateException("No parser for ${book.format}"),
                    )
                val local = prepareOffline(book)
                assets.repairMissingFb2Cover(local, parser, ::openStream)
                Resource.Success(contentLoader.load(local, parser, ::openStream))
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Resource.Error(t)
            }
        }

    override suspend fun prepareOffline(book: Book): Book =
        withContext(dispatchers.io) { assets.ensureOwnedCopy(book) }

    override suspend fun updateProgress(bookId: Long, progress: Float, position: Int) {
        withContext(dispatchers.io) {
            bookDao.updateProgress(bookId, progress, position, now())
        }
    }

    override suspend fun saveReadingPosition(
        bookId: Long,
        progress: Float,
        position: Int,
        anchor: String?,
        revision: Int,
    ) = withContext(dispatchers.io) {
        bookDao.saveReadingPosition(
            bookId,
            progress.coerceIn(0f, 1f),
            position.coerceAtLeast(0),
            anchor,
            revision,
            now(),
        )
    }

    override suspend fun saveListeningPosition(bookId: Long, position: Int, anchor: String?) =
        withContext(dispatchers.io) { bookDao.saveListeningPosition(bookId, position.coerceAtLeast(0), anchor) }

    override suspend fun setCompleted(bookId: Long, completed: Boolean) =
        withContext(dispatchers.io) { bookDao.setCompleted(bookId, completed) }

    override suspend fun invalidateContent(bookId: Long) = withContext(dispatchers.io) {
        val book = bookDao.getById(bookId)?.toDomain()
        contentLoader.invalidate(book)
    }

    override suspend fun updateTags(bookId: Long, tags: List<String>) {
        withContext(dispatchers.io) { bookDao.updateTags(bookId, tags) }
    }

    override suspend fun updateMetadata(
        bookId: Long,
        title: String,
        author: String?,
        description: String?,
        coverImagePath: String?,
        tags: List<String>,
        series: String?,
        seriesNumber: Int?,
    ) {
        withContext(dispatchers.io) {
            assets.withAssetLock {
                val previous = bookDao.getById(bookId)?.coverImagePath
                bookDao.updateMetadata(bookId, title, author, description, coverImagePath, tags, series, seriesNumber)
                if (previous != coverImagePath) assets.deleteUnreferencedCover(previous)
            }
        }
    }

    override suspend fun addReadingTime(bookId: Long, deltaMs: Long) {
        if (deltaMs <= 0L) return
        withContext(dispatchers.io) { bookDao.addReadingTime(bookId, deltaMs) }
    }

    override suspend fun deleteBook(bookId: Long) {
        withContext(dispatchers.io) {
            var deletedBook: Book? = null
            var cacheDirToDelete: File? = null
            assets.withAssetLock {
                val book = bookDao.getById(bookId) ?: return@withAssetLock
                val domainBook = book.toDomain()
                deletedBook = domainBook
                // Compute cache directory before deleting the source file (key depends on file size & mtime).
                cacheDirToDelete = contentLoader.cacheDirectoryFor(domainBook)
                contentLoader.clearMemoryIfMatches(book.uri)
                bookDao.deleteById(bookId)
                assets.deleteOwnedBookIfUnreferenced(book.uri)
                assets.deleteUnreferencedCover(book.coverImagePath)
            }
            deletedBook?.let { contentLoader.invalidate(it, cacheDirToDelete) }
        }
    }

    private fun openStream(uri: String) =
        contentResolver.openInputStream(Uri.parse(uri))
            ?: throw IOException("Cannot open stream for $uri")

    /** Best-effort file size via the SAF metadata column; 0 when the provider doesn't report it. */
    private fun fileSizeOf(uri: String): Long = runCatching {
        contentResolver.query(Uri.parse(uri), null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getLong(idx) else 0L
        } ?: 0L
    }.getOrDefault(0L)
}
