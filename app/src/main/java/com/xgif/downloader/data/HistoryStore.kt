package com.xgif.downloader.data

import android.content.Context
import com.xgif.downloader.core.GifResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Recent conversions, persisted as JSON in shared preferences. Kept small and
 * tolerant: a corrupt entry is dropped rather than crashing the list.
 */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("xgif_history", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    fun load(): List<GifResult> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val items = ArrayList<GifResult>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            runCatching { fromJson(obj) }.getOrNull()?.let { result ->
                // Drop entries whose file was removed behind our back.
                if (File(result.filePath).exists()) items += result
            }
        }
        return items
    }

    fun add(result: GifResult): List<GifResult> {
        val current = load().toMutableList()
        current.removeAll { it.filePath == result.filePath }
        current.add(0, result)
        while (current.size > MAX_ITEMS) {
            val dropped = current.removeAt(current.size - 1)
            runCatching { File(dropped.filePath).delete() }
            dropped.thumbPath?.let { runCatching { File(it).delete() } }
        }
        persist(current)
        return current
    }

    fun remove(result: GifResult): List<GifResult> {
        val current = load().toMutableList()
        current.removeAll { it.filePath == result.filePath }
        runCatching { File(result.filePath).delete() }
        result.thumbPath?.let { runCatching { File(it).delete() } }
        persist(current)
        return current
    }

    fun clear(): List<GifResult> {
        load().forEach { item ->
            runCatching { File(item.filePath).delete() }
            item.thumbPath?.let { runCatching { File(it).delete() } }
        }
        prefs.edit().remove(KEY).apply()
        return emptyList()
    }

    /** Directory where generated GIFs live. */
    fun gifDir(): File = File(appContext.filesDir, "gifs").apply { mkdirs() }

    fun thumbDir(): File = File(appContext.filesDir, "thumbs").apply { mkdirs() }

    private fun persist(items: List<GifResult>) {
        val array = JSONArray()
        items.forEach { array.put(toJson(it)) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private fun toJson(r: GifResult): JSONObject = JSONObject().apply {
        put("filePath", r.filePath)
        put("thumbPath", r.thumbPath ?: JSONObject.NULL)
        put("width", r.width)
        put("height", r.height)
        put("frames", r.frames)
        put("bytes", r.bytes)
        put("durationMs", r.durationMs)
        put("sourceUrl", r.sourceUrl)
        put("tweetId", r.tweetId)
        put("authorHandle", r.authorHandle)
        put("createdAt", r.createdAt)
    }

    private fun fromJson(o: JSONObject): GifResult = GifResult(
        filePath = o.getString("filePath"),
        thumbPath = if (o.isNull("thumbPath")) null else o.optString("thumbPath"),
        width = o.optInt("width"),
        height = o.optInt("height"),
        frames = o.optInt("frames"),
        bytes = o.optLong("bytes"),
        durationMs = o.optLong("durationMs"),
        sourceUrl = o.optString("sourceUrl"),
        tweetId = o.optString("tweetId"),
        authorHandle = o.optString("authorHandle"),
        createdAt = o.optLong("createdAt"),
    )

    private companion object {
        const val KEY = "items"
        const val MAX_ITEMS = 60
    }
}
