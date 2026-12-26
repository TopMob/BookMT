package com.TopMob.bookmt.presentation.reader.pdf

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.TopMob.bookmt.R
import com.TopMob.bookmt.presentation.reader.components.ReaderLoading
import com.TopMob.bookmt.presentation.components.MarkDialogRequest
import com.TopMob.bookmt.domain.model.BookmarkType
import kotlin.math.roundToInt

private val PdfNightColorFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -0.82f, 0f, 0f, 0f, 232f,
            0f, -0.82f, 0f, 0f, 232f,
            0f, 0f, -0.82f, 0f, 224f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReaderScreen(onBack: () -> Unit, model: PdfReaderViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var selectedMark by remember { mutableStateOf<MarkDialogRequest?>(null) }
    var showBookmarks by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showPageText by remember { mutableStateOf(false) }
    var showGoToPage by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var scale by remember(state.page) { mutableFloatStateOf(1f) }
    var pan by remember(state.page) { mutableStateOf(Offset.Zero) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) model.resume()
            if (event == Lifecycle.Event.ON_PAUSE) model.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); model.pause() }
    }
    val label = stringResource(R.string.reader_page_indicator, state.page + 1, state.count.coerceAtLeast(1))
    val currentPageBookmark = remember(state.bookmarks, state.page) {
        state.bookmarks.firstOrNull { it.position == state.page && it.type == BookmarkType.BOOKMARK }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.book?.title ?: "PDF", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(
                        enabled = state.count > 0,
                        onClick = { showSearch = true },
                    ) {
                        Icon(Icons.Filled.Search, stringResource(R.string.reader_search_book))
                    }
                    IconButton(onClick = { showBookmarks = true }) {
                        Icon(Icons.Filled.Bookmark, stringResource(R.string.bookmarks))
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.action_more))
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.reader_table_of_contents)) },
                                enabled = state.count > 0,
                                onClick = { showMenu = false; showToc = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pdf_page_text)) },
                                enabled = state.count > 0,
                                onClick = {
                                    showMenu = false
                                    model.loadCurrentPageText()
                                    showPageText = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.pdf_night_mode)) },
                                trailingIcon = if (state.nightMode) {
                                    { Icon(Icons.Filled.Check, contentDescription = null) }
                                } else null,
                                onClick = { showMenu = false; model.toggleNightMode() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.reader_go_to_page)) },
                                enabled = state.count > 1,
                                onClick = { showMenu = false; showGoToPage = true },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp)) {
                var seek by remember { mutableStateOf<Float?>(null) }
                val displayPage = seek?.roundToInt() ?: state.page
                val displayLabel = stringResource(R.string.reader_page_indicator, displayPage + 1, state.count.coerceAtLeast(1))
                Slider(
                    value = seek ?: state.page.toFloat(),
                    onValueChange = { seek = it },
                    enabled = state.count > 1,
                    valueRange = 0f..(state.count - 1).coerceAtLeast(1).toFloat(),
                    onValueChangeFinished = { seek?.let { model.goTo(it.roundToInt()) }; seek = null },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = state.page > 0, onClick = { model.goTo(state.page - 1) }) { Text("‹") }
                    TextButton(onClick = {
                        if (scale > 1.01f) {
                            scale = 1f
                            pan = Offset.Zero
                        } else if (state.count > 1) {
                            showGoToPage = true
                        }
                    }) {
                        Text(displayLabel)
                    }
                    TextButton(enabled = state.page + 1 < state.count, onClick = { model.goTo(state.page + 1) }) { Text("›") }
                    IconButton(
                        enabled = state.count > 0,
                        onClick = {
                            if (currentPageBookmark != null) selectedMark = MarkDialogRequest(currentPageBookmark)
                            else model.addBookmark(label)
                        },
                    ) {
                        Icon(
                            imageVector = if (currentPageBookmark != null) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = stringResource(if (currentPageBookmark != null) R.string.mark_details else R.string.reader_add_bookmark),
                        )
                    }
                }
            }
        },
    ) { padding ->
        val canvasBackground = if (state.nightMode) Color(0xFF171717) else MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(canvasBackground),
            contentAlignment = Alignment.Center,
        ) {
            state.bitmap?.let { bitmap ->
                val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = label,
                    colorFilter = if (state.nightMode) PdfNightColorFilter else null,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(state.page) {
                            detectTransformGestures { _, translation, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 5f)
                                val maxX = size.width * (scale - 1) / 2f
                                val maxY = size.height * (scale - 1) / 2f
                                pan = Offset((pan.x + translation.x).coerceIn(-maxX, maxX), (pan.y + translation.y).coerceIn(-maxY, maxY))
                            }
                        }
                        .graphicsLayer { scaleX = scale; scaleY = scale; translationX = pan.x; translationY = pan.y },
                )
            }
            if (state.loading) {
                if (state.bitmap == null) ReaderLoading()
                else com.TopMob.bookmt.presentation.components.ComfortLoadingIndicator()
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp)) }
        }
    }

    if (state.requiresPassword) {
        PdfPasswordDialog(
            wrongPassword = state.wrongPassword,
            onSubmit = model::submitPassword,
            onCancel = onBack,
        )
    }

    if (showToc) {
        PdfTocDialog(
            entries = state.toc,
            currentPage = state.page,
            onSelect = model::goTo,
            onDismiss = { showToc = false },
        )
    }

    if (showSearch) {
        PdfSearchDialog(
            query = state.searchQuery,
            status = state.searchStatus,
            results = state.searchResults,
            onQueryChange = model::onSearchQueryChange,
            onClear = model::clearSearch,
            onSelectPage = model::goTo,
            onDismiss = { showSearch = false },
        )
    }

    if (showPageText) {
        PdfPageTextDialog(
            pageLabel = label,
            loading = state.loadingPageText,
            text = state.pageText,
            onCopyAll = { extracted ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("PDF", extracted))
            },
            onSaveNote = { excerpt, note -> model.addQuoteNote(label, excerpt, note) },
            onDismiss = { showPageText = false; model.dismissPageText() },
        )
    }

    if (showGoToPage && state.count > 1) {
        PdfGoToPageDialog(
            currentPage = state.page,
            pageCount = state.count,
            onGoTo = model::goTo,
            onDismiss = { showGoToPage = false },
        )
    }

    if (showBookmarks) {
        PdfBookmarksDialog(
            bookmarks = state.bookmarks,
            onSelectPage = model::goTo,
            onDelete = { id ->
                selectedMark = state.bookmarks.firstOrNull { it.id == id }?.let { MarkDialogRequest(it, deleting = true) }
            },
            onDismiss = { showBookmarks = false },
        )
    }
    selectedMark?.let {
        com.TopMob.bookmt.presentation.components.MarkDetails(it, { selectedMark = null }, model::deleteBookmark)
    }
}
