package com.TopMob.bookmt.data.settings

import android.content.Context
import androidx.core.content.edit
import com.TopMob.bookmt.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Small derived launch cache, not a second source of user preferences. Cleared on ZIP restore. */
object AppearanceLaunchCache {
    private const val FILE = "appearance_launch_cache"

    fun write(context: Context, value: AppearanceSettings) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val names = mapOf("app" to value.appTheme.name, "motion" to value.motion.name,
            "light" to value.lastLightTheme.name, "dark" to value.lastDarkTheme.name,
            "inherit" to value.readerFollowsApp.toString())
        val custom = value.customColors.sanitized()
        val cached = prefs.all
        if (cached["ui_version"] != 2 || names.any { (key, name) -> cached[key] != name } ||
            cached["custom_bg"] != custom.backgroundArgb || cached["custom_text"] != custom.textArgb ||
            cached["custom_accent"] != custom.accentArgb
        ) {
            prefs.edit {
                putInt("ui_version", 2)
                putInt("custom_bg", custom.backgroundArgb)
                putInt("custom_text", custom.textArgb)
                putInt("custom_accent", custom.accentArgb)
                names.forEach { (key, name) -> putString(key, name) }
            }
        }
    }

    fun read(context: Context): AppearanceSettings {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        // Old or malformed cache values must not throw ClassCastException before the first frame.
        val cached = prefs.all
        val app = if (cached["ui_version"] == 2) cached["app"] as? String else null
        if (app != null) return AppearanceSettings(
            appTheme = AppThemeMode.entries.firstOrNull { it.name == app } ?: AppThemeMode.SYSTEM,
            motion = MotionMode.entries.firstOrNull { it.name == cached["motion"] } ?: MotionMode.SYSTEM,
            lastLightTheme = ReaderTheme.entries.firstOrNull { it.name == cached["light"] } ?: ReaderTheme.DAY,
            lastDarkTheme = ReaderTheme.entries.firstOrNull { it.name == cached["dark"] } ?: ReaderTheme.NIGHT,
            readerFollowsApp = cached["inherit"] != "false",
            customColors = CustomThemeColors(
                backgroundArgb = cached["custom_bg"] as? Int ?: CustomThemeColors.DEFAULT_BACKGROUND,
                textArgb = cached["custom_text"] as? Int ?: CustomThemeColors.DEFAULT_TEXT,
                accentArgb = cached["custom_accent"] as? Int ?: CustomThemeColors.DEFAULT_ACCENT,
            ),
        ).sanitized()
        // One-time bootstrap for pre-comfort installations; a timeout is never persisted as a choice.
        return runBlocking(Dispatchers.IO) {
            try { withTimeoutOrNull(500) { ReaderSettingsDataStore(context).settings.first().appearance } }
            catch (_: java.io.IOException) { null }
        } ?: AppearanceSettings()
    }

    fun invalidate(context: Context) {
        // Restore must observe a failed synchronous commit before it clears the journal.
        check(context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()) {
            "Cannot invalidate restored appearance cache"
        }
    }
}
