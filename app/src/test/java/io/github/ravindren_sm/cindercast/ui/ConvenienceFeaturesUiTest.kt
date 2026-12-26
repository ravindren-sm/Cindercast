package io.github.ravindren_sm.cindercast.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import io.github.ravindren_sm.cindercast.data.CatalogEpisodeBrowser
import io.github.ravindren_sm.cindercast.data.CatalogResult
import io.github.ravindren_sm.cindercast.data.EpisodeRef
import io.github.ravindren_sm.cindercast.data.LivePlayback
import io.github.ravindren_sm.cindercast.data.NextEpisodeLogic
import io.github.ravindren_sm.cindercast.data.PagedChannels
import io.github.ravindren_sm.cindercast.data.PlayTarget
import io.github.ravindren_sm.cindercast.data.PortalSession
import io.github.ravindren_sm.cindercast.data.ResumeStore
import io.github.ravindren_sm.cindercast.data.SeasonRef
import io.github.ravindren_sm.cindercast.data.SessionStatus
import io.github.ravindren_sm.cindercast.data.VideoZoomMode
import io.github.ravindren_sm.cindercast.data.VodCatalog
import io.github.ravindren_sm.cindercast.data.VodPlayback
import io.github.ravindren_sm.cindercast.profiles.ContinueTile
import io.github.ravindren_sm.cindercast.provider.HttpProbe
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import io.github.ravindren_sm.cindercast.provider.PortalSettings
import io.github.ravindren_sm.cindercast.provider.RequestPacer
import io.github.ravindren_sm.cindercast.provider.SessionManager
import io.github.ravindren_sm.cindercast.provider.StalkerClient
import io.github.ravindren_sm.cindercast.provider.StalkerIdentity
import io.github.ravindren_sm.cindercast.provider.VodItem
import io.github.ravindren_sm.cindercast.ui.components.LIVE_LAST_CHANNEL_TAG
import io.github.ravindren_sm.cindercast.ui.components.TRACKS_FAVORITE_ID
import io.github.ravindren_sm.cindercast.ui.components.TRACKS_ZOOM_ID
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.screens.DETAIL_PLAY_ID
import io.github.ravindren_sm.cindercast.ui.screens.DETAIL_RESTART_ID
import io.github.ravindren_sm.cindercast.ui.screens.HomeScreen
import io.github.ravindren_sm.cindercast.ui.screens.LivePlayerScreen
import io.github.ravindren_sm.cindercast.ui.screens.MovieDetailScreen
import io.github.ravindren_sm.cindercast.ui.screens.PLAYER_SURFACE_ID
import io.github.ravindren_sm.cindercast.ui.screens.VOD_FAVORITE_BTN_ID
import io.github.ravindren_sm.cindercast.ui.screens.VOD_PREV_EPISODE_BTN_ID
import io.github.ravindren_sm.cindercast.ui.screens.VOD_QUICK_BAR_TAG
import io.github.ravindren_sm.cindercast.ui.screens.VOD_SKIP_INTRO_BTN_ID
import io.github.ravindren_sm.cindercast.ui.screens.VOD_SPEED_BTN_ID
import io.github.ravindren_sm.cindercast.ui.screens.VOD_ZOOM_BADGE_TAG
import io.github.ravindren_sm.cindercast.ui.screens.VOD_ZOOM_BTN_ID
import io.github.ravindren_sm.cindercast.ui.screens.VodPlayerScreen
import io.github.ravindren_sm.cindercast.ui.screens.continueFocusId
import io.github.ravindren_sm.cindercast.ui.theme.CindercastTheme
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w1920dp-h1080dp-land-mdpi")
class ConvenienceFeaturesUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val servers = mutableListOf<MockWebServer>()
    private val sessions = mutableListOf<PortalSession>()

    @After
    fun tearDown() {
        sessions.forEach { it.shutdown() }
        servers.forEach { runCatching { it.shutdown() } }
    }

    private fun startFakeServer(): MockWebServer {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.queryParameter("action")) {
                    "handshake" -> MockResponse().setResponseCode(200).setBody("""{"js":{"token":"tok"}}""")
                    "get_profile" -> MockResponse().setResponseCode(200).setBody("""{"js":{"status":0}}""")
                    "create_link" -> MockResponse().setResponseCode(200)
                        .setBody("""{"js":{"cmd":"ffmpeg http://127.0.0.1:9999/stream.m3u8","error":""}}""")
                    "get_ordered_list" -> {
                        val seasonId = url.queryParameter("season_id") ?: "0"
                        val episodeId = url.queryParameter("episode_id") ?: "0"
                        val body = when {
                            seasonId == "0" && episodeId == "0" -> """
                                {"js":{"total_items":2,"max_page_items":14,"data":[
                                  {"id":"s2","name":"Season 2","is_season":1,"is_series":0,"is_episode":0,"series":[]},
                                  {"id":"s1","name":"Season 1","is_season":1,"is_series":0,"is_episode":0,"series":[]}
                                ]}}
                            """.trimIndent()
                            seasonId == "s1" && episodeId == "0" -> """
                                {"js":{"total_items":2,"max_page_items":14,"data":[
                                  {"id":"e2","name":"Episode 2 - Drift","is_season":0,"is_series":0,"is_episode":1,"screenshot_uri":"/img/s1e2.jpg"},
                                  {"id":"e1","name":"Episode 1 - Spark","is_season":0,"is_series":0,"is_episode":1,"screenshot_uri":"/img/s1e1.jpg"}
                                ]}}
                            """.trimIndent()
                            seasonId == "s2" && episodeId == "0" -> """
                                {"js":{"total_items":1,"max_page_items":14,"data":[
                                  {"id":"e1","name":"Episode 1 - Ember","is_season":0,"is_series":0,"is_episode":1,"screenshot_uri":"/img/s2e1.jpg"}
                                ]}}
                            """.trimIndent()
                            episodeId != "0" -> """
                                {"js":{"total_items":1,"max_page_items":14,"data":[
                                  {"id":"f-${seasonId}-${episodeId}","name":"1080p","cmd":"ffmpeg http://127.0.0.1/${seasonId}-${episodeId}"}
                                ]}}
                            """.trimIndent()
                            else -> """{"js":{"total_items":0,"max_page_items":14,"data":[]}}"""
                        }
                        MockResponse().setResponseCode(200).setBody(body)
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"js":{"total_items":0,"max_page_items":14,"data":[]}}""")
                }
            }
        }
        server.start()
        servers += server
        return server
    }

    private fun fakeSession(server: MockWebServer): PortalSession {
        val portalUrl = server.url("/stalker_portal/c/").toString()
        val session = PortalSession(newManager = { settings ->
            SessionManager(
                StalkerClient(
                    settings.portalUrl,
                    settings.mac,
                    HttpProbe(RequestPacer(minIntervalMillis = 0L), 1_000_000),
                    StalkerIdentity.HONEST,
                ),
            )
        })
        sessions += session
        val valid = PortalSettings.validate(portalUrl, "00:1A:79:00:00:01") as PortalSettings.Result.Valid
        session.configure(valid.settings)
        session.onForeground()
        val deadline = System.currentTimeMillis() + 3_000L
        while (session.status !is SessionStatus.Ready && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        return session
    }

    private fun emptyResume(): ResumeStore = object : ResumeStore {
        override fun get(id: String): Long? = null
        override fun put(id: String, positionMillis: Long) {}
        override fun clear(id: String) {}
    }

    @Test
    fun `VideoZoomMode cycles and NextEpisodeLogic previous handles intra-season, cross-season, and S01E01`() {
        assertEquals(VideoZoomMode.ZOOM, VideoZoomMode.FIT.next())
        assertEquals(VideoZoomMode.FILL, VideoZoomMode.ZOOM.next())
        assertEquals(VideoZoomMode.FIT, VideoZoomMode.FILL.next())

        val s1 = SeasonRef(VodItem("s1", "Season 1", false, true, false, null, emptyList()))
        val s2 = SeasonRef(VodItem("s2", "Season 2", false, true, false, null, emptyList()))
        val s1e1 = EpisodeRef(VodItem("e1", "Episode 1", false, false, true, null, emptyList()))
        val s1e2 = EpisodeRef(VodItem("e2", "Episode 2", false, false, true, null, emptyList()))
        val s2e1 = EpisodeRef(VodItem("e1", "Episode 1", false, false, true, null, emptyList()))
        val map = mapOf("s1" to listOf(s1e2, s1e1), "s2" to listOf(s2e1))

        assertNull(NextEpisodeLogic.previous(listOf(s2, s1), "s1", "e1") { map[it.item.id] })

        val intra = NextEpisodeLogic.previous(listOf(s2, s1), "s1", "e2") { map[it.item.id] }!!
        assertEquals("s1", intra.season.item.id)
        assertEquals("e1", intra.episode.item.id)

        val cross = NextEpisodeLogic.previous(listOf(s2, s1), "s2", "e1") { map[it.item.id] }!!
        assertEquals("s1", cross.season.item.id)
        assertEquals("e2", cross.episode.item.id)

        val server = startFakeServer()
        val session = fakeSession(server)
        val browser = CatalogEpisodeBrowser(VodCatalog(session))
        val s2e1Target = PlayTarget(
            file = VodItem("f-s2-e1", "1080p", false, false, false, "ffmpeg http://127.0.0.1/s2e1", emptyList()),
            title = "Starlight: Episode 1 - Ember",
            resumeKey = "show1/s2/e1",
            kind = "EPISODE",
            titleId = "show1",
            subtitle = "Season 2 · Episode 1 - Ember",
            posterUri = "/img/show.jpg",
            historyTitle = "Starlight",
        )
        val prev = browser.findPrevious(s2e1Target)!!
        assertEquals("show1/s1/e2", prev.resumeKey)
        assertEquals("/img/s1e2.jpg", prev.posterUri)
    }

    @Test
    fun `MovieDetailScreen shows Resume and Start over when saved progress exists, plain Play otherwise`() {
        val movie = VodItem("m1", "Solaris", false, false, false, "ffmpeg http://127.0.0.1/m1", emptyList())
        val memory = FocusMemory()
        var startedOver = false

        rule.setContent {
            CindercastTheme {
                MovieDetailScreen(
                    item = movie,
                    portalUrl = "http://127.0.0.1/",
                    memory = memory,
                    onPlay = {},
                    savedPositionMs = 300_000L,
                    onStartOver = { startedOver = true },
                )
            }
        }

        rule.onNodeWithText("Resume 5:00").assertIsDisplayed()
        rule.onNodeWithText("Start over").assertIsDisplayed()
        rule.runOnUiThread { memory.tryFocus(DETAIL_RESTART_ID) }
        rule.onNodeWithTag(DETAIL_RESTART_ID).performKeyInput { pressKey(Key.DirectionCenter) }
        assertTrue(startedOver)
    }

    @Test
    fun `MovieDetailScreen without saved progress shows Play only`() {
        val movie = VodItem("m1", "Solaris", false, false, false, "ffmpeg http://127.0.0.1/m1", emptyList())
        val memory = FocusMemory()

        rule.setContent {
            CindercastTheme {
                MovieDetailScreen(
                    item = movie,
                    portalUrl = "http://127.0.0.1/",
                    memory = memory,
                    onPlay = {},
                    savedPositionMs = null,
                    onStartOver = {},
                )
            }
        }

        rule.onNodeWithTag(DETAIL_PLAY_ID).assertIsDisplayed()
        rule.onNodeWithText("Play").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("Start over").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `Home TileMenu shows Movie details for movie tile and invokes onOpenMovie`() {
        val memory = FocusMemory()
        val movieTile = ContinueTile(
            resumeKey = "mov1",
            kind = "MOVIE",
            titleId = "mov1",
            title = "Solaris",
            subtitle = null,
            posterUri = null,
            playCmd = "cmd-mov",
            progress = 0.4f,
            timeLeft = "50 min left",
            positionMs = 300_000L,
            completed = false,
            isUpNext = false,
        )
        var openedMovie: Pair<ContinueTile, String?>? = null

        rule.setContent {
            CindercastTheme {
                HomeScreen(
                    continueTiles = listOf(movieTile),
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
                    onOpenMovie = { tile, focusId -> openedMovie = tile to focusId },
                )
            }
        }

        rule.runOnUiThread { memory.tryFocus(continueFocusId(0)) }
        rule.onNodeWithTag(continueFocusId(0)).performKeyInput { pressKey(Key.Menu) }
        rule.onNodeWithText("Movie details").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithText("Seasons & episodes").fetchSemanticsNodes().isEmpty())
        rule.waitUntil(3_000) { memory.focusedId == "home-menu-0" }
        rule.onNodeWithTag("home-menu-0").performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(movieTile, openedMovie?.first)
        assertEquals(continueFocusId(0), openedMovie?.second)
    }

    @Test
    fun `VodPlayerScreen QuickBar cycles Zoom, toggles Favorite, shows Skip intro and Prev ep, and handles MediaNext and MediaPrevious`() {
        val memory = FocusMemory()
        val server = startFakeServer()
        val session = fakeSession(server)
        val vodPlayback = VodPlayback(session)
        val current = PlayTarget(
            file = VodItem("f-s1-e2", "1080p", false, false, false, "ffmpeg http://127.0.0.1/s1e2", emptyList()),
            title = "Starlight: Episode 2 - Drift",
            resumeKey = "show1/s1/e2",
            kind = "EPISODE",
            titleId = "show1",
            subtitle = "Season 1 · Episode 2 - Drift",
            posterUri = "/img/show.jpg",
            historyTitle = "Starlight",
        )
        val prev = PlayTarget(
            file = VodItem("f-s1-e1", "1080p", false, false, false, "ffmpeg http://127.0.0.1/s1e1", emptyList()),
            title = "Starlight: Episode 1 - Spark",
            resumeKey = "show1/s1/e1",
            kind = "EPISODE",
            titleId = "show1",
            subtitle = "Season 1 · Episode 1 - Spark",
            posterUri = "/img/s1e1.jpg",
            historyTitle = "Starlight",
        )
        val next = PlayTarget(
            file = VodItem("f-s2-e1", "1080p", false, false, false, "ffmpeg http://127.0.0.1/s2e1", emptyList()),
            title = "Starlight: Episode 1 - Ember",
            resumeKey = "show1/s2/e1",
            kind = "EPISODE",
            titleId = "show1",
            subtitle = "Season 2 · Episode 1 - Ember",
            posterUri = "/img/s2e1.jpg",
            historyTitle = "Starlight",
        )
        var switchedTo: PlayTarget? = null
        var favToggled = 0

        rule.setContent {
            CindercastTheme {
                VodPlayerScreen(
                    target = current,
                    playback = vodPlayback,
                    resume = emptyResume(),
                    memory = memory,
                    portalUrl = "http://127.0.0.1/",
                    findNext = { next },
                    findPrevious = { prev },
                    onPlayNext = { switchedTo = it },
                    isFavorite = false,
                    onToggleFavorite = { favToggled++ },
                )
            }
        }

        rule.waitUntil(3_000) { memory.focusedId == PLAYER_SURFACE_ID }
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithTag(VOD_QUICK_BAR_TAG).assertIsDisplayed()
        rule.waitUntil(3_000) { memory.focusedId == VOD_SPEED_BTN_ID }

        // Wait for eager prefetch of next + prev episodes.
        rule.waitUntil(4_000) {
            rule.onAllNodesWithText("Prev ep").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag(VOD_SKIP_INTRO_BTN_ID, useUnmergedTree = true).assertIsDisplayed()

        // Cycle Zoom -> shows VOD_ZOOM_BADGE_TAG with "Zoom".
        rule.runOnUiThread { memory.tryFocus(VOD_ZOOM_BTN_ID) }
        rule.onNodeWithTag(VOD_ZOOM_BTN_ID).performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onNodeWithTag(VOD_ZOOM_BADGE_TAG).assertIsDisplayed()
        rule.onNodeWithText("Zoom").assertIsDisplayed()

        // Toggle Favorite.
        rule.runOnUiThread { memory.tryFocus(VOD_FAVORITE_BTN_ID) }
        rule.onNodeWithTag(VOD_FAVORITE_BTN_ID).performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(1, favToggled)

        // Close QuickBar and test MediaNext / MediaPrevious keys.
        rule.onRoot().performKeyInput { pressKey(Key.Back) }
        rule.waitUntil(3_000) { memory.focusedId == PLAYER_SURFACE_ID }
        rule.onRoot().performKeyInput { pressKey(Key.MediaNext) }
        assertEquals("show1/s2/e1", switchedTo?.resumeKey)

        switchedTo = null
        rule.onRoot().performKeyInput { pressKey(Key.MediaPrevious) }
        assertEquals("show1/s1/e1", switchedTo?.resumeKey)

        // Open QuickBar and select Prev ep button.
        switchedTo = null
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitUntil(3_000) { memory.focusedId == VOD_SPEED_BTN_ID }
        rule.runOnUiThread { memory.tryFocus(VOD_PREV_EPISODE_BTN_ID) }
        rule.onNodeWithTag(VOD_PREV_EPISODE_BTN_ID).performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals("show1/s1/e1", switchedTo?.resumeKey)
    }

    @Test
    fun `LivePlayerScreen supports Last Channel flip-flop via Left-Left and exposes Zoom and Favorite in Menu`() {
        val memory = FocusMemory()
        val server = startFakeServer()
        val session = fakeSession(server)
        val playback = LivePlayback(session)
        val c1 = LiveChannel("1", "1", "News One", "ffmpeg http://127.0.0.1/1")
        val c2 = LiveChannel("2", "2", "Sports Two", "ffmpeg http://127.0.0.1/2")
        val changedTo = mutableListOf<Int>()
        var favToggled = false

        rule.setContent {
            CindercastTheme {
                LivePlayerScreen(
                    channels = PagedChannels.fixed(listOf(c1, c2)),
                    startIndex = 0,
                    playback = playback,
                    memory = memory,
                    onChannelChanged = { changedTo += it },
                    isFavorite = { false },
                    onToggleFavorite = { favToggled = true },
                )
            }
        }

        rule.waitUntil(3_000) { memory.focusedId == PLAYER_SURFACE_ID }
        // Zap Up -> channel index 1 (previousIndex becomes 0).
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        rule.waitUntil(3_000) { changedTo.lastOrNull() == 1 }

        // Open MiniList with Left -> shows LAST channel row for News One.
        rule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onNodeWithTag(LIVE_LAST_CHANNEL_TAG).assertIsDisplayed()
        rule.onNodeWithText("LAST").assertIsDisplayed()

        // Second Left flips straight back to channel 0.
        rule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.waitUntil(3_000) { changedTo.lastOrNull() == 0 }

        // Open Menu -> exposes Zoom and Favorite controls and toggles favorite.
        rule.onRoot().performKeyInput { pressKey(Key.Menu) }
        rule.onNodeWithTag(TRACKS_ZOOM_ID, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag(TRACKS_FAVORITE_ID, useUnmergedTree = true).assertIsDisplayed()
        rule.runOnUiThread { memory.tryFocus(TRACKS_FAVORITE_ID) }
        rule.onNodeWithTag(TRACKS_FAVORITE_ID).performKeyInput { pressKey(Key.DirectionCenter) }
        assertTrue(favToggled)
    }
}
