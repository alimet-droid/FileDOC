package com.example.ui.player

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import androidx.annotation.StringRes
import com.example.R
import kotlin.math.abs

enum class VideoFilterPreset(
    @StringRes val titleRes: Int,
    val badgeLabel: String
) {
    ORIGINAL(R.string.player_filter_preset_original, ""),
    HD_SHARP(R.string.player_filter_preset_hd, "HD"),
    VIVID_HDR(R.string.player_filter_preset_vivid, "VIVID"),
    CINEMA(R.string.player_filter_preset_cinema, "CINE"),
    NIGHT_CARE(R.string.player_filter_preset_night, "NIGHT"),
    HIGH_CONTRAST(R.string.player_filter_preset_contrast, "CNT"),
    MONOCHROME(R.string.player_filter_preset_mono, "B/W")
}

data class VideoFilterConfig(
    val preset: VideoFilterPreset = VideoFilterPreset.ORIGINAL,
    val sharpness: Float = 0f,       // 0.0 .. 1.0 (subtle halo-clamped luma clarity)
    val brightness: Float = 0f,      // -0.18 .. +0.18 (highlight-safe exposure lift)
    val contrast: Float = 1f,        // 0.85 .. 1.25 (filmic S-curve contrast)
    val saturation: Float = 1f,      // 0.0 .. 1.35 (skin-safe natural vibrance above 1.0)
    val warmth: Float = 0f,          // -0.50 .. +0.50 (multiplicative white balance)
    val monochrome: Float = 0f       // 0.0 or 1.0
) {
    val isIdentity: Boolean
        get() = sharpness < 0.01f &&
            abs(brightness) < 0.005f &&
            abs(contrast - 1f) < 0.005f &&
            abs(saturation - 1f) < 0.005f &&
            abs(warmth) < 0.005f &&
            monochrome < 0.01f

    val activeBadge: String?
        get() = when {
            isIdentity -> null
            preset != VideoFilterPreset.ORIGINAL -> preset.badgeLabel
            sharpness >= 0.25f -> "HD"
            else -> "FLT"
        }

    companion object {
        const val MIN_BRIGHTNESS = -0.18f
        const val MAX_BRIGHTNESS = 0.18f
        const val MIN_CONTRAST = 0.85f
        const val MAX_CONTRAST = 1.25f
        const val MIN_SATURATION = 0f
        const val MAX_SATURATION = 1.35f
        const val MIN_WARMTH = -0.50f
        const val MAX_WARMTH = 0.50f

        fun fromPreset(preset: VideoFilterPreset): VideoFilterConfig = when (preset) {
            VideoFilterPreset.ORIGINAL -> VideoFilterConfig(preset = preset)
            VideoFilterPreset.HD_SHARP -> VideoFilterConfig(
                preset = preset,
                sharpness = 0.36f,
                brightness = 0.0f,
                contrast = 1.05f,
                saturation = 1.03f,
                warmth = 0f
            )
            VideoFilterPreset.VIVID_HDR -> VideoFilterConfig(
                preset = preset,
                sharpness = 0.22f,
                brightness = 0.01f,
                contrast = 1.09f,
                saturation = 1.12f,
                warmth = 0.02f
            )
            VideoFilterPreset.CINEMA -> VideoFilterConfig(
                preset = preset,
                sharpness = 0.10f,
                brightness = -0.01f,
                contrast = 1.07f,
                saturation = 0.96f,
                warmth = 0.16f
            )
            VideoFilterPreset.NIGHT_CARE -> VideoFilterConfig(
                preset = preset,
                sharpness = 0.0f,
                brightness = -0.02f,
                contrast = 0.96f,
                saturation = 0.92f,
                warmth = 0.32f
            )
            VideoFilterPreset.HIGH_CONTRAST -> VideoFilterConfig(
                preset = preset,
                sharpness = 0.20f,
                brightness = 0.0f,
                contrast = 1.15f,
                saturation = 1.02f,
                warmth = 0f
            )
            VideoFilterPreset.MONOCHROME -> VideoFilterConfig(
                preset = preset,
                sharpness = 0.18f,
                brightness = 0.0f,
                contrast = 1.08f,
                saturation = 0f,
                monochrome = 1f
            )
        }
    }
}

