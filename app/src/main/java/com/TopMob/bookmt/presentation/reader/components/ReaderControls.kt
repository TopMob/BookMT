package com.TopMob.bookmt.presentation.reader.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Slider
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.tts.TtsStatus

/** Top app bar shown when reading controls are visible. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderTopBar(
    title: String,
    visible: Boolean,
    onBack: () -> Unit,
    onOpenToc: () -> Unit,
    onOpenNotes: () -> Unit,
    onToggleTheme: () -> Unit,
    onSearch: () -> Unit = {},
    onSettings: () -> Unit = {},
    onGoTo: () -> Unit = {},
    onReturn: (() -> Unit)? = null,
    autoPaging: Boolean = false,
    onAutoPage: () -> Unit = {},
    onShareNotes: (() -> Unit)? = null,
) {
    val motion = com.TopMob.bookmt.presentation.theme.LocalComfortMotion.current
    val distance = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    AnimatedVisibility(
        visible = visible,
        enter = motion.enterBar(-distance),
        exit = motion.exitBar(-distance),
    ) {
        TopAppBar(
            title = {
                Text(text = title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            },
            actions = {
                IconButton(onClick = onOpenToc) {
                    Icon(
                        Icons.AutoMirrored.Filled.List,
                        contentDescription = stringResource(R.string.reader_table_of_contents),
                    )
                }
                IconButton(onClick = onOpenNotes) {
                    Icon(
                        Icons.Filled.Bookmarks,
                        contentDescription = stringResource(R.string.reader_notes_bookmarks),
                    )
                }
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.action_more)) }
                DropdownMenu(menu, { menu = false }) {
                    listOf(
                        R.string.reader_search_book to onSearch,
                        R.string.settings_title to onSettings,
                        R.string.reader_go_to_page to onGoTo,
                        (if (autoPaging) R.string.reader_stop_auto else R.string.reader_auto_page) to onAutoPage,
                        R.string.switch_palette to onToggleTheme,
                    ).forEach { (label, action) ->
                        DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; action() })
                    }
                    if (onShareNotes != null) DropdownMenuItem(text = { Text(stringResource(R.string.share_book_marks)) },
                        onClick = { menu = false; onShareNotes() })
                    if (onReturn != null) DropdownMenuItem(text = { Text(stringResource(R.string.reader_return)) },
                        onClick = { menu = false; onReturn() })
                }
            },
        )
    }
}

/**
 * Bottom control bar: quick-navigation slider with a live percentage readout plus the multi-voice
 * read-aloud transport.
 */
