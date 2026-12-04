package com.TopMob.bookmt.domain.repository

import com.TopMob.bookmt.core.common.Resource
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.model.BookContent
import kotlinx.coroutines.flow.Flow

/**
 * Single source of truth for the book library. Reactive reads return [Flow]s backed by Room so the
 * bookshelf updates automatically; mutations are suspend one-shots.
 */
interface BookRepository {

    /** Observes the full library. Sorting/filtering is applied in the domain/presentation layer. */
    fun observeBooks(): Flow<List<Book>>

    fun observeBook(bookId: Long): Flow<Book?>

    suspend fun getBook(bookId: Long): Book?

    /**
     * Imports a book from a content URI: extracts metadata, persists a [Book] row, and returns it.
     * Heavy body parsing is deferred until the book is opened ([loadContent]).
     */
    suspend fun importBook(uri: String, fileName: String, mimeType: String?): Resource<Book>

    /** Fully parses a previously-imported book's content for reading. */
    suspend fun loadContent(book: Book): Resource<BookContent>

    /** Ensures a legacy external document has an owned local copy without changing its identity. */
    suspend fun prepareOffline(book: Book): Book = book

    suspend fun updateProgress(bookId: Long, progress: Float, position: Int)

    suspend fun saveReadingPosition(bookId: Long, progress: Float, position: Int, anchor: String?, revision: Int) = updateProgress(bookId, progress, position)
    suspend fun saveListeningPosition(bookId: Long, position: Int, anchor: String?) { }
    suspend fun setCompleted(bookId: Long, completed: Boolean) { }
    suspend fun invalidateContent(bookId: Long) { }

    suspend fun updateTags(bookId: Long, tags: List<String>)

    /** Updates the user-editable card fields (title, author, description, cover, tags, series). */
    suspend fun updateMetadata(
        bookId: Long,
        title: String,
        author: String?,
        description: String?,
        coverImagePath: String?,
        tags: List<String>,
        series: String? = null,
        seriesNumber: Int? = null,
    )

    /** Adds [deltaMs] to a book's accumulated reading-time counter. */
    suspend fun addReadingTime(bookId: Long, deltaMs: Long)

    suspend fun deleteBook(bookId: Long)
}
