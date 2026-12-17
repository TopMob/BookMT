package com.TopMob.bookmt

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.TopMob.bookmt.data.importing.DocumentImport
import android.content.Context
import android.os.Bundle
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.core.view.WindowCompat
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.TopMob.bookmt.data.settings.AppearanceLaunchCache
import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.presentation.navigation.Screen
import com.TopMob.bookmt.presentation.theme.AppMotionScale
import com.TopMob.bookmt.presentation.theme.ComfortMotion
import com.TopMob.bookmt.presentation.theme.LocalComfortMotion
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.TopMob.bookmt.core.common.LocaleManager
import com.TopMob.bookmt.data.settings.AppSettingsDataStore
import com.TopMob.bookmt.presentation.navigation.BookMTNavHost
import com.TopMob.bookmt.presentation.reader.ReaderNavigationAction
import com.TopMob.bookmt.presentation.reader.VolumeKey
import com.TopMob.bookmt.presentation.reader.VolumeKeyController
import com.TopMob.bookmt.presentation.reader.findActivity
import com.TopMob.bookmt.presentation.settings.AppSettingsViewModel
import com.TopMob.bookmt.presentation.theme.BookMTTheme
import dagger.hilt.android.AndroidEntryPoint

/**
 * Single-activity host. [AndroidEntryPoint] enables Hilt injection into this activity and the
 * Compose-hosted ViewModels reached through [BookMTNavHost].
 *
 * Implements [VolumeKeyController] so the reader can opt into hardware volume-key and physical
 * keyboard navigation while it is on screen; when no handler is registered the keys behave normally.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity(), VolumeKeyController {

    @Inject lateinit var documentImport: dagger.Lazy<DocumentImport>
    private var waitingForRestore = false
    private lateinit var motionScale: AppMotionScale
    private var importedBookId by mutableStateOf<Long?>(null)
    private val consumedKeys = mutableSetOf<Int>()

    override var onVolumeKey: ((VolumeKey) -> Boolean)? = null
    override var onReaderNavigation: ((ReaderNavigationAction, KeyEvent) -> Boolean)? = null

    /** Localize the whole activity before any view is created, based on the persisted language. */
    override fun attachBaseContext(newBase: Context) {
        // Even the language fallback opens DataStore. Wait before reading any launch settings.
        val app = newBase.applicationContext as BookMTApplication
        waitingForRestore = app.restoreState.value != RestoreState.READY
        if (waitingForRestore) {
            super.attachBaseContext(newBase)
            return
        }
        val language = AppSettingsDataStore.readLanguageBlocking(newBase)
        super.attachBaseContext(LocaleManager.wrap(newBase, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (waitingForRestore) {
            super.onCreate(savedInstanceState)
            val progress = android.widget.ProgressBar(this).apply {
                contentDescription = getString(R.string.backup_restoring)
            }
            setContentView(android.widget.FrameLayout(this).apply {
                addView(progress, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            })
            lifecycleScope.launch {
                val state = (application as BookMTApplication).restoreState.first { it != RestoreState.RUNNING }
                if (state == RestoreState.READY) {
                    // Reattach using the restored language, theme and preferences.
                    recreate()
                } else {
                    setContentView(android.widget.TextView(this@MainActivity).apply {
                        gravity = android.view.Gravity.CENTER
                        setText(R.string.backup_recovery_failed)
                    })
                }
            }
            return
        }
        val launchAppearance = AppearanceLaunchCache.read(this)
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        setTheme(when (launchAppearance.appTheme.resolve(systemDark)) {
            ReaderTheme.DAY -> R.style.Theme_BookMT_Day
            ReaderTheme.SEPIA -> R.style.Theme_BookMT_Sepia
            ReaderTheme.NIGHT -> R.style.Theme_BookMT_Night
            ReaderTheme.AMOLED_BLACK -> R.style.Theme_BookMT_Black
            ReaderTheme.CUSTOM -> if (launchAppearance.customColors.isDark()) R.style.Theme_BookMT_Night else R.style.Theme_BookMT_Day
        })
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        motionScale = AppMotionScale(this).also { it.mode = launchAppearance.motion; it.start() }
        window.decorView.compositionContext = window.decorView.createLifecycleAwareWindowRecomposer(
            coroutineContext = motionScale, lifecycle = lifecycle)
        if (savedInstanceState == null || savedInstanceState.getBoolean("waitingForRestore")) importIntent(intent)
        setContent {
            val viewModel: AppSettingsViewModel = hiltViewModel()
            val settingsState by viewModel.uiState.collectAsStateWithLifecycle()
            val appearance = if (settingsState.ready) settingsState.readerSettings.appearance else launchAppearance
            val darkSystem = isSystemInDarkTheme()
            val appTheme = appearance.appTheme.resolve(darkSystem)
            val navController = rememberNavController()
            val entry by navController.currentBackStackEntryAsState()
            val activeTheme = if (entry?.destination?.route == Screen.Reader.route && settingsState.ready)
                settingsState.readerSettings.resolvedTheme(darkSystem) else appTheme
            SideEffect {
                motionScale.mode = appearance.motion
                val dark = activeTheme == ReaderTheme.NIGHT ||
                    activeTheme == ReaderTheme.AMOLED_BLACK ||
                    (activeTheme == ReaderTheme.CUSTOM && appearance.customColors.isDark())
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            CompositionLocalProvider(LocalComfortMotion provides ComfortMotion(appearance.motion, motionScale.systemScale > 0f)) {
                BookMTTheme(activeTheme, appearance.customColors) {
                    ApplyLanguageChanges()
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        // Never publish a default-themed navigation graph before persisted preferences arrive.
                        if (settingsState.ready) BookMTNavHost(navController = navController,
                            importedBookId = importedBookId, onImportHandled = { importedBookId = null })
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("waitingForRestore", waitingForRestore)
    }

    override fun onPause() {
        consumedKeys.clear()
        super.onPause()
    }

    override fun onDestroy() {
        if (::motionScale.isInitialized) motionScale.stop()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!waitingForRestore) importIntent(intent)
    }

    private fun importIntent(intent: Intent?) {
        val uris = incomingBookUris(intent)
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            val result = documentImport.get().import(uris)
            if (result.bookIds.size == 1) importedBookId = result.bookIds.single()
            if (result.failures.isNotEmpty()) android.widget.Toast.makeText(this@MainActivity,
                result.failures.joinToString("\n"), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event == null) return super.onKeyDown(keyCode, event)

        val vKey = keyCode.toVolumeKey()
        if (vKey != null && onVolumeKey?.invoke(vKey) == true) {
            // Consuming the DOWN event flips the page and suppresses the system volume HUD.
            consumedKeys += keyCode
            return true
        }

        val handler = onReaderNavigation
        if (handler != null) {
            val navAction = keyCode.toNavigationAction(event)
            if (navAction != null && handler(navAction, event)) {
                consumedKeys += keyCode
                return true
            }
        }

        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        // Swallow UP only for keys whose DOWN event was actually handled by the reader.
        if (consumedKeys.remove(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun Int.toVolumeKey(): VolumeKey? = when (this) {
        KeyEvent.KEYCODE_VOLUME_UP -> VolumeKey.UP
        KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeKey.DOWN
        else -> null
    }

    private fun Int.toNavigationAction(event: KeyEvent): ReaderNavigationAction? = when (this) {
        KeyEvent.KEYCODE_PAGE_DOWN -> ReaderNavigationAction.PAGE_NEXT
        KeyEvent.KEYCODE_PAGE_UP -> ReaderNavigationAction.PAGE_PREVIOUS
        KeyEvent.KEYCODE_SPACE -> if (event.isShiftPressed) ReaderNavigationAction.PAGE_PREVIOUS else ReaderNavigationAction.PAGE_NEXT
        KeyEvent.KEYCODE_DPAD_DOWN -> ReaderNavigationAction.LINE_NEXT
        KeyEvent.KEYCODE_DPAD_UP -> ReaderNavigationAction.LINE_PREVIOUS
        KeyEvent.KEYCODE_DPAD_RIGHT -> ReaderNavigationAction.PAGE_NEXT
        KeyEvent.KEYCODE_DPAD_LEFT -> ReaderNavigationAction.PAGE_PREVIOUS
        else -> null
    }
}

/**
 * Recreates the activity when the user picks a different language, so the new locale is baked in via
 * [MainActivity.attachBaseContext]. [LocaleManager.applied] is the language currently live, so this
 * only fires on an actual change rather than on every recomposition.
 */
@Composable
private fun ApplyLanguageChanges(
    viewModel: AppSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(state.language) {
        val activity = context.findActivity() ?: return@LaunchedEffect
        if (LocaleManager.applied != null && state.language != LocaleManager.applied) {
            activity.recreate()
        }
    }
}

/** Only accept provider documents from other apps. File paths are private to the receiving process. */
internal fun incomingBookUris(intent: Intent?): List<Uri> {
    return try {
        val candidates: List<*> = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(
                androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java),
            )
            Intent.ACTION_SEND_MULTIPLE -> androidx.core.content.IntentCompat
                .getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList<Uri>()
        }
        // Older Android versions do not verify the element type of a parcelable list.
        candidates.filterIsInstance<Uri>().filter { it.scheme == "content" && !it.authority.isNullOrBlank() }.distinct()
    } catch (_: RuntimeException) {
        // Malformed extras from a share target must not prevent the library from opening.
        emptyList()
    }
}
