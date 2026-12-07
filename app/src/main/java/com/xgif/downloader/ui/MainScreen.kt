package com.xgif.downloader.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xgif.downloader.core.Formatters
import com.xgif.downloader.core.FpsTier
import com.xgif.downloader.core.GifResult
import com.xgif.downloader.core.PresetOption
import com.xgif.downloader.core.ResolutionOption
import com.xgif.downloader.core.TweetInfo
import com.xgif.downloader.core.TweetMedia
import com.xgif.downloader.data.HistoryLimits
import com.xgif.downloader.ui.components.Bordered
import com.xgif.downloader.ui.components.BrandSpinner
import com.xgif.downloader.ui.components.ClipPlayer
import com.xgif.downloader.ui.components.MediaPlaceholder
import com.xgif.downloader.ui.components.MetaPill
import com.xgif.downloader.ui.components.MetaPillRow
import com.xgif.downloader.ui.components.ProgressBlock
import com.xgif.downloader.ui.components.SectionCard
import com.xgif.downloader.ui.components.SectionLabel
import com.xgif.downloader.ui.theme.Accent
import com.xgif.downloader.ui.theme.AccentSoft
import com.xgif.downloader.ui.theme.Danger
import com.xgif.downloader.ui.theme.Ink
import com.xgif.downloader.ui.theme.Mint
import com.xgif.downloader.ui.theme.MintSoft
import com.xgif.downloader.ui.theme.Outline
import com.xgif.downloader.ui.theme.Surface
import com.xgif.downloader.ui.theme.SurfaceHigh
import com.xgif.downloader.ui.theme.TextPrimary
import com.xgif.downloader.ui.theme.TextSecondary
import com.xgif.downloader.ui.theme.Warn
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * How much of the GIF area must be visible before the screen leaves the scroll
 * position alone, in pixels. Roughly a thumb's worth: less than this and the
 * area is more "off screen" than "there", so it is scrolled into view.
 */
private const val ANCHOR_VISIBLE_MARGIN_PX = 120

