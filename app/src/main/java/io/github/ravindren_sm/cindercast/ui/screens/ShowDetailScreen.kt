package io.github.ravindren_sm.cindercast.ui.screens

import io.github.ravindren_sm.cindercast.provider.VodPage
import io.github.ravindren_sm.cindercast.data.NextEpisodeLogic
import androidx.activity.compose.BackHandler
import io.github.ravindren_sm.cindercast.ui.focus.trapFocus
import io.github.ravindren_sm.cindercast.ui.focus.keepHorizontalFocus
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.data.CatalogResult
import io.github.ravindren_sm.cindercast.data.LiveCatalog
import io.github.ravindren_sm.cindercast.data.PagedTitles
import io.github.ravindren_sm.cindercast.data.PlayTarget
import io.github.ravindren_sm.cindercast.data.PosterUrl
import io.github.ravindren_sm.cindercast.data.ResumeKeys
import io.github.ravindren_sm.cindercast.data.ResumeStore
import io.github.ravindren_sm.cindercast.data.TimeText
import io.github.ravindren_sm.cindercast.data.VodCatalog
import io.github.ravindren_sm.cindercast.provider.PortalText
import io.github.ravindren_sm.cindercast.provider.VodItem
import io.github.ravindren_sm.cindercast.ui.components.FocusVariant
import io.github.ravindren_sm.cindercast.ui.components.HEART
import io.github.ravindren_sm.cindercast.ui.components.OsHeartIcon
import io.github.ravindren_sm.cindercast.ui.components.OsFocusable
import io.github.ravindren_sm.cindercast.ui.components.Poster
import io.github.ravindren_sm.cindercast.ui.components.onMenuKey
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.theme.Radii
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface SeasonsState {
    data object Loading : SeasonsState
    data class Loaded(val seasons: List<VodItem>) : SeasonsState
    data class Failed(val message: String) : SeasonsState
}

/**
 * One show's page state, held by the shell so seasons, loaded episodes and scroll survive playing an episode and
 * coming back. The portal's levels: seasons, then a season's episodes (paged), then an episode's files.
 */
class ShowDetailState(val show: VodItem, private val catalog: VodCatalog) {
    var seasonsState: SeasonsState by mutableStateOf(SeasonsState.Loading)
        private set
    val seasons: List<VodItem> get() = (seasonsState as? SeasonsState.Loaded)?.seasons.orEmpty()
    val seasonsLoaded: Boolean get() = seasonsState is SeasonsState.Loaded
    val seasonsError: String? get() = (seasonsState as? SeasonsState.Failed)?.message
    var selectedSeason: Int by mutableIntStateOf(0)
        private set
    var episodes: PagedTitles by mutableStateOf(PagedTitles { CatalogResult.Failed(LiveCatalog.NOT_CONNECTED) })
        private set
    val episodeListState = LazyListState()

    /** The button the page leads with: Resume (or Up next) for a show in progress, else Play. */
    var primaryButtonId: String by mutableStateOf(SHOW_PLAY_ID)
        internal set
    /** The highlight has moved on to Resume once; from then on it is the viewer's. */
    internal var ledToResume = false

    /** Set just before the player opens. */
    var playTarget: PlayTarget? by mutableStateOf(null)

    /**
     * Loads the seasons, first to last whatever the portal's order, and selects the one with id [watching] (the season last
     * watched), else the first. Blocking: call off the main thread.
     */
    fun loadSeasons(watching: String? = null) {
        when (val r = catalog.seasons(show)) {
            is CatalogResult.Ok -> {
                val ordered = NextEpisodeLogic.inNumberOrder(r.value) { NextEpisodeLogic.seasonNumber(it.name) }
                seasonsState = SeasonsState.Loaded(ordered)
                selectSeason(ordered.indexOfFirst { it.id == watching }.coerceAtLeast(0), resetScroll = false)
            }
            is CatalogResult.Failed -> seasonsState = SeasonsState.Failed(r.message)
        }
    }

    fun selectSeason(index: Int, resetScroll: Boolean = true) {
        val season = seasons.getOrNull(index) ?: return
        selectedSeason = index
        episodes = PagedTitles { page -> if (page == 1) wholeSeason(season) else catalog.episodes(show, season, page) }
        if (resetScroll) episodeListState.requestScrollToItem(0)
    }

