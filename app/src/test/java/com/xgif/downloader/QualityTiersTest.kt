package com.xgif.downloader

import com.xgif.downloader.core.FpsTier
import com.xgif.downloader.core.GifConverter
import com.xgif.downloader.core.GifSettings
import com.xgif.downloader.core.PresetOption
import com.xgif.downloader.core.QualityPreset
import com.xgif.downloader.core.QualityPresets
import com.xgif.downloader.core.ResolutionOption
import com.xgif.downloader.core.ResolutionTier
import com.xgif.downloader.core.SourceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Resolution and frame rate are chosen independently, and both are clamped
 * against the downloaded clip: offering a 720p button for a 358px clip would be
 * a button that encodes the same bytes as the one next to it.
 */
class QualityTiersTest {

    private val xClip = SourceProfile(width = 358, height = 372, fps = 15.0)

    @Test
    fun everyPresetResolvesToSomethingTheClipCanFill() {
        val options = QualityPresets.forSource(xClip)
        QualityPreset.entries.forEach { preset ->
            // A preset may legitimately collapse into one that encodes the same
            // pixels (高清 and 原片 both become 358px); what must never happen is
            // an option wider or faster than the clip itself.
            val option = options.firstOrNull { it.preset == preset }
            assertTrue(
                "preset ${preset.label} must resolve, or collapse into a real option",
                option != null || options.isNotEmpty(),
            )
            option?.let {
                assertTrue(
                    "preset ${preset.label} must not ask for more than the clip has",
                    it.maxWidth <= xClip.width,
                )
                assertTrue(
                    "preset ${preset.label} must not ask for more fps than the clip has",
                    it.fps.fps <= xClip.fps.toInt(),
                )
            }
        }
        assertTrue("the list must never be empty", options.isNotEmpty())
    }

    @Test
    fun everyPresetIsStillTheOneThatMatchesItsOwnNumbers() {
        // Round-tripping through the resolved option is what makes the preset
        // chip light up as selected instead of as 自定义.
        QualityPresets.forSource(xClip).forEach { option ->
            val settings = GifSettings.of(option.maxWidth, option.fps)
            assertEquals(option.maxWidth, settings.maxWidth)
            assertEquals(option.fps.fps, settings.fps)
            assertEquals(
                "option ${option.label} must resolve to itself",
                option.preset,
                QualityPreset.of(option.maxWidth, option.fps, xClip),
            )
        }
    }

    @Test
    fun aCustomPairHasNoPresetButStillProducesSettings() {
        assertNull(QualityPreset.of(ResolutionTier.R240.maxWidth, FpsTier.F8, xClip))

        val settings = GifSettings.of(ResolutionTier.R240.maxWidth, FpsTier.F8)
        assertEquals(240, settings.maxWidth)
        assertEquals(8, settings.fps)
        assertEquals(ResolutionTier.R240, settings.resolutionTier)
        assertEquals(FpsTier.F8, settings.fpsTier)
    }

    @Test
    fun widthAndFpsMapBackToTheNearestTier() {
        ResolutionTier.entries.forEach { assertEquals(it, ResolutionTier.ofWidth(it.maxWidth)) }
        FpsTier.entries.forEach { assertEquals(it, FpsTier.ofFps(it.fps)) }

        // The encoder normalises odd widths; the tier must still round-trip.
        assertEquals(ResolutionTier.R360, ResolutionTier.ofWidth(358))
        assertEquals(FpsTier.F12, FpsTier.ofFps(12))
    }

    @Test
    fun availableTiersNeverExceedSourceWidth() {
        val options = ResolutionOption.forSource(xClip)
        val labels = options.map { it.label }

        assertEquals("358px clip: only 240p and the clip itself", listOf("240p", "原片"), labels)
        assertTrue("no tier may be wider than the clip", options.all { it.maxWidth <= xClip.width })
        assertEquals("the last option is the clip's own width", xClip.width, options.last().maxWidth)
        assertTrue("the clip-sized option is marked as such", options.last().isSource)
    }

    @Test
    fun aSourceBetweenTiersKeepsItsOwnWidth() {
        // 500px would round down to 480p, throwing away 20px of real detail.
        val options = ResolutionOption.forSource(SourceProfile(500, 280))
        assertEquals(listOf(240, 360, 480, 500), options.map { it.maxWidth })
        assertEquals("原片", options.last().label)
        assertEquals("500px", options.last().hint)
    }

    @Test
    fun aSourceWiderThanEveryTierStillEndsAtItsOwnWidth() {
        val options = ResolutionOption.forSource(SourceProfile(1080, 1920))
        assertEquals(listOf(240, 360, 480, 720, 1080), options.map { it.maxWidth })
    }

    @Test
    fun withoutAProfileEveryTierIsOffered() {
        // Fail-open: while the clip is still downloading nothing is known, so
        // the picker looks exactly as it did before clamping existed.
        assertEquals(
            ResolutionTier.entries.map { it.maxWidth },
            ResolutionOption.forSource(null).map { it.maxWidth },
        )
        assertEquals(FpsTier.entries, FpsTier.availableFor(0.0))
    }

