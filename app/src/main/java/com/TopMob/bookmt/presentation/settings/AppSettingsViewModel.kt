package com.TopMob.bookmt.presentation.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.TopMob.bookmt.core.common.LocaleManager
import com.TopMob.bookmt.data.backup.BackupManager
import com.TopMob.bookmt.data.tts.DefaultVoices
import com.TopMob.bookmt.data.tts.TtsModelDescriptor
import com.TopMob.bookmt.data.tts.TtsModelRegistry
import com.TopMob.bookmt.domain.model.AppLanguage
import com.TopMob.bookmt.domain.model.ReaderSettings
import com.TopMob.bookmt.domain.repository.AppSettingsRepository
import com.TopMob.bookmt.domain.repository.ReaderSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Exposes app-wide settings (UI language + backup/restore) and applies user changes. */
@HiltViewModel
class AppSettingsViewModel @Inject constructor(
    private val appSettingsRepository: AppSettingsRepository,
    private val readerSettingsRepository: ReaderSettingsRepository,
    private val backupManager: BackupManager,
    private val ttsModelRegistry: TtsModelRegistry,
) : ViewModel() {

    val uiState: StateFlow<AppSettingsUiState> = kotlinx.coroutines.flow.combine(
        appSettingsRepository.settings,
        readerSettingsRepository.settings
    ) { appSettings, readerSettings ->
        AppSettingsUiState(
            language = appSettings.language,
            readerSettings = readerSettings,
            ready = true,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = AppSettingsUiState(language = LocaleManager.applied ?: AppLanguage.SYSTEM),
    )

    private val _backupBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val backupBusy: StateFlow<Boolean> = _backupBusy.asStateFlow()

    val ttsModels: StateFlow<List<TtsModelDescriptor>> = ttsModelRegistry.models

    private val _ttsImportBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    val ttsImportBusy: StateFlow<Boolean> = _ttsImportBusy.asStateFlow()

    private val _events = Channel<BackupEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val _ttsEvents = Channel<TtsModelEvent>(Channel.BUFFERED)
    val ttsEvents = _ttsEvents.receiveAsFlow()

    fun onLanguageChange(language: AppLanguage) {
        viewModelScope.launch { appSettingsRepository.update { it.copy(language = language) } }
    }

    fun onUpdateReaderSettings(transform: (ReaderSettings) -> ReaderSettings) {
        viewModelScope.launch { readerSettingsRepository.update(transform) }
    }

    fun onSelectTtsModel(modelId: String) {
        viewModelScope.launch {
            val normalized = if (modelId == DefaultVoices.BUNDLED_MODEL_ID) "" else modelId
            readerSettingsRepository.update { it.copy(ttsModelId = normalized) }
        }
    }

    fun onImportTtsModel(source: Uri) {
        if (_ttsImportBusy.value) return
        _ttsImportBusy.value = true
        viewModelScope.launch {
            try {
                ttsModelRegistry.importModelArchive(source).fold(
                    onSuccess = { descriptor ->
                        readerSettingsRepository.update { it.copy(ttsModelId = descriptor.id) }
                        _ttsEvents.send(TtsModelEvent.Imported(descriptor.displayName))
                    },
                    onFailure = { error ->
                        _ttsEvents.send(TtsModelEvent.Failed(error.message))
                    },
                )
            } finally {
                _ttsImportBusy.value = false
            }
        }
    }

    fun onDeleteTtsModel(modelId: String) {
        if (_ttsImportBusy.value) return
        viewModelScope.launch {
            if (ttsModelRegistry.deleteModel(modelId)) {
                readerSettingsRepository.update { current ->
                    if (current.ttsModelId == modelId) current.copy(ttsModelId = "") else current
                }
                _ttsEvents.send(TtsModelEvent.Deleted)
            }
        }
    }

    fun onExportBackup(target: Uri) = performBackup { backupManager.export(target).fold({ BackupEvent.Exported }, { BackupEvent.Failed(it.message) }) }
    fun onImportBackup(source: Uri) = performBackup { backupManager.import(source).fold({ BackupEvent.Imported }, { BackupEvent.Failed(it.message) }) }

    private fun performBackup(action: suspend () -> BackupEvent) {
        if (_backupBusy.value) return
        _backupBusy.value = true
        viewModelScope.launch {
            try { _events.send(action()) }
            finally { _backupBusy.value = false }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

data class AppSettingsUiState(
    val language: AppLanguage = AppLanguage.SYSTEM,
    val readerSettings: ReaderSettings = ReaderSettings(),
    val ready: Boolean = false,
)

/** One-off results of a backup/restore action, surfaced to the screen. */
sealed interface BackupEvent {
    data object Exported : BackupEvent
    data object Imported : BackupEvent
    data class Failed(val message: String?) : BackupEvent
}

/** One-off results of a local TTS model import/delete action. */
sealed interface TtsModelEvent {
    data class Imported(val displayName: String) : TtsModelEvent
    data object Deleted : TtsModelEvent
    data class Failed(val message: String?) : TtsModelEvent
}
