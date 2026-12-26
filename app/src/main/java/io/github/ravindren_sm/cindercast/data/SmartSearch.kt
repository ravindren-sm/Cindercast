package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.profiles.db.CatalogIndexDao
import io.github.ravindren_sm.cindercast.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.cindercast.profiles.db.TitleTagDao
import io.github.ravindren_sm.cindercast.provider.PortalText
import io.github.ravindren_sm.cindercast.provider.VodItem

/**
 * What the portal's own search cannot do, using the title index on this device: phrases that describe titles ("hindi movies",
 * see [SearchIntent]) and names spelled differently (see [NameMatch]). Both leave out what the profile may not see: [categories]
 * holds the categories offered to the viewer (adult ones already removed) and the policy is applied to every title.
 */
class SmartSearch(private val dao: CatalogIndexDao, private val tags: TitleTagDao, private val enrich: (List<VodItem>) -> List<VodItem> = { it }) {

    /** Titles for a phrase that describes them, or null when the text is not such a phrase or nothing on the device fits. */
    suspend fun described(intent: SearchIntent, categories: List<VodCategory>, policy: ContentPolicy, filtersOn: Boolean): SearchResults? {
        val kind = when (intent.kind) { SavedKind.MOVIES -> "MOVIE"; SavedKind.SHOWS -> "SHOW"; SavedKind.BOTH -> null }
        // The category says which language a title is offered in ("HINDI DUB | ENGLISH MOVIES"); the original language would not.
        val ids = categories.filter { c ->
            policy.passesCategory(c.id) && (intent.languages.isEmpty() || FilterRules.languagesIn(PortalText.decodeEntities(c.title)).any { it in intent.languages })
        }.map { it.id }
        if (ids.isEmpty()) return null
        val g = intent.genres.map { SavedGenres.spellings(it) }
        val (g1, g1b) = g.getOrNull(0) ?: (null to null)
        val (g2, g2b) = g.getOrNull(1) ?: (null to null)
        val from = ids.take(MAX_CATEGORIES)
        suspend fun known(l1: String?, l2: String?) = if (intent.newest) emptyList() else dao.knownInCategories(from, KNOWN_VOTES, l1, l2, kind, g1, g1b, g2, g2b, SCAN)
        // "Hindi movies" means films made in Hindi first; the portal's Hindi categories are mostly dubbed foreign ones.
        val made = intent.languages.mapNotNull { SavedLanguages.codeOf(it) }.take(2)
        val originals = if (made.isEmpty()) emptyList() else known(made[0], made.getOrNull(1))
        val known = (originals + known(null, null)).distinctBy { it.kind to it.id }
        val items = (if (known.size >= ENOUGH_KNOWN) known else dao.inCategories(from, kind, g1, g1b, g2, g2b, if (intent.newest) 1 else 0, SCAN)).map { it.toVodItem() }
        val seen = visible(items, categories, policy)
        if (seen.isEmpty()) return null
        val votes = if (intent.newest) emptyMap() else seen.map { it.id }.distinct().chunked(500).flatMap { tags.votes(it) }.associate { (it.id to (it.kind == "SHOW")) to it.votes }
        val original = originals.mapTo(HashSet()) { it.id to (it.kind == "SHOW") }
        fun row(items: List<VodItem>) = TitleMerge.group(items).let { g -> if (intent.newest) g else g.sortedWith(compareByDescending<TitleGroup> { t -> t.versions.any { (it.id to it.isSeries) in original } }
            .thenByDescending { t -> standing(t, t.versions.maxOf { votes[it.id to it.isSeries] ?: 0 }) }) }.take(ROW)
        val movies = row(seen.filter { !it.isSeries })
        val shows = row(seen.filter { it.isSeries })
        val note = "Showing ${intent.label()}, ${if (intent.newest) "newest" else "best known"} first." + if (filtersOn) " Your filters are not used for this." else ""
        SearchHooks.event("described movies=${movies.size} shows=${shows.size}")
        return SearchResults(movies, shows, emptyList(), note = note)
    }

