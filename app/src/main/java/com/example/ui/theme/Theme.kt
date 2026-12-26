package com.example.ui.theme

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.model.AppLanguage
import com.example.data.model.AppThemePreset
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.i18n.localeForAppLanguage
import com.example.ui.i18n.stringsForLanguage
import java.util.Locale

private val MidnightAmberColorScheme = darkColorScheme(
    primary = MidnightPrimary,
    onPrimary = MidnightOnPrimary,
    primaryContainer = MidnightPrimaryContainer,
    onPrimaryContainer = MidnightPrimaryBright,
    secondary = MidnightSecondary,
    onSecondary = MidnightOnSecondary,
    secondaryContainer = MidnightSecondaryContainer,
    onSecondaryContainer = MidnightSecondary,
    tertiary = MidnightTertiary,
    onTertiary = MidnightBase,
    tertiaryContainer = MidnightTertiaryContainer,
    onTertiaryContainer = MidnightTertiary,
    background = MidnightBase,
    onBackground = MidnightOnBg,
    surface = MidnightSurface,
    onSurface = MidnightOnBg,
    surfaceVariant = MidnightElevated,
    onSurfaceVariant = MidnightOnSurfaceVar,
    surfaceContainerLowest = MidnightBase,
    surfaceContainerLow = MidnightSurface,
    surfaceContainer = MidnightElevated,
    surfaceContainerHigh = MidnightHighest,
    surfaceContainerHighest = MidnightHighest,
    outline = MidnightOutline,
    outlineVariant = MidnightOutlineSubtle,
    error = CrimsonError,
    onError = MidnightBase,
    errorContainer = CrimsonErrorContainer,
    onErrorContainer = CrimsonError
)

private val OceanCyanColorScheme = darkColorScheme(
    primary = OceanPrimary,
    onPrimary = OceanOnPrimary,
    primaryContainer = OceanPrimaryContainer,
    onPrimaryContainer = OceanPrimaryBright,
    secondary = OceanSecondary,
    onSecondary = OceanOnSecondary,
    secondaryContainer = OceanSecondaryContainer,
    onSecondaryContainer = OceanSecondary,
    tertiary = OceanTertiary,
    onTertiary = OceanBase,
    tertiaryContainer = OceanTertiaryContainer,
    onTertiaryContainer = OceanTertiary,
    background = OceanBase,
    onBackground = OceanOnBg,
    surface = OceanSurface,
    onSurface = OceanOnBg,
    surfaceVariant = OceanElevated,
    onSurfaceVariant = OceanOnSurfaceVar,
    surfaceContainerLowest = OceanBase,
    surfaceContainerLow = OceanSurface,
    surfaceContainer = OceanElevated,
    surfaceContainerHigh = OceanHighest,
    surfaceContainerHighest = OceanHighest,
    outline = OceanOutline,
    outlineVariant = OceanOutlineSubtle,
    error = CrimsonError,
    onError = OceanBase,
    errorContainer = CrimsonErrorContainer,
    onErrorContainer = CrimsonError
)

private val EmeraldVaultColorScheme = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = EmeraldOnPrimary,
    primaryContainer = EmeraldPrimaryContainer,
    onPrimaryContainer = EmeraldPrimaryBright,
    secondary = EmeraldSecondary,
    onSecondary = EmeraldOnSecondary,
    secondaryContainer = EmeraldSecondaryContainer,
    onSecondaryContainer = EmeraldSecondary,
    tertiary = EmeraldTertiary,
    onTertiary = EmeraldBase,
    tertiaryContainer = EmeraldTertiaryContainer,
    onTertiaryContainer = EmeraldTertiary,
    background = EmeraldBase,
    onBackground = EmeraldOnBg,
    surface = EmeraldSurface,
    onSurface = EmeraldOnBg,
    surfaceVariant = EmeraldElevated,
    onSurfaceVariant = EmeraldOnSurfaceVar,
    surfaceContainerLowest = EmeraldBase,
    surfaceContainerLow = EmeraldSurface,
    surfaceContainer = EmeraldElevated,
    surfaceContainerHigh = EmeraldHighest,
    surfaceContainerHighest = EmeraldHighest,
    outline = EmeraldOutline,
    outlineVariant = EmeraldOutlineSubtle,
    error = CrimsonError,
    onError = EmeraldBase,
    errorContainer = CrimsonErrorContainer,
    onErrorContainer = CrimsonError
)

