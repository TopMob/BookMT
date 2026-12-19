package com.TopMob.bookmt.domain.model

/**
 * User-tunable reading preferences, persisted via DataStore. Pure domain type consumed by the
 * Reader UI; immutable so it flows cleanly through Compose state.
 */
data class ReaderSettings(
    val theme: ReaderTheme = ReaderTheme.DAY,
    val fontSizeSp: Float = 18f,
    val fontFamily: ReaderFontFamily = ReaderFontFamily.SERIF,
    val lineSpacingMultiplier: Float = 1.4f,
    val horizontalMarginDp: Int = 24,
    val verticalMarginDp: Int = 16,
    val textAlignment: ReaderTextAlignment = ReaderTextAlignment.START,
    val readingMode: ReadingMode = ReadingMode.PAGED,
    /** When true, an edge swipe controls system brightness instead of the global setting. */
    val brightnessOverrideEnabled: Boolean = false,
    /** Manual brightness 0f..1f used when [brightnessOverrideEnabled] is true. */
    val brightnessLevel: Float = 0.5f,
    val keepScreenOn: Boolean = true,
    /** When false the bottom bar hides the seek slider and shows only the page number. */
    val showProgressSlider: Boolean = true,
    /** Absolute path to a user-supplied TTF/OTF font; overrides [fontFamily] when set. */
    val customFontPath: String? = null,
    val fullScreen: Boolean = false,
    val volumeKeysEnabled: Boolean = false,
    val orientation: ReaderOrientation = ReaderOrientation.SYSTEM,
    val autoPageSeconds: Int = 30,
    val ttsModelId: String = "",
    val ttsMaleVoice: Boolean = false,
    val ttsNarratorVoiceId: String = "",
    val ttsFemaleVoiceId: String = "",
    val ttsMaleVoiceId: String = "",
    val ttsMultiVoice: Boolean = false,
    val ttsSpeed: Float = 1f,
    val ttsLicenseAccepted: Boolean = false,
    val bookFormatting: Boolean = true,
    val hyphenation: Boolean = true,
    val ttsSentencePauseMs: Int = 220,
    val ttsParagraphPauseMs: Int = 550,
    val autoHighlightLines: Boolean = true,
    val pageEffect: PageEffect = PageEffect.PAPER,
    val appearance: AppearanceSettings = AppearanceSettings(),
) {
    companion object {
        const val MIN_FONT_SIZE_SP = 10f
        const val MAX_FONT_SIZE_SP = 40f
        const val MIN_LINE_SPACING = 1.0f
        const val MAX_LINE_SPACING = 2.5f
        const val MIN_TTS_SPEED = 0.75f
        const val MAX_TTS_SPEED = 3f
        const val TTS_SPEED_STEPS = 44
    }

    /** Bound restored/legacy preferences before they reach sliders or text measurement. */
    fun sanitized(): ReaderSettings {
        val defaults = ReaderSettings()
        return copy(
            appearance = appearance.sanitized(),
            fontSizeSp = fontSizeSp.takeIf { it.isFinite() }?.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP) ?: defaults.fontSizeSp,
            lineSpacingMultiplier = lineSpacingMultiplier.takeIf { it.isFinite() }?.coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING) ?: defaults.lineSpacingMultiplier,
            horizontalMarginDp = horizontalMarginDp.coerceIn(0, 64),
            verticalMarginDp = verticalMarginDp.coerceIn(0, 64),
            autoPageSeconds = autoPageSeconds.coerceIn(5, 180),
            ttsSpeed = ttsSpeed.takeIf { it.isFinite() }?.coerceIn(MIN_TTS_SPEED, MAX_TTS_SPEED) ?: 1f,
            ttsSentencePauseMs = ttsSentencePauseMs.coerceIn(0, 1000),
            ttsParagraphPauseMs = ttsParagraphPauseMs.coerceIn(0, 1500),
            brightnessLevel = brightnessLevel.takeIf { it.isFinite() }?.coerceIn(0.01f, 1f) ?: defaults.brightnessLevel,
        )
    }
}

/** Built-in and custom reading themes. Concrete colors live in the presentation theme layer. */
enum class ReaderTheme { DAY, SEPIA, NIGHT, AMOLED_BLACK, CUSTOM }

enum class ReaderOrientation { SYSTEM, PORTRAIT, LANDSCAPE }

enum class ReaderFontFamily { SERIF, SANS_SERIF, MONOSPACE, SYSTEM }

enum class ReaderTextAlignment { START, JUSTIFY, CENTER }

enum class PageEffect { PAPER, SLIDE, INSTANT }

enum class ReadingMode {
    /** Discrete pages flipped via tap zones / swipes. */
    PAGED,

    /** Continuous vertical scrolling. */
    SCROLL,
}