    /**
     * The season's episodes, first to last, as one page. Portals list the newest first and in parts, which made Play start a new
     * show at its latest episode, and "Up next" and "Mark season watched" see only a part of it. A season of more than
     * [WHOLE_SEASON_PAGES] pages (daily shows) stays as the portal lists it and loads as the viewer scrolls.
     */
    private fun wholeSeason(season: VodItem): CatalogResult<VodPage> {
        val answer = catalog.episodes(show, season, 1)
        val first = (answer as? CatalogResult.Ok)?.value ?: return answer
        val all = first.items.toMutableList()
        if (first.pageSize > 0 && first.totalItems > first.pageSize * WHOLE_SEASON_PAGES) return CatalogResult.Ok(first)
        var page = 1
        while (page < WHOLE_SEASON_PAGES && all.size < first.totalItems) {
            // Part of a season in the wrong order would mislead: without every page, keep to the portal's own order and paging.
            val more = (catalog.episodes(show, season, ++page) as? CatalogResult.Ok)?.value ?: return CatalogResult.Ok(first)
            val known = all.mapTo(HashSet()) { it.id }
            if (!all.addAll(more.items.filter { it.id !in known })) break
        }
        return CatalogResult.Ok(VodPage(1, NextEpisodeLogic.inNumberOrder(all) { NextEpisodeLogic.episodeNumber(it.name) }, all.size, all.size))
    }

    /** The first episode of the selected season, also when the list is a long one shown newest first. Blocking. */
    fun firstEpisode(): VodItem? {
        val loaded = episodes.items
        val total = episodes.total ?: return loaded.firstOrNull()
        val season = seasons.getOrNull(selectedSeason)
        val size = loaded.size
        if (season == null || size == 0 || size >= total) return loaded.firstOrNull()
        val first = (catalog.episodes(show, season, 1) as? CatalogResult.Ok)?.value ?: return loaded.first()
        val last = (catalog.episodes(show, season, (total + first.pageSize - 1) / first.pageSize) as? CatalogResult.Ok)?.value?.items.orEmpty()
        return NextEpisodeLogic.inNumberOrder(first.items + last) { NextEpisodeLogic.episodeNumber(it.name) }.firstOrNull()
    }

    /** The playable files of [episode] in the selected season. Blocking. */
    fun filesFor(episode: VodItem): CatalogResult<List<VodItem>> {
        val season = seasons.getOrNull(selectedSeason) ?: return CatalogResult.Failed(VodCatalog.NO_SEASONS)
        return when (val r = catalog.files(show, season, episode)) {
            is CatalogResult.Ok -> CatalogResult.Ok(r.value.filter { it.playableCmd != null })
            is CatalogResult.Failed -> r
        }
    }

    fun targetFor(file: VodItem, episode: VodItem): PlayTarget {
        val season = seasons[selectedSeason]
        return PlayTarget(
            file, "${show.name}: ${episode.name}", ResumeKeys.episode(show.id, season.id, episode.id),
            kind = "EPISODE", titleId = show.id, subtitle = "${season.name} · ${episode.name}", posterUri = show.posterUri, historyTitle = show.name, genres = show.genres,
        )
    }

    /**
     * Moves the page to an episode the player went on to by itself (the next episode), so Back lands on it: selects its season
     * and scrolls to it. Returns the focus id to return to: the episode when it is in the loaded list, else its season tab
     * (a newly selected season's episodes are not loaded yet), or null when the episode is not part of this show's page.
     */
    fun showPlayed(seasonId: String, episodeId: String): String? {
        val si = seasons.indexOfFirst { it.id == seasonId }.takeIf { it >= 0 } ?: return null
        if (si != selectedSeason) { selectSeason(si); return seasonFocusId(si) }
        val ei = episodes.items.indexOfFirst { it.id == episodeId }.takeIf { it >= 0 } ?: return seasonFocusId(si)
        episodeListState.requestScrollToItem((ei - 2).coerceAtLeast(0))
        return episodeFocusId(ei)
    }

    fun resumeKeyFor(episode: VodItem): String? =
        seasons.getOrNull(selectedSeason)?.let { ResumeKeys.episode(show.id, it.id, episode.id) }
}

const val SHOW_PLAY_ID = "show-play"
const val SHOW_RESUME_ID = "show-resume"
const val SHOW_SEASON_WATCHED_ID = "show-season-watched"
const val SHOW_FAVORITE_ID = "show-fav"
const val SHOW_VERSIONS_ID = "show-versions"
fun seasonFocusId(index: Int) = "season-$index"
fun episodeFocusId(index: Int) = "episode-$index"
private fun fileFocusId(index: Int) = "file-$index"

