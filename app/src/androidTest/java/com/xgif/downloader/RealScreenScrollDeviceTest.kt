package com.xgif.downloader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xgif.downloader.core.FpsTier
import com.xgif.downloader.core.GifResult
import com.xgif.downloader.core.SourceProfile
import com.xgif.downloader.core.TweetInfo
import com.xgif.downloader.core.TweetMedia
import com.xgif.downloader.ui.MainScreen
import com.xgif.downloader.ui.UiState
import com.xgif.downloader.ui.theme.XGifTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression test for 「点了转换为 GIF，GIF 生成区域被最近转换列表顶走」.
 *
 * It drives the real [MainScreen] through the reported sequence — a ready page
 * with recent conversions below it, scrolled down to reach the convert button,
 * then 转换为 GIF — and asserts the GIF area is actually on screen afterwards.
 *
 * `assertIsDisplayed()` is the meaningful check here: it fails when the node is
 * laid out but scrolled out of the viewport, which is exactly the symptom.
 */
@RunWith(AndroidJUnit4::class)
class RealScreenScrollDeviceTest {

    @get:Rule
    val compose = createComposeRule()

    private fun historyEntry(index: Int) = GifResult(
        filePath = "/nonexistent/history_$index.gif",
        thumbPath = null,
        width = 96,
        height = 96,
        frames = 8,
        bytes = 12_000,
        durationMs = 640,
        sourceUrl = "https://x.com/test/status/900$index",
        tweetId = "900$index",
        authorHandle = "user$index",
        createdAt = 1_700_000_000_000L + index,
    )

    private fun readyState(phase: UiState.Phase, historyCount: Int) = UiState(
        urlInput = "https://x.com/someone/status/123",
        phase = phase,
        tweet = TweetInfo(
            id = "123",
            authorName = "Someone",
            authorHandle = "someone",
            avatarUrl = null,
            text = "一条用来撑高页面的测试推文",
            media = listOf(
                TweetMedia(
                    url = "https://video.twimg.com/x/clip.mp4",
                    thumbnailUrl = null,
                    type = "gif",
                    width = 360,
                    height = 372,
                    durationMs = 6_000,
                ),
            ),
        ),
        source = SourceProfile(width = 360, height = 372, fps = 15.0, durationMs = 6_000),
        maxWidth = 360,
        fpsTier = FpsTier.F15,
        progress = if (phase == UiState.Phase.Converting) 0.2f else 0f,
        progressLabel = if (phase == UiState.Phase.Converting) "正在下载原片…" else "",
        stepIndex = if (phase == UiState.Phase.Converting) 1 else 0,
        history = (1..historyCount).map { historyEntry(it) },
    )

    private fun setScreen(state: () -> UiState, onConvert: () -> Unit) {
        compose.setContent {
            XGifTheme {
                MainScreen(
                    state = state(),
                    onUrlChange = {},
                    onSubmit = {},
                    onPaste = {},
                    onPreset = {},
                    onResolution = {},
                    onFps = {},
                    onConvert = onConvert,
                    onCancel = {},
                    onSelectMedia = {},
                    onShareResult = {},
                    onSave = {},
                    onCopyLink = {},
                    onReset = {},
                    onDismissError = {},
                    onDeleteHistory = {},
                    onClearHistory = {},
                    onOpenHistory = {},
                    onDismissHistoryPreview = {},
                    onSaveHistoryItem = {},
                    onShareHistoryItem = {},
                    onReopenHistory = {},
                    onBackToSettings = {},
                    onToastShown = {},
                    onProbeDecoding = {},
                    onDismissDebug = {},
                    onOpenHistoryPage = {},
                    onCloseHistoryPage = {},
                    onSetKeepLimit = {},
                )
            }
        }
    }

    @Test
    fun convertingKeepsTheGifAreaOnScreen() {
        var phase by mutableStateOf(UiState.Phase.Ready)

        setScreen(
            state = { readyState(phase, historyCount = 5) },
            onConvert = { phase = UiState.Phase.Converting },
        )

        // Scroll to 转换为 GIF — that is where the user is standing when they
        // tap it, with the history list filling the screen below.
        compose.onNodeWithText("转换为 GIF").performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithText("转换为 GIF").performClick()

        // The progress card is the GIF generation area in this phase; it must
        // be visible, not scrolled past by the history list.
        compose.waitForIdle()
        compose.waitForIdle()
        compose.onNodeWithText("正在下载原片…").assertIsDisplayed()
    }

    @Test
    fun doneKeepsTheResultOnScreenWithANewHistoryRowInserted() {
        var phase by mutableStateOf(UiState.Phase.Ready)

        setScreen(
            state = {
                val base = readyState(phase, historyCount = 5)
                if (phase == UiState.Phase.Done) base.copy(result = historyEntry(0)) else base
            },
            onConvert = { phase = UiState.Phase.Done },
        )

        compose.onNodeWithText("转换为 GIF").performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithText("转换为 GIF").performClick()

        compose.waitForIdle()
        compose.waitForIdle()
        // 转换完成 is the result card header — the GIF area in the done phase.
        compose.onNodeWithText("转换完成").assertIsDisplayed()
    }
}
