package com.example.ui

import com.example.ui.player.VideoFilterConfig
import com.example.ui.player.VideoFilterPreset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VideoFilterEngineTest {

    @Test
    fun originalPresetIsIdentityWithNoBadge() {
        val cfg = VideoFilterConfig.fromPreset(VideoFilterPreset.ORIGINAL)
        assertTrue(cfg.isIdentity)
        assertNull(cfg.activeBadge)
    }

    @Test
    fun allPresetsStayWithinSubtleNaturalRanges() {
        VideoFilterPreset.entries.filter { it != VideoFilterPreset.ORIGINAL }.forEach { preset ->
            val cfg = VideoFilterConfig.fromPreset(preset)
            assertFalse("Preset $preset should not be identity", cfg.isIdentity)
            assertTrue("Sharpness too aggressive for $preset: ${cfg.sharpness}", cfg.sharpness in 0f..0.40f)
            assertTrue("Brightness shift too extreme for $preset: ${cfg.brightness}", abs(cfg.brightness) <= 0.05f)
            assertTrue("Contrast too harsh for $preset: ${cfg.contrast}", cfg.contrast in 0.90f..1.18f)
            assertTrue("Saturation too oversaturated for $preset: ${cfg.saturation}", cfg.saturation in 0f..1.15f)
            assertTrue("Warmth too heavy for $preset: ${cfg.warmth}", abs(cfg.warmth) <= 0.35f)
        }
    }
}
