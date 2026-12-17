package com.TopMob.bookmt.presentation.reader

internal fun lineDurations(weights: List<Int>, intervalMs: Long): List<Long> {
    val total = weights.sumOf { it.toLong() }
    if (total == 0L) return emptyList()
    var consumed = 0L
    var elapsed = 0L
    return weights.map { weight ->
        consumed += weight
        val end = intervalMs * consumed / total
        (end - elapsed).also { elapsed = end }
    }
}