/**
 * Applies natural, broadcast-calibrated real-time GPU video filters directly to a
 * [android.view.TextureView] without interrupting ExoPlayer playback:
 * - Android 13+ (API 33+): Halo-clamped luma-only clarity, filmic S-curve contrast,
 *   skin-safe vibrance, and multiplicative white-balance warmth (preserving true blacks).
 * - Android 12 (API 31-32): GPU RenderEffect ColorMatrixColorFilter.
 * - Android 7-11 (API 24-30): Hardware-layered ColorMatrixColorFilter Paint.
 */
object VideoFilterEngine {

    private const val AGSL_NATURAL_FILTER_SHADER = """
        uniform shader inputShader;
        uniform float sharpness;
        uniform float brightness;
        uniform float contrast;
        uniform float saturation;
        uniform float warmth;
        uniform float monochrome;

        half4 main(float2 coord) {
            half4 center = inputShader.eval(coord);
            half3 rgb = clamp(center.rgb, 0.0, 1.0);
            const half3 REC709 = half3(0.2126, 0.7152, 0.0722);

            // 1. Subtle luma-only halo-clamped clarity (avoids ringing & color fringes)
            if (sharpness > 0.01) {
                half3 n = inputShader.eval(coord + float2(0.0, -1.0)).rgb;
                half3 s = inputShader.eval(coord + float2(0.0,  1.0)).rgb;
                half3 e = inputShader.eval(coord + float2( 1.0, 0.0)).rgb;
                half3 w = inputShader.eval(coord + float2(-1.0, 0.0)).rgb;
                half3 blur = (n + s + e + w) * 0.25;
                float centerLuma = dot(rgb, REC709);
                float blurLuma = dot(blur, REC709);
                float detail = clamp(centerLuma - blurLuma, -0.055, 0.055);
                rgb = clamp(rgb + half3(detail * (sharpness * 0.55)), 0.0, 1.0);
            }

            // 2. Highlight-safe gentle exposure shift (preserves detail near white)
            if (abs(brightness) > 0.003) {
                half3 weight = half3(0.45) + half3(0.55) * (half3(1.0) - rgb);
                rgb = clamp(rgb + brightness * weight, 0.0, 1.0);
            }

            // 3. Filmic S-curve contrast (preserves true 0.0 blacks and 1.0 highlights)
            float cDelta = contrast - 1.0;
            if (cDelta > 0.003) {
                half3 sCurve = rgb * rgb * (half3(3.0) - half3(2.0) * rgb);
                rgb = mix(rgb, sCurve, clamp(cDelta * 1.25, 0.0, 0.42));
            } else if (cDelta < -0.003) {
                rgb = mix(rgb, half3(0.5), clamp(-cDelta * 0.65, 0.0, 0.25));
            }

            // 4. Skin-safe natural vibrance (dampens boost on already vivid hues)
            float luma = dot(rgb, REC709);
            float satTarget = saturation * (1.0 - monochrome);
            if (satTarget > 1.0) {
                float maxC = max(rgb.r, max(rgb.g, rgb.b));
                float minC = min(rgb.r, min(rgb.g, rgb.b));
                float curSat = maxC - minC;
                float effectiveSat = 1.0 + (satTarget - 1.0) * (1.0 - 0.55 * curSat);
                rgb = mix(half3(luma), rgb, effectiveSat);
            } else if (abs(satTarget - 1.0) > 0.003) {
                rgb = mix(half3(luma), rgb, satTarget);
            }

            // 5. Multiplicative white-balance warmth (keeps black true black)
            if (abs(warmth) > 0.003) {
                half3 wb = half3(
                    1.0 + warmth * 0.065,
                    1.0 + warmth * 0.012,
                    1.0 - warmth * 0.085
                );
                rgb *= wb;
            }

            return half4(clamp(rgb, 0.0, 1.0), center.a);
        }
    """

