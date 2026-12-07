package com.xgif.downloader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xgif.downloader.core.TweetUrlParser
import com.xgif.downloader.ui.MainScreen
import com.xgif.downloader.ui.MainViewModel
import com.xgif.downloader.ui.theme.XGifTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // A launch from a share sheet or a tapped x.com link arrives here.
        extractUrl(intent)?.let { viewModel.handleIncomingUrl(it) }

        setContent {
            XGifTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                val context = this
                val clipboard = remember { getSystemService(android.content.ClipboardManager::class.java) }

                MainScreen(
                    state = state,
                    onUrlChange = viewModel::onUrlChanged,
                    onSubmit = viewModel::submit,
                    onPaste = {
                        val text = clipboard?.primaryClip
                            ?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                        viewModel.pasteFromClipboard(text)
                    },
                    onPreset = viewModel::selectPreset,
                    onResolution = viewModel::selectResolution,
                    onFps = viewModel::selectFps,
                    onConvert = viewModel::convert,
                    onCancel = viewModel::convert,
                    onSelectMedia = viewModel::selectMedia,
                    onShareResult = { viewModel.shareResult { startActivity(it) } },
                    onSave = viewModel::saveResult,
                    onCopyLink = viewModel::copyLink,
                    onReset = viewModel::reset,
                    onDismissError = viewModel::dismissError,
                    onDeleteHistory = viewModel::deleteHistoryItem,
                    onClearHistory = viewModel::clearHistory,
                    onOpenHistory = viewModel::openHistoryItem,
                    onDismissHistoryPreview = viewModel::dismissHistoryPreview,
                    onSaveHistoryItem = viewModel::saveHistoryItem,
                    onShareHistoryItem = { item -> viewModel.shareItem(item) { startActivity(it) } },
                    onReopenHistory = viewModel::reopenHistoryPost,
                    onBackToSettings = viewModel::backToSettings,
                    onToastShown = viewModel::consumeToast,
                    onProbeDecoding = viewModel::probeDecoding,
                    onDismissDebug = viewModel::dismissDebugReport,
                    onOpenHistoryPage = viewModel::openHistoryPage,
                    onCloseHistoryPage = viewModel::closeHistoryPage,
                    onSetKeepLimit = viewModel::setHistoryKeepLimit,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractUrl(intent)?.let { viewModel.onNewIntentUrl(it) }
    }

    /** Pulls a post URL out of ACTION_SEND or ACTION_VIEW intents. */
    private fun extractUrl(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                TweetUrlParser.parse(text)?.let { text }
            }
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
    }
}
