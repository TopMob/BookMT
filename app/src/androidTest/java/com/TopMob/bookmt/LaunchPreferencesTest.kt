package com.TopMob.bookmt

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.TopMob.bookmt.data.settings.AppearanceLaunchCache
import com.TopMob.bookmt.data.settings.LibraryPreferences
import com.TopMob.bookmt.domain.model.AppThemeMode
import com.TopMob.bookmt.domain.model.AppearanceSettings
import com.TopMob.bookmt.domain.model.BookSortOrder
import com.TopMob.bookmt.presentation.bookshelf.BookshelfViewMode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class LaunchPreferencesTest {
    @Test fun wrongTypesInDerivedCachesCannotBlockLaunchOrSubsequentWrites() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = UUID.randomUUID().toString()
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                app.getSharedPreferences(prefix + name, mode)
        }
        try {
            context.getSharedPreferences("appearance_launch_cache", Context.MODE_PRIVATE).edit()
                .putInt("ui_version", 2).putString("app", "BLACK")
                .putBoolean("motion", true).putString("custom_bg", "bad").apply()
            assertEquals(AppThemeMode.BLACK, AppearanceLaunchCache.read(context).appTheme)
            val fresh = AppearanceSettings(appTheme = AppThemeMode.SEPIA)
            AppearanceLaunchCache.write(context, fresh)
            assertEquals(fresh, AppearanceLaunchCache.read(context))

            context.getSharedPreferences("library_view", Context.MODE_PRIVATE).edit()
                .putInt("sort", 1).putString("ascending", "bad").putInt("view", 1).apply()
            val library = LibraryPreferences(context)
            assertEquals(BookSortOrder.RECENTLY_ADDED, library.query().sortOrder)
            assertEquals(false, library.query().ascending)
            assertEquals(BookshelfViewMode.GRID, library.viewMode())
            val query = library.query().copy(ascending = true)
            library.saveQuery(query)
            assertEquals(query, library.query())
        } finally {
            app.deleteSharedPreferences(prefix + "appearance_launch_cache")
            app.deleteSharedPreferences(prefix + "library_view")
        }
    }
}
