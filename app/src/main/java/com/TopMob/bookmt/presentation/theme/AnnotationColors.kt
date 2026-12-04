package com.TopMob.bookmt.presentation.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

val HIGHLIGHT_COLORS = listOf(
    0xFFFFD54F.toInt(),
    0xFF81C784.toInt(),
    0xFF64B5F6.toInt(),
    0xFFF48FB1.toInt(),
)

/** Display adaptation only: original annotation ARGB and source anchors remain unchanged. */
fun ComfortPalette.annotationColor(argb: Int?): Color = when (argb) {
    null, HIGHLIGHT_COLORS[0] -> markYellow
    HIGHLIGHT_COLORS[1] -> markGreen
    HIGHLIGHT_COLORS[2] -> markBlue
    HIGHLIGHT_COLORS[3] -> markPink
    else -> {
        val original = Color(argb).compositeOver(readerBackground)
        (0..100).asSequence().map { lerp(original, readerBackground, it / 100f) }
            .firstOrNull { contrastRatio(readerText, it) >= 4.5f } ?: readerBackground
    }
}

internal fun contrastRatio(a: Color, b: Color): Float {
    val x = a.luminance(); val y = b.luminance()
    return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
}
