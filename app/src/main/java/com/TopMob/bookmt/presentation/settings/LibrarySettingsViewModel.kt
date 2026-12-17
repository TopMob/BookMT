package com.TopMob.bookmt.presentation.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.data.importing.DocumentImport
import com.TopMob.bookmt.data.storage.AppStorageManager
import com.TopMob.bookmt.data.storage.StorageBreakdown
import com.TopMob.bookmt.domain.model.Book
import com.TopMob.bookmt.domain.repository.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LibrarySummary(val count: Int, val finished: Int, val reading: Int, val size: Long, val time: Long, val top: List<Book>)

sealed interface FolderScanEvent {
    data class Completed(val imported: Int, val alreadyInLibrary: Int, val failedCount: Int, val limited: Boolean) : FolderScanEvent
    data object Empty : FolderScanEvent
    data object Cancelled : FolderScanEvent
}

@HiltViewModel
class LibrarySettingsViewModel @Inject constructor(
    repository: BookRepository,
    private val imports: DocumentImport,
    private val storageManager: AppStorageManager,
    dispatchers: DispatcherProvider,
) : ViewModel() {
    val summary = repository.observeBooks().map { books ->
        LibrarySummary(books.size, books.count { it.isFinished }, books.count { it.progress > 0f && !it.isFinished },
            books.sumOf { it.fileSizeBytes }, books.sumOf { it.totalReadingTimeMs },
            books.filter { it.totalReadingTimeMs > 0 }.sortedByDescending { it.totalReadingTimeMs }.take(5))
    }.flowOn(dispatchers.default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val progress = imports.progress
    private val mutableStorage = MutableStateFlow<StorageBreakdown?>(null)
    val storage: StateFlow<StorageBreakdown?> = mutableStorage.asStateFlow()
    private val mutableClearingCache = MutableStateFlow(false)
    val clearingCache: StateFlow<Boolean> = mutableClearingCache.asStateFlow()
    private val mutableFolderScanning = MutableStateFlow(false)
    val folderScanning: StateFlow<Boolean> = mutableFolderScanning.asStateFlow()
    private var folderScanJob: Job? = null
    private val _folderScanEvents = Channel<FolderScanEvent>(Channel.BUFFERED)
    val folderScanEvents = _folderScanEvents.receiveAsFlow()
    private val _cacheClearedEvents = Channel<Long>(Channel.BUFFERED)
    val cacheClearedEvents = _cacheClearedEvents.receiveAsFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    fun dismissError() { mutableError.value = null }
    fun refreshStorage() = viewModelScope.launch {
        try {
            mutableStorage.value = storageManager.measure()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {}
    }
    fun clearReadingCache() {
        if (mutableClearingCache.value) return
        mutableClearingCache.value = true
        viewModelScope.launch {
            try {
                val freed = storageManager.clearReadingCache()
                mutableStorage.value = storageManager.measure()
                _cacheClearedEvents.send(freed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableError.value = e.message
            } finally {
                mutableClearingCache.value = false
            }
        }
    }
    fun scanFolder(treeUri: Uri) {
        if (mutableFolderScanning.value) return
        mutableFolderScanning.value = true
        folderScanJob = viewModelScope.launch {
            try {
                val result = imports.scanFolder(treeUri)
                if (result.found == 0 && !result.limited) {
                    _folderScanEvents.send(FolderScanEvent.Empty)
                } else {
                    _folderScanEvents.send(
                        FolderScanEvent.Completed(
                            imported = result.imported,
                            alreadyInLibrary = result.alreadyInLibrary,
                            failedCount = result.failures.size,
                            limited = result.limited,
                        ),
                    )
                }
                if (result.failures.isNotEmpty()) {
                    mutableError.value = result.failures.take(5).joinToString("\n")
                }
                refreshStorage()
            } catch (e: CancellationException) {
                _folderScanEvents.trySend(FolderScanEvent.Cancelled)
                throw e
            } catch (e: Exception) {
                mutableError.value = e.message
            } finally {
                mutableFolderScanning.value = false
            }
        }
    }
    fun cancelFolderScan() {
        folderScanJob?.cancel()
    }
    fun prepareOffline() = viewModelScope.launch {
        try {
            val failures = imports.prepareLibrary()
            if (failures.isNotEmpty()) mutableError.value = failures.joinToString("\n")
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { mutableError.value = e.message }
    }
}
