package com.TopMob.bookmt.presentation.reader

import android.content.Intent
import kotlinx.coroutines.launch
import androidx.compose.material3.TextButton
import com.TopMob.bookmt.presentation.reader.pdf.PdfReaderScreen
import androidx.compose.ui.res.stringResource
import com.TopMob.bookmt.R
import com.TopMob.bookmt.presentation.components.MarkDialogRequest
import com.TopMob.bookmt.domain.model.Bookmark
import com.TopMob.bookmt.presentation.reader.components.ReaderSelection
import com.TopMob.bookmt.presentation.reader.components.ReaderToolDialogs
import com.TopMob.bookmt.presentation.reader.components.SelectionActionsDialog
import com.TopMob.bookmt.presentation.reader.components.EditAnnotationDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.TopMob.bookmt.domain.model.resolvedTheme
import com.TopMob.bookmt.domain.model.withReaderTheme
import com.TopMob.bookmt.domain.tts.TtsStatus
import com.TopMob.bookmt.presentation.reader.components.NotesBookmarksPanel
import com.TopMob.bookmt.presentation.reader.components.ReaderBottomBar
import com.TopMob.bookmt.presentation.reader.components.TtsSleepTimerButton
import com.TopMob.bookmt.presentation.reader.components.ReaderSideDrawer
import com.TopMob.bookmt.presentation.reader.components.ReaderTopBar
import com.TopMob.bookmt.presentation.reader.components.ReaderContent
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import com.TopMob.bookmt.presentation.reader.components.TableOfContentsPanel
import com.TopMob.bookmt.presentation.theme.ReaderColors

@Composable
fun ReaderScreen(
    onNavigateBack: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (!state.settingsLoaded) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    val theme = state.settings.resolvedTheme(androidx.compose.foundation.isSystemInDarkTheme())
    com.TopMob.bookmt.presentation.theme.BookMTTheme(theme, state.settings.appearance.customColors) {
        ReaderScreenContent(onNavigateBack, viewModel, state, theme)
    }
}

