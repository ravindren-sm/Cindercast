package io.github.ravindren_sm.cindercast.ui

import android.content.Context
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.cindercast.data.SearchResults
import io.github.ravindren_sm.cindercast.data.TitleGroup
import io.github.ravindren_sm.cindercast.ui.screens.SearchPhase
import io.github.ravindren_sm.cindercast.profiles.ContinueItems
import io.github.ravindren_sm.cindercast.profiles.ContinueTile
import io.github.ravindren_sm.cindercast.profiles.Kinds
import io.github.ravindren_sm.cindercast.profiles.ProfileRepository
import io.github.ravindren_sm.cindercast.profiles.RoomHistoryRecorder
import io.github.ravindren_sm.cindercast.profiles.db.CindercastDb
import io.github.ravindren_sm.cindercast.profiles.db.HistoryEntity
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import io.github.ravindren_sm.cindercast.provider.VodItem
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.screens.HomeScreen
import io.github.ravindren_sm.cindercast.ui.screens.SearchScreen
import io.github.ravindren_sm.cindercast.ui.screens.SearchState
import io.github.ravindren_sm.cindercast.ui.screens.continueFocusId
import io.github.ravindren_sm.cindercast.ui.screens.searchChannelFocusId
import io.github.ravindren_sm.cindercast.ui.screens.searchMovieFocusId
import io.github.ravindren_sm.cindercast.ui.screens.searchShowFocusId
import io.github.ravindren_sm.cindercast.ui.theme.CindercastTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w1920dp-h1080dp-land-mdpi")
class SearchLayoutAndLiveContinueTest {

    @get:Rule
    val rule = createComposeRule()

    private val dbs = mutableListOf<CindercastDb>()

    @After
    fun tearDown() {
        dbs.forEach { it.close() }
    }

    @Test
    fun `SearchScreen stacks Channels, Movies, Shows, and Similar vertically with zero overlap`() {
        val ch = LiveChannel("c1", "10", "Harry News HD", "ffmpeg http://127.0.0.1/c1")
        val mov = VodItem("m1", "Harry Potter", false, false, false, "ffmpeg http://127.0.0.1/m1", emptyList())
        val show = VodItem("s1", "Harry Potter: Wizards of Baking", true, false, false, null, emptyList())
        val sim = VodItem("m2", "Fantastic Beasts", false, false, false, "ffmpeg http://127.0.0.1/m2", emptyList())
        val results = SearchResults(
            movies = listOf(TitleGroup(mov, listOf(mov))),
            shows = listOf(TitleGroup(show, listOf(show))),
            channels = listOf(ch),
            similar = listOf(TitleGroup(sim, listOf(sim))),
        )
        val state = SearchState().apply {
            query = "harry potter"
            shown = results
            shownKey = "harry potter\u0001"
            phase = SearchPhase.Done(results)
        }
        val memory = FocusMemory()

        rule.setContent {
            CindercastTheme {
                SearchScreen(
                    state = state,
                    portalUrl = "http://127.0.0.1/",
                    memory = memory,
                    connected = true,
                    isFavoriteVod = { false },
                    isFavoriteChannel = { false },
                    onOpenChannel = {},
                    onOpenMovie = {},
                    onOpenShow = {},
                    onPickSuggestion = {},
                    onEnableIndex = {},
                    onPauseIndex = {},
                    onFiltersChange = {},
                    onSaveDefaultFilters = {},
                )
            }
        }

        rule.waitForIdle()
        val chCardBounds = rule.onNodeWithTag(searchChannelFocusId(0)).getUnclippedBoundsInRoot()
        val moviesHeadingBounds = rule.onNodeWithText("Movies").getUnclippedBoundsInRoot()
        val movieCardBounds = rule.onNodeWithTag(searchMovieFocusId(0)).getUnclippedBoundsInRoot()
        val showsHeadingBounds = rule.onNodeWithText("Shows").getUnclippedBoundsInRoot()
        val showCardBounds = rule.onNodeWithTag(searchShowFocusId(0)).getUnclippedBoundsInRoot()

        assertTrue(
            "Channels card bottom (${chCardBounds.bottom}) must be <= Movies heading top (${moviesHeadingBounds.top})",
            chCardBounds.bottom <= moviesHeadingBounds.top,
        )
        assertTrue(
            "Movies heading bottom (${moviesHeadingBounds.bottom}) must be <= first movie card top (${movieCardBounds.top})",
            moviesHeadingBounds.bottom <= movieCardBounds.top,
        )
        assertTrue(
            "Movie card bottom (${movieCardBounds.bottom}) must be <= Shows heading top (${showsHeadingBounds.top})",
            movieCardBounds.bottom <= showsHeadingBounds.top,
        )
        assertTrue(
            "Shows heading bottom (${showsHeadingBounds.bottom}) must be <= first show card top (${showCardBounds.top})",
            showsHeadingBounds.bottom <= showCardBounds.top,
        )
    }

