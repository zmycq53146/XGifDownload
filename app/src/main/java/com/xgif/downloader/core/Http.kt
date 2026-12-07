package com.xgif.downloader.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Small HTTP helper shared by the API client and the media downloader. */
object Http {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Mobile Safari/537.36"

    fun open(url: String, accept: String? = null): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        // Kept short on purpose: a lookup that hangs makes the app feel broken.
        // Retries at the call site cover transient slowness.
        conn.connectTimeout = 8_000
        conn.readTimeout = 12_000
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        if (accept != null) conn.setRequestProperty("Accept", accept)
        return conn
    }

    fun getText(url: String, withRetry: Boolean = false): String {
        var attempt = 0
        while (true) {
            attempt++
            val conn = open(url, accept = "application/json")
            try {
                val code = conn.responseCode
                if (code in 200..299) {
                    return conn.inputStream.bufferedReader().use { it.readText() }
                }
                if (code == 429 && withRetry && attempt < 3) {
                    Thread.sleep(800L * attempt)
                    continue
                }
                throw IOException("HTTP $code")
            } catch (e: IOException) {
                if (withRetry && attempt < 3 && e !is java.net.UnknownHostException) {
                    Thread.sleep(500L * attempt)
                    continue
                }
                throw e
            } finally {
                conn.disconnect()
            }
        }
    }

    fun getBytes(url: String): ByteArray {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Streams [url] into [target], reporting progress when the server sends a
     * content length. [shouldStop] is polled so callers can cancel mid-download.
     */
    fun download(
        url: String,
        target: File,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
        shouldStop: () -> Boolean = { false },
    ): Long {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
            target.parentFile?.mkdirs()
            var written = 0L
            conn.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (shouldStop()) throw CancelledException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress(written, total)
                    }
                }
            }
            if (written == 0L) throw IOException("下载失败：文件为空")
            return written
        } finally {
            conn.disconnect()
        }
    }

    fun stream(url: String): InputStream {
        val conn = open(url)
        return conn.inputStream
    }

    class CancelledException : IOException("已取消")
}