@Composable
private fun ReaderScreenContent(onNavigateBack: () -> Unit, viewModel: ReaderViewModel,
    state: ReaderUiState, theme: com.TopMob.bookmt.domain.model.ReaderTheme) {
    ReaderWindowPreferences(state.settings.fullScreen && !state.showControls && state.overlay == ReaderOverlay.NONE,
        state.settings.orientation)
    KeepScreenOn(enabled = state.settings.keepScreenOn)
    BrightnessOverride(
        enabled = state.settings.brightnessOverrideEnabled,
        level = state.settings.brightnessLevel,
    )
    if (state.book?.format == com.TopMob.bookmt.domain.model.BookFormat.PDF) {
        PdfReaderScreen(onNavigateBack)
        return
    }
    val colors = ReaderColors.forTheme(theme, state.settings.appearance.customColors)
    ReadingTimeTracker(
        onResumed = viewModel::onReadingResumed,
        onPaused = viewModel::onReadingPaused,
    )

    var turnPage by remember { mutableStateOf<((Int) -> Unit)?>(null) }
    var scrollLine by remember { mutableStateOf<((Int) -> Unit)?>(null) }
    var goToPage by remember { mutableStateOf<((Int) -> Unit)?>(null) }
    var selection by remember { mutableStateOf<ReaderSelection?>(null) }
    var selectedMark by remember { mutableStateOf<MarkDialogRequest?>(null) }
    val currentMark = remember(state.bookmarks, state.currentOffset) {
        state.bookmarks.firstOrNull {
            it.type == com.TopMob.bookmt.domain.model.BookmarkType.BOOKMARK && it.position == state.currentOffset
        }
    }
    var pendingShare by remember { mutableStateOf<List<Bookmark>?>(null) }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    val context = LocalContext.current
    var showTtsLicense by remember { mutableStateOf(false) }
    var startAfterLicense by remember { mutableStateOf(false) }
    var requestedNotification by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var resumeSavedSpeech by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var pendingTtsOffset by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(null) }
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) {
        val offset = pendingTtsOffset
        pendingTtsOffset = null
        if (offset != null) viewModel.onPlayTtsFromOffset(offset)
        else viewModel.onPlayTts(resumeSavedSpeech)
    }
    fun startSpeech(resumeSaved: Boolean = false, overrideOffset: Int? = null) {
        resumeSavedSpeech = resumeSaved
        pendingTtsOffset = overrideOffset
        if (android.os.Build.VERSION.SDK_INT >= 33 && !requestedNotification &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestedNotification = true
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            pendingTtsOffset = null
            if (overrideOffset != null) viewModel.onPlayTtsFromOffset(overrideOffset)
            else viewModel.onPlayTts(resumeSaved)
        }
    }
    LaunchedEffect(state.settings.ttsLicenseAccepted, startAfterLicense) {
        if (state.settings.ttsLicenseAccepted && startAfterLicense) {
            startAfterLicense = false
            startSpeech(resumeSavedSpeech, pendingTtsOffset)
        }
    }
    if (showTtsLicense) com.TopMob.bookmt.presentation.settings.TtsLicenseDialog(
        onDismiss = { showTtsLicense = false },
        onAccept = {
            viewModel.onUpdateSettings { it.copy(ttsLicenseAccepted = true) }
            showTtsLicense = false
            startAfterLicense = true
        })
    val snackbar = remember { SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    selectedMark?.let {
        com.TopMob.bookmt.presentation.components.MarkDetails(it, { selectedMark = null }, viewModel::onDeleteBookmark)
    }
    pendingShare?.let { marks ->
        com.TopMob.bookmt.presentation.components.ConfirmMarkOutput(marks.size, true, { pendingShare = null }) {
            pendingShare = null
            scope.launch {
                val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    buildString {
                        appendLine(state.book?.title.orEmpty())
                        for (mark in marks.sortedBy { it.position }) {
                            appendLine()
                            appendLine(mark.chapterTitle.orEmpty())
                            appendLine(mark.textSnippet)
                            mark.note?.let { appendLine(it) }
                            if (length > 100_000) break
                        }
                    }
                }
                if (text.length <= 100_000) {
                    try {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, text), null))
                        return@launch
                    } catch (_: android.content.ActivityNotFoundException) {
                    } catch (_: SecurityException) {
                    }
                }
                snackbar.showSnackbar(context.getString(R.string.share_failed))
            }
        }
    }
    var autoStart by remember { mutableStateOf(false) }
    if (autoStart) {
        var seconds by remember { mutableStateOf(state.settings.autoPageSeconds) }
        var highlight by remember { mutableStateOf(state.settings.autoHighlightLines) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { autoStart = false },
            title = { Text(stringResource(R.string.reader_auto_page)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.reader_auto_interval, seconds))
                    androidx.compose.material3.Slider(seconds.toFloat(), { seconds = it.toInt() }, valueRange = 5f..180f)
                    com.TopMob.bookmt.presentation.settings.PreferenceToggle(
                        stringResource(R.string.auto_follow_lines), highlight) { highlight = it }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    autoStart = false
                    viewModel.onUpdateSettings { it.copy(autoPageSeconds = seconds, autoHighlightLines = highlight) }
                    viewModel.startAutoPaging()
                }) {
                    Text(stringResource(if (state.tts.status.isActive) R.string.auto_stop_voice else R.string.auto_start))
                }
            },
            dismissButton = { TextButton(onClick = { autoStart = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    BackHandler(state.overlay != ReaderOverlay.NONE) { viewModel.onDismissOverlay() }
    val resolvedError = state.errorMessage?.let { resolveReaderErrorMessage(it) }
    LaunchedEffect(state.errorMessage, resolvedError) {
        if (state.content != null && resolvedError != null) {
            snackbar.showSnackbar(resolvedError)
            viewModel.onErrorShown()
        }
    }

    val navigationEnabled = state.overlay == ReaderOverlay.NONE && selection == null && editing == null
    val volumeKeysEnabled = state.settings.volumeKeysEnabled && navigationEnabled && !state.tts.status.isActive

    ReaderKeyNavigation(
        volumeEnabled = volumeKeysEnabled,
        navigationEnabled = navigationEnabled,
        onVolumeKey = { key ->
            val action = turnPage ?: return@ReaderKeyNavigation false
            action(if (key == VolumeKey.UP) -1 else 1)
            true
        },
        onNavigate = { action, event ->
            when (action) {
                ReaderNavigationAction.PAGE_NEXT -> {
                    val pageAction = turnPage ?: return@ReaderKeyNavigation false
                    if (event.repeatCount == 0) pageAction(1)
                    true
                }
                ReaderNavigationAction.PAGE_PREVIOUS -> {
                    val pageAction = turnPage ?: return@ReaderKeyNavigation false
                    if (event.repeatCount == 0) pageAction(-1)
                    true
                }
                ReaderNavigationAction.LINE_NEXT -> {
                    val lineAction = scrollLine
                    if (lineAction != null) {
                        lineAction(1)
                        true
                    } else {
                        val pageAction = turnPage ?: return@ReaderKeyNavigation false
                        if (event.repeatCount == 0) pageAction(1)
                        true
                    }
                }
                ReaderNavigationAction.LINE_PREVIOUS -> {
                    val lineAction = scrollLine
                    if (lineAction != null) {
                        lineAction(-1)
                        true
                    } else {
                        val pageAction = turnPage ?: return@ReaderKeyNavigation false
                        if (event.repeatCount == 0) pageAction(-1)
                        true
                    }
                }
            }
        }
    )

    Box(modifier = Modifier
        .fillMaxSize()
        .background(colors.background)
    ) {
        ReaderSurface(
            state = state,
            colors = colors,
            onRegisterTurn = { turnPage = it },
            onRegisterLineScroll = { scrollLine = it },
            onRegisterGoToPage = { goToPage = it },
            onSelection = { selection = it },
            onJump = viewModel::jumpToOffset,
            onPageChanged = viewModel::onPageChanged,
            onContentError = viewModel::onContentError,
            onRebuildCache = viewModel::onRebuildReadingCache,
            autoRunning = state.autoPaging && !state.tts.status.isActive && !state.showControls &&
                state.overlay == ReaderOverlay.NONE && selection == null && editing == null && selectedMark == null &&
                pendingShare == null && !showTtsLicense,
            onAutoFinished = viewModel::stopAutoPaging,
            modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars)
                .padding(bottom = if (state.autoPaging) 48.dp else 0.dp),
            onScrollOffsetChanged = viewModel::onScrollOffsetChanged,
            onToggleControls = viewModel::onToggleControls,
        )

        // Left-edge vertical drag adjusts brightness when the override is enabled.
        if (state.settings.brightnessOverrideEnabled) {
            BrightnessEdgeStrip(
                level = state.settings.brightnessLevel,
                onLevelChange = { newLevel ->
                    viewModel.onUpdateSettings { it.copy(brightnessLevel = newLevel) }
                },
            )
        }

        ReaderTopBar(
            title = state.currentChapterTitle ?: state.book?.title.orEmpty(),
            visible = state.showControls,
            onBack = onNavigateBack,
            onOpenToc = { viewModel.onShowOverlay(ReaderOverlay.TABLE_OF_CONTENTS) },
            onOpenNotes = { viewModel.onShowOverlay(ReaderOverlay.NOTES) },
            onSearch = { viewModel.onShowOverlay(ReaderOverlay.SEARCH) },
            onSettings = { viewModel.onShowOverlay(ReaderOverlay.SETTINGS) },
            onGoTo = { viewModel.onShowOverlay(ReaderOverlay.GO_TO) },
            onReturn = if (state.canReturn) viewModel::returnToPreviousPosition else null,
            autoPaging = state.autoPaging,
            onAutoPage = { if (state.autoPaging) viewModel.stopAutoPaging() else autoStart = true },
            onShareNotes = if (state.bookmarks.isEmpty()) null else {
                { pendingShare = state.bookmarks.toList() }
            },
            onToggleTheme = {
                val dark = theme == com.TopMob.bookmt.domain.model.ReaderTheme.NIGHT ||
                    theme == com.TopMob.bookmt.domain.model.ReaderTheme.AMOLED_BLACK ||
                    (theme == com.TopMob.bookmt.domain.model.ReaderTheme.CUSTOM && state.settings.appearance.customColors.isDark())
                viewModel.onUpdateSettings { settings ->
                    settings.withReaderTheme(if (dark) settings.appearance.lastLightTheme else settings.appearance.lastDarkTheme)
                }
            },
        )

        Box(modifier = Modifier.align(Alignment.BottomCenter)) {
            ReaderBottomBar(
                visible = state.showControls,
                currentPage = state.currentPage,
                totalPages = state.totalPages,
                progress = state.progress,
                showProgressSlider = state.settings.showProgressSlider,
                onSeek = { viewModel.jumpToOffset((it * state.totalLength).toInt()) },
                ttsStatus = state.tts.status,
                activeVoiceId = state.tts.activeVoiceId,
                onPrevChapter = viewModel::onPrevChapter,
                onNextChapter = viewModel::onNextChapter,
                bookmarked = currentMark != null,
                onAddBookmark = {
                    if (currentMark != null) selectedMark = MarkDialogRequest(currentMark) else viewModel.onAddBookmarkAtCurrentPage()
                },
                onPlayPauseTts = {
                    when (state.tts.status) {
                        TtsStatus.PLAYING, TtsStatus.PREPARING -> viewModel.onPauseTts()
                        TtsStatus.PAUSED -> viewModel.onResumeTts()
                        else -> {
                            resumeSavedSpeech = false
                            if (state.settings.ttsLicenseAccepted) startSpeech() else { showTtsLicense = true }
                        }
                    }
                },
                onStopTts = viewModel::onStopTts,
                onPrevPhrase = { viewModel.onSkipTtsPhrase(-1) },
                onNextPhrase = { viewModel.onSkipTtsPhrase(1) },
                sleepTimerRemainingSec = state.sleepTimerRemainingSec,
                onSetSleepTimer = viewModel::onSetSleepTimer,
                paginationReady = state.paginationReady,
                onResumeSavedTts = if ((state.book?.listeningPosition ?: 0) > 0 && state.book?.listeningPosition != state.currentOffset &&
                    !state.tts.status.isActive) {
                    { resumeSavedSpeech = true
                        if (state.settings.ttsLicenseAccepted) startSpeech(true) else { showTtsLicense = true } }
                } else null,
            )
        }

        val ttsActive = state.tts.status.isActive
        if (!state.showControls && ttsActive) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = 12.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                color = colors.background.copy(alpha = 0.94f),
                tonalElevation = 0.dp,
                shadowElevation = 8.dp,
                border = androidx.compose.foundation.BorderStroke(1.dp, colors.secondaryText.copy(alpha = 0.25f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val activeVoice = state.tts.activeVoiceId
                    if (activeVoice != null) {
                        Text(
                            text = com.TopMob.bookmt.data.tts.DefaultVoices.name(activeVoice),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.text,
                            modifier = Modifier.padding(start = 4.dp, end = 2.dp)
                        )
                    }
                    IconButton(
                        onClick = { viewModel.onSkipTtsPhrase(-1) },
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipPrevious,
                            contentDescription = stringResource(R.string.tts_prev_phrase),
                            tint = colors.text
                        )
                    }
                    IconButton(
                        onClick = {
                            if (state.tts.status == TtsStatus.PLAYING || state.tts.status == TtsStatus.PREPARING) {
                                viewModel.onPauseTts()
                            } else {
                                viewModel.onResumeTts()
                            }
                        },
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = if (state.tts.status == TtsStatus.PAUSED) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = stringResource(if (state.tts.status == TtsStatus.PAUSED) R.string.tts_resume else R.string.tts_pause),
                            tint = colors.text
                        )
                    }
                    IconButton(
                        onClick = { viewModel.onSkipTtsPhrase(1) },
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SkipNext,
                            contentDescription = stringResource(R.string.tts_next_phrase),
                            tint = colors.text
                        )
                    }
                    TtsSleepTimerButton(
                        remainingSec = state.sleepTimerRemainingSec,
                        onSelectMinutes = viewModel::onSetSleepTimer,
                        tint = colors.text,
                    )
                    IconButton(
                        onClick = viewModel::onStopTts,
                        modifier = Modifier.size(44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = stringResource(R.string.reader_stop_tts),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
        if (state.autoPaging && !state.showControls) IconButton(onClick = viewModel::stopAutoPaging,
            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars)) {
            Icon(Icons.Filled.Stop, stringResource(R.string.reader_stop_auto), tint = colors.text)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        ReaderToolDialogs(state, viewModel) { goToPage?.invoke(it) }
        selection?.let {
            SelectionActionsDialog(
                selection = it,
                onDismiss = { selection = null },
                onHighlight = viewModel::onHighlight,
                onNote = viewModel::onAddNote,
                onReadFromHere = { offset ->
                    if (state.settings.ttsLicenseAccepted) startSpeech(overrideOffset = offset)
                    else {
                        pendingTtsOffset = offset
                        showTtsLicense = true
                    }
                },
            )
        }
        editing?.let { EditAnnotationDialog(it, viewModel::onUpdateBookmark) { editing = null } }

        // Notes & Bookmarks side drawer
        ReaderSideDrawer(
            visible = state.overlay == ReaderOverlay.NOTES,
            onDismiss = viewModel::onDismissOverlay,
        ) {
            NotesBookmarksPanel(
                bookmarks = state.bookmarks,
                onEntryClick = {
                    viewModel.jumpToOffset(it.position)
                    viewModel.onDismissOverlay()
                },
                onDelete = { id ->
                    selectedMark = state.bookmarks.firstOrNull { it.id == id }?.let { MarkDialogRequest(it, deleting = true) }
                },
                onEdit = { editing = it },
            )
        }

        // Table of contents side drawer
        ReaderSideDrawer(
            visible = state.overlay == ReaderOverlay.TABLE_OF_CONTENTS,
            onDismiss = viewModel::onDismissOverlay,
        ) {
            TableOfContentsPanel(
                entries = state.content?.tableOfContents?.entries.orEmpty(),
                currentOffset = state.currentOffset,
                onEntryClick = {
                    viewModel.jumpToOffset(it.offset)
                    viewModel.onDismissOverlay()
                },
            )
        }
    }
}

/** Mirrors the reader's foreground lifetime to the view-model so it can accrue reading time. */
@Composable
private fun ReadingTimeTracker(onResumed: () -> Unit, onPaused: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> onResumed()
                Lifecycle.Event.ON_PAUSE -> onPaused()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onPaused()
        }
    }
}

