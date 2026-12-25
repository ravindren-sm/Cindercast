package io.github.ravindren_sm.openstream.data

import io.github.ravindren_sm.openstream.provider.VodItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchRankingCompositeTest {

    private fun movie(id: String, name: String, year: String? = null, imdb: Double? = null) = VodItem(
        id = id,
        name = name,
        isSeries = false,
        isSeason = false,
        isEpisode = false,
        cmd = null,
        episodeNumbers = emptyList(),
        year = year,
        imdbRating = imdb,
    )

    @Test fun `doomsday ranks 2026 subtitle match ahead of 2008 exact and hindi dub`() {
        val oldExact = movie("1", "Doomsday", year = "2008", imdb = 5.9)
        val oldHindi = movie("2", "Doomsday (Hindi)", year = "2008", imdb = 5.9)
        val newMarvel = movie("3", "Avengers: Doomsday", year = "2026", imdb = null)

        val ranked = SearchRanking.rank(
            listOf(oldExact, oldHindi, newMarvel),
            query = "doomsday",
            preferredLanguages = setOf("English"),
            sort = SearchSort.RELEVANCE,
            currentYear = 2026,
        )
        assertEquals(listOf("3", "1", "2"), ranked.map { it.id })
    }

    @Test fun `newest sort orders by release year descending`() {
        val y2008 = movie("1", "Doomsday", year = "2008", imdb = 8.0)
        val y2026 = movie("2", "Avengers: Doomsday", year = "2026", imdb = null)
        val y2018 = movie("3", "Doomsday Watch", year = "2018", imdb = 6.5)

        val ranked = SearchRanking.rank(
            listOf(y2008, y2026, y2018),
            query = "doomsday",
            sort = SearchSort.NEWEST,
            currentYear = 2026,
        )
        assertEquals(listOf("2", "3", "1"), ranked.map { it.id })
    }

    @Test fun `top rated sort orders by imdb rating descending`() {
        val low = movie("1", "Doomsday", year = "2026", imdb = 5.5)
        val high = movie("2", "Avengers: Doomsday", year = "2026", imdb = 8.7)
        val unrated = movie("3", "Doomsday 2", year = "2026", imdb = null)

        val ranked = SearchRanking.rank(
            listOf(low, unrated, high),
            query = "doomsday",
            sort = SearchSort.TOP_RATED,
            currentYear = 2026,
        )
        assertEquals(listOf("2", "1", "3"), ranked.map { it.id })
    }

    @Test fun `search filters encode and decode round trip sort`() {
        val defaultFilters = SearchFilters()
        assertFalse(defaultFilters.isActive)
        assertEquals("", defaultFilters.encode())

        val newest = SearchFilters(sort = SearchSort.NEWEST)
        assertTrue(newest.isActive)
        assertEquals("sort=NEWEST", newest.encode())
        assertEquals(newest, SearchFilters.decode(newest.encode()))
        assertEquals("Newest", newest.summary())

        val topRated = SearchFilters(languages = setOf("English"), sort = SearchSort.TOP_RATED)
        assertEquals(topRated, SearchFilters.decode(topRated.encode()))
    }
}
