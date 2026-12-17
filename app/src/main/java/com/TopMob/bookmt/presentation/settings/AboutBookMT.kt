package com.TopMob.bookmt.presentation.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.TopMob.bookmt.R
import com.TopMob.bookmt.presentation.theme.ComfortMotion
import com.TopMob.bookmt.presentation.theme.LocalComfortMotion

@Composable
internal fun AboutBookMT(onLicense: () -> Unit) {
    val motion = LocalComfortMotion.current
    val reveal = remember { Animatable(if (motion.duration(200) == 0) 1f else 0f) }
    LaunchedEffect(motion) {
        reveal.animateTo(1f, tween(motion.duration(200), easing = ComfortMotion.EnterEase))
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(painterResource(R.drawable.ic_launcher_foreground), null,
            modifier = Modifier.size(96.dp).graphicsLayer {
                alpha = reveal.value
                if (motion.spatial) translationY = (1f - reveal.value) * 8.dp.toPx()
            }, tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall,
            fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold, color = ink)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.about_description), Modifier.widthIn(max = 320.dp),
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Text(stringResource(R.string.about_formats), Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = secondary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(36.dp))
        SignatureOrnament()
        Spacer(Modifier.height(12.dp))
        Text("TopMob", style = MaterialTheme.typography.headlineLarge, color = ink,
            fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Medium)
        Text(stringResource(R.string.about_author), Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = secondary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        TextButton(onClick = onLicense) { Text(stringResource(R.string.tts_license), textAlign = TextAlign.Center) }
    }
}

@Composable
private fun SignatureOrnament() {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(Modifier.widthIn(max = 264.dp).fillMaxWidth().height(28.dp)) {
        val r = minOf(size.height * 0.36f, size.width / 14f)
        val rule = ink.copy(alpha = 0.32f)
        drawLine(rule, Offset(0f, center.y), center - Offset(5.5f * r, 0f), 1.dp.toPx())
        drawLine(rule, center + Offset(5.5f * r, 0f), Offset(size.width, center.y), 1.dp.toPx())
        translate(center.x - 3.6f * r, center.y) {
            val spark = Path().apply {
                moveTo(0f, -r)
                quadraticTo(0.15f * r, -0.15f * r, r, 0f)
                quadraticTo(0.15f * r, 0.15f * r, 0f, r)
                quadraticTo(-0.15f * r, 0.15f * r, -r, 0f)
                quadraticTo(-0.15f * r, -0.15f * r, 0f, -r)
            }
            drawPath(spark, ink)
        }
        repeat(13) { ray ->
            rotate(ray * 360f / 13) {
                drawLine(ink, center, center - Offset(0f, r * if (ray % 2 == 0) 1.05f else 0.82f),
                    strokeWidth = r * 0.19f, cap = StrokeCap.Round)
            }
        }
        translate(center.x + 3.6f * r, center.y) {
            repeat(6) { petal ->
                rotate(petal * 60f, Offset.Zero) {
                    drawOval(ink, Offset(-0.28f * r, -r), Size(0.76f * r, 1.15f * r), style = Stroke(r * 0.14f))
                }
            }
        }
    }
}
