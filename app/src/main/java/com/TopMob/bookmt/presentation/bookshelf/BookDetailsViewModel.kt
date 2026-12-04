package com.TopMob.bookmt.presentation.bookshelf

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.repository.BookRepository
import com.TopMob.bookmt.presentation.navigation.Screen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface BookDetailsState {
    data object Loading : BookDetailsState
    data object NotFound : BookDetailsState
    data class Loaded(val book: Book) : BookDetailsState
}

/** Backs the book details/edit screen: observes one book and persists user edits to its card. */
@HiltViewModel
class BookDetailsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: BookRepository,
    private val dispatchers: DispatcherProvider,
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {

    private val bookId: Long = checkNotNull(savedStateHandle[Screen.ARG_BOOK_ID]) {
        "BookDetailsViewModel requires a '${Screen.ARG_BOOK_ID}' argument"
    }

    val bookState: StateFlow<BookDetailsState> = repository.observeBook(bookId)
        .map { it?.let { BookDetailsState.Loaded(it) } ?: BookDetailsState.NotFound }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), BookDetailsState.Loading)

    private val _isSaving = MutableStateFlow(false)
    val isSaving = _isSaving.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    fun clearError() { _error.value = null }
    private val importedCovers = java.util.Collections.synchronizedSet(mutableSetOf<java.io.File>())
    private val cleanupScope = CoroutineScope(SupervisorJob() + dispatchers.io)

    fun importCover(uri: android.net.Uri, onImported: (String) -> Unit) {
        if (_isSaving.value) return
        _isSaving.value = true
        viewModelScope.launch {
            try {
                val path = withContext(dispatchers.io) {
                    val dir = java.io.File(context.filesDir, "covers").apply { mkdirs() }
                    val target = java.io.File(dir, "cover_${bookId}_${java.util.UUID.randomUUID()}.img")
                    importedCovers += target
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            target.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= 20L * 1024 * 1024) { "Cover exceeds 20 MB" }
                                    output.write(buffer, 0, count)
                                }
                            }
                        } ?: error("Cannot open cover")
                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeFile(target.path, bounds)
                        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Invalid image file" }
                        target.absolutePath
                    } catch (e: Exception) { target.delete(); throw e }
                }
                onImported(path)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _error.value = e.message ?: "Cannot import cover" }
            finally {
                _isSaving.value = false
                if (!currentCoroutineContext().isActive) {
                    withContext(NonCancellable + dispatchers.io) { cleanImportedCovers() }
                }
            }
        }
    }

    fun save(
        title: String,
        author: String?,
        description: String?,
        coverImagePath: String?,
        tags: List<String>,
        series: String? = null,
        seriesNumber: Int? = null,
        onSaved: () -> Unit,
    ) {
        if (_isSaving.value) return
        _isSaving.value = true
        viewModelScope.launch {
            try {
                val cleanSeries = series?.trim()?.ifBlank { null }
                val cleanNumber = if (cleanSeries != null) seriesNumber?.takeIf { it > 0 } else null
                repository.updateMetadata(
                    bookId = bookId,
                    title = title.trim().ifBlank { "Untitled" },
                    author = author?.trim()?.ifBlank { null },
                    description = description?.trim()?.ifBlank { null },
                    coverImagePath = coverImagePath,
                    tags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
                    series = cleanSeries,
                    seriesNumber = cleanNumber,
                )
                withContext(dispatchers.io) { cleanImportedCovers() }
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to save book details"
            } finally {
                _isSaving.value = false
            }
        }
    }

    private suspend fun cleanImportedCovers() {
        // Reload after a cancelled save: Room may have committed before cancellation was delivered.
        val persisted = runCatching { repository.getBook(bookId)?.coverImagePath }.getOrElse { return }
        val files = synchronized(importedCovers) { importedCovers.toList() }
        files.forEach { file ->
            if (file.absolutePath == persisted || !file.exists() || file.delete()) importedCovers.remove(file)
        }
    }

    override fun onCleared() {
        cleanupScope.launch { cleanImportedCovers() }
        super.onCleared()
    }
}
