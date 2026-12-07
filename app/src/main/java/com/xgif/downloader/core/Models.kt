package com.xgif.downloader.core

/** One downloadable media item attached to a post. */
data class TweetMedia(
    val url: String,
    val thumbnailUrl: String?,
    /** "gif" | "video" | "photo" | unknown raw value from the API */
    val type: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L,
) {
    val isAnimated: Boolean get() = type == "gif" || type == "video" || url.contains(".mp4")

    val durationLabel: String
        get() = when {
            durationMs <= 0L -> if (type == "gif") "GIF" else "视频"
            else -> Formatters.duration(durationMs)
        }
}

data class TweetInfo(
    val id: String,
    val authorName: String,
    val authorHandle: String,
    val avatarUrl: String?,
    val text: String,
    val media: List<TweetMedia>,
) {
    val animatedMedia: List<TweetMedia> get() = media.filter { it.isAnimated }
    val hasAnimatedMedia: Boolean get() = animatedMedia.isNotEmpty()
}

/**
 * Output width tiers. Resolution and frame rate are chosen independently: a
 * small, smooth GIF (240p / 20fps) and a big, choppy one (720p / 8fps) are both
 * reasonable, and the old single "quality" enum could not express either.
 */
enum class ResolutionTier(val label: String, val maxWidth: Int, val hint: String) {
    R240("240p", 240, "省流"),
    R360("360p", 360, "均衡"),
    R480("480p", 480, "清晰"),
    R720("720p", 720, "大图"),
    ;

    companion object {
        fun ofWidth(maxWidth: Int): ResolutionTier =
            entries.minBy { kotlin.math.abs(it.maxWidth - maxWidth) }
    }
}

/**
 * What the downloaded clip itself is. Tiers are not absolute: a clip X served
 * at 358px wide must not offer 480p or 720p, because the encoder never
 * upscales — those buttons would be no-ops dressed up as choices.
 *
 * [fps] is 0.0 when the container does not report a usable rate, and every
 * caller treats that as "unknown, do not cap".
 */
data class SourceProfile(
    val width: Int,
    val height: Int,
    val fps: Double = 0.0,
    /** Container duration. 0 when the file did not report one. */
    val durationMs: Long = 0L,
) {
    val hasFps: Boolean get() = fps > 0.0

    /** e.g. `358 × 372` or `358 × 372 · 15fps`, for the settings footer. */
    val summary: String
        get() = buildString {
            append("$width × $height")
            if (hasFps) append(" · ").append(Formatters.fps(fps))
        }
}

/** One entry in the resolution picker; the list depends on the source clip. */
data class ResolutionOption(
    val label: String,
    val maxWidth: Int,
    val hint: String,
    val isSource: Boolean = false,
) {
    companion object {
        /**
         * Tiers narrower than the clip, plus one "原片" entry at its exact
         * width. A 358px clip gives `[240p, 原片 358px]`; a 500px clip keeps
         * the 20px the nearest tier would throw away.
         *
         * With no profile yet (still downloading) every tier is offered, which
         * is the pre-clamping behaviour.
         */
        fun forSource(source: SourceProfile?): List<ResolutionOption> {
            if (source == null || source.width <= 0) {
                return ResolutionTier.entries.map {
                    ResolutionOption(it.label, it.maxWidth, it.hint)
                }
            }
            val narrower = ResolutionTier.entries
                .filter { it.maxWidth < source.width }
                .map { ResolutionOption(it.label, it.maxWidth, it.hint) }
            return narrower + ResolutionOption(
                label = "原片",
                maxWidth = source.width,
                hint = "${source.width}px",
                isSource = true,
            )
        }
    }
}

/** Output frame-rate tiers. */
enum class FpsTier(val label: String, val fps: Int, val hint: String) {
    F8("8 fps", 8, "省流"),
    F10("10 fps", 10, "轻快"),
    F12("12 fps", 12, "推荐"),
    F15("15 fps", 15, "顺滑"),
    F20("20 fps", 20, "最流畅"),
    ;

