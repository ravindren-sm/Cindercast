package io.github.ravindren_sm.cindercast.data.imdb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImdbRatingsTest {
    private val file = sequenceOf("tconst\taverageRating\tnumVotes", "tt0000001\t5.7\t2100", "tt0000002\t5.8\t270", "tt0000003\t6.5\t2000", "tt0000004\t0.0\t5", "bad", "")

    @Test fun `only the wanted titles are kept`() {
        val r = ImdbRatings.parse(file, setOf("tt0000001", "tt0000003"))
        assertEquals(mapOf("tt0000001" to ImdbScore(5.7, 2100), "tt0000003" to ImdbScore(6.5, 2000)), r)
    }

    @Test fun `the header, blank, broken and zero lines are skipped`() {
        val r = ImdbRatings.parse(file, setOf("tconst", "bad", "tt0000004"))
        assertTrue(r.isEmpty())
    }

    @Test fun `a line with no vote column still parses`() {
        assertEquals(7.1, ImdbRatings.parse(sequenceOf("tt0000009\t7.1"), setOf("tt0000009"))["tt0000009"]!!.rating, 0.001)
    }

    @Test fun `the credit line is IMDb's required wording`() {
        assertEquals("Information courtesy of IMDb (https://www.imdb.com). Used with permission.", ImdbRatings.CREDIT)
        assertFalse(ImdbRatings.URL.contains("imdb.com/title"))
    }

    @Test fun `refresh policy respects empty ids, initial load, weekly expiry, and new id threshold`() {
        val hour = 3_600_000L
        val day = 24 * hour
        assertFalse(ImdbRefreshPolicy.shouldAutoRefresh(0, 0, 0L, 10 * day))
        assertTrue(ImdbRefreshPolicy.shouldAutoRefresh(10, 0, 0L, 10 * day))
        assertFalse(ImdbRefreshPolicy.shouldAutoRefresh(100, 100, 10 * day, 11 * day))
        assertTrue(ImdbRefreshPolicy.shouldAutoRefresh(100, 100, 10 * day, 17 * day))
        assertFalse(ImdbRefreshPolicy.shouldAutoRefresh(130, 100, 10 * day, 10 * day + 2 * hour))
        assertTrue(ImdbRefreshPolicy.shouldAutoRefresh(130, 100, 10 * day, 10 * day + 7 * hour))
        assertFalse(ImdbRefreshPolicy.shouldAutoRefresh(120, 100, 10 * day, 10 * day + 7 * hour))
    }
}
