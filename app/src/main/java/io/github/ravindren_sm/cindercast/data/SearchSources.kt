package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.profiles.FavoriteItems
import io.github.ravindren_sm.cindercast.profiles.FavoritesState
import io.github.ravindren_sm.cindercast.profiles.Kinds
import io.github.ravindren_sm.cindercast.profiles.ProfileRepository
import io.github.ravindren_sm.cindercast.profiles.db.CatalogIndexDao
import io.github.ravindren_sm.cindercast.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.cindercast.profiles.db.FavoriteEntity
import io.github.ravindren_sm.cindercast.profiles.db.HistoryEntity
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import io.github.ravindren_sm.cindercast.provider.VodItem

/**
 * Gathers the text the device already has for [SuggestionEngine]: the profile's recent searches, favorites and watch
 * history, the channel names (once the channel list has been read), and the local title index. No portal request.
 */
class SearchSources(
    private val repo: ProfileRepository,
    private val favorites: FavoritesState,
    private val index: CatalogIndexDao,
    private val channels: () -> List<LiveChannel>,
) {
    suspend fun suggestions(
        profileId: Long,
        query: String,
        kids: KidsRules? = null,
        allowedCategoryIds: Set<String>? = null,
        hiddenCategoryIds: Set<String> = emptySet(),
        languages: Set<String> = emptySet(),
        languageCategoryIds: Set<String>? = null,
    ): List<Suggestion> {
        val effectiveAllowed = when {
            allowedCategoryIds != null && languageCategoryIds != null -> allowedCategoryIds intersect languageCategoryIds
            allowedCategoryIds != null -> allowedCategoryIds
            else -> languageCategoryIds
        }
        val policy = ContentPolicy(kids = kids, allowedCategoryIds = effectiveAllowed, hiddenCategoryIds = hiddenCategoryIds)
        val q = SearchRanking.normalize(query)
        val sources = mutableMapOf<SuggestionSource, List<String>>()
        var favs: List<FavoriteEntity> = emptyList()
        var watched: List<HistoryEntity> = emptyList()
        var live: List<LiveChannel> = emptyList()
        var rows: List<CatalogTitleEntity> = emptyList()
        val recent = if (profileId > 0) repo.recentSearches(profileId, 8) else emptyList()
        sources[SuggestionSource.RECENT] = recent.filter { (kids == null || kids.allowsText(it)) && FilterRules.titleMatchesLanguage(it, languages) }
        if (q.isNotEmpty()) {
            // A Kids profile has no Live TV, so a favorite channel is not offered there either.
            favs = favorites.all.filter { kids == null || it.kind != Kinds.CHANNEL }
            watched = if (profileId > 0) repo.recentlyWatched(profileId, 40) else emptyList()
            live = if (kids == null) channels() else emptyList()
            sources[SuggestionSource.FAVORITE] = favs.map { it.name }.filter { (kids == null || kids.allowsText(it)) && FilterRules.titleMatchesLanguage(it, languages) }
            sources[SuggestionSource.WATCHED] = watched.map { it.title }.filter { (kids == null || kids.allowsText(it)) && FilterRules.titleMatchesLanguage(it, languages) }
            sources[SuggestionSource.CHANNEL] = live.map { it.name }.filter { FilterRules.titleMatchesLanguage(it, languages) }
            if (q.length >= 2) {
                rows = titlesFor(q, policy, languages)
                sources[SuggestionSource.TITLE] = rows.map { it.name }
            }
        }
        val titleGroups by lazy { TitleMerge.group(rows.map { it.toVodItem() }) }
        return SuggestionEngine.suggest(query, sources).map { s ->
            val target: SuggestionTarget? = when (s.source) {
                SuggestionSource.RECENT -> null
                SuggestionSource.FAVORITE -> favs.firstOrNull { it.name.trim() == s.text }?.let { f ->
                    if (f.kind == Kinds.CHANNEL) SuggestionTarget.Channel(listOf(FavoriteItems.toChannel(f))) else SuggestionTarget.Title(listOf(FavoriteItems.toVod(f)))
                }
                SuggestionSource.WATCHED -> watched.firstOrNull { it.title.trim() == s.text }?.let { SuggestionTarget.Title(listOf(titleOf(it))) }
                SuggestionSource.CHANNEL -> live.firstOrNull { it.name.trim() == s.text }?.let { c ->
                    val key = ChannelVersions.key(c.name)
                    SuggestionTarget.Channel(if (key.isEmpty()) listOf(c) else SearchRanking.groupChannels(live.filter { ChannelVersions.key(it.name) == key }).first().feeds)
                }
                SuggestionSource.TITLE -> titleGroups.firstOrNull { g -> g.versions.any { it.name.trim() == s.text } }?.let { SuggestionTarget.Title(it.versions) }
            }
            Suggestion(s.text, s.source, target)
        }
    }

    suspend fun suggestions(
        profileId: Long,
        query: String,
        policy: ContentPolicy,
        languages: Set<String> = emptySet(),
        languageCategoryIds: Set<String>? = null,
    ): List<Suggestion> =
        suggestions(profileId, query, policy.kids, policy.allowedCategoryIds, policy.hiddenCategoryIds, languages, languageCategoryIds)

    /** The movie or show behind a watch-history entry (an episode's entry carries its show's id and name). */
    private fun titleOf(h: HistoryEntity): VodItem {
        val show = h.kind == Kinds.EPISODE
        return VodItem(h.titleId, h.title, isSeries = show, isSeason = false, isEpisode = false, cmd = h.playCmd.takeIf { !show }, episodeNumbers = emptyList(), posterUri = h.posterUri)
    }

    private suspend fun titlesFor(q: String, policy: ContentPolicy, languages: Set<String> = emptySet()): List<CatalogTitleEntity> {
        val allowed = policy.allowedCategoryIds
        if (allowed != null && allowed.isEmpty()) return emptyList()
        val kids = policy.kids
        val hasFilter = allowed != null || policy.hiddenCategoryIds.isNotEmpty() || kids != null || languages.isNotEmpty()
        val fts = ftsPrefixQuery(q)
        val rows: List<CatalogTitleEntity> = if (fts != null) {
            index.searchFtsFiltered(
                ftsQuery = fts,
                filterCats = if (allowed != null) 1 else 0,
                categoryIds = allowed?.toList().orEmpty().ifEmpty { listOf("") },
                kind = null,
                minYear = null,
                minRating = null,
                includeUnrated = 1,
                limit = if (hasFilter) FTS_FILTERED_LIMIT else MAX_TITLE_ROWS,
            )
        } else {
            val esc = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            val fetchLimit = if (hasFilter) FILTERED_INDEX_SCAN_LIMIT else MAX_TITLE_ROWS
            index.match("$esc%", "% $esc%", fetchLimit)
        }
        // Whole-name starts first, so the 60-row cut does not hide them behind word matches.
        return rows.filter { row ->
            policy.passesCategory(row.categoryId) &&
                FilterRules.titleMatchesLanguage(row.name, languages) &&
                (kids == null || kids.allows(row.name, row.age, row.genres, row.id))
        }.sortedBy { if (it.nameKey.startsWith(q)) 0 else 1 }.take(MAX_TITLE_ROWS)
    }

    companion object {
        private const val MAX_TITLE_ROWS = 60
        private const val FTS_FILTERED_LIMIT = 200
        private const val FILTERED_INDEX_SCAN_LIMIT = 5_000
        private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")

        /**
         * Builds a safe SQLite FTS4 prefix query (`"tok1* tok2*"`), preserving 1-character tokens such as `X` in *X-Men*
         * or `2` in *Dune 2* when paired with at least one token of length >= 2. Returns null if no 2+-char token exists.
         */
        fun ftsPrefixQuery(normalized: String): String? {
            val raw = TOKEN_REGEX.findAll(normalized).map { it.value }.distinct().take(6).toList()
            if (raw.none { it.length >= 2 }) return null
            return raw.joinToString(" ") { "${it}*" }
        }
    }
}
