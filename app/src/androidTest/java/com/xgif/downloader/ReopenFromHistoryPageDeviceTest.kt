package com.xgif.downloader

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xgif.downloader.core.GifResult
import com.xgif.downloader.data.HistoryStore
import com.xgif.downloader.ui.MainScreen
import com.xgif.downloader.ui.MainViewModel
import com.xgif.downloader.ui.theme.XGifTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Regression test for 「在全量记录页点『重新解析这条推文』像没反应」.
 *
 * The解析 did run, but the full-history page stayed on top of it, so the user
 * only saw anything after backing out by hand. This drives the real
 * [MainViewModel] and the real [MainScreen] — the same wiring `MainActivity`
 * uses — and asserts that tapping the button returns to the main screen with
 * the history page gone.
 */
@RunWith(AndroidJUnit4::class)
class ReopenFromHistoryPageDeviceTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var store: HistoryStore
    private lateinit var viewModel: MainViewModel
    private val seeded = mutableListOf<File>()

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun seedHistory() {
        store = HistoryStore(app)
        store.clear()

        val dir = store.gifDir()
        repeat(2) { i ->
            val gif = File(dir, "reopen_test_$i.gif").apply { writeBytes(ByteArray(32) { i.toByte() }) }
            seeded += gif
            store.add(
                GifResult(
                    filePath = gif.absolutePath,
                    thumbPath = null,
                    width = 96,
                    height = 96,
                    frames = 4,
                    bytes = gif.length(),
                    durationMs = 320,
                    // A real, parseable post URL — reopen depends on it, and
                    // the parser requires a 5-25 digit status id.
                    sourceUrl = "https://x.com/reopen$i/status/30000000000000$i",
                    tweetId = "30000000000000$i",
                    authorHandle = "reopen$i",
                    createdAt = System.currentTimeMillis() + i,
                ),
            )
        }
        viewModel = MainViewModel(app)
    }

    @After
    fun cleanUp() {
        store.clear()
        seeded.forEach { runCatching { it.delete() } }
    }

    @Test
    fun tappingReopenClosesThePageAndReturnsToTheMainScreen() {
        compose.setContent {
            XGifTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                MainScreen(
                    state = state,
                    onUrlChange = viewModel::onUrlChanged,
                    onSubmit = viewModel::submit,
                    onPaste = {},
                    onPreset = viewModel::selectPreset,
                    onResolution = viewModel::selectResolution,
                    onFps = viewModel::selectFps,
                    onConvert = viewModel::convert,
                    onCancel = viewModel::convert,
                    onSelectMedia = viewModel::selectMedia,
                    onShareResult = {},
                    onSave = viewModel::saveResult,
                    onCopyLink = viewModel::copyLink,
                    onReset = viewModel::reset,
                    onDismissError = viewModel::dismissError,
                    onDeleteHistory = viewModel::deleteHistoryItem,
                    onClearHistory = viewModel::clearHistory,
                    onOpenHistory = viewModel::openHistoryItem,
                    onDismissHistoryPreview = viewModel::dismissHistoryPreview,
                    onSaveHistoryItem = viewModel::saveHistoryItem,
                    onShareHistoryItem = {},
                    onReopenHistory = viewModel::reopenHistoryPost,
                    onBackToSettings = viewModel::backToSettings,
                    onToastShown = viewModel::consumeToast,
                    onProbeDecoding = {},
                    onDismissDebug = viewModel::dismissDebugReport,
                    onOpenHistoryPage = viewModel::openHistoryPage,
                    onCloseHistoryPage = viewModel::closeHistoryPage,
                    onSetKeepLimit = viewModel::setHistoryKeepLimit,
                )
            }
        }

        // Open the full-history page.
        viewModel.openHistoryPage()
        compose.waitForIdle()
        compose.onNodeWithText("保留记录数").assertIsDisplayed()

        // Open one record's preview sheet — the same call a row's click makes —
        // while the page is still on top. That is the state the report is
        // about: sheet over page over main screen.
        viewModel.openHistoryItem(store.load().first())
        compose.waitForIdle()
        compose.onNodeWithText("重新解析这条推文").performClick()
        compose.waitForIdle()

        // Both layers must be gone and the main screen back on top.
        compose.onNodeWithText("保留记录数").assertDoesNotExist()
        compose.onNodeWithText("重新解析这条推文").assertDoesNotExist()
        compose.onNodeWithText("推文链接").assertIsDisplayed()

        assertFalse(
            "full-history page must close when re-parsing",
            viewModel.state.value.historyPageOpen,
        )
        assertFalse(
            "preview sheet must close when re-parsing",
            viewModel.state.value.historyPreview != null,
        )
    }
}