@Composable
private fun ReaderSurface(
    state: ReaderUiState,
    colors: ReaderColors,
    autoRunning: Boolean,
    onAutoFinished: () -> Unit,
    onRegisterTurn: (((Int) -> Unit)?) -> Unit,
    onRegisterLineScroll: (((Int) -> Unit)?) -> Unit,
    onRegisterGoToPage: (((Int) -> Unit)?) -> Unit,
    onSelection: (ReaderSelection) -> Unit,
    onJump: (Int) -> Unit,
    onPageChanged: (Int, Int) -> Unit,
    onScrollOffsetChanged: (Int) -> Unit,
    onToggleControls: () -> Unit,
    onContentError: (Throwable) -> Unit,
    onRebuildCache: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content = state.content
    val s = state.settings
    val preferRussianLocale = remember(state.book?.title, state.book?.author, content?.title) {
        val sample = listOfNotNull(state.book?.title, state.book?.author, content?.title).joinToString(" ")
        sample.any { it in '\u0400'..'\u04FF' } || java.util.Locale.getDefault().language == "ru"
    }
    val textStyle = remember(
        s.fontSizeSp,
        s.lineSpacingMultiplier,
        s.fontFamily,
        s.customFontPath,
        s.textAlignment,
        s.hyphenation,
        preferRussianLocale,
        colors.text,
    ) { s.toTextStyle(colors.text, preferRussianLocale) }
    when {
        state.isLoading -> Box(Modifier.fillMaxSize()) {
            com.TopMob.bookmt.presentation.components.ComfortLoadingIndicator(Modifier.align(Alignment.Center))
        }

        content == null -> Box(Modifier.fillMaxSize()) {
            com.TopMob.bookmt.presentation.components.ComfortErrorState(
                message = state.errorMessage?.let { resolveReaderErrorMessage(it) } ?: stringResource(R.string.reader_open_error),
                actionLabel = stringResource(R.string.reader_rebuild_cache),
                onAction = onRebuildCache, modifier = Modifier.align(Alignment.Center))
        }

        else -> ReaderContent(
            content = content,
            textStyle = textStyle,
            colors = colors,
            horizontalPadding = state.settings.horizontalMarginDp,
            verticalPadding = state.settings.verticalMarginDp,
            mode = state.settings.readingMode,
            pageEffect = state.settings.pageEffect,
            autoSeconds = if (autoRunning) state.settings.autoPageSeconds else null,
            highlightLines = state.settings.autoHighlightLines,
            onAutoFinished = onAutoFinished,
            currentOffset = state.currentOffset,
            navigationVersion = state.navigationVersion,
            onRegisterTurn = onRegisterTurn,
            onRegisterLineScroll = onRegisterLineScroll,
            onRegisterGoToPage = onRegisterGoToPage,
            onSelection = onSelection,
            onJump = onJump,
            bookmarks = state.bookmarks,
            searchResults = state.searchResults,
            onPageChanged = onPageChanged,
            onOffsetChanged = onScrollOffsetChanged,
            onToggleControls = onToggleControls,
            modifier = modifier,
            formatting = state.settings.bookFormatting,
            spokenSegment = state.tts.currentSegment.takeIf { state.tts.status.isActive },
            onContentError = onContentError,
            onRebuildCache = onRebuildCache,
            prioritizeAudio = state.tts.status.isRunning,
        )
    }
}

@Composable
private fun resolveReaderErrorMessage(message: String): String = when (message) {
    "Some older bookmarks could not be accurately mapped to the text. Check them in the bookmarks list." ->
        stringResource(R.string.reader_position_warning)
    "Failed to open book", "Failed to open book content" ->
        stringResource(R.string.reader_open_error)
    "Failed to save reading progress" ->
        stringResource(R.string.reader_save_progress_error)
    "Failed to save reading time" ->
        stringResource(R.string.reader_save_time_error)
    "Failed to search book content" ->
        stringResource(R.string.reader_search_error)
    "Unable to save annotation" ->
        stringResource(R.string.reader_annotation_error)
    "Read aloud is unavailable" ->
        stringResource(R.string.reader_tts_unavailable)
    else -> message
}
