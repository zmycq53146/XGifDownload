package com.xgif.downloader.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xgif.downloader.core.Formatters
import com.xgif.downloader.core.GifConverter
import com.xgif.downloader.core.GifResult
import com.xgif.downloader.core.Http
import com.xgif.downloader.core.Mp4Parser
import com.xgif.downloader.core.PostApi
import com.xgif.downloader.core.DecodeProbe
import com.xgif.downloader.core.FpsTier
import com.xgif.downloader.core.PresetOption
import com.xgif.downloader.core.ResolutionOption
import com.xgif.downloader.core.SourceProfile
import com.xgif.downloader.core.TweetInfo
import com.xgif.downloader.core.TweetRef
import com.xgif.downloader.core.TweetUrlParser
import com.xgif.downloader.data.GallerySaver
import com.xgif.downloader.data.HistoryLimits
import com.xgif.downloader.data.HistoryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val api = PostApi()
    private val converter = GifConverter()
    private val history = HistoryStore(app)

    private var currentJob: Job? = null
    private val cancelFlag = AtomicBoolean(false)
    private var session: SessionFiles? = null
    private var pendingUrl: String? = null

    init {
        _state.update {
            it.copy(
                history = history.load(),
                keepLimit = history.keepLimit,
            )
        }
        pendingUrl?.let { handleIncomingUrl(it) }
    }

    // ------------------------------------------------------------- input

    fun handleIncomingUrl(url: String?) {
        if (url.isNullOrBlank()) return
        val ref = TweetUrlParser.parse(url)
        if (ref == null) {
            pendingUrl = null
            _state.update {
                it.copy(urlInput = url, urlError = "这段内容里没找到推文链接")
            }
            return
        }
        pendingUrl = null
        _state.update { it.copy(urlInput = ref.canonicalUrl, urlError = null) }
        loadPost(ref, autoplayPreview = true)
    }

    /** Called when the app is already running and receives a share/view intent. */
    fun onNewIntentUrl(url: String?) {
        cancelCurrent()
        handleIncomingUrl(url)
    }

    /** Diagnostics: probe the bundled clips plus whatever is cached. */
    fun probeDecoding() {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val app = getApplication<Application>()
                val targets = LinkedHashMap<String, File>()

                // Self-recorded clip from the device itself: isolates "is this
                // a container problem?" from "can this device decode anything?".
                listOf("probe_selfrecord.mp4", "sample_gif_clip.mp4").forEach { name ->
                    runCatching {
                        val out = File(app.cacheDir, name)
                        if (!out.exists() || out.length() < 512) {
                            app.assets.open(name).use { input ->
                                out.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                        targets["assets/$name"] = out
                    }
                }

                File(app.cacheDir, "sources").listFiles()?.forEach { f ->
                    targets["downloaded/${f.name}"] = f
                }

                if (targets.isEmpty()) return@withContext "没有可测试的视频文件。"

                buildString {
                    for ((label, f) in targets) {
                        appendLine("=== $label (${Formatters.bytes(f.length())}) ===")
                        appendLine(DecodeProbe.probe(f).report())
                        appendLine("MP4 结构：${Mp4Parser.parse(f) ?: "解析失败"}")
                        appendLine()
                    }
                }
            }
            android.util.Log.i("XGif", "decode probe:\n$report")
            _state.update { it.copy(debugReport = report) }
        }
    }

    fun dismissDebugReport() {
        _state.update { it.copy(debugReport = null) }
    }

    fun onUrlChanged(value: String) {
        val trimmed = value.trim()
        val parsed = TweetUrlParser.parse(trimmed)
        _state.update {
            it.copy(
                urlInput = value,
                urlError = when {
                    trimmed.isEmpty() -> null
                    parsed == null && TweetUrlParser.looksLikePostInput(trimmed) -> "链接格式不完整"
                    else -> null
                },
            )
        }
    }

    fun pasteFromClipboard(text: String?) {
        if (text.isNullOrBlank()) {
            _state.update { it.copy(toast = "剪贴板里没有内容") }
            return
        }
        val ref = TweetUrlParser.parse(text)
        if (ref == null) {
            _state.update { it.copy(urlInput = text, urlError = "剪贴板里没找到推文链接") }
            return
        }
        _state.update { it.copy(urlInput = ref.canonicalUrl, urlError = null) }
        loadPost(ref, autoplayPreview = true)
    }

    fun submit() {
        val ref = TweetUrlParser.parse(_state.value.urlInput)
        if (ref == null) {
            _state.update { it.copy(urlError = "请粘贴 x.com 或 twitter.com 的推文链接") }
            return
        }
        loadPost(ref, autoplayPreview = true)
    }

    // ------------------------------------------------------------- loading

    private fun loadPost(ref: TweetRef, autoplayPreview: Boolean) {
        cancelCurrent()
        cancelFlag.set(false)
        clearPreview()
        _state.update {
            it.copy(
                phase = UiState.Phase.FetchingPost,
                tweet = null,
                result = null,
                error = null,
                progress = 0.02f,
                stepIndex = Steps.FETCH,
                progressLabel = "正在解析推文…",
                selectedMediaIndex = 0,
            )
        }

        currentJob = viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { api.fetch(ref) }
                _state.update {
                    it.copy(
                        phase = UiState.Phase.Ready,
                        tweet = info,
                        progress = 0f,
                        progressLabel = "",
                        selectedMediaIndex = info.media.indexOfFirst { m -> m.isAnimated }.coerceAtLeast(0),
                    )
                }
                if (autoplayPreview && info.hasAnimatedMedia) {
                    preparePreview()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(parseError(e, isPostPhase = true))
            }
        }
    }

    /**
     * Loads the clip so it can be played directly.
     *
     * There is no frame-extraction pass any more: once the original MP4 is on
     * disk it is handed to the player as-is. That removes the multi-second
     * 「抽取画面」wait that used to sit between download and preview, and it
     * means the preview is the actual clip rather than a sampled stand-in.
     */
    private fun preparePreview() {
        val media = _state.value.selectedMedia ?: return
        if (!media.isAnimated) return
        val info = _state.value.tweet ?: return

        cancelCurrent()
        cancelFlag.set(false)
        clearPreview()
        _state.update {
            it.copy(
                phase = UiState.Phase.Converting,
                progress = 0.03f,
                stepIndex = Steps.DOWNLOAD,
                progressLabel = "正在下载原片…",
                error = null,
            )
        }

        currentJob = viewModelScope.launch {
            try {
                val source = withContext(Dispatchers.IO) {
                    downloadSource(info, media) { done, total ->
                        val frac = if (total > 0) done.toDouble() / total else 0.0
                        _state.update {
                            it.copy(
                                progress = (0.03f + 0.27f * frac).toFloat(),
                                progressLabel = if (total > 0) {
                                    "正在下载原片… ${Formatters.bytes(done)} / ${Formatters.bytes(total)}"
                                } else {
                                    "正在下载原片… ${Formatters.bytes(done)}"
                                },
                            )
                        }
                    }
                }
                session = SessionFiles(source, info, media.url)
                // Size and frame rate of the clip as served, which is what the
                // output tiers are clamped against. Sampling rate is only
                // trusted when the container reports a plausible one.
                val profile = withContext(Dispatchers.IO) {
                    Mp4Parser.parse(source)?.let { parsed ->
                        if (parsed.width > 0 && parsed.height > 0) {
                            SourceProfile(
                                width = parsed.width,
                                height = parsed.height,
                                fps = parsed.frameRate.takeIf { it in 1.0..120.0 } ?: 0.0,
                                durationMs = parsed.durationMs,
                            )
                        } else null
                    }
                }
                _state.update {
                    // Tiers narrower than the clip are the only honest ones, so
                    // a pick carried over from the previous clip (or from before
                    // the size was known) is pulled down to fit.
                    val clampedWidth = profile?.width?.let { w -> it.maxWidth.coerceAtMost(w) }
                        ?: it.maxWidth
                    val clampedFps = profile?.fps?.takeIf { f -> f > 0.0 }
                        ?.let { f -> FpsTier.capTo(f, it.fpsTier) }
                        ?: it.fpsTier
                    it.copy(
                        phase = UiState.Phase.Ready,
                        clipFile = source,
                        clipSize = profile?.let { p -> p.width to p.height },
                        source = profile,
                        maxWidth = clampedWidth,
                        fpsTier = clampedFps,
                        progress = 0f,
                        progressLabel = "",
                        stepIndex = 0,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!cancelFlag.get()) fail(parseError(e, isPostPhase = false))
            }
        }
    }

    private suspend fun downloadSource(
        info: TweetInfo,
        media: com.xgif.downloader.core.TweetMedia,
        onProgress: (Long, Long) -> Unit,
    ): File {
        val dir = File(getApplication<Application>().cacheDir, "sources").apply { mkdirs() }
        // Keyed by media, not just by post: a post with several animated
        // attachments would otherwise reuse the first clip for every one of
        // them, so the preview and the source profile would describe a
        // different video than the one being converted.
        val mediaKey = media.url.hashCode().toUInt().toString(16)
        val target = File(dir, "x_${info.id}_$mediaKey.mp4")
        if (target.exists() && target.length() > 8 * 1024) return target
        withContext(Dispatchers.IO) {
            Http.download(
                url = media.url,
                target = target,
                onProgress = onProgress,
                shouldStop = { cancelFlag.get() },
            )
        }
        return target
    }

    // ------------------------------------------------------------- options

    fun selectPreset(option: PresetOption) {
        applyTiers(option.maxWidth, option.fps)
    }

    fun selectResolution(option: ResolutionOption) {
        applyTiers(option.maxWidth, _state.value.fpsTier)
    }

    fun selectFps(fps: FpsTier) {
        applyTiers(_state.value.maxWidth, fps)
    }

    /**
     * Output tiers only affect the encode. The preview keeps playing the clip
     * already downloaded, so tapping through 240→360→480 costs nothing at all.
     *
     * The clip is a hard ceiling here as well: a width above what the source
     * has would encode to the same pixels under a different label.
     */
    private fun applyTiers(maxWidth: Int, fps: FpsTier) {
        val current = _state.value
        val width = current.source?.width?.let { maxWidth.coerceAtMost(it) } ?: maxWidth
        val rate = current.source?.fps?.takeIf { it > 0.0 }?.let { FpsTier.capTo(it, fps) } ?: fps
        if (current.maxWidth == width && current.fpsTier == rate) return
        _state.update {
            it.copy(
                maxWidth = width,
                fpsTier = rate,
            )
        }
    }

    fun selectMedia(index: Int) {
        val info = _state.value.tweet ?: return
        if (index !in info.media.indices) return
        if (index == _state.value.selectedMediaIndex && _state.value.hasPreview) return
        _state.update { it.copy(selectedMediaIndex = index, result = null) }
        session = null
        preparePreview()
    }

    // ------------------------------------------------------------- convert

    fun convert() {
        val info = _state.value.tweet ?: return
        val media = _state.value.selectedMedia ?: return
        if (!media.isAnimated) {
            _state.update { it.copy(toast = "这条推文里没有动图") }
            return
        }
        if (_state.value.phase == UiState.Phase.Converting) {
            cancelCurrent()
            _state.update {
                it.copy(
                    phase = UiState.Phase.Ready,
                    progress = 0f,
                    progressLabel = "已取消",
                    stepIndex = 0,
                )
            }
            return
        }

        val settings = _state.value.settings
        cancelCurrent()
        cancelFlag.set(false)
        _state.update {
            it.copy(
                phase = UiState.Phase.Converting,
                progress = 0.02f,
                stepIndex = Steps.DOWNLOAD,
                progressLabel = "准备中…",
                error = null,
                result = null,
            )
        }

        currentJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            try {
                val source: File = session
                    ?.takeIf { it.tweet.id == info.id && it.mediaUrl == media.url }
                    ?.sourceFile
                    ?: withContext(Dispatchers.IO) {
                        downloadSource(info, media) { done, total ->
                            val frac = if (total > 0) done.toDouble() / total else 0.0
                            _state.update {
                                it.copy(
                                    stepIndex = Steps.DOWNLOAD,
                                    progress = (0.02f + 0.23f * frac).toFloat(),
                                    progressLabel = "正在下载原片…",
                                )
                            }
                        }
                    }
                session = SessionFiles(source, info, media.url)

                val gifDir = history.gifDir()
                val thumbDir = history.thumbDir()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val handle = info.authorHandle.ifBlank { "x" }
                val baseName = "${handle}_${info.id}_$stamp"
                val target = File(gifDir, "$baseName.gif")

                val outcome = withContext(Dispatchers.IO) {
                    converter.convert(
                        source = source,
                        target = target,
                        settings = settings,
                        onProgress = { p ->
                            val label = when (p.stage) {
                                GifConverter.Progress.Stage.PROBING -> "正在分析视频…"
                                GifConverter.Progress.Stage.SAMPLING -> "正在抽取画面… ${p.done}/${p.total}"
                                GifConverter.Progress.Stage.QUANTIZING -> "正在压缩调色板…"
                                GifConverter.Progress.Stage.ENCODING -> "正在写入 GIF… ${p.done}/${p.total}"
                            }
                            val step = when (p.stage) {
                                GifConverter.Progress.Stage.PROBING -> Steps.EXTRACT
                                GifConverter.Progress.Stage.SAMPLING -> Steps.EXTRACT
                                GifConverter.Progress.Stage.QUANTIZING -> Steps.QUANTIZE
                                GifConverter.Progress.Stage.ENCODING -> Steps.ENCODE
                            }
                            _state.update {
                                it.copy(
                                    stepIndex = step,
                                    progress = (0.25f + 0.72f * p.fraction).coerceIn(0.02f, 0.99f),
                                    progressLabel = label,
                                )
                            }
                        },
                        isCancelled = { cancelFlag.get() },
                    )
                }

                val thumb = withContext(Dispatchers.IO) { makeThumb(target, File(thumbDir, "$baseName.jpg")) }

                val result = GifResult(
                    filePath = target.absolutePath,
                    thumbPath = thumb?.absolutePath,
                    width = outcome.width,
                    height = outcome.height,
                    frames = outcome.frames,
                    bytes = outcome.bytes,
                    durationMs = outcome.durationMs,
                    sourceUrl = info.let { "https://x.com/${it.authorHandle}/status/${it.id}" },
                    tweetId = info.id,
                    authorHandle = info.authorHandle,
                )
                val updatedHistory = withContext(Dispatchers.IO) { history.add(result) }

                // Nothing is written to the gallery here on purpose: the file
                // waits in app storage until the user taps 保存到相册.
                _state.update {
                    it.copy(
                        phase = UiState.Phase.Done,
                        result = result.copy(),
                        history = updatedHistory,
                        progress = 1f,
                        stepIndex = Steps.ENCODE,
                        progressLabel = "GIF 已生成",
                    )
                }
                val elapsed = System.currentTimeMillis() - started
                if (elapsed > 0) { /* keep the timer meaningful for future telemetry */ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GifConverter.Cancelled) {
                _state.update {
                    it.copy(phase = UiState.Phase.Ready, progress = 0f, progressLabel = "已取消", stepIndex = 0)
                }
            } catch (e: Exception) {
                if (cancelFlag.get()) {
                    _state.update {
                        it.copy(phase = UiState.Phase.Ready, progress = 0f, progressLabel = "已取消", stepIndex = 0)
                    }
                } else {
                    fail(parseError(e, isPostPhase = false))
                }
            }
        }
    }

    private fun makeThumb(gif: File, target: File): File? {
        // First frame of the GIF is a JPEG thumbnail; MediaMetadataRetriever can
        // read GIF frame 0 on all supported versions.
        return runCatching {
            val mmr = android.media.MediaMetadataRetriever()
            try {
                mmr.setDataSource(gif.absolutePath)
                val bmp = mmr.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return null
                val scaled = Bitmap.createScaledBitmap(bmp, 320, (bmp.height * 320 / bmp.width).coerceAtLeast(1), true)
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
                }
                if (scaled !== bmp) scaled.recycle()
                bmp.recycle()
                target
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()
    }

    // ------------------------------------------------------------- results

    fun shareResult(onReady: (android.content.Intent) -> Unit) {
        val result = _state.value.result ?: return
        shareItem(result, onReady)
    }

    fun shareItem(item: GifResult, onReady: (android.content.Intent) -> Unit) {
        val file = File(item.filePath)
        if (!file.exists()) {
            _state.update { it.copy(toast = "文件已被删除") }
            return
        }
        val app = getApplication<Application>()
        val uri = androidx.core.content.FileProvider.getUriForFile(
            app,
            "${app.packageName}.fileprovider",
            file,
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/gif"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            putExtra(android.content.Intent.EXTRA_TEXT, item.sourceUrl)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        onReady(android.content.Intent.createChooser(intent, "分享 GIF"))
    }

    /** Writes the generated GIF to the gallery — only when the user asks. */
    fun saveResult() {
        val result = _state.value.result ?: return
        saveToGallery(result)
    }

    /** Saves a history entry from the preview sheet. */
    fun saveHistoryItem(item: GifResult) {
        saveToGallery(item)
    }

    private fun saveToGallery(item: GifResult) {
        val file = File(item.filePath)
        if (!file.exists()) {
            _state.update { it.copy(toast = "文件已被删除") }
            return
        }
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) { GallerySaver.save(getApplication(), file, file.name) }
            }
            val ok = outcome.isSuccess
            val failure = outcome.exceptionOrNull()
            _state.update {
                it.copy(
                    savedPaths = if (ok) it.savedPaths + item.filePath else it.savedPaths,
                    toast = if (ok) "已保存到相册 Pictures/XGif" else "保存失败",
                    // A successful save must not clear an unrelated error card.
                    error = if (!ok && failure != null) {
                        AppError(
                            title = "没能写进相册",
                            detail = failure.message ?: "未知原因",
                            kind = AppError.Kind.Storage,
                        )
                    } else {
                        it.error
                    },
                )
            }
        }
    }

    /** Leaves the result page so the user can pick different tiers and re-run. */
    fun backToSettings() {
        _state.update {
            it.copy(
                phase = UiState.Phase.Ready,
                result = null,
                progress = 0f,
                progressLabel = "",
                stepIndex = 0,
            )
        }
    }

    fun copyLink() {
        val result = _state.value.result ?: return
        val app = getApplication<Application>()
        val cm = app.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("推文链接", result.sourceUrl))
        _state.update { it.copy(toast = "已复制原推链接") }
    }

    fun reset() {
        cancelCurrent()
        clearPreview()
        session = null
        _state.update {
            it.copy(
                phase = UiState.Phase.Idle,
                tweet = null,
                result = null,
                error = null,
                urlError = null,
                progress = 0f,
                progressLabel = "",
                stepIndex = 0,
            )
        }
    }

    fun consumeToast() {
        _state.update { it.copy(toast = null) }
    }

    fun dismissError() {
        _state.update {
            it.copy(
                error = null,
                phase = if (it.phase == UiState.Phase.Failed) UiState.Phase.Idle else it.phase,
            )
        }
    }

    fun deleteHistoryItem(item: GifResult) {
        viewModelScope.launch {
            val remaining = withContext(Dispatchers.IO) { history.remove(item) }
            _state.update { st ->
                st.copy(
                    history = remaining,
                    historyPreview = if (st.historyPreview?.filePath == item.filePath) null else st.historyPreview,
                    result = if (st.result?.filePath == item.filePath) null else st.result,
                    phase = if (st.result?.filePath == item.filePath) UiState.Phase.Idle else st.phase,
                )
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            val remaining = withContext(Dispatchers.IO) { history.clear() }
            _state.update { it.copy(history = remaining, historyPreview = null) }
        }
    }

    /**
     * Opens a history entry in a preview sheet. It deliberately leaves the post
     * currently loaded, its preview frames and its result untouched: tapping a
     * row must not throw away work.
     */
    fun openHistoryItem(item: GifResult) {
        if (!File(item.filePath).exists()) {
            _state.update { it.copy(toast = "文件已被删除") }
            return
        }
        _state.update { it.copy(historyPreview = item) }
    }

    fun dismissHistoryPreview() {
        _state.update { it.copy(historyPreview = null) }
    }

    // ------------------------------------------------------------- history page

    /** Opens the full record list over the current post. */
    fun openHistoryPage() {
        _state.update { it.copy(historyPageOpen = true) }
    }

    fun closeHistoryPage() {
        _state.update { it.copy(historyPageOpen = false) }
    }

    /**
     * Changes how many records are kept. The store trims immediately, so the
     * list on screen is the post-trim list rather than a prediction of it.
     *
     * Lowering the limit can delete the record currently on the result page.
     * That must not leave the result card showing a file that no longer exists,
     * so the page falls back to idle exactly like deleting that record does.
     */
    fun setHistoryKeepLimit(value: Int) {
        viewModelScope.launch {
            val kept = withContext(Dispatchers.IO) { history.setKeepLimit(value) }
            _state.update { st ->
                val resultTrimmed = st.result?.let { r -> kept.none { it.filePath == r.filePath } } == true
                st.copy(
                    keepLimit = HistoryLimits.clamp(value),
                    history = kept,
                    historyPreview = st.historyPreview?.let { p -> kept.firstOrNull { it.filePath == p.filePath } },
                    result = if (resultTrimmed) null else st.result,
                    phase = if (resultTrimmed) UiState.Phase.Idle else st.phase,
                )
            }
        }
    }

    /** Explicit "load this post again" from the history sheet. */
    fun reopenHistoryPost(item: GifResult) {
        val ref = TweetUrlParser.parse(item.sourceUrl)
        if (ref == null) {
            _state.update { it.copy(toast = "这条记录没有可用的推文链接") }
            return
        }
        // Both layers have to close, not just the preview sheet: the sheet is
        // opened from the full-history page, so leaving that page on top hides
        // the parsing that just started. The load did happen, but the user saw
        // no reaction until they backed out by hand.
        _state.update {
            it.copy(
                historyPreview = null,
                historyPageOpen = false,
                urlInput = ref.canonicalUrl,
            )
        }
        loadPost(ref, autoplayPreview = true)
    }

    // ------------------------------------------------------------- helpers

    private fun cancelCurrent() {
        cancelFlag.set(true)
        currentJob?.cancel()
        currentJob = null
    }

    private fun clearPreview() {
        _state.update {
            it.copy(
                clipFile = null,
                clipSize = null,
                // The clip's identity is gone with it, so the tiers must stop
                // being clamped to a size that is no longer on screen.
                source = null,
            )
        }
    }

    private fun fail(error: AppError) {
        _state.update {
            it.copy(
                phase = UiState.Phase.Failed,
                error = error,
                progress = 0f,
                progressLabel = "",
                stepIndex = 0,
            )
        }
    }

    private fun parseError(e: Exception, isPostPhase: Boolean): AppError = when (e) {
        is PostApi.Failure.NotFound -> AppError(
            "找不到这条推文",
            "它可能已被删除、设为私密，或者链接不完整。",
            AppError.Kind.PostNotFound,
        )
        is PostApi.Failure.Protected -> AppError(
            "无法读取受保护的推文",
            "作者限制了可见范围。",
            AppError.Kind.PostNotFound,
        )
        is PostApi.Failure.NoMedia -> AppError(
            "这条推文没有动图",
            "试试带 GIF 或视频的推文。",
            AppError.Kind.NoMedia,
        )
        is PostApi.Failure.RateLimited -> AppError(
            "请求太频繁",
            "等几十秒再试一次。",
            AppError.Kind.Network,
        )
        is PostApi.Failure.Network -> AppError(
            "网络连接失败",
            e.message,
            AppError.Kind.Network,
        )
        is java.net.UnknownHostException -> AppError(
            "网络连接失败",
            "请检查网络后重试。",
            AppError.Kind.Network,
        )
        is GifConverter.ConversionException -> AppError(
            "转换失败",
            e.message,
            AppError.Kind.Generic,
        )
        else -> AppError(
            if (isPostPhase) "解析推文失败" else "转换失败",
            e.message ?: "未知错误",
            AppError.Kind.Generic,
        )
    }

    override fun onCleared() {
        cancelCurrent()
        clearPreview()
        super.onCleared()
    }
}
