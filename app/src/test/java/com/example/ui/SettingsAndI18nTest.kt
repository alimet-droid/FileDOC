package com.example.ui

import com.example.data.model.AppAppearanceSettings
import com.example.data.model.AppLanguage
import com.example.data.model.AppThemePreset
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.GermanStrings
import com.example.ui.i18n.TurkishStrings
import com.example.ui.i18n.localeForAppLanguage
import com.example.ui.i18n.stringsForLanguage
import com.example.ui.theme.DriveCinePhoneTypography
import com.example.ui.theme.DriveCineTypography
import com.example.ui.theme.colorSchemeForPreset
import com.example.ui.theme.scaledBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SettingsAndI18nTest {

    @Test
    fun allLanguagePacksProvideNonBlankCoreLabels() {
        AppLanguage.entries.forEach { lang ->
            val strings = stringsForLanguage(lang, Locale.ENGLISH)
            assertTrue("navFolders blank for $lang", strings.navFolders.isNotBlank())
            assertTrue("navVideos blank for $lang", strings.navVideos.isNotBlank())
            assertTrue("navImages blank for $lang", strings.navImages.isNotBlank())
            assertTrue("navSources blank for $lang", strings.navSources.isNotBlank())
            assertTrue("settingsTitle blank for $lang", strings.settingsTitle.isNotBlank())
            AppThemePreset.entries.forEach { preset ->
                assertTrue("themeName blank for $lang / $preset", strings.themeName(preset).isNotBlank())
            }
        }
    }

    @Test
    fun systemLanguageResolvesMatchingLocaleAndFallsBackToEnglish() {
        assertEquals(TurkishStrings, stringsForLanguage(AppLanguage.SYSTEM, Locale("tr", "TR")))
        assertEquals(GermanStrings, stringsForLanguage(AppLanguage.SYSTEM, Locale.GERMAN))
        assertEquals(EnglishStrings, stringsForLanguage(AppLanguage.SYSTEM, Locale.JAPANESE))
    }

    @Test
    fun allSixThemesProduceDistinctColorSchemesAndProperLightFlag() {
        val schemes = AppThemePreset.entries.map { it to colorSchemeForPreset(it) }
        assertEquals(6, schemes.size)
        val distinctBackgrounds = schemes.map { it.second.background }.toSet()
        assertEquals(6, distinctBackgrounds.size)

        assertTrue(AppThemePreset.DAYLIGHT_PAPER.isLight)
        assertFalse(AppThemePreset.MIDNIGHT_AMBER.isLight)
        assertFalse(AppThemePreset.PURE_AMOLED.isLight)
        assertNotEquals(
            colorSchemeForPreset(AppThemePreset.DAYLIGHT_PAPER).background,
            colorSchemeForPreset(AppThemePreset.PURE_AMOLED).background
        )
    }

    @Test
    fun typographyScaledByScalesProportionallyAndClampsBounds() {
        val baseTitleSize = DriveCineTypography.titleLarge.fontSize.value
        val scaledUp = DriveCineTypography.scaledBy(1.25f)
        assertEquals(baseTitleSize * 1.25f, scaledUp.titleLarge.fontSize.value, 0.01f)

        val scaledClampedHigh = DriveCineTypography.scaledBy(5.0f)
        assertEquals(baseTitleSize * AppAppearanceSettings.MAX_FONT_SCALE, scaledClampedHigh.titleLarge.fontSize.value, 0.01f)

        val basePhoneBody = DriveCinePhoneTypography.bodyMedium.fontSize.value
        val scaledClampedLow = DriveCinePhoneTypography.scaledBy(0.1f)
        assertEquals(basePhoneBody * AppAppearanceSettings.MIN_FONT_SCALE, scaledClampedLow.bodyMedium.fontSize.value, 0.01f)
    }

    @Test
    fun storedParsersFallbackSafelyOnUnknownValues() {
        assertEquals(AppThemePreset.MIDNIGHT_AMBER, AppThemePreset.fromStored("INVALID"))
        assertEquals(AppThemePreset.OCEAN_CYAN, AppThemePreset.fromStored("OCEAN_CYAN"))
        assertEquals(AppLanguage.TR, AppLanguage.fromStored("unknown"))
        assertEquals(AppLanguage.FR, AppLanguage.fromStored("fr"))
    }

    @Test
    fun localeForAppLanguageMapsEveryLanguageDeterministically() {
        assertEquals("tr", localeForAppLanguage(AppLanguage.TR).language)
        assertEquals("en", localeForAppLanguage(AppLanguage.EN).language)
        assertEquals("de", localeForAppLanguage(AppLanguage.DE).language)
        assertEquals("fr", localeForAppLanguage(AppLanguage.FR).language)
        assertEquals("es", localeForAppLanguage(AppLanguage.ES).language)
        assertEquals("ru", localeForAppLanguage(AppLanguage.RU).language)
        assertEquals("de", localeForAppLanguage(AppLanguage.SYSTEM, Locale.GERMAN).language)
        assertEquals("fr", localeForAppLanguage(AppLanguage.SYSTEM, Locale.FRENCH).language)
    }
}
