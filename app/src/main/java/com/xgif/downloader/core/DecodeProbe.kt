package com.xgif.downloader.core

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File

/**
 * Diagnostics helper: probes a local clip with every available decode path and
 * reports what worked. Used to pick a decode strategy on unknown hardware.
 */
object DecodeProbe {

    data class Result(
        val mmrWidth: Int,
        val mmrHeight: Int,
        val mmrDuration: Long,
        val extractorTracks: Int,
        val extractorMime: String?,
        val extractedWidth: Int,
        val extractedHeight: Int,
        val framesOk: Int,
        val framesTried: Int,
        val manualNote: String,
        val note: String,
    ) {
        fun report(): String = buildString {
            appendLine("MMR: ${mmrWidth}x${mmrHeight} dur=${mmrDuration}ms")
            appendLine("Extractor: tracks=$extractorTracks mime=$extractorMime ${extractedWidth}x$extractedHeight")
            appendLine("Frames: $framesOk/$framesTried")
            appendLine("手动解码: $manualNote")
            append(note)
        }
    }

    /**
     * Runs our own MP4 reader through every registered decoder. Kept separate
     * because it isolates "our parser is wrong" from "no decoder here can
     * handle this bitstream".
     */
    private fun probeManual(file: File): String {
        val track = Mp4SampleReader.read(file)
            ?: return "解析失败（Mp4SampleReader 读不到 H.264 轨道）"
        val header = "${track.width}x${track.height} ${track.samples.size}样本 " +
            "profile=${track.sps.getOrNull(1)?.toInt()?.and(0xFF)} lenSize=${track.nalLengthSize}"

        val attempts = mutableListOf<String>()
        val names = runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                .codecInfos.filter { !it.isEncoder }
                .filter { i -> i.supportedTypes.any { it.equals(track.codecMime, true) } }
                .map { it.name }
        }.getOrDefault(emptyList())

        for (name in names.distinct()) {
            val src = runCatching {
                ManualMp4FrameSource.openWithDecoderForProbe(file, name)
            }.getOrNull()
            if (src == null) {
                attempts += "$name=配置失败"
                continue
            }
            val frame = runCatching { src.frameAt(0L) }.getOrNull()
            attempts += if (frame != null) {
                "$name=OK ${frame.width}x${frame.height}"
            } else {
                "$name=无输出"
            }
            frame?.recycle()
            src.close()
            if (frame != null) break
        }
        return header + "\n  " + attempts.joinToString("\n  ").ifBlank { "无可用解码器" }
    }

    fun probe(file: File): Result {
        var mmrW = 0
        var mmrH = 0
        var mmrDur = 0L
        var mmrError = ""
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            mmrW = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            mmrH = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            mmrDur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            mmrError = "setDataSource: ${e.message}"
        }

        var tracks = 0
        var mime: String? = null
        var exW = 0
        var exH = 0
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            tracks = extractor.trackCount
            for (i in 0 until tracks) {
                val fmt = extractor.getTrackFormat(i)
                val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/")) {
                    mime = m
                    exW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                    exH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                    break
                }
            }
        } catch (e: Exception) {
            // Zeroes indicate the failure.
        } finally {
            runCatching { extractor.release() }
        }

        var ok = 0
        val tried = 4
        var frameError = ""
        try {
            for (t in longArrayOf(0, 200_000, 500_000, 900_000)) {
                val bmp = mmr.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (bmp != null && bmp.width > 0) {
                    ok++
                    bmp.recycle()
                }
            }
        } catch (e: Exception) {
            frameError = "getFrame: ${e.message}"
        } finally {
            runCatching { mmr.release() }
        }

        return Result(
            mmrWidth = mmrW,
            mmrHeight = mmrH,
            mmrDuration = mmrDur,
            extractorTracks = tracks,
            extractorMime = mime,
            extractedWidth = exW,
            extractedHeight = exH,
            framesOk = ok,
            framesTried = tried,
            manualNote = runCatching { probeManual(file) }.getOrDefault("探针异常"),
            note = buildString {
                if (mmrError.isNotEmpty()) append(mmrError).append("; ")
                if (frameError.isNotEmpty()) append(frameError).append("; ")
                append(if (ok == 0) "没有可用的解码路径" else "设备解码正常")
            },
        )
    }
}
