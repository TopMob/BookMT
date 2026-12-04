package com.TopMob.bookmt.presentation.reader.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.TextAnchors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun ReaderLinkDialog(
    content: BookContent,
    target: String,
    onJump: (Int) -> Unit,
    onError: (Throwable) -> Unit,
    onDismiss: () -> Unit,
) {
    val offset = content.targets[target]
        ?: content.targets[target.removePrefix("#")]
        ?: content.targets["#$target"]
    val footnoteError = stringResource(R.string.reader_footnote_error)
    val preview by produceState<String?>(null, target) {
        try {
            value = withContext(Dispatchers.IO) {
                if (offset == null) {
                    target
                } else {
                    val next = content.targets.values.filter { it > offset }.minOrNull() ?: content.totalLength
                    val end = minOf(next, offset + 5000)
                    TextAnchors.range(content, offset, end).trim() + if (end < next) "\n…" else ""
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            value = footnoteError
            onError(e)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (offset == null) R.string.reader_link else R.string.reader_footnote)) },
        text = {
            Text(
                preview ?: stringResource(R.string.book_details_loading),
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            if (offset != null) {
                TextButton(onClick = {
                    onDismiss()
                    onJump(offset)
                }) { Text(stringResource(R.string.reader_go_to)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
internal fun ReaderImageDialog(
    path: String,
    alt: String,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember(path) { mutableFloatStateOf(1f) }
        var translation by remember(path) { mutableStateOf(Offset.Zero) }
        var containerSize by remember(path) { mutableStateOf(IntSize.Zero) }
        val transform = rememberTransformableState { zoom, pan, _ ->
            val nextScale = (scale * zoom).coerceIn(1f, 6f)
            scale = nextScale
            if (nextScale > 1f) {
                val maxX = ((containerSize.width * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                val maxY = ((containerSize.height * (nextScale - 1f)) / 2f).coerceAtLeast(0f)
                val next = translation + pan
                translation = Offset(next.x.coerceIn(-maxX, maxX), next.y.coerceIn(-maxY, maxY))
            } else {
                translation = Offset.Zero
            }
        }
        Surface(Modifier.fillMaxSize(), color = Color.Black.copy(alpha = 0.95f), contentColor = Color.White) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    AsyncImage(
                        File(path),
                        alt.ifBlank { stringResource(R.string.reader_image) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds()
                            .onSizeChanged { containerSize = it }
                            .pointerInput(path) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (scale > 1.2f) {
                                            scale = 1f
                                            translation = Offset.Zero
                                        } else {
                                            scale = 2.5f
                                        }
                                    },
                                )
                            }
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = translation.x
                                translationY = translation.y
                            }
                            .transformable(transform),
                    )
                    if (alt.isNotBlank()) Text(alt, color = Color.White.copy(alpha = 0.87f), modifier = Modifier.padding(16.dp))
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close), tint = Color.White)
                }
            }
        }
    }
}