    fun applyToView(view: View, config: VideoFilterConfig) {
        if (config.isIdentity) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                view.setRenderEffect(null)
            }
            view.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val appliedShader = try {
                val shader = RuntimeShader(AGSL_NATURAL_FILTER_SHADER).apply {
                    setFloatUniform("sharpness", config.sharpness.coerceIn(0f, 1f))
                    setFloatUniform("brightness", config.brightness.coerceIn(VideoFilterConfig.MIN_BRIGHTNESS, VideoFilterConfig.MAX_BRIGHTNESS))
                    setFloatUniform("contrast", config.contrast.coerceIn(VideoFilterConfig.MIN_CONTRAST, VideoFilterConfig.MAX_CONTRAST))
                    setFloatUniform("saturation", config.saturation.coerceIn(VideoFilterConfig.MIN_SATURATION, VideoFilterConfig.MAX_SATURATION))
                    setFloatUniform("warmth", config.warmth.coerceIn(VideoFilterConfig.MIN_WARMTH, VideoFilterConfig.MAX_WARMTH))
                    setFloatUniform("monochrome", config.monochrome.coerceIn(0f, 1f))
                }
                view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "inputShader"))
                true
            } catch (_: Throwable) {
                false
            }
            if (appliedShader) return
        }

        val colorFilter = ColorMatrixColorFilter(buildColorMatrix(config))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(RenderEffect.createColorFilterEffect(colorFilter))
        } else {
            val paint = Paint().apply { this.colorFilter = colorFilter }
            view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        }
    }

    private fun buildColorMatrix(config: VideoFilterConfig): ColorMatrix {
        val result = ColorMatrix()

        // 1. Natural Saturation / Monochrome
        val rawSat = if (config.monochrome > 0.5f) 0f else config.saturation.coerceIn(
            VideoFilterConfig.MIN_SATURATION,
            VideoFilterConfig.MAX_SATURATION
        )
        // Gently soften positive saturation on fallback ColorMatrix devices
        val sat = if (rawSat > 1f) 1f + (rawSat - 1f) * 0.75f else rawSat
        if (abs(sat - 1f) > 0.005f) {
            val satMatrix = ColorMatrix().apply { setSaturation(sat) }
            result.postConcat(satMatrix)
        }

        // 2. Subtle Contrast + Brightness + Multiplicative Warmth (preserving true blacks)
        val effectiveContrast = (config.contrast + config.sharpness * 0.04f).coerceIn(
            VideoFilterConfig.MIN_CONTRAST,
            1.28f
        )
        val clampedBrightness = config.brightness.coerceIn(
            VideoFilterConfig.MIN_BRIGHTNESS,
            VideoFilterConfig.MAX_BRIGHTNESS
        )
        val translate = (-0.5f * effectiveContrast + 0.5f + clampedBrightness * 0.75f) * 255f
        val clampedWarmth = config.warmth.coerceIn(
            VideoFilterConfig.MIN_WARMTH,
            VideoFilterConfig.MAX_WARMTH
        )
        val rBoost = 1f + (clampedWarmth * 0.055f)
        val gBoost = 1f + (clampedWarmth * 0.010f)
        val bBoost = (1f - (clampedWarmth * 0.075f)).coerceAtLeast(0.80f)
        val contrastWarmthMatrix = ColorMatrix(
            floatArrayOf(
                effectiveContrast * rBoost, 0f, 0f, 0f, translate,
                0f, effectiveContrast * gBoost, 0f, 0f, translate,
                0f, 0f, effectiveContrast * bBoost, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        result.postConcat(contrastWarmthMatrix)
        return result
    }
}
