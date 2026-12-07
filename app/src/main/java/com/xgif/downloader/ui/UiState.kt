package com.xgif.downloader.ui

import com.xgif.downloader.core.FpsTier
import com.xgif.downloader.core.GifResult
import com.xgif.downloader.core.GifSettings
import com.xgif.downloader.core.GifSizeEstimator
import com.xgif.downloader.core.PresetOption
import com.xgif.downloader.core.QualityPresets
import com.xgif.downloader.core.ResolutionOption
import com.xgif.downloader.core.ResolutionTier
import com.xgif.downloader.core.SourceProfile
import com.xgif.downloader.core.TweetInfo
import com.xgif.downloader.core.TweetMedia
import com.xgif.downloader.data.HistoryLimits
import java.io.File

/**
 * One immutable snapshot of everything the screen needs.
 *
 * The whole flow lives in this one object rather than scattered booleans, so the
 * UI can never render an impossible combination (spinner over an error, a
 * convert button with no media, ...).
 */
data class UiState(
    val urlInput: String = "",
    val urlError: String? = null,

    val phase: Phase = Phase.Idle,
    val tweet: TweetInfo? = null,
    val selectedMediaIndex: Int = 0,

    /**
     * Requested output width ceiling. Kept as pixels rather than a tier because
     * the widest useful value is the clip's own width, which is not a tier.
     */
    val maxWidth: Int = ResolutionTier.R360.maxWidth,
    val fpsTier: FpsTier = FpsTier.F12,
    /** Size and frame rate of the downloaded original, once known. */
    val source: SourceProfile? = null,

    val progress: Float = 0f,
    val progressLabel: String = "",
    val stepIndex: Int = 0,

    /**
     * The downloaded original clip, played directly as the preview. Null while
     * it is still being fetched.
     */
    val clipFile: File? = null,
    /** Pixel size of [clipFile], used to reserve the right aspect ratio. */
    val clipSize: Pair<Int, Int>? = null,

    val result: GifResult? = null,
    /** Files written to the gallery during this session, keyed by path. */
    val savedPaths: Set<String> = emptySet(),

    val error: AppError? = null,
    val toast: String? = null,

    val debugReport: String? = null,

    /** A history entry opened for a quick look; does not disturb the current post. */
    val historyPreview: GifResult? = null,

    /**
     * Every record still on disk, newest first. The main screen shows only the
     * first [INLINE_HISTORY_COUNT] of them; the rest live behind 「查看全部」.
     */
    val history: List<GifResult> = emptyList(),

    /** How many records the store is allowed to keep. User-adjustable. */
    val keepLimit: Int = HistoryLimits.DEFAULT,

    /** True while the full-history page covers the screen. */
    val historyPageOpen: Boolean = false,
) {
    enum class Phase { Idle, FetchingPost, Ready, Converting, Done, Failed }

    val selectedMedia: TweetMedia?
        get() = tweet?.media?.getOrNull(selectedMediaIndex)

    /** Tiers the clip can actually fill, recomputed whenever the clip changes. */
    val widthOptions: List<ResolutionOption>
        get() = ResolutionOption.forSource(source)

    val fpsOptions: List<FpsTier>
        get() = FpsTier.availableFor(source?.fps ?: 0.0)

    val presetOptions: List<PresetOption>
        get() = QualityPresets.forSource(source)

    /** The recommended shortcut the current pick corresponds to, or null. */
    val preset: PresetOption?
        get() = QualityPresets.matching(maxWidth, fpsTier, source)

    val settings: GifSettings
        get() = GifSettings.of(maxWidth, fpsTier)

    val isBusy: Boolean
        get() = phase == Phase.FetchingPost || phase == Phase.Converting

    val canConvert: Boolean
        get() = phase == Phase.Ready && tweet?.hasAnimatedMedia == true

    val hasPreview: Boolean get() = clipFile != null

    val savedToGallery: Boolean
        get() = result?.let { it.filePath in savedPaths } == true

    /** True when this history entry was written to the gallery this session. */
    fun isSaved(item: GifResult): Boolean = item.filePath in savedPaths

    /**
     * The slice shown inline under the result card. Small on purpose: every
     * extra row pushes the GIF area up when one is inserted, and a long tail is
     * what 「查看全部」 is for.
     */
    val recentHistory: List<GifResult>
        get() = history.take(INLINE_HISTORY_COUNT)

    /** Records that only exist on the full-history page. */
    val hasMoreHistory: Boolean get() = history.size > INLINE_HISTORY_COUNT

    /** Rough frame count this clip will produce at the current fps tier. */
    val estimatedFrames: Int?
        get() = gifSizePreview()?.frames ?: frameEstimateFromMedia()

    private fun frameEstimateFromMedia(): Int? {
        val duration = selectedMedia?.durationMs ?: return null
        if (duration <= 0L) return null
        return ((duration / 1000.0) * fpsTier.fps).toInt().coerceIn(2, 400)
    }

    /**
     * Predicted file size for the current tier, or for another width/fps pair
     * (the preset chips compare several at once). Null until the clip's size
     * and duration are both known.
     */
    fun gifSizePreview(maxWidth: Int = this.maxWidth, fps: Int = fpsTier.fps): GifSizeEstimator.Estimate? {
        val src = source ?: return null
        if (src.width <= 0 || src.height <= 0) return null
        val duration = src.durationMs.takeIf { it > 0L } ?: selectedMedia?.durationMs ?: 0L
        return GifSizeEstimator.estimate(src.width, src.height, duration, maxWidth, fps)
    }
}

data class AppError(
    val title: String,
    val detail: String? = null,
    val kind: Kind = Kind.Generic,
) {
    enum class Kind { Generic, PostNotFound, NoMedia, Network, Storage, Cancelled }
}

/** Progress steps surfaced in the UI so long encodes never feel stuck. */
object Steps {
    val labels = listOf("解析推文", "下载原片", "抽取画面", "压缩调色", "写入 GIF")
    const val FETCH = 0
    const val DOWNLOAD = 1
    const val EXTRACT = 2
    const val QUANTIZE = 3
    const val ENCODE = 4
}

/** Cached source clip for the post currently shown. */
internal data class SessionFiles(
    val sourceFile: File,
    val tweet: TweetInfo,
    val mediaUrl: String,
)

/**
 * Rows of recent conversions shown under the result before the list moves
 * behind 「查看全部」. Deliberately small — see [UiState.recentHistory].
 */
const val INLINE_HISTORY_COUNT = 3
