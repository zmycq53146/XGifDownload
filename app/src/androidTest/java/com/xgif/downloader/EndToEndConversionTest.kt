package com.xgif.downloader

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xgif.downloader.core.GifConverter
import com.xgif.downloader.core.GifSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * End-to-end conversion on the device: X's MP4 in, a real animated GIF out.
 *
 * This is the regression test for the bug that made the app appear broken on
 * emulators. X's clips carry a `ctts` box that some platform MP4 parsers refuse,
 * so the app normalises the container ([com.xgif.downloader.core.Mp4Remuxer])
 * before decoding. If that path regresses, this test fails instead of the app
 * silently showing "cannot preview".
 *
 * The asset is the actual clip X served for
 * https://x.com/jzewn/status/2128278046968782940 (346x358, ~6.7s, H.264).
 */
@RunWith(AndroidJUnit4::class)
class EndToEndConversionTest {

    private val appCtx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun xClip(): File {
        val out = File(appCtx.cacheDir, "e2e/x_clip.mp4")
        if (!out.exists() || out.length() < 1024) {
            out.parentFile?.mkdirs()
            appCtx.assets.open("sample_gif_clip.mp4").use { i ->
                FileOutputStream(out).use { o -> i.copyTo(o) }
            }
        }
        return out
    }

    @Test
    fun xClipConvertsToPlayableGif() {
        val source = xClip()
        val target = File(appCtx.cacheDir, "e2e/out.gif")
        target.delete()

        val outcome = GifConverter().convert(
            source = source,
            target = target,
            settings = GifSettings(maxWidth = 320, fps = 10, colors = 128, dither = true, loop = true),
        )

        assertTrue("conversion must write a file", target.exists())
        assertTrue("gif must be non-trivial, got ${target.length()}", target.length() > 5_000)
        assertEquals("reported size must match the file", target.length(), outcome.bytes)
        assertTrue("must produce multiple frames, got ${outcome.frames}", outcome.frames >= 4)
        assertTrue("width capped by settings", outcome.width <= 320)
        assertTrue("aspect ratio preserved", outcome.height in 300..400)

        // The platform must be able to decode what we wrote.
        val decoded = android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(target),
            android.graphics.ImageDecoder.OnHeaderDecodedListener { d, _, _ ->
                d.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE)
            },
        )
        assertNotNull(decoded)
        assertEquals(outcome.width, decoded.width)
        assertEquals(outcome.height, decoded.height)

        // Real footage: many distinct colours, not a flat or garbage frame.
        val seen = HashSet<Int>()
        for (y in 0 until decoded.height step 8) {
            for (x in 0 until decoded.width step 8) {
                seen += decoded.getPixel(x, y)
                if (seen.size > 32) break
            }
        }
        assertTrue("frame must contain real photographic colour, got ${seen.size}", seen.size > 16)
        decoded.recycle()

        // And it must be animated, not a still.
        val drawable = android.graphics.ImageDecoder.decodeDrawable(
            android.graphics.ImageDecoder.createSource(target),
        )
        assertTrue(
            "must decode as AnimatedImageDrawable, got ${drawable?.javaClass?.simpleName}",
            drawable is android.graphics.drawable.AnimatedImageDrawable,
        )
        (drawable as android.graphics.drawable.AnimatedImageDrawable).stop()

        android.util.Log.i(
            "XGifTest",
            "e2e: ${outcome.width}x${outcome.height} ${outcome.frames} frames ${outcome.bytes} bytes",
        )
    }

    @Test
    fun conversionIsCancellable() {
        val source = xClip()
        val target = File(appCtx.cacheDir, "e2e/cancelled.gif")
        target.delete()

        var cancelled = false
        val result = runCatching {
            GifConverter().convert(
                source = source,
                target = target,
                settings = GifSettings(maxWidth = 480, fps = 20, colors = 256, dither = true, loop = true),
                isCancelled = { if (!cancelled && System.currentTimeMillis() > 0) { cancelled = true; true } else false },
            )
        }
        assertTrue("cancellation must abort the conversion", result.isFailure)
        assertTrue(
            "cancellation must surface as Cancelled, got ${result.exceptionOrNull()}",
            result.exceptionOrNull() is GifConverter.Cancelled,
        )
        assertTrue("no partial gif must be left behind", !target.exists())
    }

    @Test
    fun qualityPresetsProduceDifferentSizes() {
        val source = xClip()
        fun encode(width: Int, fps: Int, colors: Int, name: String): Long {
            val f = File(appCtx.cacheDir, "e2e/$name.gif")
            f.delete()
            GifConverter().convert(
                source = source,
                target = f,
                settings = GifSettings(width, fps, colors, true, true),
            )
            return f.length()
        }
        val small = encode(160, 8, 64, "small")
        val large = encode(320, 12, 192, "large")
        assertTrue("higher quality must be larger ($small vs $large)", large > small)
    }
}
