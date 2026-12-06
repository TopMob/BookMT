package com.TopMob.bookmt.presentation.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.data.tts.DefaultVoices
import com.TopMob.bookmt.data.tts.TtsModelDescriptor
import com.TopMob.bookmt.domain.model.ReaderSettings
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.VoiceProfile
import com.TopMob.bookmt.presentation.util.formatFileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun TtsPreferences(
    settings: ReaderSettings,
    update: ((ReaderSettings) -> ReaderSettings) -> Unit,
    models: List<TtsModelDescriptor> = emptyList(),
    importBusy: Boolean = false,
    onSelectModel: ((String) -> Unit)? = null,
    onImportModel: (() -> Unit)? = null,
    onDeleteModel: ((String) -> Unit)? = null,
) {
    var license by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<TtsModelDescriptor?>(null) }

    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Text(stringResource(R.string.tts_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.tts_description), style = MaterialTheme.typography.bodySmall)

    if (models.isNotEmpty() && onSelectModel != null) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.tts_models_title), style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Column(Modifier.selectableGroup()) {
            models.forEach { model ->
                val selected = (settings.ttsModelId.isBlank() && model.isBundled) ||
                    settings.ttsModelId == model.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectModel(model.id) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = { onSelectModel(model.id) })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(model.displayName, style = MaterialTheme.typography.bodyMedium)
                        val detail = if (model.isBundled) {
                            stringResource(R.string.tts_model_bundled)
                        } else if (model.sizeBytes > 0L) {
                            stringResource(R.string.tts_model_imported_meta, model.voices.size, formatFileSize(model.sizeBytes))
                        } else {
                            stringResource(R.string.tts_model_imported_voices, model.voices.size)
                        }
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!model.isBundled && onDeleteModel != null) {
                        IconButton(enabled = !importBusy, onClick = { pendingDelete = model }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.tts_model_delete),
                            )
                        }
                    }
                }
            }
        }
        if (onImportModel != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(enabled = !importBusy, onClick = onImportModel) {
                Text(stringResource(if (importBusy) R.string.tts_model_importing else R.string.tts_model_import))
            }
            if (importBusy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.tts_model_import_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
    }

    val activeVoices = remember(models, settings.ttsModelId) {
        val selectedModel = models.firstOrNull {
            (settings.ttsModelId.isBlank() && it.isBundled) || settings.ttsModelId == it.id
        }
        selectedModel?.voices?.takeIf { it.isNotEmpty() } ?: DefaultVoices.allBundled
    }
    val assignment = remember(activeVoices, settings) { DefaultVoices.forVoices(activeVoices, settings) }

    Spacer(Modifier.height(8.dp))
    VoiceChipRow(
        title = stringResource(R.string.tts_voice_narrator),
        voices = activeVoices,
        selectedId = assignment.narrator.id,
        onSelect = { voice ->
            val isMale = SpeakerRole.MALE_CHARACTER in voice.suitableRoles &&
                SpeakerRole.FEMALE_CHARACTER !in voice.suitableRoles
            update { it.copy(ttsNarratorVoiceId = voice.id, ttsMaleVoice = isMale) }
        },
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(R.string.tts_multi_voice), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.tts_multi_voice_desc), style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = settings.ttsMultiVoice,
            onCheckedChange = { enabled -> update { it.copy(ttsMultiVoice = enabled) } },
        )
    }
    if (settings.ttsMultiVoice && activeVoices.size > 1) {
        VoiceChipRow(
            title = stringResource(R.string.tts_voice_female_dialogue),
            voices = activeVoices,
            selectedId = assignment.femaleCharacter?.id ?: assignment.narrator.id,
            onSelect = { voice -> update { it.copy(ttsFemaleVoiceId = voice.id) } },
        )
        VoiceChipRow(
            title = stringResource(R.string.tts_voice_male_dialogue),
            voices = activeVoices,
            selectedId = assignment.maleCharacter?.id ?: assignment.narrator.id,
            onSelect = { voice -> update { it.copy(ttsMaleVoiceId = voice.id) } },
        )
    }
    CommittedPreferenceSlider(
        settings.ttsSpeed,
        ReaderSettings.MIN_TTS_SPEED..ReaderSettings.MAX_TTS_SPEED,
        { stringResource(R.string.tts_speed, it) },
        steps = 34,
    ) { value -> update { it.copy(ttsSpeed = value) } }
    CommittedPreferenceSlider(
        settings.ttsSentencePauseMs.toFloat(),
        0f..1000f,
        { stringResource(R.string.tts_sentence_pause, it.toInt()) },
        steps = 19,
    ) { value -> update { it.copy(ttsSentencePauseMs = value.toInt()) } }
    CommittedPreferenceSlider(
        settings.ttsParagraphPauseMs.toFloat(),
        0f..1500f,
        { stringResource(R.string.tts_paragraph_pause, it.toInt()) },
        steps = 29,
    ) { value -> update { it.copy(ttsParagraphPauseMs = value.toInt()) } }
    Text(stringResource(R.string.tts_settings_hint), style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { license = true }) { Text(stringResource(R.string.tts_license)) }
    if (license) TtsLicenseDialog(onDismiss = { license = false }) {
        update { it.copy(ttsLicenseAccepted = true) }; license = false
    }
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.tts_model_delete_confirm_title)) },
            text = { Text(stringResource(R.string.tts_model_delete_confirm_body, target.displayName)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDeleteModel?.invoke(target.id)
                }) { Text(stringResource(R.string.tts_model_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.tts_cancel)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceChipRow(
    title: String,
    voices: List<VoiceProfile>,
    selectedId: String,
    onSelect: (VoiceProfile) -> Unit,
) {
    Text(title, style = MaterialTheme.typography.labelLarge)
    Spacer(Modifier.height(4.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        voices.forEach { voice ->
            FilterChip(
                selected = voice.id == selectedId,
                onClick = { onSelect(voice) },
                label = { Text(voice.displayName) },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
fun TtsLicenseDialog(onDismiss: () -> Unit, onAccept: () -> Unit) {
    val context = LocalContext.current
    val text by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("licenses/TTS-NOTICE.txt").bufferedReader().use { it.readText() }
            }.getOrDefault("")
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.tts_license)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.tts_license_intro))
                Spacer(Modifier.height(12.dp))
                Text(text ?: stringResource(R.string.tts_preparing), style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = {
            TextButton(enabled = text != null, onClick = onAccept) { Text(stringResource(R.string.tts_accept)) }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.tts_cancel)) } })
}