@Composable
fun MainScreen(
    state: UiState,
    onUrlChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onPaste: () -> Unit,
    onPreset: (PresetOption) -> Unit,
    onResolution: (ResolutionOption) -> Unit,
    onFps: (FpsTier) -> Unit,
    onConvert: () -> Unit,
    onCancel: () -> Unit,
    onSelectMedia: (Int) -> Unit,
    onShareResult: () -> Unit,
    onSave: () -> Unit,
    onCopyLink: () -> Unit,
    onReset: () -> Unit,
    onDismissError: () -> Unit,
    onDeleteHistory: (GifResult) -> Unit,
    onClearHistory: () -> Unit,
    onOpenHistory: (GifResult) -> Unit,
    onDismissHistoryPreview: () -> Unit,
    onSaveHistoryItem: (GifResult) -> Unit,
    onShareHistoryItem: (GifResult) -> Unit,
    onReopenHistory: (GifResult) -> Unit,
    onBackToSettings: () -> Unit,
    onToastShown: () -> Unit,
    onProbeDecoding: () -> Unit,
    onDismissDebug: () -> Unit,
    onOpenHistoryPage: () -> Unit,
    onCloseHistoryPage: () -> Unit,
    onSetKeepLimit: (Int) -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    var showClearHistory by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()

    /*
     * The screen is one vertically scrolling column, so its scroll offset is
     * only meaningful against the content it was taken from. Converting swaps
     * the ready page (preview + settings, tall) for a short progress card and
     * then for the result card with a freshly inserted history row — three
     * very different content heights — while the offset survives as a raw
     * pixel value.
     *
     * The user is necessarily scrolled far down when they tap 转换为 GIF,
     * because that button sits at the bottom of the settings card. Measured on
     * the emulator: ready page scrolled to 1680px, GIF area 1020px above the
     * top of the viewport. When the short progress card / result page takes
     * over, that offset is still applied, so the GIF area stays off screen and
     * the history rows below it are what the user lands on. Hence
     * 「被最近转换列表顶走」.
     *
     * The fix re-anchors on the content the user asked for. A 1px marker sits
     * at the top edge of the GIF area, outside the swapping content, so its
     * position inside the scroll content is constant. On every move into
     * Converting or Done the marker's position relative to the viewport is
     * measured, and if it is not comfortably on screen the list is scrolled to
     * put it at the top. When it is already visible nothing moves, so a page
     * that was fine does not jump.
     */
    var viewportCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var anchorCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }

    LaunchedEffect(state.phase, state.result?.filePath) {
        if (state.phase != UiState.Phase.Converting && state.phase != UiState.Phase.Done) return@LaunchedEffect
        // Two frames: the first lets the incoming page be measured, the second
        // covers AnimatedContent finishing its cross-fade, which is when the
        // scroll range finally reflects the new page.
        repeat(2) {
            withFrameNanos { }
            val viewport = viewportCoords ?: return@repeat
            val anchor = anchorCoords ?: return@repeat
            if (!viewport.isAttached || !anchor.isAttached) return@repeat
            val onScreen = viewport.localPositionOf(anchor, androidx.compose.ui.geometry.Offset.Zero).y
            val viewportHeight = viewport.size.height
            val hidden = onScreen < 0f || onScreen > viewportHeight - ANCHOR_VISIBLE_MARGIN_PX
            if (hidden) {
                // Screen offset + current scroll = the marker's fixed position
                // inside the content, so this does not depend on the old offset.
                val anchorOffset = (onScreen + scrollState.value).toInt()
                scrollState.animateScrollTo(anchorOffset.coerceIn(0, scrollState.maxValue))
            }
        }
    }

    LaunchedEffect(state.toast) {
        val msg = state.toast ?: return@LaunchedEffect
        snackbar.showSnackbar(msg)
        onToastShown()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding(),
        ) {
            TopBar(
                busy = state.isBusy,
                onReset = onReset,
                showReset = state.phase != UiState.Phase.Idle,
            )

            Column(
                Modifier
                    .fillMaxSize()
                    // Before `verticalScroll` on purpose: this reports the
                    // viewport (what is on screen), while placing it after
                    // would report the scroll content, which is several times
                    // taller and useless as a visibility reference.
                    .onGloballyPositioned { viewportCoords = it }
                    .verticalScroll(scrollState)
                    .padding(horizontal = 18.dp),
            ) {
                Spacer(Modifier.height(6.dp))
                // Cap the content width so the layout stays a phone-ish column
                // inside wide windows (tablets, emulators, split screen).
                Column(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp)
                        .align(Alignment.CenterHorizontally),
                ) {
                    HeroHeader(compact = state.phase != UiState.Phase.Idle)
                    Spacer(Modifier.height(18.dp))

                    UrlCard(
                        state = state,
                        onUrlChange = onUrlChange,
                        onSubmit = onSubmit,
                        onPaste = onPaste,
                    )

                    state.urlError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            it,
                            color = Danger,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    // 1px anchor at the top edge of the GIF area, outside the
                    // swapping content so its place in the scroll content never
                    // changes. Only used to measure, so it is invisible.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .onGloballyPositioned { anchorCoords = it },
                    )

                    AnimatedContent(
                        targetState = state.phase,
                        transitionSpec = {
                            fadeIn(tween(220)) togetherWith fadeOut(tween(140))
                        },
                        label = "phase",
                    ) { phase ->
                        when (phase) {
                            UiState.Phase.Idle, UiState.Phase.Failed -> {
                                if (state.error != null) {
                                    ErrorCard(state.error, onRetry = onSubmit, onDismiss = onDismissError)
                                } else {
                                    EmptyStateHint()
                                }
                            }
                            UiState.Phase.FetchingPost -> LoadingCard("正在解析推文…")
                            UiState.Phase.Ready -> ReadyContent(
                                state = state,
                                focusManager = focusManager,
                                onPreset = onPreset,
                                onResolution = onResolution,
                                onFps = onFps,
                                onConvert = onConvert,
                                onSelectMedia = onSelectMedia,
                            )
                            UiState.Phase.Converting -> ConvertingContent(state, onCancel)
                            UiState.Phase.Done -> ResultContent(
                                state = state,
                                onShare = onShareResult,
                                onSave = onSave,
                                onCopyLink = onCopyLink,
                                onBackToSettings = onBackToSettings,
                            )
                        }
                    }

                    state.recentHistory.takeIf { it.isNotEmpty() }?.let { items ->
                        Spacer(Modifier.height(22.dp))
                        HistorySection(
                            items = items,
                            total = state.history.size,
                            hasMore = state.hasMoreHistory,
                            onOpen = onOpenHistory,
                            onDelete = onDeleteHistory,
                            onClear = { showClearHistory = true },
                            onOpenAll = onOpenHistoryPage,
                        )
                    }

                    Spacer(Modifier.height(28.dp))
                    FooterNote(onProbe = onProbeDecoding, onOpenHistory = onOpenHistoryPage)
                    Spacer(Modifier.height(20.dp))
                }
            }
        }

        // Full-history page. Drawn over the main column rather than replacing
        // it so the post being worked on (and the player inside it) keeps its
        // state and simply comes back when the page closes.
        if (state.historyPageOpen) {
            HistoryPage(
                items = state.history,
                keepLimit = state.keepLimit,
                onBack = onCloseHistoryPage,
                onOpen = onOpenHistory,
                onDelete = onDeleteHistory,
                onClear = { showClearHistory = true },
                onKeepLimitChange = onSetKeepLimit,
            )
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(16.dp),
        )
    }

    if (showClearHistory) {
        AlertDialog(
            onDismissRequest = { showClearHistory = false },
            title = { Text("清空转换记录？") },
            text = { Text("记录里的 GIF 文件也会从应用内删除，已保存到相册的副本不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    showClearHistory = false
                    onClearHistory()
                }) { Text("清空", color = Danger) }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistory = false }) { Text("取消") }
            },
            containerColor = SurfaceHigh,
        )
    }

    state.debugReport?.let { report ->
        AlertDialog(
            onDismissRequest = onDismissDebug,
            title = { Text("解码自检") },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        report,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                        color = TextPrimary,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissDebug) { Text("关闭") }
            },
            containerColor = SurfaceHigh,
        )
    }

    state.historyPreview?.let { item ->
        HistoryPreviewSheet(
            item = item,
            saved = state.isSaved(item),
            onDismiss = onDismissHistoryPreview,
            onSave = { onSaveHistoryItem(item) },
            onShare = onShareHistoryItem,
            onDelete = { onDeleteHistory(item) },
            onReopen = { onReopenHistory(item) },
        )
    }
}

