package io.github.ravindren_sm.cindercast.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.cindercast.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.cindercast.profiles.db.CindercastDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [SmartSearch] against a real title index, including what a profile may not see. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SmartSearchIndexTest {
    private lateinit var db: CindercastDb
    private lateinit var search: SmartSearch
    private val offered = listOf(VodCategory("en", "ENGLISH MOVIES"), VodCategory("hi", "HINDI MOVIES 4K"), VodCategory("hishow", "HINDI SERIES"))
    private val none = SearchResults(emptyList(), emptyList(), emptyList())

    private fun row(id: String, name: String, category: String, rating: Double? = null, kind: String = "MOVIE", genres: String? = null) =
        CatalogTitleEntity(kind, id, name, SearchRanking.normalize(name), null, null, null, null, category, rating, null, genres)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), CindercastDb::class.java).allowMainThreadQueries().build()
        val dao = db.catalogIndex()
        runBlocking {
            dao.putTitles(listOf(
                row("1", "Dangal", "hi", 8.3), row("2", "3 Idiots", "hi", 8.4, genres = "Comedy"), row("3", "Chhota Bheem", "hishow", 6.0, "SHOW"),
                row("4", "Spider-Man: Homecoming", "en", 7.4), row("5", "Spiderman Parody", "adult", 9.9), row("6", "Hindi Night", "adult", 9.9),
            ))
        }
        search = SmartSearch(dao, db.titleTags())
    }
    @After fun tearDown() = db.close()

    private fun described(text: String, categories: List<VodCategory> = offered, policy: ContentPolicy = ContentPolicy()) =
        runBlocking { search.described(SearchIntent.parse(text)!!, categories, policy, false) }
    private fun similar(text: String, categories: List<VodCategory> = offered, policy: ContentPolicy = ContentPolicy()) =
        runBlocking { search.similar(text, none, categories, policy).titles.map { it.best.name } }

    @Test fun phrasesListTheLanguageBestFirst() {
        assertEquals(listOf("3 Idiots", "Dangal"), described("hindi movies")!!.movies.map { it.best.name })
        assertEquals(listOf("Chhota Bheem"), described("hindi shows")!!.shows.map { it.best.name })
        assertEquals(listOf("3 Idiots"), described("hindi comedy movies")!!.movies.map { it.best.name })
        assertNull(described("tamil movies"))
    }

    @Test fun knownTitlesComeBeforeObscureOnesAndRecordings() {
        runBlocking { db.catalogIndex().putTitles(listOf(
            row("7", "Nobody Knows It", "hi", 8.9), row("8", "Fresh Film - CAM", "hi", 9.5), row("9", "Dangal - 4K", "hi", 8.3), row("10", "Dangal (Hindi)", "hi", 8.3),
        )) }
        assertEquals(listOf("Dangal - 4K", "Nobody Knows It", "3 Idiots", "Fresh Film - CAM"), described("hindi movies")!!.movies.map { it.best.name })
    }

    @Test fun votesDecideWhichHighRatingCounts() {
        runBlocking {
            db.catalogIndex().putTitles(listOf(row("30", "Seen By Six", "hi")))
            for ((id, imdb) in listOf("30" to "tt30", "2" to "tt2")) db.titleTags().put(io.github.ravindren_sm.cindercast.profiles.db.TitleTagEntity("MOVIE", id, 1, null, null, null, "hi", null, null, false, 0, imdbId = imdb))
            db.titleTags().setImdbScores(io.github.ravindren_sm.cindercast.data.imdb.ImdbRatings.parse(sequenceOf("tt30\t9.8\t6", "tt2\t8.4\t440000"), setOf("tt30", "tt2")))
        }
        assertEquals("3 Idiots", described("hindi movies")!!.movies.first().best.name)
    }

    @Test fun wellKnownTitlesAreReadByVotesWithinTheCategoriesAndKind() = runBlocking {
        votes("1" to 200_000, "2" to 440_000, "4" to 700_000, "5" to 900_000, "3" to 100)
        fun names(kind: String?, g: String? = null) = runBlocking { db.catalogIndex().knownInCategories(listOf("hi", "hishow"), 3_000, null, null, kind, g, g, null, null, 10).map { it.name } }
        assertEquals(listOf("3 Idiots", "Dangal"), names(null)); assertEquals(emptyList<String>(), names("SHOW")); assertEquals(listOf("3 Idiots"), names("MOVIE", "Comedy"))
    }

    @Test fun filmsMadeInTheLanguageComeBeforeDubbedOnes() = runBlocking {
        db.catalogIndex().putTitles(listOf(row("50", "The Godfather (Hindi)", "hi", 9.2)))
        votes("50" to 2_000_000, "1" to 200_000)
        db.openHelper.writableDatabase.execSQL("UPDATE title_tags SET language = CASE id WHEN '50' THEN 'en' ELSE 'hi' END")
        // Too few well-known ones here, so the whole categories are read; the order must be the same either way.
        assertEquals(listOf("Dangal", "The Godfather (Hindi)"), described("hindi movies")!!.movies.map { it.best.name }.filter { it != "3 Idiots" })
    }

    private suspend fun votes(vararg byId: Pair<String, Int>) {
        for ((id, _) in byId) db.titleTags().put(io.github.ravindren_sm.cindercast.profiles.db.TitleTagEntity("MOVIE", id, 1, null, null, null, null, null, null, false, 0, imdbId = "tt$id"))
        db.titleTags().setImdbScores(byId.associate { (id, v) -> "tt$id" to io.github.ravindren_sm.cindercast.data.imdb.ImdbScore(8.0, v) })
    }

    @Test fun looselySimilarTitlesStayOutWhenTheNameIsThere() {
        runBlocking { db.catalogIndex().putTitles(listOf(row("40", "Bluey: The Movie", "en"), row("41", "Blue", "en"), row("42", "Blues", "en"))) }
        assertEquals(listOf("Bluey: The Movie"), similar("bluey"))
    }

    @Test fun namesSpelledDifferentlyAreFound() {
        assertEquals(listOf("Spider-Man: Homecoming"), similar("spiderman"))
        assertEquals(listOf("Chhota Bheem"), similar("chota bheem"))
        assertEquals(listOf("Dangal"), similar("dangel"))
    }

    @Test fun theNameTypedComesFirstUnlessItIsAlreadyShown() = runBlocking {
        db.catalogIndex().putTitles(listOf(row("20", "WALL-E", "en", 8.4)))
        fun shown(vararg names: String) = SearchResults(TitleMerge.group(names.mapIndexed { i, n -> row("s$i", n, "en").toVodItem() }), emptyList(), emptyList())
        val s = search.similar("walle", shown("Wallet", "Cold Wallet", "Walled In", "The Wallers"), offered, ContentPolicy())
        assertEquals(listOf("WALL-E"), s.titles.map { it.best.name }); assertEquals(true, s.first)
        assertEquals(false, search.similar("spider man", shown("Spider Man"), offered, ContentPolicy()).first)
        assertEquals(false, search.similar("dangel", none, offered, ContentPolicy()).first)
    }

    @Test fun titlesTheProfileMayNotSeeStayOut() {
        // "adult" is not among the offered categories, and with no category list nothing is offered at all.
        assertEquals(emptyList<String>(), similar("spiderman parody"))
        assertEquals(emptyList<String>(), similar("spiderman", categories = emptyList()))
        assertNull(described("hindi movies", categories = emptyList()))
        assertNull(described("comedy movies", categories = emptyList()))
        assertEquals(emptyList<String>(), similar("spiderman", policy = ContentPolicy(allowedCategoryIds = setOf("hi"))))
        assertNull(described("hindi movies", policy = ContentPolicy(hiddenCategoryIds = setOf("hi"))))
    }
}
