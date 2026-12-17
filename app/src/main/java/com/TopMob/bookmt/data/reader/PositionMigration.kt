package com.TopMob.bookmt.data.reader

import androidx.room.withTransaction
import com.TopMob.bookmt.data.local.BookMTDatabase
import com.TopMob.bookmt.data.local.entity.BookmarkEntity
import com.TopMob.bookmt.domain.model.*

/** Derives old anchors before changing offsets; commits every annotation and position together. */
internal class PositionMigration(private val database: BookMTDatabase) {
    suspend fun relocate(book: Book, marks: List<BookmarkEntity>, legacy: BookContent?, content: BookContent): BookContent {
        var warnings = 0
        fun anchor(stored: String?, offset: Int) = stored ?: legacy?.let { TextAnchors.capture(it, offset)?.encode() }
        val migrateBook = book.contentRevision != content.revision
        val readingAnchor = if (migrateBook) anchor(book.positionAnchor, book.lastReadPosition) else book.positionAnchor
        val reading = if (book.lastReadPosition == 0 && book.positionAnchor == null) TextAnchors.Resolution(0, true)
            else TextAnchors.resolve(content, readingAnchor, book.lastReadPosition)
        if (migrateBook && book.lastReadPosition > 0 && !reading.matched) warnings++
        val listeningAnchor = if (migrateBook && book.listeningPosition > 0)
            anchor(book.listeningAnchor, book.listeningPosition) else book.listeningAnchor
        val listening = TextAnchors.resolve(content, listeningAnchor, book.listeningPosition)
        val legacyMarks = marks.filter { it.contentRevision != content.revision }
        val updated = legacyMarks.map { mark ->
            val startAnchor = anchor(mark.startAnchor, mark.position)
            val endAnchor = anchor(mark.endAnchor, mark.endPosition)
            val start = TextAnchors.resolve(content, startAnchor, mark.position)
            val end = TextAnchors.resolve(content, endAnchor, mark.endPosition)
            val matched = start.matched && end.matched && end.offset >= start.offset
            if (!matched) warnings++
            val preservedStart = mark.position.coerceIn(0, content.totalLength)
            val preservedEnd = mark.endPosition.coerceIn(preservedStart, content.totalLength)
            mark.copy(position = if (matched) start.offset else preservedStart,
                endPosition = if (matched) end.offset else preservedEnd,
                startAnchor = if (matched) TextAnchors.capture(content, start.offset)?.encode() else startAnchor,
                endAnchor = if (matched) TextAnchors.capture(content, end.offset)?.encode() else endAnchor,
                contentRevision = if (matched) content.revision else mark.contentRevision)
        }
        val newReadingAnchor = if (reading.matched) TextAnchors.capture(content, reading.offset)?.encode() else readingAnchor
        val newListeningAnchor = if (listening.matched) TextAnchors.capture(content, listening.offset)?.encode() else listeningAnchor
        database.withTransaction {
            // A newer reading checkpoint or a changed source must win over the old snapshot.
            val current = database.bookDao().getById(book.id) ?: return@withTransaction
            if (current.uri != book.uri) return@withTransaction
            if (migrateBook && current.contentRevision == book.contentRevision &&
                current.lastReadPosition == book.lastReadPosition && current.positionAnchor == book.positionAnchor &&
                current.listeningPosition == book.listeningPosition && current.listeningAnchor == book.listeningAnchor
            ) {
                database.bookDao().update(current.copy(
                    lastReadPosition = reading.offset, positionAnchor = newReadingAnchor,
                    listeningPosition = listening.offset, listeningAnchor = newListeningAnchor,
                    contentRevision = if (reading.matched) content.revision else current.contentRevision,
                ))
            }
            updated.forEach { database.bookmarkDao().updateAnchors(it.id, it.position, it.endPosition, it.startAnchor, it.endAnchor, it.contentRevision) }
        }
        val offsets = linkedMapOf(book.lastReadPosition to reading.offset)
        legacyMarks.zip(updated).forEach { (old, new) -> offsets[old.position] = new.position; offsets[old.endPosition] = new.endPosition }
        return content.copy(positionWarnings = warnings, relocatedOffsets = offsets)
    }
}
