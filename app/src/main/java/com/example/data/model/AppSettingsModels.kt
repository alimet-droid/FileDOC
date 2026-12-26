package com.example.data.model

import androidx.compose.runtime.Immutable

/**
 * Curated application visual themes selectable from Settings.
 */
enum class AppThemePreset(
    val isLight: Boolean,
    val previewBackgroundHex: Long,
    val previewSurfaceHex: Long,
    val previewPrimaryHex: Long,
    val previewSecondaryHex: Long
) {
    MIDNIGHT_AMBER(
        isLight = false,
        previewBackgroundHex = 0xFF0B0D12,
        previewSurfaceHex = 0xFF191F2E,
        previewPrimaryHex = 0xFFF5A623,
        previewSecondaryHex = 0xFF56CCF2
    ),
    OCEAN_CYAN(
        isLight = false,
        previewBackgroundHex = 0xFF06111C,
        previewSurfaceHex = 0xFF102436,
        previewPrimaryHex = 0xFF38BDF8,
        previewSecondaryHex = 0xFF2DD4BF
    ),
    EMERALD_VAULT(
        isLight = false,
        previewBackgroundHex = 0xFF07130E,
        previewSurfaceHex = 0xFF12261E,
        previewPrimaryHex = 0xFF34D399,
        previewSecondaryHex = 0xFFFBBF24
    ),
    PURE_AMOLED(
        isLight = false,
        previewBackgroundHex = 0xFF000000,
        previewSurfaceHex = 0xFF141418,
        previewPrimaryHex = 0xFFFFB84D,
        previewSecondaryHex = 0xFF60A5FA
    ),
    CRIMSON_SUNSET(
        isLight = false,
        previewBackgroundHex = 0xFF130B0E,
        previewSurfaceHex = 0xFF26171E,
        previewPrimaryHex = 0xFFFF6B6B,
        previewSecondaryHex = 0xFFF59E0B
    ),
    DAYLIGHT_PAPER(
        isLight = true,
        previewBackgroundHex = 0xFFF7F5F0,
        previewSurfaceHex = 0xFFFFFFFF,
        previewPrimaryHex = 0xFFC87600,
        previewSecondaryHex = 0xFF007396
    );

    companion object {
        fun fromStored(name: String?): AppThemePreset =
            entries.firstOrNull { it.name == name } ?: MIDNIGHT_AMBER
    }
}

/**
 * Bundled multi-language packs selectable live from Settings without restarting.
 */
enum class AppLanguage(
    val code: String,
    val nativeName: String,
    val shortBadge: String
) {
    SYSTEM("system", "Sistem / Auto", "AUTO"),
    TR("tr", "Türkçe", "TR"),
    EN("en", "English", "EN"),
    DE("de", "Deutsch", "DE"),
    FR("fr", "Français", "FR"),
    ES("es", "Español", "ES"),
    RU("ru", "Русский", "RU");

    companion object {
        fun fromStored(code: String?): AppLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.name == code } ?: TR
    }
}

/**
 * Consolidated user-configurable appearance & general app settings persisted in DataStore.
 */
@Immutable
data class AppAppearanceSettings(
    val theme: AppThemePreset = AppThemePreset.MIDNIGHT_AMBER,
    val language: AppLanguage = AppLanguage.TR,
    val fontScale: Float = DEFAULT_FONT_SCALE,
    val compactMode: Boolean = false,
    val confirmBeforeDelete: Boolean = true,
    val showFileDetails: Boolean = true,
    val autoResumePlayback: Boolean = true,
    val keepScreenOn: Boolean = false,
    val autoFullscreenFolders: Boolean = true
) {
    val clampedFontScale: Float
        get() = fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)

    companion object {
        const val MIN_FONT_SCALE = 0.80f
        const val MAX_FONT_SCALE = 1.35f
        const val DEFAULT_FONT_SCALE = 1.0f
    }
}
