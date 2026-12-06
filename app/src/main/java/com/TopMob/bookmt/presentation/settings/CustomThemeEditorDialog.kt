package com.TopMob.bookmt.presentation.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.model.CustomThemeColors
import com.TopMob.bookmt.presentation.theme.ComfortPalettes
import kotlin.math.roundToInt

private enum class ColorTarget { BACKGROUND, TEXT, ACCENT }

private val CustomPresets = listOf(
    CustomThemeColors(0xFFF4EFE6.toInt(), 0xFF2B2620.toInt(), 0xFF3E6B5C.toInt()),
    CustomThemeColors(0xFFEDF2EC.toInt(), 0xFF223026.toInt(), 0xFF3B6E4C.toInt()),
    CustomThemeColors(0xFFF3E5C8.toInt(), 0xFF3B2C1A.toInt(), 0xFF8C5A2B.toInt()),
    CustomThemeColors(0xFF141C26.toInt(), 0xFFD9E2EC.toInt(), 0xFF7FA6C9.toInt()),
    CustomThemeColors(0xFF1D1815.toInt(), 0xFFE4D8CA.toInt(), 0xFFC89B6E.toInt()),
    CustomThemeColors(0xFF1A1C1E.toInt(), 0xFFDCE0E5.toInt(), 0xFF8FB8A0.toInt()),
)

@Composable
fun CustomThemeEditorDialog(
    initial: CustomThemeColors,
    onDismiss: () -> Unit,
    onApply: (CustomThemeColors) -> Unit,
) {
    var draft by remember(initial) { mutableStateOf(initial.sanitized()) }
    var activeChannel by remember { mutableStateOf(ColorTarget.BACKGROUND) }
    val previewPalette = remember(draft) { ComfortPalettes.fromCustom(draft) }
    val contrast = remember(draft) { CustomThemeColors.contrastRatio(draft.backgroundArgb, draft.textArgb) }
    val canApply = contrast >= 3.0

    val activeArgb = when (activeChannel) {
        ColorTarget.BACKGROUND -> draft.backgroundArgb
        ColorTarget.TEXT -> draft.textArgb
        ColorTarget.ACCENT -> draft.accentArgb
    }
    fun updateActiveChannel(argb: Int) {
        draft = when (activeChannel) {
            ColorTarget.BACKGROUND -> draft.copy(backgroundArgb = argb)
            ColorTarget.TEXT -> draft.copy(textArgb = argb)
            ColorTarget.ACCENT -> draft.copy(accentArgb = argb)
        }.sanitized()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.appearance_custom_editor_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = previewPalette.readerBackground,
                    border = BorderStroke(1.dp, previewPalette.border),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.appearance_custom_preview_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = previewPalette.readerText,
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = previewPalette.accent,
                            ) {
                                Text(
                                    text = "#%06X".format(draft.accentArgb and 0xFFFFFF),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = previewPalette.onAccent,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.appearance_custom_preview_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = previewPalette.readerText,
                        )
                    }
                }

                val contrastColor = when {
                    contrast < 3.0 -> MaterialTheme.colorScheme.error
                    contrast < 4.5 -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(
                    text = stringResource(R.string.appearance_custom_contrast, contrast),
                    style = MaterialTheme.typography.labelMedium,
                    color = contrastColor,
                )
                if (contrast < 3.0) {
                    Text(
                        text = stringResource(R.string.appearance_custom_contrast_blocked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (contrast < 4.5) {
                    Text(
                        text = stringResource(R.string.appearance_custom_contrast_low),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(stringResource(R.string.appearance_custom_presets), style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CustomPresets.forEach { preset ->
                        val selected = draft == preset
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(preset.backgroundArgb))
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    shape = CircleShape,
                                )
                                .clickable(role = Role.Button) { draft = preset },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(Color(preset.textArgb)),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ChannelChip(
                        label = stringResource(R.string.appearance_custom_background),
                        color = Color(draft.backgroundArgb),
                        selected = activeChannel == ColorTarget.BACKGROUND,
                        onClick = { activeChannel = ColorTarget.BACKGROUND },
                    )
                    ChannelChip(
                        label = stringResource(R.string.appearance_custom_text),
                        color = Color(draft.textArgb),
                        selected = activeChannel == ColorTarget.TEXT,
                        onClick = { activeChannel = ColorTarget.TEXT },
                    )
                    ChannelChip(
                        label = stringResource(R.string.appearance_custom_accent),
                        color = Color(draft.accentArgb),
                        selected = activeChannel == ColorTarget.ACCENT,
                        onClick = { activeChannel = ColorTarget.ACCENT },
                    )
                }

                val r = (activeArgb shr 16) and 0xFF
                val g = (activeArgb shr 8) and 0xFF
                val b = activeArgb and 0xFF
                Text(
                    text = "#%06X".format(activeArgb and 0xFFFFFF),
                    style = MaterialTheme.typography.labelLarge,
                )
                RgbSlider("R", r) { newR ->
                    updateActiveChannel((0xFF shl 24) or (newR shl 16) or (g shl 8) or b)
                }
                RgbSlider("G", g) { newG ->
                    updateActiveChannel((0xFF shl 24) or (r shl 16) or (newG shl 8) or b)
                }
                RgbSlider("B", b) { newB ->
                    updateActiveChannel((0xFF shl 24) or (r shl 16) or (g shl 8) or newB)
                }

                TextButton(onClick = { draft = CustomThemeColors() }) {
                    Text(stringResource(R.string.appearance_custom_reset))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = canApply, onClick = { onApply(draft.sanitized()) }) {
                Text(stringResource(R.string.appearance_custom_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun ChannelChip(
    label: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        leadingIcon = {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            )
        },
        label = { Text(label) },
    )
}

@Composable
private fun RgbSlider(
    channel: String,
    value: Int,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("$channel: $value", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.28f))
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(0, 255)) },
            valueRange = 0f..255f,
            modifier = Modifier.weight(0.72f),
        )
    }
    Spacer(Modifier.height(0.dp))
}