    /** [first]: see [SearchResults.similarFirst]. */
    class Similar(val titles: List<TitleGroup>, val first: Boolean)

    /** Titles whose names resemble [query] and are not among [shown]. Reads every name in the index, in portions. */
    suspend fun similar(query: String, shown: SearchResults, categories: List<VodCategory>, policy: ContentPolicy): Similar {
        val matcher = NameMatch(query)
        if (!matcher.usable) return NONE
        val titles = shown.movies + shown.shows
        val q = SearchRanking.normalize(query)
        // Enough was found: look only for the same name written differently.
        val closeOnly = titles.size >= ENOUGH
        // The name typed, whole: "Wallet" starts with "walle" but is another word.
        val named = titles.any { g -> SearchRanking.normalize(g.best.name).let { it == q || (it.startsWith(q) && !it[q.length].isLetterOrDigit()) } }
        if (closeOnly && named) return NONE
        val best = ArrayList<Pair<Int, Long>>()
        var after = 0L
        while (true) {
            val names = dao.namesAfter(after, PORTION)
            for (n in names) matcher.score(n.nameKey, closeOnly)?.let { best += it to n.rowNumber }
            if (names.size < PORTION) break
            after = names.last().rowNumber
        }
        // Any title with the very letters typed makes the merely similar ones noise ("bluey" and everything called Blue).
        val exact = best.filter { it.first < NameMatch.LOOSE }
        val order = exact.ifEmpty { best }.sortedBy { it.first }.take(CANDIDATES).map { it.second }
        if (order.isEmpty()) return NONE
        // Asked for one by one so each row keeps its place in the order.
        val rows: List<CatalogTitleEntity> = order.mapNotNull { dao.titleAt(it) }
        val known = titles.flatMapTo(HashSet()) { g -> g.versions.map { it.id } }
        val found = TitleMerge.group(visible(rows.map { it.toVodItem() }.filter { it.id !in known }, categories, policy)).take(if (exact.isEmpty()) LOOSE else ROW)
        SearchHooks.event("similar candidates=${best.size} shown=${found.size}")
        val same = found.firstOrNull()?.let { matcher.score(SearchRanking.normalize(it.best.name), closeOnly = true) }
        return Similar(found, first = !named && same != null && same < NameMatch.INSIDE)
    }

    /**
     * How likely a viewer who named no title wants this one. The rating alone puts films nobody has heard of first (a few voters
     * give them a 9), so it counts in full only with many votes; a title the portal carries in several versions is a known one, and a cinema recording is nobody's first choice.
     */
    private fun standing(g: TitleGroup, votes: Int): Double {
        val v = g.best
        val rating = v.imdbRating ?: v.kinopoiskRating?.coerceAtMost(7.0) ?: 5.0
        val trusted = (votes * rating + FEW_VOTES * 5.5) / (votes + FEW_VOTES)
        return trusted + 0.2 * (g.versions.size - 1).coerceAtMost(5) + (if (TitleMerge.qualityScore(v.name) == 0) -3.0 else 0.0)
    }

    private fun visible(items: List<VodItem>, categories: List<VodCategory>, policy: ContentPolicy): List<VodItem> {
        val offered = categories.mapTo(HashSet()) { it.id }
        // Without the category list nothing can be told apart from the categories the viewer may not see, so nothing is shown.
        return enrich(items.filter { it.categoryId in offered }).filter { policy.passes(it) }
    }

    private companion object {
        val NONE = Similar(emptyList(), first = false)
        const val FEW_VOTES = 5_000.0
        const val LOOSE = 12
        const val PORTION = 5_000
        const val CANDIDATES = 60
        const val SCAN = 400
        const val KNOWN_VOTES = 3_000
        const val ENOUGH_KNOWN = 60
        const val ROW = 40
        const val ENOUGH = 4
        const val MAX_CATEGORIES = 400
    }
}
