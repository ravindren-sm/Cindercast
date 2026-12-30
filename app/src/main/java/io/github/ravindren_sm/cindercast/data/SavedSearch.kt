package io.github.ravindren_sm.cindercast.data

import android.content.SharedPreferences
import io.github.ravindren_sm.cindercast.profiles.CategoryRules
import io.github.ravindren_sm.cindercast.profiles.db.CatalogIndexDao
import io.github.ravindren_sm.cindercast.provider.VodItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Which kinds of title a saved search covers. */
enum class SavedKind { BOTH, MOVIES, SHOWS }

/**
 * A named, editable search that runs against the title index on the device (no typing, no portal request).
 *
 * [genres] are display names ("Comedy", "Science Fiction", "Sci-Fi"); the query matches both spellings of a genre (see [SavedGenres]).
 * [allGenres] true: a title needs EVERY chosen genre; false: ANY of them. [languages] are the tag service's codes ("en", "sv").
 * Limits applied when the query runs: at most [MAX_GENRES] genres and [MAX_LANGUAGES] languages (extras are ignored).
 */
data class SavedSearch(
    val id: String,
    val name: String,
    val genres: Set<String> = emptySet(),
    val allGenres: Boolean = false,
    val languages: Set<String> = emptySet(),
    val minRating: Double? = null,
    val yearFrom: Int? = null,
    val kind: SavedKind = SavedKind.BOTH,
    val sort: BrowseSort = BrowseSort.BEST,
) {
    /** No criteria at all: running it would list the whole index. */
    val isEmpty: Boolean get() = genres.isEmpty() && languages.isEmpty() && minRating == null && yearFrom == null && kind == SavedKind.BOTH

    /** Compact description, for example "Comedy + Sci-Fi · English · 6+ · from 2010" ("+" joins genres that must all match, "/" any). */
    fun summary(): String {
        val parts = buildList {
            when (kind) { SavedKind.MOVIES -> add("Movies"); SavedKind.SHOWS -> add("Shows"); SavedKind.BOTH -> Unit }
            if (genres.isNotEmpty()) add(genres.joinToString(if (allGenres) " + " else " / "))
            if (languages.isNotEmpty()) add(languages.joinToString(" / ") { SavedLanguages.nameOf(it) })
            minRating?.let { add(ratingText(it)) }
            yearFrom?.let { add("from $it") }
        }
        return if (parts.isEmpty()) "Everything" else parts.joinToString(" · ")
    }

    /** A short default name when the viewer gives none, for example "English Comedy / Sci-Fi Movies 6+ from 2010". */
    fun autoName(): String {
        val kindWord = when (kind) {
            SavedKind.MOVIES -> "Movies"; SavedKind.SHOWS -> "Shows"
            SavedKind.BOTH -> if (genres.isEmpty() && languages.isEmpty()) "Titles" else ""
        }
        val text = listOf(
            languages.joinToString(" / ") { SavedLanguages.nameOf(it) },
            genres.joinToString(if (allGenres) " + " else " / "),
            kindWord,
            minRating?.let { ratingText(it) }.orEmpty(),
            yearFrom?.let { "from $it" }.orEmpty(),
        ).filter { it.isNotEmpty() }.joinToString(" ")
        return text.take(40).trim()
    }

    /** Converts this saved search into [SearchFilters] for opening on the Search tab. */
    fun toSearchFilters(): SearchFilters {
        val knownLangs = SearchFilters.LANGUAGE_NAMES.toSet()
        val langNames = languages.map { SavedLanguages.nameOf(it) }.filter { it in knownLangs }.toSet()
        val scope = when (kind) {
            SavedKind.BOTH -> SearchScope.ALL
            SavedKind.MOVIES -> SearchScope.MOVIES
            SavedKind.SHOWS -> SearchScope.SHOWS
        }
        val searchSort = when (sort) {
            BrowseSort.BEST, BrowseSort.IMDB, BrowseSort.KINOPOISK -> SearchSort.TOP_RATED
            BrowseSort.YEAR, BrowseSort.NEWEST -> SearchSort.NEWEST
            BrowseSort.NAME -> SearchSort.RELEVANCE
        }
        return SearchFilters(
            languages = langNames,
            genres = genres,
            minRating = minRating,
            yearFrom = yearFrom,
            scope = scope,
            sort = searchSort,
        )
    }

    private fun ratingText(r: Double) = (if (r == Math.floor(r)) r.toInt().toString() else r.toString()) + "+"

    companion object {
        const val MAX_GENRES = 4
        const val MAX_LANGUAGES = 4
    }
}

