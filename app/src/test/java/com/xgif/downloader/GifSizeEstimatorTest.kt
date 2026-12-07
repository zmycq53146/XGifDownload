package com.xgif.downloader

import com.xgif.downloader.core.GifConverter
import com.xgif.downloader.core.GifSizeEstimator
import com.xgif.downloader.core.SourceProfile
import com.xgif.downloader.ui.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The size shown next to a tier has to describe the file that tier will
 * actually write: same pixels, same frame count, and a bigger tier is a
 * bigger file.
 */
class GifSizeEstimatorTest {

    @Test
    fun previewUsesTheEncoderGrid() {
        val durationMs = 4_000L
        val preview = GifSizeEstimator.estimate(346, 358, durationMs, 720, 12)
        val grid = GifConverter.frameGrid(durationMs, 12, 346, 358, 720)
        assertEquals(grid.width, preview!!.width)
        assertEquals(grid.height, preview.height)
        assertEquals(grid.count, preview.frames)
        assertEquals("a tier wider than the clip does not upscale", 346, preview.width)
    }

    @Test
    fun aHigherTierEstimatesALargerFile() {
        val small = GifSizeEstimator.estimate(1080, 1920, 4_000, 240, 8)!!
        val large = GifSizeEstimator.estimate(1080, 1920, 4_000, 720, 20)!!
        assertEquals(240, small.width)
        assertEquals(720, large.width)
        assertTrue("more frames at a higher fps", large.frames > small.frames)
        assertTrue(
            "720p/20fps must dwarf 240p/8fps (${small.bytes} vs ${large.bytes})",
            large.bytes > small.bytes * 5,
        )
    }

    @Test
    fun missingInputsHaveNoPreview() {
        assertNull(GifSizeEstimator.estimate(0, 100, 1000, 240, 12))
        assertNull(GifSizeEstimator.estimate(100, 100, 0, 240, 12))
        assertNull(GifSizeEstimator.estimate(100, 100, 1000, 240, 0))
    }

    @Test
    fun labelRoundsTheWayFinishedResultsDo() {
        val preview = GifSizeEstimator.estimate(358, 372, 5_000, 240, 10)!!
        assertTrue(preview.label.startsWith("约 "))
        assertTrue(preview.bytes > 10_000)
    }

    @Test
    fun theSettingsScreenPreviewsEveryPresetFromTheClip() {
        val state = UiState(
            source = SourceProfile(width = 720, height = 1280, fps = 30.0, durationMs = 3_000),
        )
        val current = state.gifSizePreview()
        assertEquals(360, current!!.width)
        state.presetOptions.forEach { option ->
            val preview = state.gifSizePreview(option.maxWidth, option.fps.fps)
            assertEquals(option.maxWidth, preview!!.width)
            assertTrue(preview.bytes > 0)
        }
        val share = state.gifSizePreview(240, 10)!!
        val hd = state.gifSizePreview(480, 15)!!
        assertTrue(hd.bytes > share.bytes)
    }
}