private val PureAmoledColorScheme = darkColorScheme(
    primary = AmoledPrimary,
    onPrimary = AmoledOnPrimary,
    primaryContainer = AmoledPrimaryContainer,
    onPrimaryContainer = AmoledPrimaryBright,
    secondary = AmoledSecondary,
    onSecondary = AmoledOnSecondary,
    secondaryContainer = AmoledSecondaryContainer,
    onSecondaryContainer = AmoledSecondary,
    tertiary = AmoledTertiary,
    onTertiary = AmoledBase,
    tertiaryContainer = AmoledTertiaryContainer,
    onTertiaryContainer = AmoledTertiary,
    background = AmoledBase,
    onBackground = AmoledOnBg,
    surface = AmoledSurface,
    onSurface = AmoledOnBg,
    surfaceVariant = AmoledElevated,
    onSurfaceVariant = AmoledOnSurfaceVar,
    surfaceContainerLowest = AmoledBase,
    surfaceContainerLow = AmoledSurface,
    surfaceContainer = AmoledElevated,
    surfaceContainerHigh = AmoledHighest,
    surfaceContainerHighest = AmoledHighest,
    outline = AmoledOutline,
    outlineVariant = AmoledOutlineSubtle,
    error = CrimsonError,
    onError = AmoledBase,
    errorContainer = CrimsonErrorContainer,
    onErrorContainer = CrimsonError
)

private val CrimsonSunsetColorScheme = darkColorScheme(
    primary = CrimsonPrimary,
    onPrimary = CrimsonOnPrimary,
    primaryContainer = CrimsonPrimaryContainer,
    onPrimaryContainer = CrimsonPrimaryBright,
    secondary = CrimsonSecondary,
    onSecondary = CrimsonOnSecondary,
    secondaryContainer = CrimsonSecondaryContainer,
    onSecondaryContainer = CrimsonSecondary,
    tertiary = CrimsonTertiary,
    onTertiary = CrimsonBase,
    tertiaryContainer = CrimsonTertiaryContainer,
    onTertiaryContainer = CrimsonTertiary,
    background = CrimsonBase,
    onBackground = CrimsonOnBg,
    surface = CrimsonSurface,
    onSurface = CrimsonOnBg,
    surfaceVariant = CrimsonElevated,
    onSurfaceVariant = CrimsonOnSurfaceVar,
    surfaceContainerLowest = CrimsonBase,
    surfaceContainerLow = CrimsonSurface,
    surfaceContainer = CrimsonElevated,
    surfaceContainerHigh = CrimsonHighest,
    surfaceContainerHighest = CrimsonHighest,
    outline = CrimsonOutline,
    outlineVariant = CrimsonOutlineSubtle,
    error = CrimsonError,
    onError = CrimsonBase,
    errorContainer = CrimsonErrorContainer,
    onErrorContainer = CrimsonError
)

private val DaylightPaperColorScheme = lightColorScheme(
    primary = DaylightPrimary,
    onPrimary = DaylightOnPrimary,
    primaryContainer = DaylightPrimaryContainer,
    onPrimaryContainer = DaylightPrimaryBright,
    secondary = DaylightSecondary,
    onSecondary = DaylightOnSecondary,
    secondaryContainer = DaylightSecondaryContainer,
    onSecondaryContainer = DaylightSecondary,
    tertiary = DaylightTertiary,
    onTertiary = DaylightOnTertiary,
    tertiaryContainer = DaylightTertiaryContainer,
    onTertiaryContainer = DaylightTertiary,
    background = DaylightBase,
    onBackground = DaylightOnBg,
    surface = DaylightSurface,
    onSurface = DaylightOnBg,
    surfaceVariant = DaylightElevated,
    onSurfaceVariant = DaylightOnSurfaceVar,
    surfaceContainerLowest = DaylightSurface,
    surfaceContainerLow = DaylightBase,
    surfaceContainer = DaylightElevated,
    surfaceContainerHigh = DaylightHighest,
    surfaceContainerHighest = DaylightHighest,
    outline = DaylightOutline,
    outlineVariant = DaylightOutlineSubtle,
    error = DaylightError,
    onError = DaylightSurface,
    errorContainer = DaylightErrorContainer,
    onErrorContainer = DaylightError
)

fun colorSchemeForPreset(preset: AppThemePreset): ColorScheme = when (preset) {
    AppThemePreset.MIDNIGHT_AMBER -> MidnightAmberColorScheme
    AppThemePreset.OCEAN_CYAN -> OceanCyanColorScheme
    AppThemePreset.EMERALD_VAULT -> EmeraldVaultColorScheme
    AppThemePreset.PURE_AMOLED -> PureAmoledColorScheme
    AppThemePreset.CRIMSON_SUNSET -> CrimsonSunsetColorScheme
    AppThemePreset.DAYLIGHT_PAPER -> DaylightPaperColorScheme
}

private val DriveCineShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val DriveCinePhoneShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(9.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(22.dp)
)

@Immutable
data class DriveCineDimens(
    val isCompactPhone: Boolean,
    val screenHorizontalPadding: Dp,
    val cardPadding: Dp,
    val cardCorner: Dp,
    val itemSpacing: Dp,
    val gridSpacing: Dp,
    val iconBadgeSize: Dp,
    val iconSmall: Dp,
    val iconMedium: Dp,
    val iconLarge: Dp,
    val brandLogoSize: Dp,
    val navIconSize: Dp,
    val storageBarHeight: Dp
)