/** Language codes of the tag service and their names. */
object SavedLanguages {
    private val names = mapOf(
        "en" to "English", "hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu", "ml" to "Malayalam", "kn" to "Kannada", "bn" to "Bengali",
        "pa" to "Punjabi", "mr" to "Marathi", "ko" to "Korean", "ja" to "Japanese", "zh" to "Chinese", "es" to "Spanish", "fr" to "French",
        "de" to "German", "it" to "Italian", "pt" to "Portuguese", "ru" to "Russian", "tr" to "Turkish", "ar" to "Arabic", "sv" to "Swedish",
    )
    fun nameOf(code: String): String = names[code.lowercase()] ?: code
    /** The tag service's code for a language name ("English" gives "en"), or null when the name is not known. */
    fun codeOf(name: String): String? = names.entries.firstOrNull { it.value.equals(name.trim(), ignoreCase = true) }?.key
}

/**
 * A saved search made from the Search tab's filters, so the viewer can list titles with those filters without typing.
 * Languages and genres carry over; the minimum rating carries over; category choices and the English-subtitles choice have no
 * meaning for the title index and are dropped ([dropsCategoriesOrSubtitles] says when). Genres are capped at four, languages at four.
 */
fun SavedSearch.Companion.fromFilters(id: String, f: SearchFilters): SavedSearch =
    SavedSearch(
        id = id, name = "",
        genres = f.genres.sorted().take(SavedSearch.MAX_GENRES).toSet(),
        languages = f.languages.mapNotNull { SavedLanguages.codeOf(it) }.sorted().take(SavedSearch.MAX_LANGUAGES).toSet(),
        minRating = f.minRating,
    ).let { it.copy(name = it.autoName()) }

/** True when [f] has choices that [SavedSearch.Companion.fromFilters] cannot carry over. */
fun dropsCategoriesOrSubtitles(f: SearchFilters): Boolean = f.categoryIds.isNotEmpty() || f.englishSubtitles

/**
 * The two spellings the index may hold for one genre. Portal lists say "Sci-Fi", the tag service (TMDB) says "Science Fiction".
 * TMDB's combined TV genres ("Sci-Fi & Fantasy", "Action & Adventure", "War & Politics") already contain "Sci-Fi", "Action",
 * "Adventure", "War" as substrings, so the substring match finds them without extra entries. The result is the pair
 * (first, second); the second equals the first when there is no alternative.
 */
object SavedGenres {
    private val scifi = setOf("sci-fi", "science fiction", "sci fi", "scifi", "science-fiction")
    fun spellings(genre: String): Pair<String, String> {
        val g = genre.trim()
        return if (g.lowercase() in scifi) "Sci-Fi" to "Science Fiction" else g to g
    }
}

/** Reads and writes saved searches as JSON; no Android classes, so it is unit-testable. */
object SavedSearchCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(list: List<SavedSearch>): String = buildJsonArray {
        list.forEach { s ->
            add(buildJsonObject {
                put("id", s.id); put("name", s.name)
                put("genres", buildJsonArray { s.genres.forEach { add(JsonPrimitive(it)) } })
                put("allGenres", s.allGenres)
                put("languages", buildJsonArray { s.languages.forEach { add(JsonPrimitive(it)) } })
                s.minRating?.let { put("minRating", it) }
                s.yearFrom?.let { put("yearFrom", it) }
                put("kind", s.kind.name); put("sort", s.sort.name)
            })
        }
    }.toString()

    /** Reads [encode]'s output; missing fields take defaults, unknown fields are ignored, entries without an id are dropped, unreadable text gives nothing. */
    fun decode(text: String?): List<SavedSearch> = try {
        if (text.isNullOrBlank()) emptyList()
        else (json.parseToJsonElement(text) as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun strings(k: String): Set<String> = (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toCollection(LinkedHashSet())
            val id = s("id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            SavedSearch(
                id = id, name = s("name").orEmpty(),
                genres = strings("genres"), allGenres = (o["allGenres"] as? JsonPrimitive)?.booleanOrNull ?: false,
                languages = strings("languages"),
                minRating = (o["minRating"] as? JsonPrimitive)?.doubleOrNull,
                yearFrom = (o["yearFrom"] as? JsonPrimitive)?.intOrNull,
                kind = SavedKind.entries.firstOrNull { it.name == s("kind") } ?: SavedKind.BOTH,
                sort = BrowseSort.entries.firstOrNull { it.name == s("sort") } ?: BrowseSort.BEST,
            )
        }
    } catch (_: Exception) { emptyList() }
}

