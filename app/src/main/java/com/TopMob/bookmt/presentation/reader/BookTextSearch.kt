package com.TopMob.bookmt.presentation.reader

import com.TopMob.bookmt.domain.model.BookContent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class BookSearchResult(val offset: Int, val length: Int, val chapter: String?, val excerpt: String)

object BookTextSearch {
    /** Searches chapter by chapter without allocating another full copy of the book. */
    suspend fun find(content: BookContent, query: String, limit: Int): List<BookSearchResult> {
        val needle = query.trim().take(512)
        if (needle.isEmpty()) return emptyList()
        val results = ArrayList<BookSearchResult>()
        val lastChapterIndex = content.chapters.lastIndex
        for ((chapterIndex, chapter) in content.chapters.withIndex()) {
            currentCoroutineContext().ensureActive()
            val text = chapter.text
            var cursor = 0
            while (cursor < text.length) {
                currentCoroutineContext().ensureActive()
                val index = text.indexOf(needle, cursor, ignoreCase = true)
                if (index < 0) break
                results += BookSearchResult(
                    chapter.startOffset + index,
                    needle.length,
                    chapter.title,
                    text.substring(
                        (index - 55).coerceAtLeast(0),
                        (index + needle.length + 90).coerceAtMost(text.length),
                    ).replace('\n', ' '),
                )
                if (results.size >= limit) return results
                cursor = index + needle.length
            }
            if (needle.length > 1 && chapterIndex < lastChapterIndex) {
                val boundaryStart = maxOf(cursor, text.length - needle.length + 1)
                if (boundaryStart < text.length) {
                    val boundaryEnd = minOf(content.totalLength, chapter.startOffset + text.length + needle.length - 1)
                    val overlap = com.TopMob.bookmt.domain.model.TextAnchors.range(
                        content,
                        chapter.startOffset + boundaryStart,
                        boundaryEnd,
                    )
                    val rel = overlap.indexOf(needle, 0, ignoreCase = true)
                    if (rel >= 0) {
                        val absOffset = chapter.startOffset + boundaryStart + rel
                        val excerpt = com.TopMob.bookmt.domain.model.TextAnchors.range(
                            content,
                            (absOffset - 55).coerceAtLeast(chapter.startOffset),
                            minOf(content.totalLength, absOffset + needle.length + 90),
                        ).replace('\n', ' ')
                        results += BookSearchResult(absOffset, needle.length, chapter.title, excerpt)
                        if (results.size >= limit) return results
                    }
                }
            }
        }
        return results
    }
}
