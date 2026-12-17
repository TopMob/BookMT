package com.TopMob.bookmt.data.importing

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.core.common.Resource
import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.usecase.ImportBookUseCase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class ImportBatch(val bookIds: List<Long>, val failures: List<String>)

data class ImportProgress(val completed: Int, val total: Int)

data class FolderScanResult(
    val found: Int,
    val imported: Int,
    val alreadyInLibrary: Int,
    val failures: List<String>,
    val limited: Boolean = false,
)

@Singleton
class DocumentImport @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val importBook: ImportBookUseCase,
    private val books: com.TopMob.bookmt.domain.repository.BookRepository,
    private val dispatchers: DispatcherProvider,
) {
    private val mutex = Mutex()
    private val current = MutableStateFlow<ImportProgress?>(null)
    val progress = current.asStateFlow()

    suspend fun prepareLibrary(): List<String> = mutex.withLock {
        val library = books.observeBooks().first()
        val failures = mutableListOf<String>()
        try {
            library.forEachIndexed { index, book ->
                current.value = ImportProgress(index, library.size)
                try { books.prepareOffline(book) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { failures += "${book.title}: ${e.message}" }
                current.value = ImportProgress(index + 1, library.size)
            }
        } finally { current.value = null }
        failures
    }

    suspend fun import(uris: List<Uri>): ImportBatch = mutex.withLock {
        withContext(dispatchers.io) {
            val failures = mutableListOf<String>()
            val bookIds = mutableListOf<Long>()
            val unique = uris.distinct()
            try {
                unique.forEachIndexed { index, uri ->
                    current.value = ImportProgress(index, unique.size)
                    try {
                        val resolver = context.contentResolver
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        } ?: uri.lastPathSegment.orEmpty()
                        val result = importBook(uri.toString(), name, resolver.getType(uri))
                        if (result is Resource.Error) failures += "$name: ${result.message.orEmpty()}"
                        if (result is Resource.Success) bookIds += result.data.id
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { failures += "${uri.lastPathSegment}: ${e.message}" }
                    current.value = ImportProgress(index + 1, unique.size)
                }
            } finally { current.value = null }
            ImportBatch(bookIds, failures)
        }
    }

    suspend fun scanFolder(treeUri: Uri): FolderScanResult = mutex.withLock {
        withContext(dispatchers.io) {
            current.value = ImportProgress(0, 0)
            val resolver = context.contentResolver
            val found = mutableListOf<Triple<Uri, String, String?>>()
            val failures = mutableListOf<String>()
            try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                val queue = ArrayDeque<Pair<String, Int>>()
                val scheduled = hashSetOf(rootId)
                var limited = false
                queue.addLast(rootId to 0)
                while (queue.isNotEmpty() && found.size < MAX_SCAN_FILES) {
                    currentCoroutineContext().ensureActive()
                    val (docId, depth) = queue.removeFirst()
                    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                    resolver.query(
                        childrenUri,
                        arrayOf(
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_MIME_TYPE,
                        ),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            if (found.size >= MAX_SCAN_FILES) {
                                limited = true
                                break
                            }
                            currentCoroutineContext().ensureActive()
                            val childId = cursor.getString(0) ?: continue
                            val name = cursor.getString(1) ?: ""
                            val mime = cursor.getString(2)
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (childId in scheduled) continue
                                if (depth >= MAX_SCAN_DEPTH || scheduled.size >= MAX_SCAN_DIRECTORIES) {
                                    limited = true
                                } else {
                                    scheduled.add(childId)
                                    queue.addLast(childId to (depth + 1))
                                }
                            } else if (isSupportedBookFile(name, mime)) {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                                found += Triple(docUri, name, mime)
                            }
                        }
                    }
                }
                if (found.isEmpty()) {
                    return@withContext FolderScanResult(0, 0, 0, emptyList(), limited)
                }
                val existingIds = books.observeBooks().first().mapTo(HashSet()) { it.id }
                val seenIds = HashSet<Long>()
                var imported = 0
                var alreadyInLibrary = 0
                found.forEachIndexed { index, (docUri, name, mime) ->
                    currentCoroutineContext().ensureActive()
                    current.value = ImportProgress(index, found.size)
                    try {
                        when (val result = importBook(docUri.toString(), name, mime)) {
                            is Resource.Success -> {
                                val id = result.data.id
                                if (id in existingIds || !seenIds.add(id)) {
                                    alreadyInLibrary++
                                } else {
                                    imported++
                                }
                            }
                            is Resource.Error -> failures += "$name: ${result.message.orEmpty()}"
                            Resource.Loading -> Unit
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures += "$name: ${e.message}"
                    }
                    current.value = ImportProgress(index + 1, found.size)
                }
                FolderScanResult(
                    found = found.size,
                    imported = imported,
                    alreadyInLibrary = alreadyInLibrary,
                    failures = failures,
                    limited = limited || queue.isNotEmpty(),
                )
            } finally {
                current.value = null
            }
        }
    }

    companion object {
        private const val MAX_SCAN_DIRECTORIES = 5_000
        private const val MAX_SCAN_DEPTH = 12
        private const val MAX_SCAN_FILES = 5_000

        internal fun isSupportedBookFile(name: String, mimeType: String?): Boolean {
            if (name.isBlank() || name.startsWith(".")) return false
            return BookFormat.fromFileName(name) != BookFormat.UNKNOWN ||
                BookFormat.fromMimeType(mimeType) != BookFormat.UNKNOWN
        }
    }
}
