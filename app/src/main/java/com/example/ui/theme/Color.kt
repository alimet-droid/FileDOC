package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

// ============================================================================
// Theme-Aware Semantic Color Accessors
// Existing screens reference these tokens directly; backing them with
// MaterialTheme.colorScheme ensures all 6 themes (including Daylight Paper
// Light and AMOLED/Ocean/Emerald/Crimson) apply cleanly across every screen.
// ============================================================================

val ObsidianBase: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background

val ObsidianSurface: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface

val ObsidianSurfaceElevated: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceVariant

val ObsidianSurfaceHighest: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHighest

val ObsidianOutline: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outline

val ObsidianOutlineSubtle: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant

val CinemaAmber: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

val CinemaAmberBright: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimaryContainer

val CinemaAmberDeep: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimary

val CinemaAmberContainer: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primaryContainer

val CloudCyan: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary

val CloudCyanDeep: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSecondary

val CloudCyanContainer: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondaryContainer

val ReelCoral: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.tertiary

val ReelCoralContainer: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.tertiaryContainer

val BoneWhite: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onBackground

val MistGray: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

val SlateMuted: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)

// Semantic Status (static accents usable anywhere)
val EmeraldSuccess = Color(0xFF2EC48B)
val CrimsonError = Color(0xFFE55353)
val CrimsonErrorContainer = Color(0xFF3D1419)

// ============================================================================
// Raw Static Palette Tokens for the 6 Curated Themes
// ============================================================================

// 1. Midnight Cinema (Obsidian + Warm Amber)
internal val MidnightBase = Color(0xFF0B0D12)
internal val MidnightSurface = Color(0xFF121620)
internal val MidnightElevated = Color(0xFF191F2E)
internal val MidnightHighest = Color(0xFF232B3E)
internal val MidnightOutline = Color(0xFF2C364D)
internal val MidnightOutlineSubtle = Color(0xFF1E2638)
internal val MidnightPrimary = Color(0xFFF5A623)
internal val MidnightPrimaryBright = Color(0xFFFFC15E)
internal val MidnightOnPrimary = Color(0xFF422800)
internal val MidnightPrimaryContainer = Color(0xFF332106)
internal val MidnightSecondary = Color(0xFF56CCF2)
internal val MidnightOnSecondary = Color(0xFF003547)
internal val MidnightSecondaryContainer = Color(0xFF0E2B3B)
internal val MidnightTertiary = Color(0xFFFF7A59)
internal val MidnightTertiaryContainer = Color(0xFF3B1912)
internal val MidnightOnBg = Color(0xFFF4F6FA)
internal val MidnightOnSurfaceVar = Color(0xFFA7B1C6)

// 2. Deep Ocean Cyan
internal val OceanBase = Color(0xFF06111C)
internal val OceanSurface = Color(0xFF0B1A29)
internal val OceanElevated = Color(0xFF102436)
internal val OceanHighest = Color(0xFF18334A)
internal val OceanOutline = Color(0xFF234563)
internal val OceanOutlineSubtle = Color(0xFF152D42)
internal val OceanPrimary = Color(0xFF38BDF8)
internal val OceanPrimaryBright = Color(0xFF7DD3FC)
internal val OceanOnPrimary = Color(0xFF002D44)
internal val OceanPrimaryContainer = Color(0xFF0A3248)
internal val OceanSecondary = Color(0xFF2DD4BF)
internal val OceanOnSecondary = Color(0xFF003731)
internal val OceanSecondaryContainer = Color(0xFF0D3330)
internal val OceanTertiary = Color(0xFFFBBF24)
internal val OceanTertiaryContainer = Color(0xFF3B2B08)
internal val OceanOnBg = Color(0xFFF0F7FF)
internal val OceanOnSurfaceVar = Color(0xFF9AB4CC)

// 3. Emerald Vault
internal val EmeraldBase = Color(0xFF07130E)
internal val EmeraldSurface = Color(0xFF0D1D16)
internal val EmeraldElevated = Color(0xFF12261E)
internal val EmeraldHighest = Color(0xFF1B362B)
internal val EmeraldOutline = Color(0xFF284D3E)
internal val EmeraldOutlineSubtle = Color(0xFF193228)
internal val EmeraldPrimary = Color(0xFF34D399)
internal val EmeraldPrimaryBright = Color(0xFF6EE7B7)
internal val EmeraldOnPrimary = Color(0xFF003824)
internal val EmeraldPrimaryContainer = Color(0xFF0C3828)
internal val EmeraldSecondary = Color(0xFFFBBF24)
internal val EmeraldOnSecondary = Color(0xFF3D2900)
internal val EmeraldSecondaryContainer = Color(0xFF352607)
internal val EmeraldTertiary = Color(0xFF5EEAD4)
internal val EmeraldTertiaryContainer = Color(0xFF0E3530)
internal val EmeraldOnBg = Color(0xFFEEF7F2)
internal val EmeraldOnSurfaceVar = Color(0xFF9BB8AA)

