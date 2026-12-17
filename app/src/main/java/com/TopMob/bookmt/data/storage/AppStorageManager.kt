package com.TopMob.bookmt.data.storage

import android.content.Context
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.data.reader.DiskBookCache
import com.TopMob.bookmt.presentation.reader.ReaderPageCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class StorageBreakdown(
    val booksBytes: Long,
    val coversAndFontsBytes: Long,
    val ttsModelsBytes: Long,
    val readingCacheBytes: Long,
)

/** Measures on-device library storage and safely clears disposable reading caches. */
@Singleton
class AppStorageManager @Inject constructor(
    @ApplicationContext context: Context,
    private val dispatchers: DispatcherProvider,
) {
    private val filesDir = context.filesDir
    private val cacheDir = context.cacheDir

    suspend fun measure(): StorageBreakdown = withContext(dispatchers.io) {
        measure(filesDir, cacheDir)
    }

    suspend fun clearReadingCache(): Long = withContext(dispatchers.io) {
        val freed = clearReadingCache(cacheDir)
        ReaderPageCache.clear()
        freed
    }

    companion object {
        internal fun measure(filesDir: File, cacheDir: File): StorageBreakdown =
            StorageBreakdown(
                booksBytes = directorySize(File(filesDir, "books")),
                coversAndFontsBytes = directorySize(File(filesDir, "covers")) +
                    directorySize(File(filesDir, "fonts")),
                ttsModelsBytes = directorySize(File(filesDir, "tts_teratts_models")) +
                    directorySize(File(filesDir, "tts_models")),
                readingCacheBytes = directorySize(File(cacheDir, "reader-documents")),
            )

        internal fun clearReadingCache(cacheDir: File): Long {
            val documents = File(cacheDir, "reader-documents")
            val before = directorySize(documents)
            DiskBookCache(documents).clearUnused()
            return (before - directorySize(documents)).coerceAtLeast(0L)
        }

        private fun directorySize(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length()
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }
}
