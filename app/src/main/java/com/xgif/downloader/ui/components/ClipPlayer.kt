package com.xgif.downloader.ui.components

import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.xgif.downloader.R
import com.xgif.downloader.ui.theme.Ink
import com.xgif.downloader.ui.theme.TextSecondary
import java.io.File

/**
 * Plays the downloaded original clip, looping, muted.
 *
 * This is the preview: the file X served is decoded by ExoPlayer and shown
 * as-is, so nothing has to be extracted before the user can look at it. That
 * matters twice over — there is no multi-second 抽帧 wait between 下载 and
 * 预览 any more, and ExoPlayer ships its own MP4 extractor, so it does not care
 * about the `ctts` container quirk that breaks the platform parsers on some
 * devices (see Mp4Remuxer).
 *
 * The clip is muted because the output is a GIF: what is on screen is what the
 * GIF will contain, and audio would only surprise the user mid-page.
 */
@Composable
fun ClipPlayer(
    file: File,
    modifier: Modifier = Modifier,
    onVideoSize: (Int, Int) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val key = "${file.path}@${file.lastModified()}"

    val player = remember(key) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            playWhenReady = true
            prepare()
        }
    }

    var playing by remember(player) { mutableStateOf(true) }
    var buffering by remember(player) { mutableStateOf(true) }
    var failure by remember(player) { mutableStateOf<String?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    onVideoSize(videoSize.width, videoSize.height)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                failure = error.message ?: error.errorCodeName
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    // Leaving the app must not leave a decoder running in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        var wasPlaying = player.playWhenReady
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    wasPlaying = player.playWhenReady
                    player.pause()
                }
                Lifecycle.Event.ON_START -> if (wasPlaying) player.play()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier
            .background(Ink)
            .clickable(enabled = failure == null) {
                if (player.isPlaying) player.pause() else player.play()
            },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx -> TextureView(ctx) },
            update = { view ->
                // setVideoTextureView clears and re-attaches the surface, which
                // would flicker on every recomposition; attach exactly once.
                if (view.getTag(R.id.clip_player_view) != player) {
                    view.setTag(R.id.clip_player_view, player)
                    player.setVideoTextureView(view)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        when {
            failure != null -> Column(
                Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "这台设备无法播放这段原片",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextSecondary,
                )
                Text(
                    "仍然可以尝试转换为 GIF。",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                )
            }

            buffering -> BrandSpinner(28.dp)

            !playing -> Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = "播放",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}
