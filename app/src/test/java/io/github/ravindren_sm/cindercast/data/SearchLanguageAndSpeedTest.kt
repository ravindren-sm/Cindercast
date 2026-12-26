package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.HttpProbe
import io.github.ravindren_sm.cindercast.provider.PortalSettings
import io.github.ravindren_sm.cindercast.provider.RequestPacer
import io.github.ravindren_sm.cindercast.provider.SessionManager
import io.github.ravindren_sm.cindercast.provider.StalkerClient
import io.github.ravindren_sm.cindercast.provider.StalkerIdentity
import io.github.ravindren_sm.cindercast.provider.VodItem
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SearchLanguageAndSpeedTest {

    private val server = MockWebServer()

    @After fun tearDown() {
        server.shutdown()
    }

    @Test fun `dubbed category is classified by dub language not English`() {
        assertEquals(setOf("Hindi"), FilterRules.languagesIn("HINDI DUB | ENGLISH MOVIES"))
        assertEquals(setOf("Tamil"), FilterRules.languagesIn("TAMIL DUBBED ENGLISH"))
        assertEquals(setOf("Hindi"), FilterRules.languagesIn("ENGLISH MOVIES DUBBED IN HINDI"))
        assertEquals(setOf("English"), FilterRules.languagesIn("ENGLISH MOVIES 4K"))

        val categories = listOf(
            VodCategory("1", "HINDI DUB | ENGLISH MOVIES"),
            VodCategory("2", "ENGLISH MOVIES 4K"),
            VodCategory("3", "NETFLIX | ENGLISH MOVIES"),
        )
        val plan = FilterRules.plan(categories, SearchFilters(languages = setOf("English")))
        assertFalse("1" in plan.allIds)
        assertTrue("2" in plan.allIds)
        assertTrue("3" in plan.allIds)
    }

    private fun movie(id: String, name: String, categoryId: String) = VodItem(
        id = id,
        name = name,
        isSeries = false,
        isSeason = false,
        isEpisode = false,
        cmd = "ffmpeg http://127.0.0.1/$id",
        episodeNumbers = emptyList(),
        categoryId = categoryId,
    )

    @Test fun `title language tag filters out mismatched languages`() {
        val enFilter = SearchFilters(languages = setOf("English"))
        val hindi = movie("1", "Resident Evil (Hindi)", "2")
        val english = movie("2", "Resident Evil", "2")
        val explicitEn = movie("3", "Resident Evil (English)", "2")

        assertFalse(FilterRules.passes(hindi, enFilter))
        assertTrue(FilterRules.passes(english, enFilter))
        assertTrue(FilterRules.passes(explicitEn, enFilter))
    }

    @Test fun `stepped relaxation keeps English and avoids duplicate portal calls`() {
        val vodCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.queryParameter("action")) {
                    "handshake" -> MockResponse().setResponseCode(200).setBody("""{"js":{"token":"tok"}}""")
                    "get_profile" -> MockResponse().setResponseCode(200).setBody("""{"js":{"status":0}}""")
                    "get_ordered_list" -> {
                        if (url.queryParameter("type") == "vod") {
                            vodCalls.incrementAndGet()
                            MockResponse().setResponseCode(200).setBody(
                                """{"js":{"total_items":2,"max_page_items":14,"data":[
                                    {"id":"101","name":"Resident Evil (Hindi)","category_id":"1","rating_imdb":"6.6","genres_str":"Horror"},
                                    {"id":"102","name":"Resident Evil","category_id":"2","rating_imdb":"6.6","genres_str":"Horror"}
                                ]}}""",
                            )
                        } else {
                            MockResponse().setResponseCode(200).setBody("""{"js":{"total_items":0,"max_page_items":14,"data":[]}}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"js":{"data":[]}}""")
                }
            }
        }
        server.start()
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
        val valid = PortalSettings.validate(portalUrl, "00:1A:79:00:00:01") as PortalSettings.Result.Valid
        session.configure(valid.settings)
        session.onForeground()
        val deadline = System.currentTimeMillis() + 3_000L
        while (session.status !is SessionStatus.Ready && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        try {
            val catalog = SearchCatalog(session)
            val categories = listOf(
                VodCategory("1", "HINDI DUB | ENGLISH MOVIES"),
                VodCategory("2", "ENGLISH MOVIES 4K"),
            )
            // Strict default filter: English + Comedy + 8+ (matches 0 Resident Evil Horror 6.6 items)
            val filters = SearchFilters(languages = setOf("English"), genres = setOf("Comedy"), minRating = 8.0)
            val res = catalog.search("residen", filters, categories) as CatalogResult.Ok
            assertTrue(res.value.relaxed)
            assertEquals(1, res.value.movies.size)
            assertEquals("Resident Evil", res.value.movies.first().best.name)
            // Only ONE portal get_ordered_list request (reused cached global page during relaxation).
            assertEquals(1, vodCalls.get())
        } finally {
            session.shutdown()
        }
    }
}
