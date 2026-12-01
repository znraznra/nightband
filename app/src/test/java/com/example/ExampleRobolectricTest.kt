package com.example

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.BatteryMonitor
import com.example.data.db.RadioDatabase
import com.example.data.db.StationEntity
import com.example.data.network.RadioRepository
import com.example.service.RadioPlayerService
import com.example.service.SharedPlayerManager
import com.example.ui.components.StationCard
import com.example.ui.theme.MyApplicationTheme
import com.example.widget.NightbandWidgetProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `app name is Nightband`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Nightband", appName)
    }

    @Test
    fun `shared player manager returns single shared ExoPlayer instance`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = SharedPlayerManager.getOrCreatePlayer(context)
        val second = SharedPlayerManager.getOrCreatePlayer(context)
        assertSame(first, second)
        SharedPlayerManager.releasePlayer()
    }

    @Test
    fun `radio player service starts and handles play pause stop without crashing`() {
        val controller = Robolectric.buildService(RadioPlayerService::class.java).create()
        val service = controller.get()

        val playIntent = Intent(service, RadioPlayerService::class.java).apply {
            action = RadioPlayerService.ACTION_PLAY
            putExtra(RadioPlayerService.EXTRA_STREAM_URL, "https://stream.example.org/night.mp3")
            putExtra(RadioPlayerService.EXTRA_FALLBACK_URL, "http://stream.example.org/night.mp3")
            putExtra(RadioPlayerService.EXTRA_STATION_NAME, "Nightband Test FM")
            putExtra(RadioPlayerService.EXTRA_STATION_COUNTRY, "US")
        }
        service.onStartCommand(playIntent, 0, 1)

        val pauseIntent = Intent(service, RadioPlayerService::class.java).apply {
            action = RadioPlayerService.ACTION_PAUSE
        }
        service.onStartCommand(pauseIntent, 0, 2)

        val stopIntent = Intent(service, RadioPlayerService::class.java).apply {
            action = RadioPlayerService.ACTION_STOP
        }
        service.onStartCommand(stopIntent, 0, 3)

        controller.destroy()
    }

    @Test
    fun `one-shot search and room cache cleanup preserve favorite and recent state`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, RadioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.radioDao()
        val repo = RadioRepository(db, dao)

        val station = StationEntity(
            stationuuid = "uuid-1",
            name = "Midnight Jazz",
            url = "https://example.org/jazz",
            urlResolved = "https://example.org/jazz",
            tags = "jazz,night",
            country = "US",
            codec = "AAC",
            bitrate = 128
        )
        dao.upsertPreservingUserState(listOf(station))
        dao.updateFavorite("uuid-1", true)
        dao.markAsRecent("uuid-1", 12345L)

        // Simulate re-syncing the same station with updated metadata
        dao.upsertPreservingUserState(
            listOf(station.copy(name = "Midnight Jazz HD", bitrate = 192, isFavorite = false, isRecent = false))
        )

        val matches = repo.searchLocalStationsOneShot("Jazz")
        assertEquals(1, matches.size)
        assertEquals("Midnight Jazz HD", matches.first().name)
        assertTrue(matches.first().isFavorite)
        assertTrue(matches.first().isRecent)

        repo.clearRoomQueryCache()

        val saved = dao.getFavoriteStations().first()
        assertEquals(1, saved.size)
        assertEquals(12345L, saved.first().lastPlayedTimestamp)
        db.close()
    }

    @Test
    fun `battery monitor and widget provider update cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val status = BatteryMonitor.updateMetrics(context, isAudioPlaying = true)
        assertTrue(status.drainRateText.isNotBlank())

        val widgetProvider = NightbandWidgetProvider()
        widgetProvider.onUpdate(context, AppWidgetManager.getInstance(context), intArrayOf(1))
    }

    @Test
    fun `station card long press opens context menu with favorite and share actions`() {
        var favoriteClicked = false
        val station = StationEntity(
            stationuuid = "uuid-ctx",
            name = "Ambient Sleep Radio",
            url = "https://example.org/ambient",
            urlResolved = "https://example.org/ambient",
            tags = "ambient,sleep",
            country = "DE",
            codec = "MP3",
            bitrate = 128,
            isFavorite = false
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                StationCard(
                    station = station,
                    onPlay = {},
                    onFavorite = { favoriteClicked = true }
                )
            }
        }

        composeTestRule.onNodeWithTag("station_card_uuid-ctx").performTouchInput {
            longClick()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("station_context_menu").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add to favorites").assertIsDisplayed()
        composeTestRule.onNodeWithText("Share station URL").assertIsDisplayed()

        composeTestRule.onNodeWithTag("context_menu_favorite").performClick()
        composeTestRule.waitForIdle()
        assertTrue(favoriteClicked)
    }
}
