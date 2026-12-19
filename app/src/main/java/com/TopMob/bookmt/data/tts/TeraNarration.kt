package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.SpeechLink
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.model.VoiceProfile
import kotlin.math.abs
import kotlin.math.sqrt

internal interface TeraNarrationSession : TtsSynthesisSession {
    fun predictedSeconds(text: String, voice: VoiceProfile): Float
}

internal enum class NarrationProfile(
    val maxChars: Int,
    private val proseDuration: Float,
    val style: String? = null,
    private val styleDuration: Float = 1f,
) {
    ALICE(110, 1f, "f115", .98397f),
    ELENA(100, 1.03f, "f2ext3", .92210f),
    DMITRY(120, 1.05f),
    MAXIM(110, 0.98f, "m512", 1.09345f);

    fun synthesisScale(text: String, speed: Float): Float = durationScale(text) / speed * styleDuration

    fun durationScale(text: String): Float {
        if (this == ELENA && text.endsWith("...")) return 1.035f
        if (text.count(Char::isLetter) < 32 || text.any { it in ",!?…:;" } || "..." in text) return 1f
        return proseDuration
    }

    fun canStart(segment: TextSegment): Boolean =
        segment.linkToNext != SpeechLink.NONE && segment.text.length <= maxChars - 10 &&
            segment.text.firstOrNull()?.isLetter() == true && segment.text.none { it in DIALOGUE }

    fun canJoin(first: TextSegment, second: TextSegment): Boolean =
        canStart(first) && first.role == second.role && first.speakerName == second.speakerName &&
            second.startOffset - first.endOffset in 1..8 &&
            first.text.length + second.text.length + 1 <= maxChars &&
            second.text.firstOrNull()?.isLetter() == true && second.text.none { it in DIALOGUE } &&
            second.text.none { it in "!?" } &&
            (first.linkToNext == SpeechLink.VERSE || '…' !in second.text && !second.text.endsWith("..."))

    companion object {
        private const val DIALOGUE = "—–«»\"“”„"
        fun forVoice(voice: VoiceProfile): NarrationProfile? = when (voice.modelAssetPath) {
            "ru_f1" -> ALICE
            "ru_f2" -> ELENA
            "ru_m1" -> DMITRY
            "ru_m5" -> MAXIM
            else -> null
        }
    }
}

internal data class NarrationBoundary(val leftEnd: Int, val rightStart: Int)

internal object NarrationPauses {
    fun find(samples: FloatArray, rate: Int, fraction: Float, verse: Boolean): NarrationBoundary? {
        if (fraction !in 0.15f..0.85f || rate < 1000 || samples.size < rate / 2) return null
        val window = rate / 100
        val expected = (samples.size * fraction).toInt()
        val radius = minOf(rate / 2, minOf(expected, samples.size - expected) / 3)
        val threshold = (samples.maxOf { abs(it) } * .009f).coerceIn(.0008f, .009f)
        val minimum = window * if (verse) 10 else 12
        var quietStart = 0
        var boundary: NarrationBoundary? = null
        for (pos in 0..samples.size - window step window) {
            var energy = 0.0
            for (i in pos until pos + window) energy += samples[i].toDouble() * samples[i]
            if (sqrt(energy / window) > threshold) {
                val duration = pos - quietStart
                if (duration >= minimum && quietStart > 0) {
                    val middle = quietStart + duration / 2
                    if (abs(middle - expected) <= radius) {
                        if (boundary != null) return null
                        boundary = NarrationBoundary(quietStart + 4 * window, pos - 4 * window)
                    }
                }
                quietStart = pos + window
            }
        }
        return boundary
    }
}
