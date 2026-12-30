package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.HttpProbe
import io.github.ravindren_sm.cindercast.provider.LiveChannel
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adversarial contract tests modelling real Stalker portal quirks (literal SQL `LIKE '%q%'`, omitted `category_id`,
 * punctuation/apostrophes/diacritics/Roman numerals, partial local indexes, and multi-word channel/FTS matching).
 */
class AdversarialSearchTest {

    private val server = MockWebServer()

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun startAdversarialPortal(
        items: List<Pair<String, String>>, // categoryId to JSON object
        omitCategoryIdOnGlobal: Boolean = false,
        vodCalls: MutableList<String> = mutableListOf(),
    ): PortalSession {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.queryParameter("action")) {
                    "handshake" -> MockResponse().setResponseCode(200).setBody("""{"js":{"token":"tok"}}""")
                    "get_profile" -> MockResponse().setResponseCode(200).setBody("""{"js":{"status":0}}""")
                    "get_ordered_list" -> {
                        if (url.queryParameter("type") == "vod") {
                            val needle = (url.queryParameter("search") ?: "").lowercase()
                            val cat = url.queryParameter("category") ?: "*"
                            synchronized(vodCalls) { vodCalls += "$cat:$needle" }
                            val matched = items.filter { (itemCat, json) ->
                                (cat == "*" || cat == itemCat) &&
                                    (needle.isEmpty() || json.lowercase().contains(needle))
                            }.map { (_, json) ->
                                if (cat == "*" && omitCategoryIdOnGlobal) {
                                    json.replace(Regex(""","category_id":"[^"]*""""), "")
                                } else json
                            }
                            val page = url.queryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            val pageSize = 14
                            val startIdx = (page - 1) * pageSize
                            val slice = if (startIdx < matched.size) matched.subList(startIdx, minOf(startIdx + pageSize, matched.size)) else emptyList()
                            val body = """{"js":{"total_items":${matched.size},"max_page_items":$pageSize,"data":[${slice.joinToString(",")}]}}"""
                            MockResponse().setResponseCode(200).setBody(body)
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
        return session
    }

    private fun vod(
        id: String,
        name: String,
        categoryId: String = "2",
        year: String? = null,
        imdb: Double? = null,
        director: String? = null,
    ) = VodItem(
        id = id,
        name = name,
        isSeries = false,
        isSeason = false,
        isEpisode = false,
        cmd = "ffmpeg http://127.0.0.1/$id",
        episodeNumbers = emptyList(),
        categoryId = categoryId,
        year = year,
        imdbRating = imdb,
        director = director,
    )

    @Test
    fun `partial index hit merges with portal instead of shadowing LOTR`() {
        val vodCalls = mutableListOf<String>()
        val items = listOf(
            "2" to """{"id":"1","name":"Rudra And Return of King Makoona","category_id":"2","rating_imdb":"5.2"}""",
            "2" to """{"id":"2","name":"The Lord of the Rings: The Return of the King","category_id":"2","rating_imdb":"9.0"}""",
        )
        val session = startAdversarialPortal(items, vodCalls = vodCalls)
        try {
            val catalog = SearchCatalog(session)
            val res = catalog.search(
                query = "return of ki",
                localVodLookup = { _, _, _, _ -> listOf(vod("1", "Rudra And Return of King Makoona", imdb = 5.2)) },
                trustEmptyLocal = false,
                mergeLocalWithPortal = true,
                nowMs = 1_000L,
            ) as CatalogResult.Ok
            val names = res.value.movies.map { it.best.name }
            assertTrue("Expected portal call on partial index, got $vodCalls", vodCalls.isNotEmpty())
            assertEquals("The Lord of the Rings: The Return of the King", names.first())
            assertTrue(names.contains("Rudra And Return of King Makoona"))
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun `complete index skips portal on both hit and empty miss`() {
        val vodCalls = mutableListOf<String>()
        val items = listOf("2" to """{"id":"2","name":"Portal Only Movie","category_id":"2"}""")
        val session = startAdversarialPortal(items, vodCalls = vodCalls)
        try {
            val catalog = SearchCatalog(session)
            val miss = catalog.search(
                query = "nonexistent",
                localVodLookup = { _, _, _, _ -> emptyList() },
                trustEmptyLocal = true,
                mergeLocalWithPortal = false,
                nowMs = 1_000L,
            ) as CatalogResult.Ok
            assertTrue(miss.value.movies.isEmpty())
            assertTrue("Expected 0 portal calls on complete index, got $vodCalls", vodCalls.isEmpty())
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun `folded normalization handles apostrophes, diacritics, ampersand, punctuation, compounds, and Roman numerals`() {
        assertTrue(SearchRanking.explains(vod("1", "Ocean's Eleven"), "oceans eleven"))
        assertTrue(SearchRanking.explains(vod("2", "Schindler's List"), "schindlers list"))
        assertTrue(SearchRanking.explains(vod("3", "Pokémon: The First Movie"), "pokemon"))
        assertTrue(SearchRanking.explains(vod("4", "Amélie"), "amelie"))
        assertTrue(SearchRanking.explains(vod("5", "Fast & Furious"), "fast and furious"))
        assertTrue(SearchRanking.explains(vod("6", "Mission: Impossible"), "mission impossible"))
        assertTrue(SearchRanking.explains(vod("7", "Spider-Man"), "spiderman"))
        assertTrue(SearchRanking.explains(vod("8", "The Lord of the Rings III"), "lord of the rings 3"))
        assertEquals("2", SearchRanking.foldForMatch("II"))
        assertEquals("v for vendetta", SearchRanking.foldForMatch("V for Vendetta"))
        assertEquals("x men", SearchRanking.foldForMatch("X-Men"))
        assertEquals("i robot", SearchRanking.foldForMatch("I, Robot"))

        // Punctuation-less query gets top title match score for Mission: Impossible.
        val ranked = SearchRanking.rank(
            listOf(vod("a", "Another Mission Impossible Story"), vod("b", "Mission: Impossible")),
            "mission impossible",
        )
        assertEquals("b", ranked.first().id)

        // matchReason must not misattribute apostrophe-folded title matches to cast/description.
        assertNull(SearchRanking.matchReason(vod("1", "Ocean's Eleven"), "oceans"))

        // Safety: partial substring inside a director's surname still must not match.
        val director = vod("9", "Apollo 18", director = "Gonzalo Lopez-Gallego")
        assertFalse(SearchRanking.explains(director, "lego"))
    }

    @Test
    fun `ftsPrefixQuery retains single-char tokens when paired with a multi-char token`() {
        assertEquals("x* men*", SearchSources.ftsPrefixQuery("x men"))
        assertEquals("dune* 2*", SearchSources.ftsPrefixQuery("dune 2"))
        assertEquals("district* 9*", SearchSources.ftsPrefixQuery("district 9"))
        assertEquals("ocean* s*", SearchSources.ftsPrefixQuery("ocean's"))
        assertNull(SearchSources.ftsPrefixQuery("a"))
        assertNull(SearchSources.ftsPrefixQuery("1 2"))
    }

    @Test
    fun `channel search matches multi-word queries across separators`() {
        val channels = listOf(
            LiveChannel("1", "101", "US | FOX [HD] 1", "cmd1"),
            LiveChannel("2", "102", "US: ESPN HD 4K", "cmd2"),
            LiveChannel("3", "103", "US: CNN SD", "cmd3"),
        )
        assertEquals(listOf("1"), SearchRanking.matchChannels(channels, "fox 1").map { it.id })
        assertEquals(listOf("2"), SearchRanking.matchChannels(channels, "espn 4k").map { it.id })
    }

    @Test
    fun `per-category fallback triggers distinctive token query when global search omits category_id`() {
        val vodCalls = mutableListOf<String>()
        val items = listOf(
            "10" to """{"id":"2","name":"The Lord of the Rings: The Return of the King","category_id":"10","rating_imdb":"9.0"}""",
            "20" to """{"id":"3","name":"Hindi Return","category_id":"20","rating_imdb":"6.0"}""",
        )
        val session = startAdversarialPortal(items, omitCategoryIdOnGlobal = true, vodCalls = vodCalls)
        try {
            val catalog = SearchCatalog(session)
            val cats = listOf(VodCategory("10", "English Movies"), VodCategory("20", "Hindi Movies"))
            val res = catalog.search(
                query = "return of ki",
                filters = SearchFilters(languages = setOf("English")),
                categories = cats,
                nowMs = 1_000L,
            ) as CatalogResult.Ok
            assertTrue("Expected per-category article variant search, got $vodCalls", vodCalls.any { it == "10:return of the ki" })
            assertTrue("Expected per-category fallback token search, got $vodCalls", vodCalls.any { it == "10:return" })
            assertEquals(listOf("The Lord of the Rings: The Return of the King"), res.value.movies.map { it.best.name })
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun `fallbackTokens handles apostrophes and punctuation safely`() {
        assertEquals(listOf("ocean"), SearchCatalog.fallbackTokens("ocean's 11"))
        assertEquals(listOf("oceans", "eleven"), SearchCatalog.fallbackTokens("oceans eleven"))
        assertEquals(listOf("return"), SearchCatalog.fallbackTokens("return of ki"))
    }

    @Test
    fun `phraseVariants inserts the after prepositions without duplicating existing articles`() {
        assertEquals(listOf("return of the king"), SearchCatalog.phraseVariants("return of king"))
        assertEquals(listOf("lord of the rings"), SearchCatalog.phraseVariants("lord of rings"))
        assertEquals(emptyList<String>(), SearchCatalog.phraseVariants("return of the king"))
        assertEquals(emptyList<String>(), SearchCatalog.phraseVariants("dune"))
    }

    @Test
    fun `five versions of one movie do not suppress fallback and article variant finds LOTR behind 100 newer return movies`() {
        val vodCalls = mutableListOf<String>()
        val rudraVersions = listOf("HD", "FHD", "Hindi", "4K", "SD").mapIndexed { i, tag ->
            "2" to """{"id":"rudra-$i","name":"Rudra And Return of King Makoonga ($tag)","category_id":"2","year":"2024","rating_imdb":"5.2"}"""
        }
        val newerReturnNoise = (1..100).map { i ->
            "2" to """{"id":"noise-$i","name":"Return of Stranger $i","category_id":"2","year":"2026","rating_imdb":"6.0"}"""
        }
        val lotr = "2" to """{"id":"lotr","name":"The Lord of the Rings: The Return of the King","category_id":"2","year":"2003","rating_imdb":"9.0"}"""
        val session = startAdversarialPortal(rudraVersions + newerReturnNoise + lotr, vodCalls = vodCalls)
        try {
            val catalog = SearchCatalog(session)
            val res = catalog.search(
                query = "return of king",
                nowMs = 1_000L,
            ) as CatalogResult.Ok
            val names = res.value.movies.map { it.best.name }
            assertTrue("Expected article-inserted variant query, got $vodCalls", vodCalls.contains("*:return of the king"))
            assertTrue("Expected LOTR in results behind 100 newer return titles, got $names", names.contains("The Lord of the Rings: The Return of the King"))
            assertEquals("The Lord of the Rings: The Return of the King", names.first())
            assertTrue(names.any { it.startsWith("Rudra And Return of King Makoonga") })
        } finally {
            session.shutdown()
        }
    }
}
