package com.TopMob.bookmt.domain.model

import kotlin.math.pow

data class CustomThemeColors(
    val backgroundArgb: Int = DEFAULT_BACKGROUND,
    val textArgb: Int = DEFAULT_TEXT,
    val accentArgb: Int = DEFAULT_ACCENT,
) {
    fun sanitized(): CustomThemeColors = copy(
        backgroundArgb = backgroundArgb or 0xFF000000.toInt(),
        textArgb = textArgb or 0xFF000000.toInt(),
        accentArgb = accentArgb or 0xFF000000.toInt(),
    )

    fun isDark(): Boolean = relativeLuminance(backgroundArgb) < 0.22

    companion object {
        const val DEFAULT_BACKGROUND = 0xFFF4EFE6.toInt()
        const val DEFAULT_TEXT = 0xFF2B2620.toInt()
        const val DEFAULT_ACCENT = 0xFF3E6B5C.toInt()

        fun relativeLuminance(argb: Int): Double {
            fun channel(c: Int): Double {
                val s = (c and 0xFF) / 255.0
                return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(argb shr 16) +
                0.7152 * channel(argb shr 8) +
                0.0722 * channel(argb)
        }

        fun contrastRatio(aArgb: Int, bArgb: Int): Double {
            val la = relativeLuminance(aArgb)
            val lb = relativeLuminance(bArgb)
            return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
        }
    }
}

/** Persisted with reader preferences so existing ZIP backups include the complete appearance. */
data class AppearanceSettings(
    val appTheme: AppThemeMode = AppThemeMode.SYSTEM,
    val readerFollowsApp: Boolean = true,
    val lastLightTheme: ReaderTheme = ReaderTheme.DAY,
    val lastDarkTheme: ReaderTheme = ReaderTheme.NIGHT,
    val motion: MotionMode = MotionMode.SYSTEM,
    val customColors: CustomThemeColors = CustomThemeColors(),
) {
    fun sanitized() = copy(
        lastLightTheme = lastLightTheme.takeIf { it == ReaderTheme.DAY || it == ReaderTheme.SEPIA } ?: ReaderTheme.DAY,
        lastDarkTheme = lastDarkTheme.takeIf { it == ReaderTheme.NIGHT || it == ReaderTheme.AMOLED_BLACK } ?: ReaderTheme.NIGHT,
        customColors = customColors.sanitized(),
    )
}

enum class AppThemeMode { SYSTEM, DAY, SEPIA, NIGHT, BLACK, CUSTOM }
enum class MotionMode { SYSTEM, MINIMAL, OFF }

fun AppThemeMode.resolve(systemDark: Boolean): ReaderTheme = when (this) {
    AppThemeMode.SYSTEM -> if (systemDark) ReaderTheme.NIGHT else ReaderTheme.DAY
    AppThemeMode.DAY -> ReaderTheme.DAY
    AppThemeMode.SEPIA -> ReaderTheme.SEPIA
    AppThemeMode.NIGHT -> ReaderTheme.NIGHT
    AppThemeMode.BLACK -> ReaderTheme.AMOLED_BLACK
    AppThemeMode.CUSTOM -> ReaderTheme.CUSTOM
}

fun ReaderTheme.asAppTheme(): AppThemeMode = when (this) {
    ReaderTheme.DAY -> AppThemeMode.DAY
    ReaderTheme.SEPIA -> AppThemeMode.SEPIA
    ReaderTheme.NIGHT -> AppThemeMode.NIGHT
    ReaderTheme.AMOLED_BLACK -> AppThemeMode.BLACK
    ReaderTheme.CUSTOM -> AppThemeMode.CUSTOM
}

fun ReaderSettings.resolvedTheme(systemDark: Boolean): ReaderTheme =
    appearance.appTheme.resolve(systemDark)

fun ReaderSettings.withReaderTheme(value: ReaderTheme): ReaderSettings = copy(
    theme = value,
    appearance = appearance.copy(
        readerFollowsApp = true,
        appTheme = value.asAppTheme(),
        lastLightTheme = if (value == ReaderTheme.DAY || value == ReaderTheme.SEPIA) value else appearance.lastLightTheme,
        lastDarkTheme = if (value == ReaderTheme.NIGHT || value == ReaderTheme.AMOLED_BLACK) value else appearance.lastDarkTheme,
    ),
)

/** One visible theme setting, shared by the library, reader and all overlays. */
fun ReaderSettings.withAppTheme(value: AppThemeMode): ReaderSettings =
    if (value == AppThemeMode.SYSTEM) copy(appearance = appearance.copy(appTheme = value, readerFollowsApp = true))
    else withReaderTheme(value.resolve(false))