/**
 * Quick look at a history entry. Deliberately a sheet rather than a page
 * switch: the post you were working on stays exactly as it was behind it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryPreviewSheet(
    item: GifResult,
    saved: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onShare: (GifResult) -> Unit,
    onDelete: () -> Unit,
    onReopen: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val formatted = remember(item.createdAt) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(item.createdAt))
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Surface,
        contentColor = TextPrimary,
        dragHandle = null,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(top = 16.dp, bottom = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "@${item.authorHandle.ifBlank { "未知" }}",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        formatted,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }
            }

            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(CheckerboardPreview()),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedGifView(
                    file = File(item.filePath),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .aspectRatio(
                            if (item.height > 0) (item.width.toFloat() / item.height).coerceIn(0.5f, 2f) else 1f,
                        ),
                )
            }

            Spacer(Modifier.height(12.dp))
            MetaPillRow(listOf(item.dimensionLabel, item.sizeLabel, "${item.frames} 帧", item.durationLabel))

            Spacer(Modifier.height(8.dp))
            Text(
                if (saved) "已保存到相册 Pictures/XGif" else "文件在应用内，可随时保存到相册",
                style = MaterialTheme.typography.labelSmall,
                color = if (saved) Mint else TextSecondary.copy(alpha = 0.8f),
            )

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onSave,
                    modifier = Modifier
                        .weight(1.3f)
                        .height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink),
                ) {
                    Text(
                        if (saved) "再存一份" else "保存到相册",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
                FilledTonalButton(
                    onClick = { onShare(item) },
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = SurfaceHigh,
                        contentColor = TextPrimary,
                    ),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("分享", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .weight(0.8f)
                        .height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Danger),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Outline),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                item.sourceUrl,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = onReopen,
                colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary),
            ) {
                Text("重新解析这条推文", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun TopBar(busy: Boolean, showReset: Boolean, onReset: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Brush.linearGradient(listOf(Accent, Mint))),
            contentAlignment = Alignment.Center,
        ) {
            Text("G", color = Ink, fontWeight = FontWeight.Black, fontSize = 17.sp)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            "X 动图 → GIF",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
        )
        Spacer(Modifier.weight(1f))
        if (busy) {
            BrandSpinner(size = 20.dp)
            Spacer(Modifier.width(6.dp))
            Text("处理中", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        } else if (showReset) {
            TextButton(onClick = onReset, colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary)) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("清空", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun HeroHeader(compact: Boolean) {
    Column {
        if (!compact) {
            Text(
                "把 X 上的动图\n变成真正的 GIF",
                style = MaterialTheme.typography.displaySmall,
                color = TextPrimary,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "粘贴推文链接，自动下载原片、转成 GIF，满意后再存进相册。",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        } else {
            Text(
                "粘贴链接，一键转 GIF",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
            )
        }
    }
}

@Composable
private fun UrlCard(
    state: UiState,
    onUrlChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onPaste: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    SectionCard {
        Column {
            SectionLabel("推文链接")
            Spacer(Modifier.height(10.dp))
            TextField(
                value = state.urlInput,
                onValueChange = onUrlChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        "https://x.com/用户/status/…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary.copy(alpha = 0.65f),
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = SurfaceHigh,
                    unfocusedContainerColor = SurfaceHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = Accent,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                ),
                trailingIcon = {
                    if (state.urlInput.isNotEmpty()) {
                        IconButton(onClick = { onUrlChange("") }) {
                            Icon(Icons.Filled.Clear, contentDescription = "清除", tint = TextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                enabled = !state.isBusy,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPaste,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Outline),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                    enabled = !state.isBusy,
                ) {
                    Text("粘贴", style = MaterialTheme.typography.labelLarge)
                }
                Button(
                    onClick = onSubmit,
                    modifier = Modifier.weight(1.8f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White),
                    enabled = !state.isBusy && state.urlInput.isNotBlank(),
                ) {
                    Text(if (state.phase == UiState.Phase.Ready) "重新加载" else "开始解析", style = MaterialTheme.typography.labelLarge)
                }
            }
            if (state.urlInput.isBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "提示：在 X App 里点「分享 → 复制链接」，回到这里粘贴即可。",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.8f),
                )
            }
        }
    }
}

@Composable
private fun LoadingCard(label: String) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandSpinner(26.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text("通常 1-3 秒", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
        }
    }
}

@Composable
private fun EmptyStateHint() {
    SectionCard {
        Column {
            SectionLabel("支持的内容")
            Spacer(Modifier.height(12.dp))
            listOf(
                "推特上的 GIF 动图（X 会把它存成 mp4）" to "自动还原成 .gif",
                "带声音的短视频" to "同样可以转成 GIF",
                "推文里的多张动图" to "可以逐张切换预览",
            ).forEach { (title, sub) ->
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .padding(top = 5.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Mint),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(title, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                        Text(sub, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorCard(error: AppError, onRetry: () -> Unit, onDismiss: () -> Unit) {
    SectionCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Danger.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = Danger, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(error.title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    error.detail?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent),
                ) { Text("重试", style = MaterialTheme.typography.labelLarge) }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Outline),
                ) { Text("换个链接", style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable
private fun ReadyContent(
    state: UiState,
    focusManager: androidx.compose.ui.focus.FocusManager,
    onPreset: (PresetOption) -> Unit,
    onResolution: (ResolutionOption) -> Unit,
    onFps: (FpsTier) -> Unit,
    onConvert: () -> Unit,
    onSelectMedia: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        state.tweet?.let { TweetCard(it, state) }

        PreviewCard(state, onSelectMedia)

        SettingsCard(state, onPreset, onResolution, onFps)

        Button(
            onClick = {
                // Drop the keyboard first: a focused text field would otherwise
                // keep 推文链接 on screen and fight the anchor for the viewport.
                focusManager.clearFocus()
                onConvert()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Ink),
            enabled = state.canConvert,
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("转换为 GIF", style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun TweetCard(tweet: TweetInfo, state: UiState) {
    SectionCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(listOf(AccentSoft, SurfaceHigh)),
                        )
                        .border(1.dp, Outline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tweet.authorName.take(1).ifBlank { "X" },
                        color = Accent,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        tweet.authorName,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "@${tweet.authorHandle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                    )
                }
                MetaPill(tweet.animatedMedia.size.let { if (it > 1) "$it 个动图" else "动图" }, accent = Mint)
            }

            if (tweet.text.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    tweet.text.trim(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary.copy(alpha = 0.92f),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Outline.copy(alpha = 0.5f))
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "推文 ID ${tweet.id}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "已就绪",
                    style = MaterialTheme.typography.labelSmall,
                    color = Mint,
                )
            }
        }
    }
}

@Composable
private fun PreviewCard(state: UiState, onSelectMedia: (Int) -> Unit) {
    SectionCard {
        Column {
            // The player reports the real size once it has a frame; until then
            // the size parsed from the container is used so the card does not
            // jump from a square to the clip's aspect ratio.
            var playerSize by remember(state.clipFile) { mutableStateOf(state.clipSize) }
            val size = playerSize ?: state.clipSize

            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("预览", Modifier.weight(1f))
                size?.let { (w, h) -> MetaPill("$w × $h") }
            }
            Spacer(Modifier.height(12.dp))

            val media = state.selectedMedia
            val ratio = remember(size) {
                if (size != null && size.second > 0) {
                    (size.first.toFloat() / size.second.toFloat()).coerceIn(0.5f, 2.0f)
                } else 1f
            }

            Bordered(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio)
                        .padding(1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val clip = state.clipFile
                    if (clip != null) {
                        ClipPlayer(
                            file = clip,
                            modifier = Modifier.fillMaxSize(),
                            onVideoSize = { w, h ->
                                if (size?.first != w || size?.second != h) playerSize = w to h
                            },
                        )
                    } else {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(SurfaceHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("暂无预览", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                        }
                    }
                }
            }

            if (size != null || media != null) {
                Spacer(Modifier.height(10.dp))
                MetaPillRow(
                    buildList {
                        size?.let { add("${it.first}×${it.second}") }
                        media?.durationLabel?.let { add(it) }
                        // The clip's own rate, which is the ceiling the fps
                        // tiers are clamped against.
                        state.source?.takeIf { it.hasFps }
                            ?.let { add("原片 ${Formatters.fps(it.fps)}") }
                        add("原片 · 循环播放")
                    },
                )
            }

            val tweets = state.tweet?.media.orEmpty()
            if (tweets.size > 1) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tweets.forEachIndexed { index, m ->
                        MediaChip(
                            index = index,
                            media = m,
                            selected = index == state.selectedMediaIndex,
                            onClick = { onSelectMedia(index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaChip(index: Int, media: TweetMedia, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 62.dp, height = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) AccentSoft else SurfaceHigh)
            .border(1.dp, if (selected) Accent else Outline, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "#${index + 1}",
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) Accent else TextSecondary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (media.isAnimated) "动图" else "图片",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = if (selected) TextPrimary else TextSecondary.copy(alpha = 0.7f),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsCard(
    state: UiState,
    onPreset: (PresetOption) -> Unit,
    onResolution: (ResolutionOption) -> Unit,
    onFps: (FpsTier) -> Unit,
) {
    SectionCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("输出设置", Modifier.weight(1f))
                if (state.preset == null) {
                    MetaPill("自定义", accent = Warn)
                    Spacer(Modifier.width(6.dp))
                }
                if (state.gifSizePreview() == null) {
                    Text(
                        buildString {
                            state.estimatedFrames?.let { append("约 $it 帧 · ") }
                            append("宽 ≤ ${state.maxWidth}px")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text("推荐档位", style = MaterialTheme.typography.labelSmall, color = TextSecondary.copy(alpha = 0.8f))
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = 4,
            ) {
                state.presetOptions.forEach { option ->
                    TierChip(
                        title = option.label,
                        subtitle = option.detail,
                        footnote = state.gifSizePreview(option.maxWidth, option.fps.fps)?.label,
                        selected = option.maxWidth == state.maxWidth && option.fps == state.fpsTier,
                        onClick = { onPreset(option) },
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text("分辨率", style = MaterialTheme.typography.labelSmall, color = TextSecondary.copy(alpha = 0.8f))
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = 4,
            ) {
                state.widthOptions.forEach { option ->
                    TierChip(
                        title = option.label,
                        subtitle = option.hint,
                        selected = option.maxWidth == state.maxWidth,
                        onClick = { onResolution(option) },
                        compact = true,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text("帧率", style = MaterialTheme.typography.labelSmall, color = TextSecondary.copy(alpha = 0.8f))
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = 5,
            ) {
                state.fpsOptions.forEach { tier ->
                    TierChip(
                        title = tier.label,
                        subtitle = tier.hint,
                        selected = tier == state.fpsTier,
                        onClick = { onFps(tier) },
                        compact = true,
                    )
                }
            }

            state.gifSizePreview()?.let { preview ->
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "预计体积",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary.copy(alpha = 0.8f),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        preview.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "${preview.width} × ${preview.height} · ${preview.frames} 帧 · 按实拍画面估算，纯色内容会更小",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.75f),
                )
            }

            Spacer(Modifier.height(10.dp))
            Text(
                state.preset?.subtitle ?: "分辨率与帧率可以自由组合，只影响输出的 GIF。",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.8f),
            )

            // The reason the list above is short: only tiers the clip can fill
            // are offered, so say what the clip is.
            state.source?.let { source ->
                Spacer(Modifier.height(4.dp))
                Text(
                    "原片 ${source.summary}，高于它的档位不会出现",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun TierChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    compact: Boolean = false,
    footnote: String? = null,
) {
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) AccentSoft else SurfaceHigh)
            .border(1.dp, if (selected) Accent else Outline, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 11.dp else 12.dp, vertical = 9.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) TextPrimary else TextSecondary,
            maxLines = 1,
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = if (selected) Accent else TextSecondary.copy(alpha = 0.65f),
            maxLines = 1,
        )
        if (footnote != null) {
            Text(
                footnote,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = if (selected) Mint else TextSecondary.copy(alpha = 0.8f),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ConvertingContent(state: UiState, onCancel: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        state.tweet?.let { TweetCard(it, state) }

        SectionCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BrandSpinner(26.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (state.progressLabel.isNotBlank()) state.progressLabel else "正在处理…",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
                ProgressBlock(state.progress, "步骤 ${state.stepIndex + 1}/${Steps.labels.size} · ${Steps.labels.getOrElse(state.stepIndex) { "" }}")
                Spacer(Modifier.height(14.dp))
                StepTrack(state.stepIndex)
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Outline),
                ) { Text("取消", style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable
private fun StepTrack(current: Int) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Steps.labels.forEachIndexed { index, label ->
            val done = index < current
            val active = index == current
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                done -> Mint
                                active -> Accent
                                else -> SurfaceHigh
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        done -> Icon(Icons.Filled.Check, contentDescription = null, tint = Ink, modifier = Modifier.size(11.dp))
                        active -> Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                        else -> Box(
                            Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(TextSecondary.copy(alpha = 0.4f)),
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                    color = if (active) TextPrimary else TextSecondary.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}

@Composable
private fun ResultContent(
    state: UiState,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onCopyLink: () -> Unit,
    onBackToSettings: () -> Unit,
) {
    val result = state.result
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Mint.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = Mint, modifier = Modifier.size(19.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("转换完成", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                        Text(
                            if (state.savedToGallery) {
                                "已保存到相册 Pictures/XGif"
                            } else {
                                "GIF 已生成，点「保存到相册」写入图库"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.savedToGallery) Mint else Warn,
                        )
                    }
                }

                if (result != null) {
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(CheckerboardPreview()),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedGifView(
                            file = File(result.filePath),
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(
                                    if (result.height > 0) {
                                        (result.width.toFloat() / result.height).coerceIn(0.5f, 2f)
                                    } else 1f,
                                ),
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    MetaPillRow(
                        listOf(
                            result.dimensionLabel,
                            result.sizeLabel,
                            "${result.frames} 帧",
                            result.durationLabel,
                        ),
                    )

                    Spacer(Modifier.height(6.dp))
                    Text(
                        "文件：${result.filePath.substringAfterLast('/')}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onShare,
                        modifier = Modifier
                            .weight(1.3f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White),
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("分享", style = MaterialTheme.typography.labelLarge)
                    }
                    FilledTonalButton(
                        onClick = onSave,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (state.savedToGallery) SurfaceHigh else Mint,
                            contentColor = if (state.savedToGallery) TextPrimary else Ink,
                        ),
                    ) {
                        Text(
                            if (state.savedToGallery) "再存一份" else "保存到相册",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    OutlinedButton(
                        onClick = onCopyLink,
                        modifier = Modifier
                            .weight(0.9f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Outline),
                    ) {
                        Text("复制链接", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = onBackToSettings,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary),
                    ) {
                        Text("调整档位再转一次", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckerboardPreview() = Brush.linearGradient(
    listOf(Color(0xFF1B212A), Color(0xFF141920)),
)

/** Plays a real saved GIF file in the result card. */
@Composable
private fun AnimatedGifView(file: File, modifier: Modifier = Modifier) {
    val anim = remember(file.path, file.lastModified()) {
        runCatching {
            android.graphics.drawable.AnimatedImageDrawable::class.java
            val source = android.graphics.ImageDecoder.createSource(file)
            android.graphics.ImageDecoder.decodeDrawable(source) as? android.graphics.drawable.AnimatedImageDrawable
        }.getOrNull()
    }
    LaunchedEffect(anim) {
        anim?.let {
            it.repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
            it.start()
        }
    }
    if (anim != null) {
        androidx.compose.foundation.Image(
            painter = rememberDrawablePainter(anim),
            contentDescription = "生成的 GIF",
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    } else {
        val bmp = remember(file.path, file.lastModified()) {
            runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull()
        }
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "生成的 GIF",
                modifier = modifier,
                contentScale = ContentScale.Fit,
            )
        } else {
            Box(modifier, contentAlignment = Alignment.Center) {
                Text("预览不可用", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
        }
    }
}

@Composable
private fun rememberDrawablePainter(drawable: android.graphics.drawable.Drawable): androidx.compose.ui.graphics.painter.Painter {
    return remember(drawable) {
        object : androidx.compose.ui.graphics.painter.Painter() {
            override val intrinsicSize: androidx.compose.ui.geometry.Size
                get() = androidx.compose.ui.geometry.Size(
                    drawable.intrinsicWidth.toFloat(),
                    drawable.intrinsicHeight.toFloat(),
                )

            override fun androidx.compose.ui.graphics.drawscope.DrawScope.onDraw() {
                drawable.setBounds(0, 0, size.width.toInt(), size.height.toInt())
                drawable.draw(drawContext.canvas.nativeCanvas)
            }
        }
    }
}

@Composable
private fun HistorySection(
    items: List<GifResult>,
    total: Int,
    hasMore: Boolean,
    onOpen: (GifResult) -> Unit,
    onDelete: (GifResult) -> Unit,
    onClear: () -> Unit,
    onOpenAll: () -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最近转换",
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "共 $total 条",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpenAll,
                colors = ButtonDefaults.textButtonColors(contentColor = Accent),
            ) {
                Text("查看全部", style = MaterialTheme.typography.labelSmall)
            }
            TextButton(
                onClick = onClear,
                colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary),
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("清空", style = MaterialTheme.typography.labelSmall)
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Only the newest few live inline: each extra row is content that
            // would shift the GIF area when a conversion inserts one.
            items.forEach { item ->
                HistoryRow(item, onOpen = { onOpen(item) }, onDelete = { onDelete(item) })
            }
            if (hasMore) {
                TextButton(
                    onClick = onOpenAll,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary),
                ) {
                    Text(
                        "还有 ${total - items.size} 条，查看全部记录",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

/**
 * The complete record list, as its own screen layer.
 *
 * It scrolls with a [LazyColumn] because the list can be a hundred rows, and it
 * hosts the keep-limit control so "how many do I keep" sits next to the thing
 * it governs.
 */
@Composable
private fun HistoryPage(
    items: List<GifResult>,
    keepLimit: Int,
    onBack: () -> Unit,
    onOpen: (GifResult) -> Unit,
    onDelete: (GifResult) -> Unit,
    onClear: () -> Unit,
    onKeepLimitChange: (Int) -> Unit,
) {
    // Back closes the page rather than leaving the app.
    BackHandler(onBack = onBack)

    Column(
        Modifier
            .fillMaxSize()
            .background(Ink)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = TextPrimary)
            }
            Text(
                "最近转换",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
            )
            Spacer(Modifier.weight(1f))
            if (items.isNotEmpty()) {
                TextButton(
                    onClick = onClear,
                    colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary),
                ) {
                    Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("清空", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 18.dp,
                end = 18.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                KeepLimitCard(
                    limit = keepLimit,
                    stored = items.size,
                    onChange = onKeepLimitChange,
                )
                Spacer(Modifier.height(10.dp))
            }

            if (items.isEmpty()) {
                item {
                    SectionCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                "还没有转换记录",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "转换完成的 GIF 会先留在这里，保存前随时可以回来预览。",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary,
                            )
                        }
                    }
                }
            }

            items(items, key = { it.filePath }) { item ->
                HistoryRow(
                    item = item,
                    onOpen = { onOpen(item) },
                    onDelete = { onDelete(item) },
                    showChevron = true,
                )
            }
        }
    }
}