    @Test
    fun `ContinueItems maps CHANNEL history rows as Live and deduplicates by channel id`() {
        val rows = listOf(
            HistoryEntity(1L, "live/42", Kinds.CHANNEL, "42", "ESPN HD", "NFL Live · Ch 42", null, 15_000L, 0L, false, 200L, "cmd-42"),
            HistoryEntity(1L, "live/42", Kinds.CHANNEL, "42", "ESPN HD", "Pre-Game · Ch 42", null, 15_000L, 0L, false, 100L, "cmd-42"),
            HistoryEntity(1L, "mov1", Kinds.MOVIE, "mov1", "Solaris", null, null, 300_000L, 1_800_000L, false, 150L, "cmd-m1"),
        )
        val tiles = ContinueItems.from(rows)
        assertEquals(2, tiles.size)
        val live = tiles[0]
        assertEquals(Kinds.CHANNEL, live.kind)
        assertEquals(0f, live.progress, 0.001f)
        assertEquals("Live", live.timeLeft)
        assertFalse(live.completed)
        assertEquals("NFL Live · Ch 42", live.subtitle)
    }

    @Test
    fun `HomeScreen renders Live TV tile with LIVE badge and Menu omits Mark as watched`() {
        val memory = FocusMemory()
        val liveTile = ContinueTile(
            resumeKey = "live/42",
            kind = Kinds.CHANNEL,
            titleId = "42",
            title = "US | ESPN HD",
            subtitle = "Monday Night Football · Ch 42",
            posterUri = null,
            playCmd = "cmd-42",
            progress = 0f,
            timeLeft = "Live",
            positionMs = 15_000L,
            completed = false,
            isUpNext = false,
        )
        rule.setContent {
            CindercastTheme {
                HomeScreen(
                    continueTiles = listOf(liveTile),
                    recentTiles = emptyList(),
                    favoriteChannels = emptyList(),
                    onOpenFavoriteChannel = {},
                    pinnedRows = emptyList(),
                    onOpenPinnedTitle = {},
                    onOpenPinnedChannel = { _, _, _ -> },
                    portalUrl = "http://127.0.0.1/",
                    memory = memory,
                    onResume = {},
                    onDoor = {},
                    onTileAction = { _, _ -> },
                )
            }
        }

        rule.onNodeWithText("LIVE").assertIsDisplayed()
        rule.onNodeWithText("Monday Night Football · Ch 42").assertIsDisplayed()
        rule.onNodeWithText("Live").assertIsDisplayed()

        rule.runOnUiThread { memory.tryFocus(continueFocusId(0)) }
        rule.onNodeWithTag(continueFocusId(0)).performKeyInput { pressKey(Key.Menu) }
        rule.onNodeWithText("Remove from Home").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("Mark as watched").fetchSemanticsNodes().isEmpty())
        assertTrue(rule.onAllNodesWithText("Seasons & episodes").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `RoomHistoryRecorder recordLive persists and updates programme subtitle in Room`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CindercastDb::class.java)
            .allowMainThreadQueries()
            .build()
        dbs += db
        val repo = ProfileRepository(db, nowMillis = { 1_700_000_000_000L })
        val profile = repo.ensureDefaultProfile()
        val recorder = RoomHistoryRecorder(repo, { profile.id }, this)
        val ch = LiveChannel("77", "77", "TNT HD", "ffmpeg http://127.0.0.1/77")

        suspend fun awaitRow(expectedSubtitle: String): HistoryEntity {
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline) {
                val row = repo.continueWatching(profile.id).singleOrNull()
                if (row != null && row.subtitle == expectedSubtitle) return row
                delay(15L)
            }
            return repo.continueWatching(profile.id).single()
        }

        recorder.recordLive(ch, "NBA Tip-Off")
        val first = awaitRow("NBA Tip-Off · Ch 77")
        assertEquals("live/77", first.resumeKey)
        assertEquals(Kinds.CHANNEL, first.kind)
        assertEquals(0L, first.durationMs)
        assertFalse(first.completed)
        assertEquals("NBA Tip-Off · Ch 77", first.subtitle)

        recorder.recordLive(ch, "Lakers vs Celtics")
        val updated = awaitRow("Lakers vs Celtics · Ch 77")
        assertEquals("Lakers vs Celtics · Ch 77", updated.subtitle)
    }
}
