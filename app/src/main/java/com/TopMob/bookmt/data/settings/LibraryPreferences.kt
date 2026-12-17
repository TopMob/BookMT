package com.TopMob.bookmt.data.settings

import android.content.Context
import androidx.core.content.edit
import com.TopMob.bookmt.domain.model.BookQuery
import com.TopMob.bookmt.domain.model.BookSortOrder
import com.TopMob.bookmt.presentation.bookshelf.BookshelfViewMode
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("library_view", Context.MODE_PRIVATE)
    fun query(): BookQuery {
        val saved = prefs.all
        return BookQuery(
            sortOrder = BookSortOrder.entries.firstOrNull { it.name == saved["sort"] } ?: BookSortOrder.RECENTLY_ADDED,
            ascending = saved["ascending"] as? Boolean ?: false,
        )
    }

    fun viewMode(): BookshelfViewMode {
        val view = prefs.all["view"]
        return BookshelfViewMode.entries.firstOrNull { it.name == view } ?: BookshelfViewMode.GRID
    }

    fun saveQuery(query: BookQuery) = prefs.edit {
        putString("sort", query.sortOrder.name)
        putBoolean("ascending", query.ascending)
    }

    fun saveViewMode(mode: BookshelfViewMode) = prefs.edit { putString("view", mode.name) }
}