/** Stepper for how many records to keep; takes effect immediately. */
@Composable
private fun KeepLimitCard(limit: Int, stored: Int, onChange: (Int) -> Unit) {
    SectionCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "保留记录数",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                    )
                    Text(
                        "当前 $stored 条 · 超出后自动删除最旧的记录和文件",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StepButton(
                        label = "−",
                        description = "减少",
                        enabled = limit > HistoryLimits.MIN,
                        onClick = { onChange(limit - HistoryLimits.STEP) },
                    )
                    Text(
                        "$limit",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        modifier = Modifier.widthIn(min = 44.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    StepButton(
                        label = "+",
                        description = "增加",
                        enabled = limit < HistoryLimits.MAX,
                        onClick = { onChange(limit + HistoryLimits.STEP) },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "可设 ${HistoryLimits.MIN}–${HistoryLimits.MAX} 条，只保留最近的记录以节省空间。",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.7f),
            )
        }
    }
}

@Composable
private fun StepButton(
    label: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) SurfaceHigh else SurfaceHigh.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = if (enabled) TextPrimary else TextSecondary.copy(alpha = 0.4f),
        )
    }
}

@Composable
private fun HistoryRow(
    item: GifResult,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    showChevron: Boolean = false,
) {
    val formatted = remember(item.createdAt) {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(item.createdAt))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Surface)
            .clickable(onClick = onOpen)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 46.dp, height = 46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(SurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            val thumb = remember(item.thumbPath) {
                item.thumbPath?.let { path ->
                    runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
                }
            }
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                MediaPlaceholder(Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "@${item.authorHandle.ifBlank { "未知" }}",
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${item.sizeLabel} · ${item.dimensionLabel} · $formatted",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, contentDescription = "删除", tint = TextSecondary.copy(alpha = 0.6f), modifier = Modifier.size(16.dp))
        }
        if (showChevron) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = TextSecondary.copy(alpha = 0.5f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun FooterNote(onProbe: () -> Unit, onOpenHistory: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(color = Outline.copy(alpha = 0.4f))
        Spacer(Modifier.height(12.dp))
        Text(
            "保存后 GIF 在 Pictures/XGif，任何 App 都能直接取用。",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary.copy(alpha = 0.7f),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "请尊重原作者版权，仅用于个人收藏与分享。",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary.copy(alpha = 0.5f),
        )
        Spacer(Modifier.height(8.dp))
        Row {
            Text(
                "转换记录",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.55f),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenHistory)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Text(
                "·",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.3f),
                modifier = Modifier.padding(vertical = 4.dp),
            )
            Text(
                "解码自检",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.55f),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onProbe)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}