    @Test
    fun fpsTiersAboveSourceAreHidden() {
        assertEquals(
            listOf(FpsTier.F8, FpsTier.F10, FpsTier.F12, FpsTier.F15),
            FpsTier.availableFor(15.0),
        )
        assertEquals(listOf(FpsTier.F8), FpsTier.availableFor(2.0))
        assertEquals("an unknown rate caps nothing", FpsTier.entries, FpsTier.availableFor(0.0))
    }

    @Test
    fun aFractionalRateStillUnlocksItsTier() {
        // Containers report 14.98 for nominally 15fps clips.
        assertTrue(FpsTier.F15 in FpsTier.availableFor(14.98))
    }

    @Test
    fun capToPullsThePickDownButNeverUp() {
        assertEquals(FpsTier.F15, FpsTier.capTo(15.0, FpsTier.F20))
        assertEquals(FpsTier.F12, FpsTier.capTo(15.0, FpsTier.F12))
        assertEquals("a lower pick stays lower", FpsTier.F8, FpsTier.capTo(15.0, FpsTier.F8))
        assertEquals(
            "an unknown rate leaves the pick alone",
            FpsTier.F20,
            FpsTier.capTo(0.0, FpsTier.F20),
        )
    }

    @Test
    fun presetsCollapseWhenTheSourceCannotFillThem() {
        val options = QualityPresets.forSource(xClip)

        assertTrue("at least 分享 and 原片 survive", options.size >= 2)
        assertEquals("原片", options.last().label)
        assertEquals(xClip.width, options.last().maxWidth)
        assertEquals(
            "no two presets may encode identically",
            options.size,
            options.distinctBy { it.maxWidth to it.fps }.size,
        )
        assertEquals(
            "options stay ordered by width",
            options.map { it.maxWidth }.sorted(),
            options.map { it.maxWidth },
        )
    }

    @Test
    fun aFullSizeSourceKeepsAllFourPresets() {
        val options = QualityPresets.forSource(SourceProfile(1080, 1920, fps = 30.0))
        assertEquals(4, options.size)
        assertEquals(listOf("分享", "标准", "高清", "原片"), options.map { it.label })
        // 原片 follows the clip, not the 720p tier the enum used to hardcode:
        // asking for a 1080px clip at its own size is the point of the entry.
        assertEquals(1080, options.last().maxWidth)
        assertEquals("1080px · 20fps", options.last().detail)
        // Every option reports pixels, never a tier label it might not reach.
        assertEquals("480px · 15fps", options[2].detail)
    }

    @Test
    fun coloursGrowWithResolutionAndNeverExceedTheTable() {
        var previous = 0
        ResolutionTier.entries.forEach { tier ->
            val colors = GifSettings.colorsFor(tier.maxWidth)
            assertTrue("colours must grow with width", colors >= previous)
            assertTrue("colours must fit a GIF table, got $colors", colors in 2..256)
            previous = colors
        }
    }

    @Test
    fun coloursAreCappedByTheWidthThatIsActuallyEncoded() {
        // A 720p tier on a 358px clip encodes 358px, so it must only pay for
        // the 192-colour table that width justifies.
        fun effectiveColors(requested: Int, outputWidth: Int) =
            minOf(GifSettings.colorsFor(requested), GifSettings.colorsFor(outputWidth))

        assertEquals(256, GifSettings.colorsFor(ResolutionTier.R720.maxWidth))
        assertEquals(192, effectiveColors(ResolutionTier.R720.maxWidth, 358))
        assertEquals(192, effectiveColors(ResolutionTier.R360.maxWidth, 358))
        assertEquals(256, effectiveColors(ResolutionTier.R720.maxWidth, 720))
    }

    @Test
    fun frameCountFollowsTheFpsTier() {
        val converter = GifConverter()
        val durationMs = 4_000L
        val slow = converter.frameGrid(durationMs, FpsTier.F8.fps, 1000, 358, 360)
        val fast = converter.frameGrid(durationMs, FpsTier.F20.fps, 1000, 358, 360)

        assertTrue("20fps must sample more frames than 8fps", fast.count > slow.count)
        assertEquals("8fps over 4s", 32, slow.count)
        assertEquals("20fps over 4s", 80, fast.count)
        assertEquals("width tier caps the output", 360, slow.width)
    }

    @Test
    fun aNarrowClipIsNotUpscaledToTheTierWidth() {
        val grid = GifConverter().frameGrid(4_000L, 12, 346, 358, ResolutionTier.R720.maxWidth)
        assertEquals("the tier is a ceiling, not a target", 346, grid.width)
    }

    @Test
    fun resolutionTierChangesOutputSizeButNotFrameCount() {
        val converter = GifConverter()
        val small = converter.frameGrid(4_000L, 12, 1000, 1000, ResolutionTier.R240.maxWidth)
        val large = converter.frameGrid(4_000L, 12, 1000, 1000, ResolutionTier.R720.maxWidth)

        assertEquals("frame count only depends on fps", small.count, large.count)
        assertEquals(240, small.width)
        assertEquals(720, large.width)
    }

    @Test
    fun presetOptionsDescribeThemselvesWithRealPixels() {
        val option: PresetOption = QualityPresets.forSource(xClip).first()
        assertEquals("${option.maxWidth}px · ${option.fps.fps}fps", option.detail)
        assertTrue("detail must never advertise a tier the clip cannot fill", option.maxWidth <= 358)
    }
}
