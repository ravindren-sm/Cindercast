package io.github.ravindren_sm.openstream.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phrases a newcomer types, and names spelled differently from the portal's. */
class SmartSearchTest {
    private fun intent(text: String) = SearchIntent.parse(text)

    @Test fun phrasesThatDescribeTitles() {
        assertEquals(SearchIntent("", setOf("Hindi"), emptySet(), SavedKind.MOVIES, false), intent("hindi movies"))
        assertEquals(SearchIntent("", setOf("English"), setOf("Comedy"), SavedKind.SHOWS, false), intent("English comedy shows"))
        assertEquals(setOf("Hindi"), intent("bollywood")?.languages)
        assertEquals(true, intent("latest hindi movies")?.newest)
        assertEquals("Hindi movies", intent("hindi movies")?.label())
        assertTrue(intent("best kids movies")!!.describes)
    }

    @Test fun aNameWithAHint() {
        val i = intent("frozen in hindi")!!
        assertEquals("frozen", i.rest); assertEquals(setOf("Hindi"), i.languages)
        assertEquals("bluey", intent("bluey show")?.rest)
        assertEquals("family man", intent("family man hindi")?.rest)
    }

    @Test fun plainTitlesAreLeftAlone() {
        for (t in listOf("paddington", "3 idiots", "toy story", "family", "movies", "scary story", "man in black")) assertNull(t, intent(t))
        // Real titles with a language word: a name is left over, so the literal text is searched first.
        for (t in listOf("hindi medium", "english vinglish")) assertEquals(t, false, intent(t)!!.describes)
    }

    private fun close(typed: String, name: String) = NameMatch(typed).score(SearchRanking.normalize(name))

    @Test fun otherSpellingsAndPunctuationMatch() {
        for ((typed, name) in listOf(
            "spiderman" to "Spider-Man: Homecoming", "spider man" to "Spiderman", "walle" to "WALL·E", "wall e" to "WALL-E",
            "chota bheem" to "Chhota Bheem", "chhota bheem" to "Chota Bheem", "kabhi khushi kabhi gham" to "Kabhi Khushi Kabhie Gham",
            "amelie" to "Amélie", "padington" to "Paddington 2", "tare zamin par" to "Taare Zameen Par", "dangel" to "Dangal",
        )) assertNotNull("$typed / $name", close(typed, name))
    }

    @Test fun otherTitlesDoNotMatch() {
        for ((typed, name) in listOf("bluey" to "Double You", "frozen" to "Dozen", "dangal" to "Bengal Tiger", "cars" to "Oscars", "up" to "Upgrade")) {
            val m = NameMatch(typed)
            assertTrue("$typed / $name", !m.usable || m.score(SearchRanking.normalize(name)) == null)
        }
    }

    @Test fun shortTextMustEndWithAWord() {
        for (name in listOf("valley girl", "valentine", "wallet")) assertNull(name, NameMatch("walle").score(name, closeOnly = true))
        assertNotNull(NameMatch("walle").score("wall-e", closeOnly = true))
    }

    @Test fun theSameNameComesBeforeLongerAndLooserOnes() {
        val order = listOf("Spider-Man", "Spider-Man: Homecoming", "The Amazing Spider-Man").map { close("spiderman", it)!! }
        assertEquals(order.sorted(), order)
        assertNull(NameMatch("padington").score("paddingtin", closeOnly = true))
    }

    @Test fun aLargeIndexIsReadQuickly() {
        val names = List(100_000) { "the title number $it of a long list" }
        val m = NameMatch("kabhi khushi kabhi gham")
        val t = System.nanoTime(); names.forEach { m.score(it) }
        assertTrue((System.nanoTime() - t) / 1_000_000 < 5_000)
    }
}