/** Each profile's saved searches, kept on the device under a key that names the profile. */
class SavedSearchStore(private val prefs: SharedPreferences) {
    private fun key(profileId: Long) = "p$profileId.saved_searches"

    fun list(profileId: Long): List<SavedSearch> = SavedSearchCodec.decode(prefs.getString(key(profileId), null))
    fun get(profileId: Long, id: String): SavedSearch? = list(profileId).firstOrNull { it.id == id }

    /** Inserts, or replaces the search with the same id in place (order kept); a new one goes last. Returns the list now stored. */
    fun save(profileId: Long, search: SavedSearch): List<SavedSearch> {
        val old = list(profileId)
        val next = if (old.any { it.id == search.id }) old.map { if (it.id == search.id) search else it } else old + search
        write(profileId, next)
        return next
    }

    fun delete(profileId: Long, id: String): List<SavedSearch> {
        val next = list(profileId).filterNot { it.id == id }
        write(profileId, next)
        return next
    }

    fun newId(): String = java.util.UUID.randomUUID().toString().take(8)

    private fun write(profileId: Long, list: List<SavedSearch>) { prefs.edit().putString(key(profileId), SavedSearchCodec.encode(list)).apply() }
}

/** Runs a [SavedSearch] against the title index on the device, with optional category-language fallback and live whole-catalog scan. */
class SavedSearchRunner(private val dao: CatalogIndexDao, private val enricher: TagEnricher? = null) {
    class Result(val items: List<VodItem>, val total: Int, val sourceNote: String? = null)

    suspend fun run(
        s: SavedSearch,
        limit: Int = 600,
        policy: ContentPolicy = ContentPolicy(),
        categories: List<VodCategory> = emptyList(),
    ): Result {
        val allowed = policy.allowedCategoryIds
        if (allowed != null && allowed.isEmpty()) return Result(emptyList(), 0)
        val g = s.genres.take(SavedSearch.MAX_GENRES).map { SavedGenres.spellings(it) }
        val l = s.languages.take(SavedSearch.MAX_LANGUAGES).map { it.trim().lowercase() }
        val kind = when (s.kind) { SavedKind.MOVIES -> "MOVIE"; SavedKind.SHOWS -> "SHOW"; SavedKind.BOTH -> null }
        val all = if (s.allGenres) 1 else 0
        val total = dao.savedSearchCount(
            kind, g.getOrNull(0)?.first, g.getOrNull(1)?.first, g.getOrNull(2)?.first, g.getOrNull(3)?.first,
            g.getOrNull(0)?.second, g.getOrNull(1)?.second, g.getOrNull(2)?.second, g.getOrNull(3)?.second,
            all, l.getOrNull(0), l.getOrNull(1), l.getOrNull(2), l.getOrNull(3), s.minRating, s.yearFrom,
        )
        val hasPolicyFilter = allowed != null || policy.hiddenCategoryIds.isNotEmpty() || policy.isKids || policy.active
        var items: List<VodItem> = emptyList()

        if (total > 0) {
            var scanLimit = if (hasPolicyFilter) minOf(maxOf(limit, INITIAL_POLICY_SCAN), total) else limit
            var scannedAll = false
            while (true) {
                val rows = dao.savedSearch(
                    kind, g.getOrNull(0)?.first, g.getOrNull(1)?.first, g.getOrNull(2)?.first, g.getOrNull(3)?.first,
                    g.getOrNull(0)?.second, g.getOrNull(1)?.second, g.getOrNull(2)?.second, g.getOrNull(3)?.second,
                    all, l.getOrNull(0), l.getOrNull(1), l.getOrNull(2), l.getOrNull(3), s.minRating, s.yearFrom, s.sort.code, scanLimit,
                )
                val categoryFiltered = rows.filter { policy.passesCategory(it.categoryId) }
                val vodItems = categoryFiltered.map { it.toVodItem() }
                val enriched = enricher?.enrich(vodItems) ?: vodItems
                val passing = enriched.filter { policy.passes(it) }
                items = if (passing.size > limit) passing.take(limit) else passing
                scannedAll = rows.size < scanLimit || scanLimit >= total || scanLimit >= MAX_POLICY_SCAN || !hasPolicyFilter
                if (items.size >= limit || scannedAll) break
                scanLimit = minOf(scanLimit * 2, total, MAX_POLICY_SCAN)
            }
        }

        // Category-language fallback: if TMDB tagging hasn't run, match untagged local index rows using portal category titles.
        if (s.languages.isNotEmpty() && categories.isNotEmpty() && items.size < limit) {
            val targetLangNames = s.languages.map { SavedLanguages.nameOf(it) }.toSet()
            val langCatIds = FilterRules.plan(categories, SearchFilters(languages = targetLangNames)).allIds
            if (langCatIds.isNotEmpty()) {
                val fallbackTotal = dao.savedSearchCount(
                    kind, g.getOrNull(0)?.first, g.getOrNull(1)?.first, g.getOrNull(2)?.first, g.getOrNull(3)?.first,
                    g.getOrNull(0)?.second, g.getOrNull(1)?.second, g.getOrNull(2)?.second, g.getOrNull(3)?.second,
                    all, null, null, null, null, s.minRating, s.yearFrom,
                )
                if (fallbackTotal > 0) {
                    val fetchLimit = minOf(maxOf(limit * 2, INITIAL_POLICY_SCAN), fallbackTotal, MAX_POLICY_SCAN)
                    val rows = dao.savedSearch(
                        kind, g.getOrNull(0)?.first, g.getOrNull(1)?.first, g.getOrNull(2)?.first, g.getOrNull(3)?.first,
                        g.getOrNull(0)?.second, g.getOrNull(1)?.second, g.getOrNull(2)?.second, g.getOrNull(3)?.second,
                        all, null, null, null, null, s.minRating, s.yearFrom, s.sort.code, fetchLimit,
                    )
                    val seenIds = items.mapTo(HashSet()) { it.id }
                    val extraRaw = rows
                        .filter { it.id !in seenIds && it.categoryId in langCatIds && policy.passesCategory(it.categoryId) }
                        .map { it.toVodItem() }
                        .filter { FilterRules.titleMatchesLanguage(it.name, targetLangNames) }
                    val extraEnriched = enricher?.enrich(extraRaw) ?: extraRaw
                    val extra = extraEnriched.filter { policy.passes(it) }
                    if (extra.isNotEmpty()) {
                        items = (items + extra).take(limit)
                        val note = if (total == 0) "Local index · matched by category" else null
                        return Result(items, items.size, sourceNote = note)
                    }
                }
            }
        }

        val adjustedTotal = if (hasPolicyFilter || total == 0) items.size else total
        return Result(items, adjustedTotal)
    }