val TabletDriveCineDimens = DriveCineDimens(
    isCompactPhone = false,
    screenHorizontalPadding = 16.dp,
    cardPadding = 14.dp,
    cardCorner = 16.dp,
    itemSpacing = 12.dp,
    gridSpacing = 10.dp,
    iconBadgeSize = 42.dp,
    iconSmall = 18.dp,
    iconMedium = 22.dp,
    iconLarge = 32.dp,
    brandLogoSize = 32.dp,
    navIconSize = 24.dp,
    storageBarHeight = 6.dp
)

val PhoneDriveCineDimens = DriveCineDimens(
    isCompactPhone = true,
    screenHorizontalPadding = 10.dp,
    cardPadding = 10.dp,
    cardCorner = 12.dp,
    itemSpacing = 7.dp,
    gridSpacing = 6.dp,
    iconBadgeSize = 34.dp,
    iconSmall = 15.dp,
    iconMedium = 18.dp,
    iconLarge = 25.dp,
    brandLogoSize = 25.dp,
    navIconSize = 20.dp,
    storageBarHeight = 5.dp
)

val LocalIsCompactPhone = staticCompositionLocalOf { false }
val LocalDriveCineDimens = staticCompositionLocalOf { TabletDriveCineDimens }
val LocalAppThemePreset = staticCompositionLocalOf { AppThemePreset.MIDNIGHT_AMBER }
val LocalAppFontScale = staticCompositionLocalOf { 1.0f }

/**
 * Preserves the host [android.app.Activity] baseContext chain (needed for BiometricPrompt,
 * WindowInsetsControllerCompat, and ActivityResult launchers) while serving localized [Resources]
 * for any `context.getString(...)` call inside Compose.
 */
private class LocalizedActivityContextWrapper(
    base: Context,
    private val localizedResources: Resources
) : ContextWrapper(base) {
    override fun getResources(): Resources = localizedResources
}

@Composable
fun DriveCineTheme(
    themePreset: AppThemePreset = AppThemePreset.MIDNIGHT_AMBER,
    fontScale: Float = 1.0f,
    compactMode: Boolean = false,
    language: AppLanguage = AppLanguage.TR,
    content: @Composable () -> Unit
) {
    val baseContext = LocalContext.current
    val baseConfiguration = LocalConfiguration.current
    val systemLocale = remember {
        runCatching {
            val locales = Resources.getSystem().configuration.locales
            if (!locales.isEmpty) locales.get(0) else Locale.getDefault()
        }.getOrDefault(Locale.getDefault())
    }
    val targetLocale = remember(language, systemLocale) {
        localeForAppLanguage(language, systemLocale)
    }
    val localizedConfiguration = remember(baseConfiguration, targetLocale) {
        Configuration(baseConfiguration).apply {
            setLocale(targetLocale)
            setLayoutDirection(targetLocale)
        }
    }
    val localizedResources = remember(baseContext, localizedConfiguration) {
        baseContext.createConfigurationContext(localizedConfiguration).resources
    }
    val localizedContext = remember(baseContext, localizedResources) {
        LocalizedActivityContextWrapper(baseContext, localizedResources)
    }
    val colorScheme = remember(themePreset) { colorSchemeForPreset(themePreset) }
    val strings = remember(language, systemLocale) { stringsForLanguage(language, systemLocale) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompactPhone = maxWidth < 600.dp
        val baseTypography = if (isCompactPhone) DriveCinePhoneTypography else DriveCineTypography
        val typography = remember(baseTypography, fontScale) {
            baseTypography.scaledBy(fontScale)
        }
        val shapes = if (isCompactPhone) DriveCinePhoneShapes else DriveCineShapes
        val baseDimens = if (isCompactPhone) PhoneDriveCineDimens else TabletDriveCineDimens
        val dimens = remember(baseDimens, compactMode) {
            if (!compactMode) {
                baseDimens
            } else {
                baseDimens.copy(
                    screenHorizontalPadding = (baseDimens.screenHorizontalPadding - 2.dp).coerceAtLeast(6.dp),
                    cardPadding = (baseDimens.cardPadding - 3.dp).coerceAtLeast(6.dp),
                    itemSpacing = (baseDimens.itemSpacing - 2.dp).coerceAtLeast(4.dp),
                    gridSpacing = (baseDimens.gridSpacing - 2.dp).coerceAtLeast(4.dp)
                )
            }
        }

        CompositionLocalProvider(
            LocalConfiguration provides localizedConfiguration,
            LocalResources provides localizedResources,
            LocalContext provides localizedContext,
            LocalIsCompactPhone provides isCompactPhone,
            LocalDriveCineDimens provides dimens,
            LocalAppThemePreset provides themePreset,
            LocalAppFontScale provides fontScale,
            LocalAppStrings provides strings
        ) {
            MaterialTheme(
                colorScheme = colorScheme,
                typography = typography,
                shapes = shapes,
                content = content
            )
        }
    }
}
