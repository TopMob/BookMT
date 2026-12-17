package com.TopMob.bookmt.presentation.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.TopMob.bookmt.domain.model.ReaderOrientation

@Composable
fun ReaderWindowPreferences(fullScreen: Boolean, orientation: ReaderOrientation) {
    val activity = LocalContext.current.findActivity() ?: return
    val view = LocalView.current
    DisposableEffect(activity, view, fullScreen) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val oldBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullScreen) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = oldBehavior
        }
    }
    DisposableEffect(activity, orientation) {
        val previous = activity.requestedOrientation
        activity.requestedOrientation = when (orientation) {
            ReaderOrientation.SYSTEM -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ReaderOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            ReaderOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose { activity.requestedOrientation = previous }
    }
}

@Composable
fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
fun BrightnessOverride(enabled: Boolean, level: Float) {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, enabled) {
        val window = activity?.window
        val attrs = window?.attributes
        val original = attrs?.screenBrightness
        onDispose {
            if (window != null && attrs != null && original != null) {
                attrs.screenBrightness = original
                window.attributes = attrs
            }
        }
    }
    LaunchedEffect(activity, enabled, level) {
        val window = activity?.window ?: return@LaunchedEffect
        val attrs = window.attributes ?: return@LaunchedEffect
        if (enabled) {
            attrs.screenBrightness = level.coerceIn(0.01f, 1f)
            window.attributes = attrs
        }
    }
}

/** Thin left-edge gesture region: dragging up brightens, down dims (relative to height). */
@Composable
fun BrightnessEdgeStrip(level: Float, onLevelChange: (Float) -> Unit) {
    val activity = LocalContext.current.findActivity()
    val density = LocalDensity.current
    val left = WindowInsets.systemGestures.getLeft(density, LayoutDirection.Ltr)
    val start = with(density) { maxOf(24.dp, left.toDp()) }
    val currentLevel by rememberUpdatedState(level)
    val latestCommit by rememberUpdatedState(onLevelChange)
    var draft by remember { mutableStateOf<Float?>(null) }
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .offset(x = start)
            .width(24.dp)
            .pointerInput(activity) {
                detectVerticalDragGestures(
                    onDragStart = { draft = currentLevel },
                    onDragEnd = {
                        draft?.let(latestCommit)
                        draft = null
                    },
                    onDragCancel = {
                        val window = activity?.window
                        val attrs = window?.attributes
                        if (window != null && attrs != null) {
                            attrs.screenBrightness = currentLevel.coerceIn(0.01f, 1f)
                            window.attributes = attrs
                        }
                        draft = null
                    },
                ) { _, dragAmount ->
                    val base = draft ?: currentLevel
                    val next = (base - dragAmount / size.height).coerceIn(0.01f, 1f)
                    draft = next
                    val window = activity?.window
                    val attrs = window?.attributes
                    if (window != null && attrs != null) {
                        attrs.screenBrightness = next
                        window.attributes = attrs
                    }
                }
            },
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
