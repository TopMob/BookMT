package com.TopMob.bookmt.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.model.*

/** The same readable, full-row choice control can be used in settings and reader sheets. */
@Composable
fun <T> ComfortChoiceRow(title: String, selected: T, options: List<T>, label: @Composable (T) -> String,
    onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button) { open = true }
        .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(label(selected), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Icon(Icons.Filled.ChevronRight, contentDescription = null)
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(title) }, text = {
        LazyColumn(Modifier.selectableGroup()) {
            items(options) { value ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = value == selected,
                    role = Role.RadioButton, onClick = { onSelect(value); open = false }).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = value == selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(label(value), modifier = Modifier.weight(1f))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_close)) } })
}

@Composable
fun AppearancePreferences(settings: ReaderSettings, update: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    var showCustomEditor by rememberSaveable { mutableStateOf(false) }
    ReaderThemePreference(settings, update)
    val custom = settings.appearance.customColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button) { showCustomEditor = true }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.appearance_custom_editor_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.appearance_custom_editor_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(custom.backgroundArgb, custom.textArgb, custom.accentArgb).forEach { argb ->
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Filled.ChevronRight, contentDescription = null)
    }
    if (showCustomEditor) {
        CustomThemeEditorDialog(
            initial = custom,
            onDismiss = { showCustomEditor = false },
            onApply = { colors ->
                update { current ->
                    current
                        .copy(appearance = current.appearance.copy(customColors = colors))
                        .withAppTheme(AppThemeMode.CUSTOM)
                }
                showCustomEditor = false
            },
        )
    }
    ComfortChoiceRow(stringResource(R.string.appearance_motion), settings.appearance.motion,
        MotionMode.entries, { motionLabel(it) }, { value -> update { it.copy(appearance = it.appearance.copy(motion = value)) } })
    Text(stringResource(R.string.appearance_motion_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
}

@Composable
fun ReaderThemePreference(settings: ReaderSettings, update: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    ComfortChoiceRow(stringResource(R.string.settings_theme), settings.appearance.appTheme,
        AppThemeMode.entries, { appThemeLabel(it) }, { value -> update { it.withAppTheme(value) } })
}

@Composable
private fun appThemeLabel(value: AppThemeMode): String = if (value == AppThemeMode.SYSTEM)
    stringResource(R.string.appearance_system) else readerThemeLabel(value.resolve(false))

@Composable
private fun motionLabel(value: MotionMode): String = stringResource(when (value) {
    MotionMode.SYSTEM -> R.string.appearance_motion_system
    MotionMode.MINIMAL -> R.string.appearance_motion_minimal
    MotionMode.OFF -> R.string.appearance_motion_off
})

@Composable
private fun readerThemeLabel(value: ReaderTheme): String = stringResource(when (value) {
    ReaderTheme.DAY -> R.string.settings_theme_day
    ReaderTheme.SEPIA -> R.string.settings_theme_sepia
    ReaderTheme.NIGHT -> R.string.settings_theme_night
    ReaderTheme.AMOLED_BLACK -> R.string.settings_theme_amoled
    ReaderTheme.CUSTOM -> R.string.appearance_theme_custom
})
