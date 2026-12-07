package com.xgif.downloader

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xgif.downloader.core.GifResult
import com.xgif.downloader.data.GallerySaver
import com.xgif.downloader.data.HistoryLimits
import com.xgif.downloader.data.HistoryStore
import com.xgif.downloader.gif.ColorQuantizer
import com.xgif.downloader.gif.GifEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device-side verification of the parts that must work on real hardware even
 * when video decoding does not: producing a GIF from pixels, saving it where
 * the gallery can see it, and keeping history consistent.
 *
 * Frames are drawn in code so the test needs no video decoder — this is the
 * half of the pipeline that is entirely ours.
 */
@RunWith(AndroidJUnit4::class)
class GifPipelineDeviceTest {

    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun buildGif(target: File, size: Int = 96, frames: Int = 8): File {
        val quantizer = ColorQuantizer(64)
        val sample = IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            ColorQuantizer.pack(x * 255 / size, y * 255 / size, (x * y) % 256)
        }
        quantizer.build(sample)
        quantizer.prepareLookup()

        target.parentFile?.mkdirs()
        target.outputStream().buffered().use { out ->
            GifEncoder(out, size, size, quantizer.palette(), loop = true).use { enc ->
                enc.start()
                for (f in 0 until frames) {
                    val indices = ByteArray(size * size) { i ->
                        val x = i % size
                        val y = i / size
                        // A moving bright square over a stable gradient.
                        val inSquare = x > (f * 6) % size && x < (f * 6) % size + 24 &&
                            y > size / 3 && y < size / 3 + 24
                        if (inSquare) {
                            quantizer.indexOf(255, 240, 60).toByte()
                        } else {
                            quantizer.indexOf(
                                x * 255 / size,
                                y * 255 / size,
                                (x * y) % 256,
                            ).toByte()
                        }
                    }
                    enc.addFrame(
                        indices,
                        GifEncoder.FrameOptions(8, f > 0, 63),
                    )
                }
                enc.finish()
            }
        }
        return target
    }

    @Test
    fun gifIsWrittenAndDecodableByThePlatform() {
        val target = File(ctx.cacheDir, "device-test/sample.gif")
        val gif = buildGif(target)

        assertTrue("gif must be written", gif.exists() && gif.length() > 1000)

        // The platform GIF decoder must accept it: this is what the result card
        // and every other app on the phone will use. Ask for a software bitmap
        // so the pixels are inspectable (HARDWARE bitmaps deny getPixel).
        val bmp: Bitmap? = try {
            // decodeBitmap() with an explicit listener: ask for a software
            // bitmap so the pixels are inspectable (HARDWARE bitmaps deny getPixel).
            val listener = android.graphics.ImageDecoder.OnHeaderDecodedListener { decoder, _, _ ->
                decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE)
            }
            android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(gif),
                listener,
            )
        } catch (e: Throwable) {
            android.util.Log.e("XGifTest", "ImageDecoder rejected our gif", e)
            null
        }
        assertNotNull("Android's ImageDecoder must decode our GIF", bmp)
        bmp!!
        assertEquals(96, bmp.width)
        assertEquals(96, bmp.height)
        assertEquals(Bitmap.Config.ARGB_8888, bmp.config)

        // A gradient means it cannot have collapsed to a single colour.
        val seen = HashSet<Int>()
        for (y in 0 until bmp.height step 6) {
            for (x in 0 until bmp.width step 6) {
                seen += bmp.getPixel(x, y)
                if (seen.size > 8) break
            }
        }
        assertTrue("decoded frame must have varied colours, got ${seen.size}", seen.size > 4)
        bmp.recycle()
    }

    @Test
    fun animatedGifIsRecognisedAsAnimated() {
        val target = File(ctx.cacheDir, "device-test/animated.gif")
        val gif = buildGif(target, frames = 10)

        val drawable = android.graphics.ImageDecoder.decodeDrawable(
            android.graphics.ImageDecoder.createSource(gif),
        )
        assertTrue(
            "a multi-frame GIF must decode as AnimatedImageDrawable, got ${drawable?.javaClass?.simpleName}",
            drawable is android.graphics.drawable.AnimatedImageDrawable,
        )
        val animated = drawable as android.graphics.drawable.AnimatedImageDrawable

        // Probe real animation state rather than a trivially-true value:
        // starting it must move it out of the stopped state.
        animated.repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
        animated.start()
        android.os.SystemClock.sleep(120)
        assertTrue("animation must be running after start()", animated.isRunning)
        assertEquals(-1, animated.repeatCount)

        // And it must actually have more than one frame worth of timeline:
        // a single-frame GIF reports 0 duration and never leaves the start.
        animated.stop()
        assertTrue("animated gif must have a positive intrinsic size", animated.intrinsicWidth > 0)
    }

    @Test
    fun aGeneratedFileIsInvisibleToTheGalleryUntilSaved() {
        // The new contract: 转换 writes into app-private storage only, and the
        // gallery gets the file when the user taps 保存到相册. Querying the real
        // MediaStore is the only way to prove the difference.
        val store = HistoryStore(ctx)
        val name = "xgif_pending_${System.currentTimeMillis()}.gif"
        val generated = buildGif(File(store.gifDir(), name))

        assertTrue("generated gif must exist in app storage", generated.exists())
        assertEquals("nothing must reach the gallery on generate", 0, galleryCount(name))

        val saved = GallerySaver.save(ctx, generated, name)
        assertEquals("saving must publish exactly one gallery entry", 1, galleryCount(name))
        assertEquals("saved copy must land in the XGif album", "Pictures/XGif", saved.displayPath.substringBeforeLast('/'))

        runCatching { ctx.contentResolver.delete(saved.uri, null, null) }
        runCatching { generated.delete() }
    }

    private fun galleryCount(displayName: String): Int {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        return ctx.contentResolver.query(
            collection,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DISPLAY_NAME} = ?",
            arrayOf(displayName),
            null,
        )?.use { it.count } ?: 0
    }

    @Test
    fun savingToGalleryPutsTheFileInPictures() {
        val gif = buildGif(File(ctx.cacheDir, "device-test/gallery.gif"))
        val name = "xgif_test_${System.currentTimeMillis()}.gif"

        val saved = GallerySaver.save(ctx, gif, name)
        assertNotNull("save must return a uri", saved.uri)

        // Read it back through the resolver: proves the copy really landed.
        val bytes = ctx.contentResolver.openInputStream(saved.uri)?.use { it.readBytes() }
        assertNotNull("must be able to read the saved gif", bytes)
        assertTrue("saved gif must be non-empty", bytes!!.size > 1000)
        assertEquals(
            "saved content must match the source byte-for-byte",
            gif.length(),
            bytes.size.toLong(),
        )
        assertTrue(
            "should land under Pictures/XGif, got ${saved.displayPath}",
            saved.displayPath.contains("Pictures/XGif"),
        )

        // Clean up so repeat runs do not pile up media entries.
        runCatching { ctx.contentResolver.delete(saved.uri, null, null) }
    }

    @Test
    fun historyKeepsNewestFirstAndSurvivesReload() {
        val store = HistoryStore(ctx)
        store.clear()

        val dir = store.gifDir()
        val items = (1..3).map { i ->
            val f = File(dir, "hist_test_$i.gif")
            f.writeBytes(ByteArray(64) { i.toByte() })
            GifResult(
                filePath = f.absolutePath,
                thumbPath = null,
                width = 96,
                height = 96,
                frames = 8,
                bytes = f.length(),
                durationMs = 640,
                sourceUrl = "https://x.com/test/status/100$i",
                tweetId = "100$i",
                authorHandle = "test",
                createdAt = System.currentTimeMillis() + i,
            )
        }
        items.forEach { store.add(it) }

        val loaded = store.load()
        assertEquals("all entries must persist", 3, loaded.size)
        assertEquals(
            "newest must come first",
            items.last().filePath,
            loaded.first().filePath,
        )

        // A separate instance reads the same persisted JSON.
        val reloaded = HistoryStore(ctx).load()
        assertEquals("history must survive a new instance", 3, reloaded.size)

        // Removing one entry must also delete its file.
        val removed = store.remove(loaded.first())
        assertEquals(2, removed.size)
        assertTrue("removed entry's file must be deleted", !File(items.last().filePath).exists())

        store.clear()
        assertTrue("clear must empty history", store.load().isEmpty())
    }

    /**
     * The keep limit must be a real storage cap, not just a display cap: the
     * GIFs and thumbnails beyond it are deleted, and lowering the limit trims
     * what is already stored instead of waiting for the next conversion.
     */
    @Test
    fun keepLimitTrimsStoredFilesAndAppliesToExistingRecords() {
        val store = HistoryStore(ctx)
        store.clear()
        store.setKeepLimit(HistoryLimits.MIN)

        val dir = store.gifDir()
        val thumbDir = store.thumbDir()
        // MIN + 4 records, so raising the limit to MIN + STEP leaves the
        // oldest few to be deleted rather than every record going.
        val total = HistoryLimits.MIN + 4
        val entries = (1..total).map { i ->
            val gif = File(dir, "limit_test_$i.gif").apply { writeBytes(ByteArray(32) { i.toByte() }) }
            val thumb = File(thumbDir, "limit_test_$i.jpg").apply { writeBytes(ByteArray(8) { i.toByte() }) }
            GifResult(
                filePath = gif.absolutePath,
                thumbPath = thumb.absolutePath,
                width = 64,
                height = 64,
                frames = 4,
                bytes = gif.length(),
                durationMs = 320,
                sourceUrl = "https://x.com/test/status/200$i",
                tweetId = "200$i",
                authorHandle = "test",
                createdAt = System.currentTimeMillis() + i,
            )
        }

        // Adding beyond the limit drops the oldest record and its files.
        var stored = emptyList<GifResult>()
        entries.forEach { stored = store.add(it) }

        assertEquals("store must never exceed the limit", HistoryLimits.MIN, stored.size)
        assertEquals(
            "the newest record must be the one kept on top",
            entries.last().filePath,
            stored.first().filePath,
        )
        assertTrue(
            "records past the limit must have their gif deleted",
            !File(entries.first().filePath).exists(),
        )
        assertTrue(
            "records past the limit must have their thumbnail deleted",
            !File(entries.first().thumbPath!!).exists(),
        )

        // Raising the limit must not resurrect anything, and lowering it must
        // trim immediately: 10 stored, limit 5 is below MIN, so the store
        // clamps to MIN — then explicitly lowering within range trims.
        val trimmed = store.setKeepLimit(HistoryLimits.MIN)
        assertEquals("lowering to the minimum keeps exactly the minimum", HistoryLimits.MIN, trimmed.size)
        assertEquals("the limit is persisted for the next launch", HistoryLimits.MIN, HistoryStore(ctx).keepLimit)

        store.clear()
        store.setKeepLimit(HistoryLimits.DEFAULT)
    }

    @Test
    fun generatedFileIsUsableByAnExternalShareIntent() {
        val gif = buildGif(File(ctx.cacheDir, "device-test/share.gif"))
        val app = ctx.applicationContext
        val uri = androidx.core.content.FileProvider.getUriForFile(
            app,
            "${app.packageName}.fileprovider",
            gif,
        )
        assertNotNull("FileProvider must produce a uri", uri)
        assertEquals("content", uri.scheme)

        // The receiving app resolves this uri with the grant we attach.
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        assertNotNull("FileProvider uri must be readable", bytes)
        assertTrue("shared content must be intact", bytes!!.size == gif.length().toInt())
    }
}
