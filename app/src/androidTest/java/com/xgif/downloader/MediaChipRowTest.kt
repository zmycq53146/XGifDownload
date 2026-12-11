package com.xgif.downloader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xgif.downloader.core.TweetMedia
import com.xgif.downloader.ui.MediaChipRow
import com.xgif.downloader.ui.MediaChipRowTestTag
import com.xgif.downloader.ui.theme.XGifTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A post can carry more than four animations. The strip below the preview used
 * to be a plain Row, so every chip past the fourth was laid out beyond the card
 * and could not be reached; this test drives a real horizontal drag and expects
 * the last chip to come into view.
 */
@RunWith(AndroidJUnit4::class)
class MediaChipRowTest {

    @get:Rule
    val rule = createComposeRule()

    private fun media(count: Int): List<TweetMedia> = (1..count).map { i ->
        TweetMedia(
            url = "https://video.twimg.com/animated/$i.mp4",
            thumbnailUrl = null,
            type = "gif",
            width = 240,
            height = 240,
            durationMs = 4_000L,
        )
    }

    @Test
    fun sixChipsCanBeSwipedToTheLastOne() {
        rule.setContent {
            XGifTheme {
                // Narrower than six 62dp chips plus their gaps, so the strip
                // starts out with the tail off-screen.
                Box(Modifier.width(240.dp)) {
                    MediaChipRow(media = media(6), selectedIndex = 0, onSelect = {})
                }
            }
        }

        rule.onNodeWithText("#1").assertIsDisplayed()
        rule.onNodeWithText("#6").assertDoesNotExist()

        rule.onNodeWithTag(MediaChipRowTestTag).performTouchInput { swipeLeft() }
        rule.onNodeWithText("#6").assertIsDisplayed()
    }

    @Test
    fun aChipRevealedByScrollingIsStillTappable() {
        var picked = -1
        rule.setContent {
            XGifTheme {
                Box(Modifier.width(240.dp)) {
                    MediaChipRow(
                        media = media(6),
                        selectedIndex = 0,
                        onSelect = { picked = it },
                    )
                }
            }
        }

        val row = rule.onNodeWithTag(MediaChipRowTestTag)
        row.performTouchInput { swipeLeft() }
        row.performTouchInput { swipeLeft() }

        rule.onNodeWithText("#6").performClick()
        rule.runOnIdle {
            assertEquals("tapping #6 must select the sixth media item", 5, picked)
        }
    }
}
