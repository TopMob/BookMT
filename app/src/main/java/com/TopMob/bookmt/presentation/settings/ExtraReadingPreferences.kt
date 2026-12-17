package com.TopMob.bookmt.presentation.settings

import android.graphics.Typeface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.model.PageEffect
import com.TopMob.bookmt.domain.model.ReaderOrientation
import com.TopMob.bookmt.domain.model.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
fun ExtraReadingPreferences(settings: ReaderSettings, update: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val fontPicker = rememberLauncherForActivityResult(com.TopMob.bookmt.presentation.util.LocalOpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            try {
                val path = withContext(Dispatchers.IO) {
                    val dir = File(context.filesDir, "fonts").apply { mkdirs() }
                    val target = File(dir, "${UUID.randomUUID()}.ttf")
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            target.outputStream().use { out ->
                                val buffer = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= 20 * 1024 * 1024) { "Font exceeds 20 MB" }
                                    out.write(buffer, 0, count)
                                }
                            }
                        } ?: error("Cannot open font")
                        Typeface.createFromFile(target) // Reject invalid data before persisting the path.
                        target.absolutePath
                    } catch (e: Exception) { target.delete(); throw e }
                }
                val previousFontPath = settings.customFontPath
                update { it.copy(customFontPath = path) }
                if (previousFontPath != null && previousFontPath != path) {
                    withContext(Dispatchers.IO) { deleteOwnedFont(context, previousFontPath) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message }
            finally { importing = false }
        }
    }
    ComfortChoiceRow(stringResource(R.string.page_effect), settings.pageEffect, PageEffect.entries,
        label = { effect -> stringResource(when (effect) {
            PageEffect.PAPER -> R.string.page_paper
            PageEffect.SLIDE -> R.string.page_slide
            PageEffect.INSTANT -> R.string.page_instant
        }) },
        onSelect = { value -> update { it.copy(pageEffect = value) } })
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(stringResource(R.string.settings_screen_controls), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 16.dp))
        PreferenceToggle(stringResource(R.string.reader_book_formatting), settings.bookFormatting) { value -> update { it.copy(bookFormatting = value) } }
        PreferenceToggle(stringResource(R.string.reader_hyphenation), settings.hyphenation) { value -> update { it.copy(hyphenation = value) } }
        PreferenceToggle(stringResource(R.string.reader_fullscreen), settings.fullScreen) { v -> update { it.copy(fullScreen = v) } }
        PreferenceToggle(stringResource(R.string.reader_volume_keys), settings.volumeKeysEnabled) { v -> update { it.copy(volumeKeysEnabled = v) } }
        PreferenceToggle(stringResource(R.string.reader_keep_awake), settings.keepScreenOn) { v -> update { it.copy(keepScreenOn = v) } }
        PreferenceToggle(stringResource(R.string.reader_manual_brightness), settings.brightnessOverrideEnabled) { v -> update { it.copy(brightnessOverrideEnabled = v) } }
        if (settings.brightnessOverrideEnabled) CommittedPreferenceSlider(
            settings.brightnessLevel,
            0.01f..1f,
            { "${(it * 100).toInt()}%" },
        ) { v -> update { it.copy(brightnessLevel = v) } }
        CommittedPreferenceSlider(settings.verticalMarginDp.toFloat(), 0f..64f,
            { stringResource(R.string.reader_vertical_margin, it.toInt()) }) { value -> update { it.copy(verticalMarginDp = value.toInt()) } }
        Text(stringResource(R.string.reader_orientation))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReaderOrientation.entries.forEach { orientation ->
                FilterChip(settings.orientation == orientation, { update { it.copy(orientation = orientation) } }, label = {
                    Text(stringResource(when (orientation) {
                        ReaderOrientation.SYSTEM -> R.string.reader_orientation_system
                        ReaderOrientation.PORTRAIT -> R.string.reader_orientation_portrait
                        ReaderOrientation.LANDSCAPE -> R.string.reader_orientation_landscape
                    }))
                })
            }
        }
        PreferenceToggle(stringResource(R.string.auto_follow_lines), settings.autoHighlightLines) { value ->
            update { it.copy(autoHighlightLines = value) }
        }
        CommittedPreferenceSlider(
            settings.autoPageSeconds.toFloat(),
            5f..180f,
            { stringResource(R.string.reader_auto_interval, it.toInt()) },
        ) { v -> update { it.copy(autoPageSeconds = v.toInt()) } }
        TextButton(enabled = !importing, onClick = { fontPicker.launch(arrayOf("*/*")) }) {
            Text(stringResource(R.string.reader_import_font))
        }
        settings.customFontPath?.let { previousFontPath ->
            TextButton(onClick = {
                update { it.copy(customFontPath = null) }
                scope.launch(Dispatchers.IO) { deleteOwnedFont(context, previousFontPath) }
            }) {
                Text(stringResource(R.string.reader_reset_font))
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun PreferenceToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked,
        role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, null)
    }
}

private fun deleteOwnedFont(context: android.content.Context, path: String) {
    runCatching {
        val dir = File(context.filesDir, "fonts").canonicalFile
        val target = File(path).canonicalFile
        if (target.isFile && target.parentFile == dir) target.delete()
    }
}
