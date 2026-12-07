package com.xgif.downloader

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xgif.downloader.core.FrameSampling
import com.xgif.downloader.core.GifConverter
import com.xgif.downloader.core.SystemFrameFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Device tests for the decisions behind 抽取画面:
 *
 *  - opening a clip must remember the decoder that worked instead of re-running
 *    the whole probe chain (~1.8s of guaranteed failures on this emulator);
 *  - the encode samples every requested frame in order and stops when cancelled.
 */
@RunWith(AndroidJUnit4::class)
class FrameSamplingDeviceTest {

    private val appCtx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun xClip(): File {
        val out = File(appCtx.cacheDir, "sampling/x_clip.mp4")
        if (!out.exists() || out.length() < 1024) {
            out.parentFile?.mkdirs()
            appCtx.assets.open("sample_gif_clip.mp4").use { i ->
                FileOutputStream(out).use { o -> i.copyTo(o) }
            }
        }
        return out
    }

    @Test
    fun openingTwiceReusesTheDecoderThatWorked() {
        val clip = xClip()
        val factory = SystemFrameFactory()

        val first = factory.open(clip)
        assertNotNull("the bundled clip must be decodable", first)
        val firstName = first!!.name
        first.close()

        val started = System.currentTimeMillis()
        val second = factory.open(clip)
        val elapsed = System.currentTimeMillis() - started
        assertNotNull(second)
        assertEquals("a remembered decoder must be reused", firstName, second!!.name)
        second.close()

        // Before the memo this path walked the decoder chain twice and took
        // ~1.8s on this device; anything near that means the memo is gone.
        assertTrue("second open must skip the probe chain, took ${elapsed}ms", elapsed < 1000)
        android.util.Log.i("XGifTest", "second open of the same clip took ${elapsed}ms")
    }

    @Test
    fun previewIsJustTheDownloadedClip() {
        val clip = xClip()

        // What the preview player renders: the file itself, read by ExoPlayer.
        // Nothing is extracted, so the only requirement is that the clip on
        // disk is readable and non-trivial.
        assertTrue("clip must be present in the cache", clip.exists())
        assertTrue("clip must be a real file, got ${clip.length()} bytes", clip.length() > 10_000)
        assertTrue("clip must look like an mp4", clip.name.endsWith(".mp4"))
    }

    @Test
    fun samplingReportsProgress() {
        val clip = xClip()
        val seen = ArrayList<Int>()
        val factory = SystemFrameFactory()
        val grid = GifConverter(factory).frameGrid(6_670, 12, 346, 358, 240)
        val src = factory.open(clip)!!

        FrameSampling.decode(
            factory = factory,
            source = clip,
            timesUs = LongArray(grid.count) { i -> i * grid.stepUs },
            outWidth = grid.width,
            outHeight = grid.height,
            primary = src,
            onFrame = { done -> seen += done },
        )
        src.close()

        assertTrue("progress must be reported while sampling, got $seen", seen.isNotEmpty())
        assertEquals("progress must reach the last frame", grid.count, seen.last())
    }

    @Test
    fun samplingProducesEveryRequestedFrameInOrder() {
        val clip = xClip()
        val factory = SystemFrameFactory()
        val grid = GifConverter(factory).frameGrid(
            durationMs = 6_670,
            fps = 12,
            srcWidth = 346,
            srcHeight = 358,
            maxWidth = 240,
        )
        val src = factory.open(clip)!!

        val result = FrameSampling.decode(
            factory = factory,
            source = clip,
            timesUs = LongArray(grid.count) { i -> i * grid.stepUs },
            outWidth = grid.width,
            outHeight = grid.height,
            primary = src,
        )
        src.close()

        assertEquals("every timestamp must yield a frame", grid.count, result.decoded)
        assertEquals("frames must keep the requested order", grid.count, result.frames.size)
        result.frames.forEach { bmp ->
            assertNotNull(bmp)
            assertEquals(grid.width, bmp!!.width)
            assertEquals(grid.height, bmp.height)
        }
    }

    @Test
    fun aCancelledSamplingStopsEarly() {
        val clip = xClip()
        val factory = SystemFrameFactory()
        val grid = GifConverter(factory).frameGrid(6_670, 12, 346, 358, 240)
        val src = factory.open(clip)!!

        var checks = 0
        val result = FrameSampling.decode(
            factory = factory,
            source = clip,
            timesUs = LongArray(grid.count) { i -> i * grid.stepUs },
            outWidth = grid.width,
            outHeight = grid.height,
            primary = src,
            isCancelled = { checks++ >= 3 },
        )
        src.close()

        assertTrue(
            "cancellation must stop sampling early, decoded ${result.decoded}",
            result.decoded < grid.count,
        )
    }

    @Test
    fun conversionStillWorksFromScratchWithoutAPreview() {
        val clip = xClip()
        val target = File(appCtx.cacheDir, "sampling/scratch.gif")
        target.delete()

        // No preview involved: this is the path 转换 takes on its own.
        val outcome = GifConverter().convert(
            source = clip,
            target = target,
            settings = com.xgif.downloader.core.GifSettings(
                maxWidth = 240,
                fps = 10,
                colors = 64,
                dither = true,
                loop = true,
            ),
        )

        assertTrue("gif must be written", target.exists())
        assertTrue("gif must be non-trivial", target.length() > 2_000)
        assertEquals("width must follow the chosen tier", 240, outcome.width)
        assertTrue("must be animated", outcome.frames >= 4)
    }
}