    /**
     * Scans matching live portal categories alongside any local index hits, so Saved Searches return useful results
     * even when the on-device title index is empty, paused, or untagged.
     */
    suspend fun runWholeCatalog(
        s: SavedSearch,
        vodCatalog: VodCatalog,
        policy: ContentPolicy = ContentPolicy(),
        allowAdult: Boolean = false,
        limit: Int = 600,
    ): Result {
        val allowed = policy.allowedCategoryIds
        if (allowed != null && allowed.isEmpty()) return Result(emptyList(), 0)
        val catsResult = vodCatalog.allCategories()
        val allCats = (catsResult as? CatalogResult.Ok)?.value ?: return run(s, limit, policy)
        val local = run(s, limit, policy, categories = allCats)
        val targetLangNames = s.languages.map { SavedLanguages.nameOf(it) }.toSet()

        val permittedCats = allCats.filter { cat ->
            policy.passesCategory(cat.id) &&
                (allowAdult || !CategoryRules.isAdult(cat.title)) &&
                when (s.kind) {
                    SavedKind.MOVIES -> VodCategory.kindOf(cat.title) == VodKind.MOVIES
                    SavedKind.SHOWS -> VodCategory.kindOf(cat.title) == VodKind.SHOWS
                    SavedKind.BOTH -> true
                }
        }
        val langMatchedCats = if (targetLangNames.isNotEmpty()) {
            permittedCats.filter { FilterRules.languagesIn(it.title).any { l -> l in targetLangNames } }
                .ifEmpty { permittedCats }
        } else permittedCats

        val genreSpellings = s.genres.take(SavedSearch.MAX_GENRES).map { SavedGenres.spellings(it) }
        fun catMatchesAnyGenre(title: String): Boolean {
            val lower = title.lowercase()
            return genreSpellings.any { (a, b) -> a.lowercase() in lower || b.lowercase() in lower }
        }

        val orderedCats = if (genreSpellings.isNotEmpty()) {
            val (genreCats, otherCats) = langMatchedCats.partition { catMatchesAnyGenre(it.title) }
            genreCats.ifEmpty { otherCats }
        } else langMatchedCats
        val selectedCats = orderedCats.take(MAX_LIVE_CATEGORIES)

        val liveItems = mutableListOf<VodItem>()
        var scannedCats = 0
        for (cat in selectedCats) {
            scannedCats++
            val catMatchesGenre = genreSpellings.isNotEmpty() && catMatchesAnyGenre(cat.title)
            var fetched = 0
            for (page in 1..LIVE_PAGES_PER_CATEGORY) {
                val r = vodCatalog.titles(cat.id, page)
                val p = (r as? CatalogResult.Ok)?.value ?: break
                val raw = p.items.map { item ->
                    if (item.categoryId == null) {
                        VodItem(
                            id = item.id, name = item.name, isSeries = item.isSeries, isSeason = item.isSeason,
                            isEpisode = item.isEpisode, cmd = item.cmd, episodeNumbers = item.episodeNumbers,
                            isFile = item.isFile, fileCmds = item.fileCmds, year = item.year,
                            description = item.description, actors = item.actors, director = item.director,
                            genres = item.genres, imdbRating = item.imdbRating, kinopoiskRating = item.kinopoiskRating,
                            age = item.age, posterUri = item.posterUri, tmdbRating = item.tmdbRating, categoryId = cat.id,
                        )
                    } else item
                }
                val enriched = enricher?.enrich(raw) ?: raw
                liveItems += enriched.filter { item ->
                    val effectiveCat = item.categoryId ?: cat.id
                    if (!policy.passesCategory(effectiveCat) || !policy.passes(item)) return@filter false
                    val kindOk = when (s.kind) {
                        SavedKind.MOVIES -> !item.isSeries
                        SavedKind.SHOWS -> item.isSeries
                        SavedKind.BOTH -> true
                    }
                    if (!kindOk) return@filter false
                    if (s.minRating != null) {
                        val rating = item.imdbRating ?: item.kinopoiskRating ?: return@filter false
                        if (rating < s.minRating) return@filter false
                    }
                    if (s.yearFrom != null) {
                        val yr = item.year?.trim()?.take(4)?.toIntOrNull() ?: return@filter false
                        if (yr < s.yearFrom) return@filter false
                    }
                    if (!FilterRules.titleMatchesLanguage(item.name, targetLangNames)) return@filter false
                    if (genreSpellings.isNotEmpty()) {
                        val gText = item.genres?.lowercase().orEmpty()
                        val genreOk = if (gText.isBlank()) {
                            !s.allGenres && catMatchesGenre
                        } else if (s.allGenres) {
                            genreSpellings.all { (a, b) -> a.lowercase() in gText || b.lowercase() in gText }
                        } else {
                            genreSpellings.any { (a, b) -> a.lowercase() in gText || b.lowercase() in gText }
                        }
                        if (!genreOk) return@filter false
                    }
                    true
                }
                fetched += p.items.size
                if (!p.hasMore(fetched)) break
            }
        }

        val combined = (local.items + liveItems).distinctBy { it.id }
        val grouped = TitleMerge.group(combined).map { it.best }
        val sorted = when (s.sort) {
            BrowseSort.BEST -> grouped.sortedByDescending { it.imdbRating ?: it.kinopoiskRating?.coerceAtMost(8.0) ?: -1.0 }
            BrowseSort.IMDB -> grouped.sortedByDescending { it.imdbRating ?: -1.0 }
            BrowseSort.KINOPOISK -> grouped.sortedByDescending { it.kinopoiskRating ?: -1.0 }
            BrowseSort.YEAR, BrowseSort.NEWEST -> grouped.sortedByDescending { it.year?.trim()?.take(4)?.toIntOrNull() ?: Int.MIN_VALUE }
            BrowseSort.NAME -> grouped.sortedBy { it.name.lowercase() }
        }.take(limit)

        val label = if (scannedCats == 1) "1 category" else "$scannedCats categories"
        return Result(sorted, sorted.size, sourceNote = "Whole catalog · $label")
    }

    private companion object {
        const val INITIAL_POLICY_SCAN = 500
        const val MAX_POLICY_SCAN = 20_000
        const val MAX_LIVE_CATEGORIES = 6
        const val LIVE_PAGES_PER_CATEGORY = 2
    }
}
