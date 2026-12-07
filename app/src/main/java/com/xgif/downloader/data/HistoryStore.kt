package com.xgif.downloader.data

import android.content.Context
import com.xgif.downloader.core.GifResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Recent conversions, persisted as JSON in shared preferences. Kept small and
 * tolerant: a corrupt entry is dropped rather than crashing the list.
 *
 * How many entries survive is a user setting ([keepLimit]). The store trims to
 * it eagerly — dropping the GIF and its thumbnail — so lowering the limit takes
 * effect at once instead of waiting for the next conversion.
 */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("xgif_history", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    /** Entries kept. Always within [HistoryLimits.MIN]..[HistoryLimits.MAX]. */
    val keepLimit: Int
        get() = HistoryLimits.clamp(prefs.getInt(KEY_LIMIT, HistoryLimits.DEFAULT))

    /**
     * Changes the limit and trims what is already stored, so the new value
     * applies to existing records rather than only to future ones.
     */
    fun setKeepLimit(value: Int): List<GifResult> {
        val limit = HistoryLimits.clamp(value)
        prefs.edit().putInt(KEY_LIMIT, limit).apply()
        val kept = trim(load().toMutableList(), limit)
        persist(kept)
        return kept
    }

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
        // A stored list longer than the current limit only happens when the
        // limit was lowered elsewhere; never hand back more than asked for.
        return items.take(keepLimit)
    }

    fun add(result: GifResult): List<GifResult> {
        val current = load().toMutableList()
        current.removeAll { it.filePath == result.filePath }
        current.add(0, result)
        val kept = trim(current, keepLimit)
        persist(kept)
        return kept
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

    /** Drops the oldest entries — file included — until [limit] is met. */
    private fun trim(items: MutableList<GifResult>, limit: Int): List<GifResult> {
        while (items.size > limit) {
            val dropped = items.removeAt(items.size - 1)
            runCatching { File(dropped.filePath).delete() }
            dropped.thumbPath?.let { runCatching { File(it).delete() } }
        }
        return items
    }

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
        const val KEY_LIMIT = "keep_limit"
    }
}