@Composable
fun ReaderBottomBar(
    visible: Boolean,
    currentPage: Int,
    totalPages: Int,
    progress: Float,
    showProgressSlider: Boolean,
    onSeek: (Float) -> Unit,
    ttsStatus: TtsStatus,
    activeVoiceId: String?,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    bookmarked: Boolean,
    onAddBookmark: () -> Unit,
    onPlayPauseTts: () -> Unit,
    onStopTts: () -> Unit,
    onPrevPhrase: () -> Unit = {},
    onNextPhrase: () -> Unit = {},
    sleepTimerRemainingSec: Int? = null,
    onSetSleepTimer: (Int?) -> Unit = {},
    paginationReady: Boolean = true,
    onResumeSavedTts: (() -> Unit)? = null,
) {
    val motion = com.TopMob.bookmt.presentation.theme.LocalComfortMotion.current
    val distance = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    AnimatedVisibility(
        visible = visible,
        enter = motion.enterBar(distance),
        exit = motion.exitBar(distance),
    ) {
        Surface(tonalElevation = 0.dp) {
            Column(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            ) {
                var seek by remember { mutableStateOf<Float?>(null) }
                if (showProgressSlider) {
                    Slider(value = seek ?: progress, onValueChange = { seek = it },
                        onValueChangeFinished = { seek?.let(onSeek); seek = null })
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onPrevChapter) {
                        Icon(
                            Icons.Filled.SkipPrevious,
                            contentDescription = stringResource(R.string.action_previous),
                        )
                    }
                    val activeSeek = seek
                    val safeTotal = totalPages.coerceAtLeast(1)
                    val indicatorText = if (activeSeek != null) {
                        val percent = (activeSeek * 100f).toInt().coerceIn(0, 100)
                        if (paginationReady) {
                            val previewPage = (activeSeek * (safeTotal - 1)).toInt().coerceIn(0, safeTotal - 1) + 1
                            "${stringResource(R.string.reader_page_indicator, previewPage, safeTotal)} · $percent%"
                        } else {
                            "$percent%"
                        }
                    } else if (paginationReady) {
                        stringResource(R.string.reader_page_indicator, currentPage, safeTotal)
                    } else {
                        stringResource(R.string.reader_measuring_pages)
                    }
                    Text(
                        text = indicatorText,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(onClick = onNextChapter) {
                        Icon(
                            Icons.Filled.SkipNext,
                            contentDescription = stringResource(R.string.action_next),
                        )
                    }
                }
                onResumeSavedTts?.let { resume ->
                    TextButton(onClick = resume) { Text(stringResource(R.string.tts_resume_saved)) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                    IconButton(onClick = {
                        if (!bookmarked) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn)
                        onAddBookmark()
                    }) {
                        androidx.compose.animation.Crossfade(bookmarked,
                            animationSpec = androidx.compose.animation.core.tween(motion.duration(100)),
                            label = "Bookmark state") { marked ->
                            Icon(
                                if (marked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = stringResource(if (marked) R.string.mark_details else R.string.reader_add_bookmark),
                                tint = if (marked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val ttsActive = ttsStatus == TtsStatus.PLAYING || ttsStatus == TtsStatus.PAUSED || ttsStatus == TtsStatus.PREPARING
                        if (activeVoiceId != null && ttsStatus == TtsStatus.PLAYING) {
                            Text(
                                text = com.TopMob.bookmt.data.tts.DefaultVoices.name(activeVoiceId),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                        }
                        if (ttsActive) {
                            IconButton(onClick = onPrevPhrase) {
                                Icon(
                                    Icons.Filled.SkipPrevious,
                                    contentDescription = stringResource(R.string.tts_prev_phrase),
                                )
                            }
                        }
                        IconButton(onClick = onPlayPauseTts) {
                            if (ttsStatus == TtsStatus.PLAYING || ttsStatus == TtsStatus.PREPARING) {
                                Icon(
                                    Icons.Filled.Pause,
                                    contentDescription = stringResource(R.string.tts_pause),
                                )
                            } else {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(R.string.reader_play_tts),
                                )
                            }
                        }
                        if (ttsStatus == TtsStatus.PREPARING) {
                            com.TopMob.bookmt.presentation.components.ComfortLoadingIndicator(compact = true)
                        }
                        if (ttsActive) {
                            IconButton(onClick = onNextPhrase) {
                                Icon(
                                    Icons.Filled.SkipNext,
                                    contentDescription = stringResource(R.string.tts_next_phrase),
                                )
                            }
                            TtsSleepTimerButton(
                                remainingSec = sleepTimerRemainingSec,
                                onSelectMinutes = onSetSleepTimer,
                            )
                            IconButton(onClick = onStopTts) {
                                Icon(
                                    Icons.Filled.Stop,
                                    contentDescription = stringResource(R.string.reader_stop_tts),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TtsSleepTimerButton(
    remainingSec: Int?,
    onSelectMinutes: (Int?) -> Unit,
    tint: androidx.compose.ui.graphics.Color? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val presets = remember { listOf(15, 30, 45, 60) }
    Box {
        IconButton(onClick = { expanded = true }) {
            if (remainingSec != null && remainingSec > 0) {
                Text(
                    text = stringResource(R.string.tts_sleep_remaining, remainingSec / 60, remainingSec % 60),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    imageVector = Icons.Filled.Bedtime,
                    contentDescription = stringResource(R.string.tts_sleep_timer),
                    tint = tint ?: androidx.compose.material3.LocalContentColor.current,
                )
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tts_sleep_off)) },
                onClick = { expanded = false; onSelectMinutes(null) },
            )
            presets.forEach { mins ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tts_sleep_minutes, mins)) },
                    onClick = { expanded = false; onSelectMinutes(mins) },
                )
            }
        }
    }
}