private const val PREFETCH_EPISODES = 6
private const val WHOLE_SEASON_PAGES = 10

private sealed interface EpisodeActionState {
    data object Idle : EpisodeActionState
    data object LoadingFiles : EpisodeActionState
    data class Notice(val message: String) : EpisodeActionState
    data class ChooseFile(
        val index: Int,
        val episode: VodItem,
        val files: List<VodItem>,
        val returnFocusId: String,
        val handler: (PlayTarget, String) -> Unit,
    ) : EpisodeActionState
}

/**
 * A show's page: poster and metadata, Play / Resume / Up next, season watched toggle, season chips and the
 * episode list. Selecting an episode opens its file; Menu on an episode toggles watched/unwatched; Menu on a
 * season chip (or the season button) toggles the entire season watched/unwatched.
 */
@Composable
fun ShowDetailScreen(
    state: ShowDetailState,
    connected: Boolean,
    portalUrl: String,
    resume: ResumeStore,
    memory: FocusMemory,
    onPlay: (target: PlayTarget, returnFocusId: String) -> Unit,
    favorite: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    onShowVersions: (() -> Unit)? = null,
    versionCount: Int = 0,
    completedKeys: Set<String> = emptySet(),
    onToggleEpisodeWatched: (VodItem, Boolean) -> Unit = { _, _ -> },
    onToggleSeasonWatched: (VodItem, List<VodItem>, Boolean) -> Unit = { _, _, _ -> },
    onResumeNext: ((PlayTarget, String) -> Unit)? = null,
    watchingSeason: suspend () -> String? = { null },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var actionState by remember { mutableStateOf<EpisodeActionState>(EpisodeActionState.Idle) }

    LaunchedEffect(connected) {
        if (connected && !state.seasonsLoaded) withContext(Dispatchers.IO) { state.loadSeasons(watchingSeason()) }
    }

    fun playEpisode(
        index: Int,
        episode: VodItem,
        returnFocusId: String = episodeFocusId(index),
        handler: (PlayTarget, String) -> Unit = onPlay,
    ) {
        if (actionState is EpisodeActionState.LoadingFiles) return
        actionState = EpisodeActionState.LoadingFiles
        scope.launch {
            val r = withContext(Dispatchers.IO) { state.filesFor(episode) }
            actionState = when (r) {
                is CatalogResult.Failed -> EpisodeActionState.Notice(r.message)
                is CatalogResult.Ok -> when {
                    r.value.isEmpty() -> EpisodeActionState.Notice(VodCatalog.NO_FILES)
                    r.value.size == 1 -> {
                        handler(state.targetFor(r.value[0], episode), returnFocusId)
                        EpisodeActionState.Idle
                    }
                    else -> EpisodeActionState.ChooseFile(index, episode, r.value, returnFocusId, handler)
                }
            }
        }
    }

    val chooseFile = actionState as? EpisodeActionState.ChooseFile
    // Back closes the chooser before it leaves the page, and puts focus back on the episode.
    BackHandler(enabled = chooseFile != null) {
        val returnId = chooseFile?.returnFocusId
        actionState = EpisodeActionState.Idle
        if (returnId != null) scope.launch { withFrameNanos { }; memory.tryFocus(returnId) }
    }
    LaunchedEffect(chooseFile != null) { if (chooseFile != null) { withFrameNanos { }; memory.tryFocus(fileFocusId(0)) } }

    val loadedEpisodes = state.episodes.items
    val currentSeason = state.seasons.getOrNull(state.selectedSeason)
    val allSeasonWatched = loadedEpisodes.isNotEmpty() && loadedEpisodes.all { ep ->
        val key = state.resumeKeyFor(ep)
        key != null && key in completedKeys
    }
    val resumableIdx = loadedEpisodes.indexOfFirst { ep -> state.resumeKeyFor(ep)?.let(resume::get) != null }
    val nextUnwatchedIdx = if (completedKeys.isNotEmpty()) {
        // The one after the last watched, not an earlier one that was skipped; failing that, any not watched yet.
        val last = loadedEpisodes.indexOfLast { ep -> state.resumeKeyFor(ep) in completedKeys }
        (last + 1..loadedEpisodes.lastIndex).firstOrNull { state.resumeKeyFor(loadedEpisodes[it]) !in completedKeys }
            ?: loadedEpisodes.indexOfFirst { ep -> state.resumeKeyFor(ep) !in completedKeys }
    } else -1
    val resumeOrNextIdx = when {
        resumableIdx >= 0 -> resumableIdx
        nextUnwatchedIdx >= 0 -> nextUnwatchedIdx
        else -> 0
    }
    val resumeOrNextLabel = if (resumableIdx >= 0) "Resume" else "Up next"
    val showResumeOrNext = loadedEpisodes.isNotEmpty() && (resumableIdx >= 0 || nextUnwatchedIdx >= 0)
    // The page opens on Play, before the episodes are known. When Resume turns up and the highlight is still on Play, it moves there.
    LaunchedEffect(showResumeOrNext) {
        state.primaryButtonId = if (showResumeOrNext) SHOW_RESUME_ID else SHOW_PLAY_ID
        if (showResumeOrNext && !state.ledToResume) {
            repeat(2) { withFrameNanos { } }
            state.ledToResume = true
            if (memory.focusedId == SHOW_PLAY_ID) memory.tryFocus(SHOW_RESUME_ID)
        }
    }
    var scrolledToResumableSeason by remember(state.show.id, state.selectedSeason) { mutableStateOf(false) }
    LaunchedEffect(state.seasonsLoaded, state.selectedSeason, loadedEpisodes.size) {
        if (!scrolledToResumableSeason && state.seasonsLoaded && resumableIdx > 1) {
            scrolledToResumableSeason = true
            state.episodeListState.scrollToItem((resumableIdx - 1).coerceAtLeast(0))
        }
    }

    Box(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = Spacing.SafeHorizontal, vertical = Spacing.S2),
            horizontalArrangement = Arrangement.spacedBy(Spacing.S4),
        ) {
            Poster(PosterUrl.resolve(state.show.posterUri, portalUrl), Modifier.width(320.dp).height(480.dp), targetWidthPx = 500)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.S1)) {
                val show = state.show
                Text(PortalText.decodeEntities(show.name), style = Tokens.TitleLarge, color = Tokens.TextPrimary, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.S2)) {
                    show.year?.let { Text(it, style = Tokens.Body, color = Tokens.TextSecondary) }
                    show.age?.let { Text(PortalText.decodeEntities(it), style = Tokens.Body, color = Tokens.TextSecondary) }
                    show.shownRating?.let { Text("${it.source} %.1f".format(it.value), style = Tokens.Body, color = Tokens.StatusWarning) }
                    show.genres?.let { Text(PortalText.decodeEntities(it), style = Tokens.Body, color = Tokens.TextSecondary, maxLines = 1) }
                }
                show.description?.let { Text(PortalText.decodeEntities(it), style = Tokens.Body, color = Tokens.TextPrimary, maxLines = 3) }
                // Up from the seasons comes back to Play, not to the button nearest the middle of the (wide) season tab.
                Row(Modifier.keepHorizontalFocus(memory, state.primaryButtonId), horizontalArrangement = Arrangement.spacedBy(Spacing.S2), verticalAlignment = Alignment.CenterVertically) {
                    OsFocusable(id = SHOW_PLAY_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = {
                        if (state.episodes.items.isEmpty()) actionState = EpisodeActionState.Notice("Episodes are still loading.")
                        else scope.launch { withContext(Dispatchers.IO) { state.firstEpisode() }?.let { playEpisode(0, it, SHOW_PLAY_ID) } }
                    }) { _ ->
                        if (showResumeOrNext) {
                            Text(
                                "Play",
                                style = Tokens.TitleMedium,
                                color = Tokens.TextPrimary,
                                modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S1),
                            )
                        } else {
                            Text(
                                "Play",
                                style = Tokens.TitleMedium,
                                color = Tokens.BgCanvas,
                                modifier = Modifier
                                    .background(Tokens.AccentPrimary, RoundedCornerShape(Radii.Sm))
                                    .padding(horizontal = Spacing.S3, vertical = Spacing.S1),
                            )
                        }
                    }
                    if (showResumeOrNext) {
                        OsFocusable(id = SHOW_RESUME_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = {
                            val ep = loadedEpisodes.getOrNull(resumeOrNextIdx)
                            if (ep != null) {
                                playEpisode(resumeOrNextIdx, ep, SHOW_RESUME_ID, onResumeNext ?: onPlay)
                            }
                        }) { _ ->
                            Text(
                                resumeOrNextLabel,
                                style = Tokens.TitleMedium,
                                color = Tokens.BgCanvas,
                                modifier = Modifier
                                    .background(Tokens.AccentPrimary, RoundedCornerShape(Radii.Sm))
                                    .padding(horizontal = Spacing.S3, vertical = Spacing.S1),
                            )
                        }
                    }
                    if (currentSeason != null && loadedEpisodes.isNotEmpty()) {
                        OsFocusable(id = SHOW_SEASON_WATCHED_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = {
                            onToggleSeasonWatched(currentSeason, loadedEpisodes, !allSeasonWatched)
                        }) { _ ->
                            Text(
                                if (allSeasonWatched) "Season watched" else "Mark season watched",
                                style = Tokens.BodyLarge,
                                color = if (allSeasonWatched) Tokens.StatusSuccess else Tokens.TextPrimary,
                                modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                            )
                        }
                    }
                    if (onShowVersions != null) OsFocusable(id = SHOW_VERSIONS_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onShowVersions) { _ ->
                        Text("Versions ($versionCount)", style = Tokens.TitleMedium, color = Tokens.TextPrimary,
                            modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S1))
                    }
                    OsFocusable(id = SHOW_FAVORITE_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onToggleFavorite) { _ ->
                        Row(
                            modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S1),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.S1),
                        ) {
                            if (favorite) OsHeartIcon(tint = Tokens.StatusError, size = 18.dp)
                            Text(if (favorite) "In favorites" else "Add to favorites", style = Tokens.TitleMedium, color = if (favorite) Tokens.StatusError else Tokens.TextPrimary)
                        }
                    }
                    when (val a = actionState) {
                        EpisodeActionState.LoadingFiles -> Text("Loading…", style = Tokens.Body, color = Tokens.TextSecondary)
                        is EpisodeActionState.Notice -> Text(a.message, style = Tokens.Body, color = Tokens.StatusError)
                        EpisodeActionState.Idle, is EpisodeActionState.ChooseFile -> Unit
                    }
                }
                when (val ss = state.seasonsState) {
                    is SeasonsState.Failed -> Retry(ss.message, memory) {
                        scope.launch { withContext(Dispatchers.IO) { state.loadSeasons(watchingSeason()) } }
                    }
                    SeasonsState.Loading -> Text(if (connected) "Loading seasons…" else "Waiting for the portal connection…", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                    is SeasonsState.Loaded -> if (ss.seasons.isEmpty()) {
                        Text("No seasons.", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                    } else {
                        // Left/Right stay on the season row; coming down from Play or up from the episodes lands on the season shown.
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.S1),
                            modifier = Modifier.padding(top = Spacing.S1).keepHorizontalFocus(memory, seasonFocusId(state.selectedSeason))) {
                            itemsIndexed(ss.seasons, key = { _, s -> s.id }) { index, season ->
                                OsFocusable(
                                    id = seasonFocusId(index), memory = memory, variant = FocusVariant.TAB,
                                    modifier = Modifier.onMenuKey {
                                        if (index == state.selectedSeason && loadedEpisodes.isNotEmpty()) {
                                            onToggleSeasonWatched(season, loadedEpisodes, !allSeasonWatched)
                                        } else {
                                            state.selectSeason(index)
                                        }
                                    },
                                    onSelect = { state.selectSeason(index) },
                                ) { _ ->
                                    Text(
                                        PortalText.decodeEntities(season.name), style = Tokens.BodyLarge, maxLines = 1,
                                        color = if (index == state.selectedSeason) Tokens.AccentPrimary else Tokens.TextPrimary,
                                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                                    )
                                }
                            }
                        }
                        EpisodeList(
                            state = state,
                            resume = resume,
                            memory = memory,
                            completedKeys = completedKeys,
                            onToggleEpisodeWatched = onToggleEpisodeWatched,
                            onSelect = { index, episode -> playEpisode(index, episode) },
                        )
                    }
                }
            }
        }

        chooseFile?.let { c ->
            Box(Modifier.fillMaxSize().trapFocus(memory).background(Tokens.BgCanvas.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.width(900.dp).background(Tokens.Surface1, RoundedCornerShape(Radii.Lg)).padding(Spacing.S3),
                    verticalArrangement = Arrangement.spacedBy(Spacing.S1),
                ) {
                    Text("Choose a version", style = Tokens.TitleMedium, color = Tokens.TextPrimary)
                    Text(PortalText.decodeEntities(c.episode.name), style = Tokens.Body, color = Tokens.TextSecondary, maxLines = 1)
                    c.files.forEachIndexed { i, file ->
                        OsFocusable(
                            id = fileFocusId(i), memory = memory, variant = FocusVariant.ROW, modifier = Modifier.fillMaxWidth(),
                            onSelect = { c.handler(state.targetFor(file, c.episode), c.returnFocusId) },
                        ) { _ ->
                            Text(PortalText.decodeEntities(file.name), style = Tokens.BodyLarge, color = Tokens.TextPrimary, maxLines = 1,
                                modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1 + 4.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeList(
    state: ShowDetailState,
    resume: ResumeStore,
    memory: FocusMemory,
    completedKeys: Set<String>,
    onToggleEpisodeWatched: (VodItem, Boolean) -> Unit,
    onSelect: (Int, VodItem) -> Unit,
) {
    val paged = state.episodes
    val listState = state.episodeListState
    val scope = rememberCoroutineScope()

    var staged by remember(paged) { mutableStateOf(false) }
    LaunchedEffect(paged) {
        withFrameNanos { }
        staged = true
    }
    LaunchedEffect(paged) {
        if (paged.items.isEmpty() && !paged.exhausted) withContext(Dispatchers.IO) { paged.loadNext() }
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to paged.items.size }
            .collect { (lastVisible, loaded) ->
                if (loaded > 0 && lastVisible >= loaded - PREFETCH_EPISODES && !paged.exhausted && paged.error == null) {
                    withContext(Dispatchers.IO) { paged.loadNext() }
                }
            }
    }

    when {
        !staged || (paged.items.isEmpty() && paged.error == null && !paged.exhausted) -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.S1), modifier = Modifier.fillMaxWidth()) {
            Text("Loading episodes…", style = Tokens.Body, color = Tokens.TextSecondary)
            repeat(5) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .background(Tokens.SurfaceEmpty, RoundedCornerShape(Radii.Sm)),
                )
            }
        }
        paged.items.isEmpty() && paged.error == null -> Text("No episodes in this season.", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
        paged.items.isEmpty() -> Retry(paged.error!!, memory) { scope.launch { withContext(Dispatchers.IO) { paged.loadNext() } } }
        else -> LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(Spacing.S1), modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(paged.items, key = { _, e -> e.id }, contentType = { _, _ -> "episode" }) { index, episode ->
                val resumeKey = state.resumeKeyFor(episode)
                val isWatched = resumeKey != null && resumeKey in completedKeys
                val saved = resumeKey?.let(resume::get)
                OsFocusable(
                    id = episodeFocusId(index), memory = memory, variant = FocusVariant.ROW,
                    // Up from the first episode goes to the season being shown, not to whichever chip is nearest
                    // the middle of this wide row.
                    modifier = Modifier.fillMaxWidth()
                        .onMenuKey { onToggleEpisodeWatched(episode, !isWatched) }
                        .then(
                            if (index == 0) Modifier.focusProperties { up = memory.requesterFor(seasonFocusId(state.selectedSeason)) } else Modifier,
                        ),
                    onSelect = { onSelect(index, episode) },
                ) { _ ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Spacing.S2, vertical = Spacing.S1 + 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(PortalText.decodeEntities(episode.name), style = Tokens.BodyLarge, color = Tokens.TextPrimary, maxLines = 1, modifier = Modifier.weight(1f))
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.S2), verticalAlignment = Alignment.CenterVertically) {
                            if (isWatched) {
                                Text("Watched", style = Tokens.Mono, color = Tokens.StatusSuccess, maxLines = 1)
                            } else if (saved != null) {
                                Text("Resume ${TimeText.format(saved)}", style = Tokens.Mono, color = Tokens.AccentPrimary, maxLines = 1)
                            }
                        }
                    }
                }
            }
            if (paged.error != null) item(key = "retry") {
                Retry(paged.error!!, memory) { scope.launch { withContext(Dispatchers.IO) { paged.loadNext() } } }
            }
        }
    }
}

@Composable
private fun Retry(message: String, memory: FocusMemory, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.S1)) {
        Text(message, style = Tokens.BodyLarge, color = Tokens.StatusError)
        OsFocusable(id = "show-retry", memory = memory, variant = FocusVariant.BUTTON, onSelect = onRetry) { _ ->
            Text("Select to try again", style = Tokens.BodyLarge, color = Tokens.TextPrimary,
                modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1))
        }
    }
}
