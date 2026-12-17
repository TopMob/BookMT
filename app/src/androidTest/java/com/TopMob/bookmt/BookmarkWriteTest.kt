package com.TopMob.bookmt

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.TopMob.bookmt.data.local.BookMTDatabase
import com.TopMob.bookmt.data.mapper.toEntity
import com.TopMob.bookmt.domain.model.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class BookmarkWriteTest {
    @Test fun rapidAddsKeepOnePointAndPreserveOtherAnnotations() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), BookMTDatabase::class.java).build()
        try {
            val bookId = db.bookDao().insert(Book(uri = "test", title = "Book", format = BookFormat.TXT).toEntity())
            val dao = db.bookmarkDao()
            val point = Bookmark(bookId = bookId, type = BookmarkType.BOOKMARK, position = 0).toEntity()
            dao.insert(point.copy(type = "NOTE", note = "keep"))
            dao.insert(point.copy(type = "HIGHLIGHT", endPosition = 3))
            val ids = List(8) { async { dao.addPoint(point) } }.awaitAll()
            assertEquals(1, ids.distinct().size)
            assertEquals(3, dao.getForBook(bookId).size)
        } finally {
            db.close()
        }
    }
}
