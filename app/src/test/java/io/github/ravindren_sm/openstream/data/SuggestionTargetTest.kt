package io.github.ravindren_sm.openstream.data

import androidx.room.Room
import io.github.ravindren_sm.openstream.profiles.FavoriteItems
import io.github.ravindren_sm.openstream.profiles.FavoritesState
import io.github.ravindren_sm.openstream.profiles.Kinds
import io.github.ravindren_sm.openstream.profiles.ProfileRepository
import io.github.ravindren_sm.openstream.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.openstream.profiles.db.OpenStreamDb
import io.github.ravindren_sm.openstream.provider.LiveChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A suggestion knows what it stands for, so choosing it opens the title or channel rather than searching for its name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SuggestionTargetTest {
    private lateinit var db: OpenStreamDb
    private lateinit var repo: ProfileRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), OpenStreamDb::class.java).allowMainThreadQueries().build()
        repo = ProfileRepository(db)
    }
    @After fun tearDown() = db.close()

    private fun row(kind: String, id: String, name: String, ord: Int) = CatalogTitleEntity(kind, id, name, name.lowercase(), null, null, "/$id", null, "1", null, null, null, ord)

    @Test fun everySourceCarriesWhatItOpens() = runBlocking {
        val p = repo.create("Tester", 0, isKids = false)
        db.catalogIndex().putTitles(listOf(row("MOVIE", "m1", "River Tale", 0), row("MOVIE", "m2", "River Tale 4K", 1), row("SHOW", "s1", "River Days", 2)))
        repo.recordSearch(p.id, "river boats")
        repo.recordProgress(p.id, "k", Kinds.EPISODE, "s9", "River Watch", "S1 E1", null, 600_000, 1_200_000, playCmd = "/e")
        val channels = listOf(LiveChannel("c1", "1", "River News HD", null), LiveChannel("c2", "2", "River News FHD", null))
        val favs = FavoritesState(repo, { p.id }, CoroutineScope(Dispatchers.Unconfined))
        val fav = FavoriteItems.ofChannel(LiveChannel("c7", "7", "River Radio", "/7"))
        repo.setFavorite(p.id, Kinds.CHANNEL, "c7", "River Radio", null, true, fav)
        favs.reload()
        val sources = SearchSources(repo, favs, db.catalogIndex()) { channels }
        val by = sources.suggestions(p.id, "river").groupBy { it.source }

        assertNull(by.getValue(SuggestionSource.RECENT).single().target)
        val watched = by.getValue(SuggestionSource.WATCHED).single().target as SuggestionTarget.Title
        assertEquals("s9", watched.best.id); assertTrue(watched.best.isSeries)
        assertEquals(listOf("c2", "c1"), (by.getValue(SuggestionSource.CHANNEL).single().target as SuggestionTarget.Channel).feeds.map { it.id })
        assertEquals("c7", (by.getValue(SuggestionSource.FAVORITE).single().target as SuggestionTarget.Channel).feeds.single().id)
        val titles = by.getValue(SuggestionSource.TITLE)
        val movie = titles.first { it.text.startsWith("River Tale") }.target as SuggestionTarget.Title
        assertEquals(listOf("m2", "m1"), movie.versions.map { it.id })
        val show = titles.first { it.text == "River Days" }
        assertEquals("s1", (show.target as SuggestionTarget.Title).best.id)
        assertEquals("Show", show.label)

        // A Kids profile has no Live TV: no channel is offered, not even a favorite one.
        assertTrue(sources.suggestions(p.id, "river", kids = KidsRules(8)).none { it.target is SuggestionTarget.Channel })
    }
}
