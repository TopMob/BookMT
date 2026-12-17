package com.TopMob.bookmt.presentation.reader.components

import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.min

internal fun Modifier.paperTurn(
    pager: PagerState,
    index: Int,
    paper: Color,
    touchHeight: () -> Float,
) = graphicsLayer {
    val distance = (index - pager.currentPage) - pager.currentPageOffsetFraction
    translationX = if (abs(distance) < 1f) -distance * size.width else 0f
}.drawWithCache {
    val w = size.width
    val h = size.height
    val front = Path()
    val back = Path()
    val shadeWidth = min(36.dp.toPx(), w * 0.12f)
    val shadow = Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 0.23f), Color.Transparent), 0f, shadeWidth)
    val edge = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.12f),
        Color.White.copy(alpha = 0.21f), Color.Black.copy(alpha = 0.07f)), -shadeWidth, 0f)

    onDrawWithContent {
        val distance = (index - pager.currentPage) - pager.currentPageOffsetFraction
        if (abs(distance) >= 1f || w <= 0f || h <= 0f) return@onDrawWithContent
        if (distance == 0f) {
            drawContent()
            return@onDrawWithContent
        }

        val progress = if (distance > 0) 1f - distance else -distance
        val bend = 4f * progress * (1f - progress)
        val middle = w * (1f - progress)
        val tilt = (touchHeight() - 0.5f) * bend * w * 0.24f
        val top = middle + tilt
        val bottom = middle - tilt
        val control = middle + bend * w * 0.045f

        front.rewind()
        val outside = if (distance > 0f) w else 0f
        front.moveTo(outside, 0f)
        front.lineTo(top, 0f)
        front.quadraticTo(control, h / 2f, bottom, h)
        front.lineTo(outside, h)
        front.close()
        clipPath(front) {
            drawRect(paper)
            this@onDrawWithContent.drawContent()
            if (distance > 0f) {
                translate(left = middle) { drawRect(shadow, alpha = bend) }
            } else {
                val free = middle - w * progress
                back.rewind()
                back.moveTo(free + 2f * tilt, 0f)
                back.quadraticTo(free - w * 0.085f * bend, h / 2f, free - 2f * tilt, h)
                back.lineTo(w, h)
                back.lineTo(w, 0f)
                back.close()
                clipPath(back) {
                    drawRect(paper)
                    scale(-1f, 1f, Offset(middle, h / 2f)) { this@onDrawWithContent.drawContent() }
                    drawRect(paper.copy(alpha = 0.94f))
                    drawRect(Color.White.copy(alpha = 0.055f * bend))
                    translate(left = middle) {
                        drawRect(edge, topLeft = Offset(-shadeWidth, 0f), size = androidx.compose.ui.geometry.Size(shadeWidth, h), alpha = bend)
                    }
                }
            }
        }
    }
}
