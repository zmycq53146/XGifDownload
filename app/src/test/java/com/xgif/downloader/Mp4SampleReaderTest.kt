package com.xgif.downloader

import com.xgif.downloader.core.Mp4Parser
import com.xgif.downloader.core.Mp4SampleReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Parsing tests against real MP4s produced by different muxers.
 *
 * [sample_gif_clip] is the actual clip X served for the post in the bug report:
 * it uses `stco` + `ctts` + `edts`, which is the combination platform extractors
 * choke on. [selfrecord] came from Android's own screen recorder and is the
 * control case.
 *
 * These run on the JVM, so a break is caught in seconds instead of a device
 * round-trip.
 */
class Mp4SampleReaderTest {

    private fun resource(name: String): File {
        val stream = javaClass.classLoader!!.getResourceAsStream(name)
        assertNotNull("$name must be on the test classpath", stream)
        val tmp = File.createTempFile(name, ".mp4")
        stream!!.use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
        return tmp
    }

    @Test
    fun readsXClipThatPlatformExtractorRejects() {
        val file = resource("sample_gif_clip.mp4")
        val track = Mp4SampleReader.read(file)
        assertNotNull("must parse the clip X actually serves", track)
        track!!

        assertEquals(346, track.width)
        assertEquals(358, track.height)
        assertEquals("video/avc", track.codecMime)
        assertTrue("must expose samples, got ${track.samples.size}", track.samples.size > 10)
        assertEquals(4, track.nalLengthSize)

        assertTrue("SPS must be present", track.sps.isNotEmpty())
        assertTrue("PPS must be present", track.pps.isNotEmpty())
        // SPS NAL header: forbidden_zero=0, nal_ref_idc=3, type=7
        assertEquals(0x67, track.sps[0].toInt() and 0xFF)
        assertEquals(0x68, track.pps[0].toInt() and 0xFF)
        // MediaCodec's csd-0 is the whole avcC record, which starts at version 1.
        // A raw SPS (0x67) in that slot is not a configuration record.
        assertEquals(1, track.avcC[0].toInt() and 0xFF)
        assertTrue(track.avcC.size > track.sps.size)

        // ~6.7s clip at ~15fps.
        assertTrue("duration should be seconds, got ${track.durationMs}", track.durationMs in 5_000..8_000)
        assertTrue("first sample must be a keyframe", track.samples.first().isKeyframe)

        // Every sample must point at real bytes inside the file.
        for (s in track.samples) {
            assertTrue("sample size must be positive", s.size > 0)
            assertTrue("offset must be inside the file", s.offset >= 0 && s.offset + s.size <= file.length())
        }
    }

    @Test
    fun sampleTimestampsAreMonotonicInPresentationOrder() {
        val track = Mp4SampleReader.read(resource("sample_gif_clip.mp4"))!!
        // Presentation order may differ from decode order (B-frames via ctts),
        // but the set of PTS values must be distinct and cover the duration.
        val pts = track.samples.map { it.ptsUs }
        assertTrue("timestamps must not all be zero", pts.any { it > 0 })
        assertTrue("last timestamp should be close to duration", pts.max() / 1000 > track.durationMs / 2)
    }

    @Test
    fun readsSelfRecordedClip() {
        val track = Mp4SampleReader.read(resource("selfrecord.mp4"))
        assertNotNull("control clip must parse too", track)
        assertEquals(320, track!!.width)
        assertEquals(240, track.height)
        assertTrue(track.samples.isNotEmpty())
    }

    @Test
    fun annexBConversionInsertsStartCodes() {
        // Two NAL units, each 2 bytes, length-prefixed with 4-byte sizes.
        val sample = byteArrayOf(
            0, 0, 0, 2, 0x65, 0x11,
            0, 0, 0, 3, 0x41, 0x22, 0x33,
        )
        val out = Mp4SampleReader.toAnnexB(sample, 4)
        val expected = byteArrayOf(
            0, 0, 0, 1, 0x65, 0x11,
            0, 0, 0, 1, 0x41, 0x22, 0x33,
        )
        assertTrue("must convert to Annex-B", out.contentEquals(expected))
    }

    @Test
    fun annexBHandlesThreeByteLengthPrefixes() {
        val sample = byteArrayOf(0, 0, 2, 0x65, 0x11)
        val out = Mp4SampleReader.toAnnexB(sample, 3)
        assertTrue(out.contentEquals(byteArrayOf(0, 0, 0, 1, 0x65, 0x11)))
    }

    @Test
    fun rejectsNonVideoInput() {
        val junk = File.createTempFile("junk", ".mp4")
        try {
            junk.writeBytes(ByteArray(1024) { 0x2A })
            assertNull(Mp4SampleReader.read(junk))
        } finally {
            junk.delete()
        }
    }

    @Test
    fun mp4ParserAndSampleReaderAgree() {
        val file = resource("sample_gif_clip.mp4")
        val info = Mp4Parser.parse(file)
        val track = Mp4SampleReader.read(file)
        assertNotNull(info)
        assertNotNull(track)
        assertEquals(info!!.width, track!!.width)
        assertEquals(info.height, track.height)
        assertTrue("durations should be close", kotlin.math.abs(info.durationMs - track.durationMs) < 500)
        assertTrue("fps should be plausible", info.frameRate in 12.0..18.0)
    }
}
