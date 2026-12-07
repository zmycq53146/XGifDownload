package com.xgif.downloader

import com.xgif.downloader.core.TweetRef
import com.xgif.downloader.core.TweetUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TweetUrlParserTest {

    private fun id(url: String): String? = TweetUrlParser.parse(url)?.statusId
    private fun handle(url: String): String? = TweetUrlParser.parse(url)?.handle

    @Test
    fun parsesPhotoSuffixUrl() {
        val url = "https://x.com/jzewn/status/2128278046968782940/photo/1"
        val ref = TweetUrlParser.parse(url)
        assertNotNull(ref)
        assertEquals("2128278046968782940", ref!!.statusId)
        assertEquals("jzewn", ref.handle)
        assertEquals("https://x.com/jzewn/status/2128278046968782940", ref.canonicalUrl)
    }

    @Test
    fun parsesVideoAndPlainVariants() {
        assertEquals("2128278046968782940", id("https://x.com/jzewn/status/2128278046968782940/video/1"))
        assertEquals("2128278046968782940", id("https://x.com/jzewn/status/2128278046968782940"))
        assertEquals("2128278046968782940", id("https://x.com/jzewn/status/2128278046968782940?s=20&t=abc"))
        assertEquals("2128278046968782940", id("https://x.com/jzewn/status/2128278046968782940/photo/1?s=46"))
        assertEquals("2128278046968782940", id("https://twitter.com/jzewn/status/2128278046968782940/photo/1"))
        assertEquals("2128278046968782940", id("https://mobile.twitter.com/jzewn/status/2128278046968782940"))
    }

    @Test
    fun parsesIdOnlyPaths() {
        assertEquals("2128278046968782940", id("https://x.com/i/status/2128278046968782940"))
        assertEquals("2128278046968782940", id("https://x.com/i/web/status/2128278046968782940"))
        assertNull(handle("https://x.com/i/status/2128278046968782940"))
    }

    @Test
    fun parsesMirrorsAndSchemeless() {
        assertEquals("2128278046968782940", id("https://fixupx.com/jzewn/status/2128278046968782940"))
        assertEquals("2128278046968782940", id("https://fxtwitter.com/jzewn/status/2128278046968782940"))
        assertEquals("2128278046968782940", id("https://vxtwitter.com/jzewn/status/2128278046968782940"))
        assertEquals("2128278046968782940", id("x.com/jzewn/status/2128278046968782940"))
        assertEquals("2128278046968782940", id("www.x.com/jzewn/status/2128278046968782940"))
    }

    @Test
    fun extractsUrlFromSurroundingText() {
        val shared = "快看这个 https://x.com/jzewn/status/2128278046968782940/photo/1 太好笑了！"
        assertEquals("2128278046968782940", id(shared))
        assertEquals("2128278046968782940", id("「x.com/jzewn/status/2128278046968782940?s=46&t=x」"))
    }

    @Test
    fun toleratesWhitespacePunctuationAndQuotes() {
        assertEquals("2128278046968782940", id("  https://x.com/jzewn/status/2128278046968782940/photo/1\n"))
        assertEquals("2128278046968782940", id("\"https://x.com/jzewn/status/2128278046968782940\""))
        assertEquals("2128278046968782940", id("https://x.com/jzewn/status/2128278046968782940。"))
        assertEquals("2128278046968782940", id("<https://x.com/jzewn/status/2128278046968782940>"))
    }

    @Test
    fun rejectsNonPostUrls() {
        assertNull(TweetUrlParser.parse(""))
        assertNull(TweetUrlParser.parse(null))
        assertNull(TweetUrlParser.parse("hello world"))
        assertNull(TweetUrlParser.parse("https://youtube.com/watch?v=abc"))
        assertNull(TweetUrlParser.parse("https://x.com/jzewn"))
        assertNull(TweetUrlParser.parse("https://x.com/jzewn/status/"))
        assertNull(TweetUrlParser.parse("https://example.com/jzewn/status/2128278046968782940"))
    }

    @Test
    fun treatsProfileAndSearchAsNonPost() {
        assertFalse(TweetUrlParser.looksLikePostInput("https://x.com/home"))
        assertTrue(TweetUrlParser.looksLikePostInput("https://x.com/a/status/1"))
    }

    @Test
    fun keepsOriginHost() {
        val ref: TweetRef? = TweetUrlParser.parse("https://vxtwitter.com/a/status/123456789")
        assertEquals("vxtwitter.com", ref?.origin)
    }
}
