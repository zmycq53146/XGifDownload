package com.xgif.downloader.core

import org.json.JSONObject

/**
 * Minimal client for the public FxTwitter / VxTwitter post API.
 *
 * X itself requires auth to read a post, so we lean on the well-known public
 * mirrors. They hand back the raw media URL (video.twimg.com), which is the
 * actual MP4 that X serves for an "animated GIF" post.
 */
class PostApi(private val http: Http = Http) {

    sealed class Failure(message: String) : Exception(message) {
        class NotFound : Failure("推文不存在或已被删除")
        class Protected : Failure("这条推文是受保护的，无法读取")
        class NoMedia : Failure("这条推文里没有动图或视频")
        class RateLimited : Failure("接口请求太频繁，请稍后再试")
        class Network(detail: String) : Failure(detail)
    }

    private data class Endpoint(val url: String, val style: Style)

    private enum class Style { FX, VX }

    private fun endpoints(ref: TweetRef): List<Endpoint> {
        val id = ref.statusId
        val handle = ref.handle
        // Ordered by reliability. The id-only fxtwitter form is fastest and
        // needs no handle, so it goes first when we have no handle to use.
        return buildList {
            if (handle != null) {
                add(Endpoint("https://api.fxtwitter.com/$handle/status/$id", Style.FX))
            }
            add(Endpoint("https://api.fxtwitter.com/status/$id", Style.FX))
            if (handle != null) {
                add(Endpoint("https://api.vxtwitter.com/$handle/status/$id", Style.VX))
            }
            add(Endpoint("https://api.vxtwitter.com/status/$id", Style.VX))
        }
    }

    suspend fun fetch(ref: TweetRef): TweetInfo {
        var lastError: Exception? = null
        for (endpoint in endpoints(ref)) {
            try {
                val body = http.getText(endpoint.url)
                val info = when (endpoint.style) {
                    Style.FX -> parseFx(body)
                    Style.VX -> parseVx(body, ref)
                }
                if (info != null) return info
            } catch (e: Failure.NotFound) {
                // A definitive answer from the first mirror: no point trying the
                // others, and no point making the user wait.
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw when (lastError) {
            is Failure -> lastError
            null -> Failure.NotFound()
            else -> classify(lastError)
        }
    }

    /**
     * Turns a transport-level failure into something the user can act on.
     * Mirrors answer 403/404 for posts that do not exist or are protected, so
     * those must not surface as a raw "HTTP 403".
     */
    private fun classify(e: Exception): Failure {
        val message = e.message.orEmpty()
        val code = message.removePrefix("HTTP ").toIntOrNull()
        return when {
            code == 404 || code == 403 || code == 401 -> Failure.NotFound()
            code == 429 -> Failure.RateLimited()
            e is java.net.UnknownHostException -> Failure.Network("网络连接失败，请检查网络")
            e is java.net.SocketTimeoutException -> Failure.Network("连接超时，请稍后重试")
            else -> Failure.Network(message.ifBlank { "无法连接推特接口" })
        }
    }

    private fun parseFx(body: String): TweetInfo? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val code = root.optInt("code", 0)
        if (code != 0 && code != 200) {
            if (code == 404) throw Failure.NotFound()
            if (code == 401 || code == 403) throw Failure.Protected()
            if (code == 429) throw Failure.RateLimited()
        }
        val tweet = root.optJSONObject("tweet") ?: throw Failure.NotFound()
        val author = tweet.optJSONObject("author")
        val mediaRoot = tweet.optJSONObject("media")

        val items = mutableListOf<TweetMedia>()
        val all = mediaRoot?.optJSONArray("all")
        if (all != null) {
            for (i in 0 until all.length()) {
                all.optJSONObject(i)?.let { items += parseFxMedia(it) }
            }
        } else if (mediaRoot != null) {
            for (key in listOf("videos", "gifs", "photos")) {
                val arr = mediaRoot.optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { items += parseFxMedia(it) }
                }
            }
        }

        val text = tweet.optString("text", "")
        val info = TweetInfo(
            id = tweet.optString("id", ""),
            authorName = author?.optString("name", "").orEmpty().ifBlank { "未知作者" },
            authorHandle = author?.optString("screen_name", "").orEmpty(),
            avatarUrl = author?.optString("avatar_url", "")?.takeIf { it.isNotBlank() },
            text = text,
            media = items.distinctBy { it.url },
        )
        if (info.media.isEmpty()) throw Failure.NoMedia()
        return info
    }

    private fun parseFxMedia(obj: JSONObject): TweetMedia {
        val type = obj.optString("type", "photo")
        var url = obj.optString("url", "")
        var width = obj.optInt("width", 0)
        var height = obj.optInt("height", 0)
        val durationMs = (obj.optDouble("duration", 0.0) * 1000).toLong()

        // Videos sometimes only expose a variants array; prefer the smallest
        // mp4 that is still a real video stream.
        if (url.isBlank() || (type == "video" && !url.contains(".mp4"))) {
            val best = bestVariant(obj)
            if (best != null) {
                url = best.first
                if (width == 0) width = best.second
                if (height == 0) height = best.third
            }
        }
        return TweetMedia(
            url = url,
            thumbnailUrl = obj.optString("thumbnail_url", "").takeIf { it.isNotBlank() },
            type = type,
            width = width,
            height = height,
            durationMs = durationMs,
        )
    }

    private fun bestVariant(obj: JSONObject): Triple<String, Int, Int>? {
        val variants = obj.optJSONArray("variants") ?: return null
        var pick: String? = null
        var pickRate = Long.MAX_VALUE
        for (i in 0 until variants.length()) {
            val v = variants.optJSONObject(i) ?: continue
            val u = v.optString("url", "")
            if (!u.contains(".mp4")) continue
            val rate = v.optLong("bitrate", 0)
            if (pick == null || rate < pickRate) {
                pick = u
                pickRate = rate
            }
        }
        return pick?.let { Triple(it, 0, 0) }
    }

    private fun parseVx(body: String, ref: TweetRef): TweetInfo? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (root.has("error")) throw Failure.NotFound()
        // VxTwitter returns an empty body or {"message":...} for missing posts.
        if (root.length() == 0) throw Failure.NotFound()
        val items = mutableListOf<TweetMedia>()

        val direct = root.optJSONArray("mediaURLs")
        if (direct != null) {
            val types = root.optJSONArray("media_extended")
            for (i in 0 until direct.length()) {
                val url = direct.optString(i, "")
                if (url.isBlank()) continue
                val meta = types?.optJSONObject(i)
                val mtype = when (meta?.optString("type")) {
                    "image" -> "photo"
                    "gif" -> "gif"
                    "video" -> "video"
                    else -> if (url.contains(".mp4")) "video" else "photo"
                }
                items += TweetMedia(
                    url = url,
                    thumbnailUrl = meta?.optString("thumbnail_url")?.takeIf { it.isNotBlank() },
                    type = mtype,
                    width = meta?.optInt("size", 0)?.let { 0 } ?: 0,
                    height = 0,
                    durationMs = meta?.optLong("duration_millis", 0L) ?: 0L,
                )
            }
        }

        val info = TweetInfo(
            id = ref.statusId,
            authorName = root.optString("user_name", "未知作者"),
            authorHandle = root.optString("user_screen_name", ref.handle.orEmpty()),
            avatarUrl = null,
            text = root.optString("text", ""),
            media = items.distinctBy { it.url },
        )
        if (info.media.isEmpty()) throw Failure.NoMedia()
        return info
    }
}
