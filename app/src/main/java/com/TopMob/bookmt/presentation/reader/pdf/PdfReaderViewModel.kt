package com.TopMob.bookmt.presentation.reader.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.data.pdf.PdfDocumentHelper
import com.TopMob.bookmt.data.pdf.PdfDocumentSession
import com.TopMob.bookmt.data.pdf.PdfOpenResult
import com.TopMob.bookmt.data.pdf.PdfSearchResult
import com.TopMob.bookmt.data.pdf.PdfTocEntry
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.model.Bookmark
import com.TopMob.bookmt.domain.model.BookmarkType
import com.TopMob.bookmt.domain.repository.BookRepository
import com.TopMob.bookmt.domain.usecase.ManageBookmarksUseCase
import com.TopMob.bookmt.presentation.navigation.Screen
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class PdfReaderState(
    val book: Book? = null,
    val page: Int = 0,
    val count: Int = 0,
    val bitmap: Bitmap? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val bookmarks: List<Bookmark> = emptyList(),
    val requiresPassword: Boolean = false,
    val wrongPassword: Boolean = false,
    val toc: List<PdfTocEntry> = emptyList(),
    val searchQuery: String = "",
    val searchBusy: Boolean = false,
    val searchResults: List<PdfSearchResult> = emptyList(),
    val searchLimited: Boolean = false,
    val pageText: String? = null,
    val loadingPageText: Boolean = false,
    val nightMode: Boolean = false,
)

