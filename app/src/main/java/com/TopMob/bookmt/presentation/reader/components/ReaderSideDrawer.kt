package com.TopMob.bookmt.presentation.reader.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.model.Bookmark
import com.TopMob.bookmt.domain.model.TocEntry

/**
 * Left-anchored slide-in drawer chrome with a dismiss scrim. Used for both the Notes &amp;
 * Bookmarks panel and the Table of Contents so they share consistent behavior.
 */
@Composable
fun ReaderSideDrawer(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val motion = com.TopMob.bookmt.presentation.theme.LocalComfortMotion.current
    val safeLeft = WindowInsets.systemGestures.getLeft(LocalDensity.current, androidx.compose.ui.unit.LayoutDirection.Ltr)
    val dismiss by rememberUpdatedState(onDismiss)
    val palette = com.TopMob.bookmt.presentation.theme.LocalComfortPalette.current
    Box(modifier = Modifier.fillMaxSize()) {
        // Scrim
        AnimatedVisibility(visible = visible, enter = fadeIn(androidx.compose.animation.core.tween(motion.duration(140))), exit = fadeOut(androidx.compose.animation.core.tween(motion.duration(120)))) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.scrim.copy(alpha = palette.scrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(androidx.compose.animation.core.tween(motion.duration(140))) +
                if (motion.spatial) slideInHorizontally(androidx.compose.animation.core.tween(200, easing = com.TopMob.bookmt.presentation.theme.ComfortMotion.EnterEase)) { -it } else androidx.compose.animation.EnterTransition.None,
            exit = fadeOut(androidx.compose.animation.core.tween(motion.duration(120))) +
                if (motion.spatial) slideOutHorizontally(androidx.compose.animation.core.tween(160, easing = com.TopMob.bookmt.presentation.theme.ComfortMotion.ExitEase)) { -it } else androidx.compose.animation.ExitTransition.None,
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            var drag by remember { mutableFloatStateOf(0f) }
            var tracking by remember { mutableStateOf(false) }
            val offset by androidx.compose.animation.core.animateFloatAsState(
                drag, androidx.compose.animation.core.tween(if (tracking || !motion.spatial) 0 else 120),
                label = "Drawer release",
            )
            Surface(
                tonalElevation = 0.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.9f).widthIn(max = 320.dp)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .graphicsLayer { translationX = if (tracking) drag else offset }
                    .pointerInput(safeLeft, visible) {
                        if (!visible) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragStart = { tracking = it.x >= safeLeft },
                            onDragCancel = { tracking = false; drag = 0f },
                            onDragEnd = {
                                if (tracking && drag < -size.width * 0.22f) dismiss()
                                else drag = 0f
                                tracking = false
                            },
                        ) { change, delta ->
                            if (tracking) {
                                change.consume()
                                drag = (drag + delta).coerceIn(-size.width.toFloat(), 0f)
                            }
                        }
                    },
            ) {
                content()
            }
        }
    }
}

@Composable
fun NotesBookmarksPanel(
    bookmarks: List<Bookmark>,
    onEntryClick: (Bookmark) -> Unit,
    onDelete: (Long) -> Unit,
    onEdit: (Bookmark) -> Unit = {},
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = stringResource(R.string.reader_notes_bookmarks),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.padding(4.dp))
        if (bookmarks.isEmpty()) {
            Text(
                text = stringResource(R.string.notes_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items = bookmarks, key = { it.id }) { bookmark ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onEntryClick(bookmark) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        bookmark.chapterTitle?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = bookmark.textSnippet.ifBlank { bookmark.type.name },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        bookmark.note?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(onClick = { onEdit(bookmark) }) {
                        Icon(Icons.Filled.Edit, stringResource(R.string.reader_note))
                    }
                    IconButton(onClick = { onDelete(bookmark.id) }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun TableOfContentsPanel(
    entries: List<TocEntry>,
    onEntryClick: (TocEntry) -> Unit,
    currentOffset: Int = -1,
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = stringResource(R.string.reader_table_of_contents),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.padding(4.dp))
        if (entries.isEmpty()) {
            Text(
                text = stringResource(R.string.reader_toc_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return
        }
        val activeIndex = remember(entries, currentOffset) {
            if (currentOffset >= 0) entries.indexOfLast { it.offset <= currentOffset } else -1
        }
        val listState = rememberLazyListState()
        LaunchedEffect(activeIndex) {
            if (activeIndex >= 0) listState.scrollToItem(activeIndex)
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(items = entries, key = { index, entry -> "${entry.offset}_${entry.level}_$index" }) { index, entry ->
                val isCurrent = index == activeIndex
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Unspecified,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onEntryClick(entry) }
                        .padding(start = (entry.level.coerceAtMost(5) * 16).dp, top = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}
