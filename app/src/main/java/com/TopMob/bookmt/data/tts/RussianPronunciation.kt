package com.TopMob.bookmt.data.tts

import java.io.Closeable

internal data class PronunciationInput(
    val text: String,
    val before: String = "",
    val after: String = "",
    val bookId: Long? = null,
    val isCancelled: () -> Boolean = { false },
)

internal fun interface RussianPronunciation : Closeable {
    val revision: Long get() = 0L
    fun annotate(input: PronunciationInput): String
    override fun close() = Unit
}

internal interface PronunciationOverrides {
    val revision: Long
    fun lookup(bookId: Long?, word: String): String?
}
