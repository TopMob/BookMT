package com.TopMob.bookmt

import android.app.Application
import android.widget.Toast
import com.TopMob.bookmt.data.backup.BackupManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class RestoreState { RUNNING, READY, BLOCKED }

@HiltAndroidApp
class BookMTApplication : Application() {
    private val restore = MutableStateFlow(RestoreState.READY)
    internal val restoreState = restore.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(applicationContext)
        if (!BackupManager.needsRestore(this)) return

        restore.value = RestoreState.RUNNING
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val restored = withContext(Dispatchers.IO) {
                    BackupManager.applyPendingRestore(this@BookMTApplication)
                }
                if (!restored) {
                    Toast.makeText(this@BookMTApplication, R.string.backup_restore_rolled_back, Toast.LENGTH_LONG).show()
                }
                restore.value = RestoreState.READY
            } catch (error: Exception) {
                android.util.Log.e("BookMT", "Cannot safely open the library", error)
                restore.value = RestoreState.BLOCKED
            }
        }
    }
}