@HiltViewModel
class PdfReaderViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val repository: BookRepository,
    private val bookmarks: ManageBookmarksUseCase,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val id: Long = checkNotNull(savedState[Screen.ARG_BOOK_ID])
    private val initialOffset: Int = savedState[Screen.ARG_OFFSET] ?: -1
    private val mutable = MutableStateFlow(PdfReaderState())
    val state = mutable.asStateFlow()

    private val mutex = Mutex()
    private val pdfBoxMutex = Mutex()
    private var renderer: PdfRenderer? = null
    private var sourceFile: File? = null
    private var temporary: File? = null
    private var decryptedTemporary: File? = null
    private var pdfSession: PdfDocumentSession? = null
    private val pageTextCache = object : LinkedHashMap<Int, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean = size > 150
    }

    private var renderJob: Job? = null
    private var metadataJob: Job? = null
    private var searchJob: Job? = null
    private var pageTextJob: Job? = null
    private var sessionStart: Long? = null

    init {
        viewModelScope.launch { bookmarks.observe(id).collect { entries -> mutable.update { it.copy(bookmarks = entries) } } }
        viewModelScope.launch {
            try {
                val book = repository.prepareOffline(repository.getBook(id) ?: error("Book not found"))
                mutable.update { it.copy(book = book) }
                val file = withContext(dispatchers.io) {
                    mutex.withLock {
                        val parsedUri = book.uri.toUri()
                        val resolved = if (parsedUri.scheme == "file" && parsedUri.path != null && File(parsedUri.path!!).isFile) {
                            File(parsedUri.path!!)
                        } else {
                            val temp = File.createTempFile("reader-", ".pdf", context.cacheDir)
                            temporary = temp
                            context.contentResolver.openInputStream(parsedUri)?.use { input ->
                                temp.outputStream().use { input.copyTo(it) }
                            } ?: error("Cannot open PDF")
                            temp
                        }
                        sourceFile = resolved
                        resolved
                    }
                }
                val count = withContext(dispatchers.io) {
                    mutex.withLock {
                        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        val pdf = try {
                            PdfRenderer(descriptor)
                        } catch (e: SecurityException) {
                            descriptor.close()
                            throw e
                        } catch (e: Exception) {
                            descriptor.close()
                            throw e
                        }
                        renderer = pdf
                        pdf.pageCount
                    }
                }
                require(count > 0) { "PDF has no pages" }
                mutable.update { it.copy(book = book, count = count) }
                val targetPage = initialOffset.takeIf { it >= 0 } ?: book.lastReadPosition
                savedState[Screen.ARG_OFFSET] = -1
                goTo(targetPage)
                loadOutlineAsync(file)
            } catch (_: SecurityException) {
                mutable.update { it.copy(loading = false, requiresPassword = true, wrongPassword = false, error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.update { it.copy(loading = false, error = e.message) }
            }
        }
    }

    private fun loadOutlineAsync(file: File) {
        metadataJob?.cancel()
        metadataJob = viewModelScope.launch(dispatchers.io) {
            try {
                val toc = pdfBoxMutex.withLock {
                    val session = pdfSession ?: when (val res = PdfDocumentHelper.openDocument(context, file)) {
                        is PdfOpenResult.Opened -> res.session.also { pdfSession = it }
                        else -> null
                    }
                    session?.let { runCatching { it.extractOutline() }.getOrDefault(emptyList()) } ?: emptyList()
                }
                if (toc.isNotEmpty()) {
                    mutable.update { it.copy(toc = toc) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Non-fatal: outline / text extraction is optional enhancement and must not mask PdfRenderer state.
            }
        }
    }

    fun submitPassword(password: String) {
        val file = sourceFile ?: return
        metadataJob?.cancel()
        renderJob?.cancel()
        searchJob?.cancel()
        pageTextJob?.cancel()
        mutable.update { it.copy(loading = true, wrongPassword = false, error = null) }
        metadataJob = viewModelScope.launch {
            var openedSession: PdfDocumentSession? = null
            var tempDecrypted: File? = null
            var publishedSession = false
            try {
                when (val result = withContext(dispatchers.io) { PdfDocumentHelper.openDocument(context, file, password) }) {
                    is PdfOpenResult.PasswordRequired -> {
                        mutable.update { it.copy(loading = false, requiresPassword = true, wrongPassword = true) }
                    }
                    is PdfOpenResult.Error -> {
                        mutable.update { it.copy(loading = false, requiresPassword = false, error = result.message) }
                    }
                    is PdfOpenResult.Opened -> {
                        openedSession = result.session
                        val (count, toc) = withContext(dispatchers.io) {
                            val decFile = File.createTempFile("reader-dec-", ".pdf", context.cacheDir)
                            tempDecrypted = decFile
                            result.session.saveDecryptedCopy(decFile)
                            val descriptor = ParcelFileDescriptor.open(decFile, ParcelFileDescriptor.MODE_READ_ONLY)
                            val pdf = try {
                                PdfRenderer(descriptor)
                            } catch (e: Exception) {
                                descriptor.close()
                                throw e
                            }
                            mutex.withLock {
                                renderer?.close()
                                renderer = pdf
                                decryptedTemporary?.delete()
                                decryptedTemporary = decFile
                            }
                            val outline = pdfBoxMutex.withLock {
                                pdfSession?.close()
                                pageTextCache.clear()
                                pdfSession = result.session
                                publishedSession = true
                                runCatching { result.session.extractOutline() }.getOrDefault(emptyList())
                            }
                            pdf.pageCount to outline
                        }
                        require(count > 0) { "PDF has no pages" }
                        mutable.update {
                            it.copy(
                                requiresPassword = false,
                                wrongPassword = false,
                                count = count,
                                toc = toc,
                            )
                        }
                        val targetPage = initialOffset.takeIf { it >= 0 } ?: (mutable.value.book?.lastReadPosition ?: 0)
                        savedState[Screen.ARG_OFFSET] = -1
                        goTo(targetPage)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.update { it.copy(loading = false, error = e.message) }
            } finally {
                if (!publishedSession) {
                    openedSession?.close()
                    tempDecrypted?.let { if (decryptedTemporary != it) it.delete() }
                }
            }
        }
    }

    fun goTo(index: Int) {
        if (mutable.value.count == 0) return
        val page = index.coerceIn(0, mutable.value.count - 1)
        renderJob?.cancel()
        pageTextJob?.cancel()
        mutable.update { it.copy(page = page, loading = true, error = null, pageText = null, loadingPageText = false) }
        renderJob = viewModelScope.launch {
            var generatedBitmap: Bitmap? = null
            var published = false
            try {
                val rendered = withContext(dispatchers.default) {
                    mutex.withLock {
                        val pdf = renderer ?: error("PDF closed")
                        pdf.openPage(page).use { source ->
                            // Bound bitmap memory, including unusually tall or wide pages.
                            val maxDimension = maxOf(source.width, source.height).coerceAtLeast(1)
                            val scale = minOf(2f, 2048f / maxDimension)
                            val bitmap = createBitmap(
                                (source.width * scale).toInt().coerceAtLeast(1),
                                (source.height * scale).toInt().coerceAtLeast(1),
                            )
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                // Retain ownership here even if withContext cancels on its return.
                                generatedBitmap = bitmap
                                bitmap
                            } catch (e: Exception) { bitmap.recycle(); throw e }
                        }
                    }
                }
                ensureActive()
                mutable.update { it.copy(bitmap = rendered, loading = false) }
                // Compose may retain this bitmap for drawing after the state changes. Let the GC
                // release published bitmaps once both the renderer and UI have dropped them.
                published = true
                repository.updateProgress(id, (page + 1f) / mutable.value.count, page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.update { it.copy(loading = false, error = e.message) }
            } finally {
                if (!published) generatedBitmap?.recycle()
            }
        }
    }

    private suspend fun ensurePdfSessionLocked(): PdfDocumentSession? {
        pdfSession?.let { return it }
        val file = sourceFile ?: return null
        return when (val result = PdfDocumentHelper.openDocument(context, file)) {
            is PdfOpenResult.Opened -> result.session.also { pdfSession = it }
            else -> null
        }
    }

    private fun getOrExtractPageTextLocked(session: PdfDocumentSession, pageIndex: Int): String {
        pageTextCache[pageIndex]?.let { return it }
        val extracted = runCatching { session.extractPageText(pageIndex) }.getOrDefault("")
        pageTextCache[pageIndex] = extracted
        return extracted
    }

    fun onSearchQueryChange(query: String) {
        mutable.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            mutable.update { it.copy(searchBusy = false, searchResults = emptyList(), searchLimited = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(250L)
            val pageCount = mutable.value.count
            if (pageCount <= 0) return@launch
            mutable.update { it.copy(searchBusy = true) }
            try {
                val results = withContext(dispatchers.io) {
                    PdfDocumentHelper.searchPages(
                        pageCount = pageCount,
                        query = trimmed,
                        maxResults = PdfDocumentHelper.MAX_SEARCH_RESULTS,
                    ) { pageIndex ->
                        // Yield between pages to visible-page requests and cancelled searches.
                        pdfBoxMutex.withLock {
                            val session = ensurePdfSessionLocked() ?: return@withLock ""
                            getOrExtractPageTextLocked(session, pageIndex)
                        }
                    }
                }
                mutable.update {
                    it.copy(
                        searchBusy = false,
                        searchResults = results,
                        searchLimited = results.size >= PdfDocumentHelper.MAX_SEARCH_RESULTS,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update { it.copy(searchBusy = false, searchResults = emptyList(), searchLimited = false) }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        mutable.update {
            it.copy(
                searchQuery = "",
                searchBusy = false,
                searchResults = emptyList(),
                searchLimited = false,
            )
        }
    }

    fun loadCurrentPageText() {
        val targetPage = mutable.value.page
        pageTextJob?.cancel()
        mutable.update { it.copy(loadingPageText = true, pageText = null) }
        pageTextJob = viewModelScope.launch {
            try {
                val text = withContext(dispatchers.io) {
                    pdfBoxMutex.withLock {
                        val session = ensurePdfSessionLocked() ?: return@withLock ""
                        getOrExtractPageTextLocked(session, targetPage)
                    }
                }
                if (mutable.value.page == targetPage) {
                    mutable.update { it.copy(pageText = text, loadingPageText = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (mutable.value.page == targetPage) {
                    mutable.update { it.copy(pageText = "", loadingPageText = false) }
                }
            }
        }
    }

    fun dismissPageText() {
        pageTextJob?.cancel()
        mutable.update { it.copy(pageText = null, loadingPageText = false) }
    }

    fun toggleNightMode() {
        mutable.update { it.copy(nightMode = !it.nightMode) }
    }

    fun addBookmark(pageLabel: String) = action {
        val s = mutable.value
        if (s.count > 0 && s.bookmarks.none { it.position == s.page && it.type == BookmarkType.BOOKMARK }) bookmarks.add(
            Bookmark(bookId = id, type = BookmarkType.BOOKMARK, position = s.page, textSnippet = pageLabel))
    }

    fun addQuoteNote(pageLabel: String, excerpt: String, note: String) = action {
        val s = mutable.value
        if (s.count <= 0) return@action
        val trimmedNote = note.trim()
        val trimmedExcerpt = excerpt.trim().replace(Regex("\\s+"), " ").take(240)
        bookmarks.add(
            Bookmark(
                bookId = id,
                type = if (trimmedNote.isNotEmpty()) BookmarkType.NOTE else BookmarkType.HIGHLIGHT,
                position = s.page,
                textSnippet = trimmedExcerpt.ifBlank { pageLabel },
                note = trimmedNote.takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun deleteBookmark(id: Long) = action { bookmarks.delete(id) }
    private fun action(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { mutable.update { it.copy(error = e.message) } }
    }
    fun resume() { if (sessionStart == null) sessionStart = SystemClock.elapsedRealtime() }
    fun pause() {
        val start = sessionStart ?: return
        sessionStart = null
        val elapsed = SystemClock.elapsedRealtime() - start
        if (elapsed <= 0L) return
        viewModelScope.launch(NonCancellable) {
            try { repository.addReadingTime(id, elapsed) }
            catch (e: Exception) { mutable.update { it.copy(error = e.message) } }
        }
    }
    override fun onCleared() {
        pause()
        renderJob?.cancel()
        metadataJob?.cancel()
        searchJob?.cancel()
        pageTextJob?.cancel()
        mutable.update { it.copy(bitmap = null) }
        viewModelScope.launch(NonCancellable + dispatchers.io) {
            mutex.withLock {
                renderer?.close()
                renderer = null
                temporary?.delete()
                temporary = null
                decryptedTemporary?.delete()
                decryptedTemporary = null
            }
            pdfBoxMutex.withLock {
                pdfSession?.close()
                pdfSession = null
                pageTextCache.clear()
            }
        }
        super.onCleared()
    }
}