// 4. Pure AMOLED Black
internal val AmoledBase = Color(0xFF000000)
internal val AmoledSurface = Color(0xFF0B0B0E)
internal val AmoledElevated = Color(0xFF141418)
internal val AmoledHighest = Color(0xFF1F1F26)
internal val AmoledOutline = Color(0xFF2E2E38)
internal val AmoledOutlineSubtle = Color(0xFF1C1C24)
internal val AmoledPrimary = Color(0xFFFFB84D)
internal val AmoledPrimaryBright = Color(0xFFFFD28A)
internal val AmoledOnPrimary = Color(0xFF3A2200)
internal val AmoledPrimaryContainer = Color(0xFF2C1B04)
internal val AmoledSecondary = Color(0xFF60A5FA)
internal val AmoledOnSecondary = Color(0xFF002B59)
internal val AmoledSecondaryContainer = Color(0xFF0B2340)
internal val AmoledTertiary = Color(0xFFF472B6)
internal val AmoledTertiaryContainer = Color(0xFF3A1228)
internal val AmoledOnBg = Color(0xFFFFFFFF)
internal val AmoledOnSurfaceVar = Color(0xFFA3A7B5)

// 5. Crimson Sunset
internal val CrimsonBase = Color(0xFF130B0E)
internal val CrimsonSurface = Color(0xFF1C1015)
internal val CrimsonElevated = Color(0xFF26171E)
internal val CrimsonHighest = Color(0xFF35202A)
internal val CrimsonOutline = Color(0xFF4D2E3C)
internal val CrimsonOutlineSubtle = Color(0xFF311C26)
internal val CrimsonPrimary = Color(0xFFFF6B6B)
internal val CrimsonPrimaryBright = Color(0xFFFF9E9E)
internal val CrimsonOnPrimary = Color(0xFF4A080C)
internal val CrimsonPrimaryContainer = Color(0xFF42151B)
internal val CrimsonSecondary = Color(0xFFF59E0B)
internal val CrimsonOnSecondary = Color(0xFF3D2200)
internal val CrimsonSecondaryContainer = Color(0xFF362205)
internal val CrimsonTertiary = Color(0xFFF472B6)
internal val CrimsonTertiaryContainer = Color(0xFF3D1429)
internal val CrimsonOnBg = Color(0xFFFDF2F4)
internal val CrimsonOnSurfaceVar = Color(0xFFC9A8B2)

// 6. Daylight Paper (High-Contrast Warm Light Theme)
internal val DaylightBase = Color(0xFFF7F5F0)
internal val DaylightSurface = Color(0xFFFFFFFF)
internal val DaylightElevated = Color(0xFFEEEAE1)
internal val DaylightHighest = Color(0xFFE3DDD0)
internal val DaylightOutline = Color(0xFFC5BDAE)
internal val DaylightOutlineSubtle = Color(0xFFDFD9CC)
internal val DaylightPrimary = Color(0xFFC47100)
internal val DaylightPrimaryBright = Color(0xFF4A2800)
internal val DaylightOnPrimary = Color(0xFFFFFFFF)
internal val DaylightPrimaryContainer = Color(0xFFFCE6C0)
internal val DaylightSecondary = Color(0xFF007396)
internal val DaylightOnSecondary = Color(0xFFFFFFFF)
internal val DaylightSecondaryContainer = Color(0xFFD6EEF7)
internal val DaylightTertiary = Color(0xFFC94426)
internal val DaylightOnTertiary = Color(0xFFFFFFFF)
internal val DaylightTertiaryContainer = Color(0xFFFCDFD7)
internal val DaylightOnBg = Color(0xFF161922)
internal val DaylightOnSurfaceVar = Color(0xFF4F5869)
internal val DaylightError = Color(0xFFC62828)
internal val DaylightErrorContainer = Color(0xFFFFDAD6)