    companion object {
        fun ofFps(fps: Int): FpsTier = entries.minBy { kotlin.math.abs(it.fps - fps) }

        /**
         * Tiers the clip can actually sustain. Sampling above its own rate only
         * duplicates frames — a bigger GIF that is not any smoother — so those
         * tiers are not offered.
         */
        fun availableFor(sourceFps: Double): List<FpsTier> {
            if (sourceFps <= 0.0) return entries
            val usable = entries.filter { it.fps <= sourceFps + FPS_SLACK }
            return usable.ifEmpty { listOf(entries.first()) }
        }

        /** [preferred], pulled down to the highest tier the clip supports. */
        fun capTo(sourceFps: Double, preferred: FpsTier): FpsTier {
            if (sourceFps <= 0.0) return preferred
            val usable = availableFor(sourceFps)
            return usable.lastOrNull { it.fps <= preferred.fps } ?: usable.first()
        }

        /** Rounding slack, so a reported 14.98fps still unlocks the 15fps tier. */
        private const val FPS_SLACK = 0.5
    }
}

/**
 * Recommended combinations, kept as a one-tap shortcut rather than the only
 * source of truth: picking one just sets a width + [FpsTier] pair.
 */
enum class QualityPreset(
    val label: String,
    val subtitle: String,
    val resolution: ResolutionTier,
    val fps: FpsTier,
) {
    Share("分享", "体积最小 · 微信/Discord", ResolutionTier.R240, FpsTier.F10),
    Standard("标准", "清晰度与体积平衡", ResolutionTier.R360, FpsTier.F12),
    Hd("高清", "细节更完整 · 文件更大", ResolutionTier.R480, FpsTier.F15),
    Source("原片", "等同原片尺寸", ResolutionTier.R720, FpsTier.F20),
    ;

    companion object {
        /** The preset a (width, fps) pick came from, or null for a custom mix. */
        fun of(maxWidth: Int, fps: FpsTier, source: SourceProfile?): QualityPreset? =
            QualityPresets.matching(maxWidth, fps, source)?.preset
    }
}

/**
 * A preset resolved against the clip it will encode: the width is the smaller
 * of what the preset asks for and what the clip actually has, and the fps is
 * pulled down to a rate the clip can sustain.
 *
 * Resolution collapses duplicates, so a 358px clip does not show 高清 and 原片
 * as two buttons that would emit byte-identical GIFs.
 */
data class PresetOption(
    val preset: QualityPreset,
    val maxWidth: Int,
    val fps: FpsTier,
    val label: String,
    val subtitle: String,
) {
    /** `358px · 12fps`, always the truth about what this option encodes. */
    val detail: String get() = "${maxWidth}px · ${fps.fps}fps"
}

object QualityPresets {

    /**
     * The recommended shortcuts for [source], narrowest first. The last entry
     * is always the source-sized one and says so, which is what makes the list
     * self-explanatory when the clip is small.
     */
    fun forSource(source: SourceProfile?): List<PresetOption> {
        val sourceWidth = source?.width?.takeIf { it > 0 }
        val options = QualityPreset.entries.mapNotNull { preset ->
            val width = when {
                sourceWidth == null -> preset.resolution.maxWidth
                // 原片 means exactly that, even when the clip is wider than any
                // tier; every other preset is a ceiling that may be lowered.
                preset == QualityPreset.Source -> sourceWidth
                else -> minOf(preset.resolution.maxWidth, sourceWidth)
            }
            val fps = FpsTier.capTo(source?.fps ?: 0.0, preset.fps)
            // A thumbnail-sized clip cannot usefully fill a small preset, but
            // the source-sized entry always stays: it is the honest one.
            if (width < MIN_WIDTH && preset != QualityPreset.Source) return@mapNotNull null
            PresetOption(
                preset = preset,
                maxWidth = width,
                fps = fps,
                label = preset.label,
                subtitle = preset.subtitle,
            )
        }
        // Same pixels, same frame rate: keeping both would offer a choice that
        // cannot change the output. The later (higher) preset wins, so the list
        // stays ordered and ends at the source-sized entry.
        val deduped = options.reversed().distinctBy { it.maxWidth to it.fps }.reversed()
        return deduped.mapIndexed { index, option ->
            if (index != deduped.lastIndex) option
            else option.copy(
                label = "原片",
                subtitle = if (source != null && source.hasFps) {
                    "等于原片 · ${option.maxWidth}px · ${Formatters.fps(source.fps)}"
                } else {
                    "等于原片 · ${option.maxWidth}px"
                },
            )
        }
    }

