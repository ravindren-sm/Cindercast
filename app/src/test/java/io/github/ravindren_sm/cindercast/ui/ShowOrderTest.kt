package io.github.ravindren_sm.cindercast.ui

import io.github.ravindren_sm.cindercast.data.PortalSession
import io.github.ravindren_sm.cindercast.data.SessionStatus
import io.github.ravindren_sm.cindercast.data.VodCatalog
import io.github.ravindren_sm.cindercast.provider.HttpProbe
import io.github.ravindren_sm.cindercast.provider.PortalSettings
import io.github.ravindren_sm.cindercast.provider.RequestPacer
import io.github.ravindren_sm.cindercast.provider.SessionManager
import io.github.ravindren_sm.cindercast.provider.StalkerClient
import io.github.ravindren_sm.cindercast.provider.StalkerIdentity
import io.github.ravindren_sm.cindercast.provider.VodItem
import io.github.ravindren_sm.cindercast.ui.screens.ShowDetailState
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** A show whose portal lists the newest season and episode first, five to a page, as real ones do. */
class ShowOrderTest {
    private var server: MockWebServer? = null
    @After fun stop() { server?.shutdown() }

    private fun show(episodesPerSeason: Int): ShowDetailState {
        fun page(total: Int, page: Int, entry: (Int) -> String) = (total downTo 1).drop((page - 1) * 5).take(5).joinToString(",", """{"js":{"total_items":"$total","max_page_items":5,"data":[""", "]}}") { entry(it) }
        val s = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val q = request.path.orEmpty()
                    fun arg(name: String) = Regex("[?&]$name=([^&]*)").find(q)?.groupValues?.get(1)
                    val p = arg("p")?.toIntOrNull() ?: 1
                    val season = arg("season_id") ?: "0"
                    return MockResponse().setBody(when {
                        "handshake" in q -> """{"js":{"token":"tok"}}"""
                        "get_profile" in q -> """{"js":{"status":0}}"""
                        season == "0" -> page(3, p) { """{"id":"s$it","name":"Season $it","is_season":"1"}""" }
                        else -> page(episodesPerSeason, p) { """{"id":"$season-e$it","name":"S0${season.last()} E$it","is_episode":"1"}""" }
                    })
                }
            }
            start()
        }
        server = s
        val session = PortalSession(newManager = { c -> SessionManager(StalkerClient(c.portalUrl, c.mac, HttpProbe(RequestPacer(0)), StalkerIdentity.HONEST)) }, intervalMillis = 10_000)
        session.configure((PortalSettings.validate(s.url("/stalker_portal/c/").toString(), "00:1A:79:00:00:01") as PortalSettings.Result.Valid).settings)
        session.onForeground()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (session.status !is SessionStatus.Ready && System.nanoTime() < deadline) Thread.sleep(10)
        return ShowDetailState(VodItem("sh", "Show", isSeries = true, isSeason = false, isEpisode = false, cmd = null, episodeNumbers = emptyList()), VodCatalog(session))
    }

    @Test fun aNewShowStartsAtItsFirstEpisodeAndListsAWholeSeasonInOrder() {
        val state = show(episodesPerSeason = 12)
        state.loadSeasons(); state.episodes.loadNext()
        assertEquals(listOf("s1", "s2", "s3"), state.seasons.map { it.id })
        assertEquals((1..12).map { "s1-e$it" }, state.episodes.items.map { it.id })
        assertEquals(true, state.episodes.exhausted)
        assertEquals("s1-e1", state.firstEpisode()?.id)
    }

    @Test fun aShowBeingWatchedOpensOnThatSeason() {
        val state = show(episodesPerSeason = 3)
        state.loadSeasons(watching = "s2")
        assertEquals("s2", state.seasons[state.selectedSeason].id)
    }

    @Test fun aVeryLongSeasonIsReadInPartsButStillStartsAtItsFirstEpisode() {
        val state = show(episodesPerSeason = 73)
        state.loadSeasons(); state.episodes.loadNext()
        assertEquals(listOf("s1-e73", "s1-e72", "s1-e71", "s1-e70", "s1-e69"), state.episodes.items.map { it.id })
        assertEquals("s1-e1", state.firstEpisode()?.id)
        state.episodes.loadNext()
        assertEquals("s1-e64", state.episodes.items.last().id)
    }
}
