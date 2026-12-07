package com.xgif.downloader.core

/**
 * A tweet/post URL that we can resolve.
 *
 * Accepts every shape X uses for the same post:
 *  - https://x.com/<handle>/status/<id>
 *  - https://x.com/<handle>/status/<id>/photo/1
 *  - https://x.com/<handle>/status/<id>/video/1
 *  - https://x.com/i/status/<id>
 *  - https://x.com/i/web/status/<id>
 *  - https://twitter.com/... , mobile.twitter.com
 *  - fixupx.com / fxtwitter.com / vxtwitter.com mirrors
 *  - bare "x.com/<handle>/status/<id>" without a scheme
 *  - a whole blob of text that merely contains such a URL
 */
data class TweetRef(
    val statusId: String,
    val handle: String? = null,
    val origin: String = "x.com",
) {
    val canonicalUrl: String
        get() = buildString {
            append("https://x.com/")
            if (!handle.isNullOrBlank()) append(handle).append("/")
            append("status/").append(statusId)
        }
}

object TweetUrlParser {

    private val HOSTS = setOf(
        "x.com", "www.x.com", "mobile.x.com", "m.x.com",
        "twitter.com", "www.twitter.com", "mobile.twitter.com", "m.twitter.com",
        "fixupx.com", "fxtwitter.com", "vxtwitter.com", "nitter.net",
    )

    /** Matches a whole URL, greedily, so the full path is captured. */
    private val URL_IN_TEXT = Regex(
        """(?i)(?:https?://)?(?:[a-z0-9-]+\.)*(?:x|twitter|fixupx|fxtwitter|vxtwitter|nitter)\.[a-z]{2,}(?:/[^\s"'<>「」（）()]*)?""",
    )
    private val STATUS_PATH = Regex("""(?i)/(?:([A-Za-z0-9_]{1,20})/)?status(?:es)?/(\d{5,25})""")
    private val ID_STATUS_PATH = Regex("""(?i)/i/(?:web/)?status/(\d{5,25})""")

    fun parse(input: String?): TweetRef? {
        if (input.isNullOrBlank()) return null
        val text = input.trim()

        // Fast path: the whole thing is a URL-ish token.
        directParse(text)?.let { return it }

        // Otherwise scan for a URL embedded in arbitrary text (share sheets often
        // produce "看这个 https://x.com/a/status/123 太好玩了").
        for (match in URL_IN_TEXT.findAll(text)) {
            directParse(match.value)?.let { return it }
        }
        return null
    }

    private fun directParse(raw: String): TweetRef? {
        var s = raw.trim().trim('<', '>', '"', '\'').trimEnd('.', ',', '。', '，', ')', ']')
        if (s.isEmpty()) return null

        val withoutScheme = s.removePrefix("https://").removePrefix("http://")
        val hostEnd = withoutScheme.indexOf('/').let { if (it < 0) withoutScheme.length else it }
        val host = withoutScheme.substring(0, hostEnd).lowercase().substringBefore(':')
        if (host !in HOSTS) return null
        s = "/" + withoutScheme.substring(hostEnd).trimStart('/')

        // Strip query / fragment so "/status/123?s=20" is understood.
        val path = s.substringBefore('#').substringBefore('?')

        ID_STATUS_PATH.find(path)?.let { return TweetRef(it.groupValues[1], null) }

        val m = STATUS_PATH.find(path) ?: return null
        val handle = m.groupValues[1].takeIf { it.isNotBlank() && !it.equals("i", true) }
        val id = m.groupValues[2]
        if (handle != null && !isValidHandle(handle)) return null
        return TweetRef(statusId = id, handle = handle, origin = host)
    }

    private fun isValidHandle(h: String): Boolean =
        h.length in 1..20 && h.all { it.isLetterOrDigit() || it == '_' }

    /** True when the text plausibly refers to a post — used for live input hints. */
    fun looksLikePostInput(input: String?): Boolean {
        if (input.isNullOrBlank()) return false
        return input.contains("status/", ignoreCase = true)
    }
}