    /** The option that (width, fps) exactly picks, or null when it is custom. */
    fun matching(width: Int, fps: FpsTier, source: SourceProfile?): PresetOption? =
        forSource(source).firstOrNull { it.maxWidth == width && it.fps == fps }

    /** Anything narrower is not worth a GIF, so it is not offered as a preset. */
    private const val MIN_WIDTH = 64
}

data class GifSettings(
    val maxWidth: Int = 360,
    val fps: Int = 12,
    val colors: Int = 192,
    val dither: Boolean = true,
    val loop: Boolean = true,
) {
    val resolutionTier: ResolutionTier get() = ResolutionTier.ofWidth(maxWidth)
    val fpsTier: FpsTier get() = FpsTier.ofFps(fps)

    companion object {
        fun of(preset: QualityPreset) = of(preset.resolution.maxWidth, preset.fps)

        /**
         * Colours follow resolution: a 240px GIF cannot spend 256 entries
         * usefully, and a 720px one needs the full table to avoid banding.
         *
         * The value here is an upper bound derived from the requested tier; the
         * encoder narrows it again to the width it actually emits, because a
         * narrow clip keeps its own width no matter which tier was tapped.
         */
        fun of(maxWidth: Int, fps: FpsTier, dither: Boolean = true) = GifSettings(
            maxWidth = maxWidth,
            fps = fps.fps,
            colors = colorsFor(maxWidth),
            dither = dither,
            loop = true,
        )

        fun colorsFor(maxWidth: Int): Int = when {
            maxWidth <= 240 -> 128
            maxWidth <= 360 -> 192
            else -> 256
        }
    }
}

/** Result of a finished conversion. */
data class GifResult(
    val filePath: String,
    val thumbPath: String?,
    val width: Int,
    val height: Int,
    val frames: Int,
    val bytes: Long,
    val durationMs: Long,
    val sourceUrl: String,
    val tweetId: String,
    val authorHandle: String,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val sizeLabel: String get() = Formatters.bytes(bytes)
    val dimensionLabel: String get() = "$width × $height"
    val durationLabel: String get() = Formatters.duration(durationMs)
}

object Formatters {
    fun bytes(value: Long): String = when {
        value < 1024 -> "$value B"
        value < 1024 * 1024 -> String.format("%.0f KB", value / 1024.0)
        value < 1024L * 1024 * 1024 -> String.format("%.1f MB", value / (1024.0 * 1024))
        else -> String.format("%.2f GB", value / (1024.0 * 1024 * 1024))
    }

    fun duration(ms: Long): String {
        if (ms <= 0) return "—"
        val totalSeconds = ms / 1000.0
        return if (totalSeconds < 10) String.format("%.1fs", totalSeconds)
        else String.format("%.0fs", totalSeconds)
    }

    /** `15fps`, or `14.6fps` when the container reports a non-integer rate. */
    fun fps(value: Double): String =
        if (value <= 0.0) "—"
        else if (kotlin.math.abs(value - kotlin.math.round(value)) < 0.05) String.format("%.0ffps", value)
        else String.format("%.1ffps", value)
}
