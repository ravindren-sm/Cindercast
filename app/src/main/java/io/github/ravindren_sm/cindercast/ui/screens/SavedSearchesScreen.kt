package io.github.ravindren_sm.cindercast.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.data.BrowseSort
import io.github.ravindren_sm.cindercast.data.SavedKind
import io.github.ravindren_sm.cindercast.data.SavedLanguages
import io.github.ravindren_sm.cindercast.data.SavedSearch
import io.github.ravindren_sm.cindercast.provider.VodItem
import io.github.ravindren_sm.cindercast.ui.components.Choice
import io.github.ravindren_sm.cindercast.ui.components.ChoicePicker
import io.github.ravindren_sm.cindercast.ui.components.FocusVariant
import io.github.ravindren_sm.cindercast.ui.components.OsFocusable
import io.github.ravindren_sm.cindercast.ui.components.OsTextField
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.focus.enterAt
import io.github.ravindren_sm.cindercast.ui.focus.trapFocus
import io.github.ravindren_sm.cindercast.ui.theme.Radii
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens

fun savedRailFocusId(i: Int) = "saved-rail-$i"
const val SAVED_NEW_ID = "saved-new"
const val SAVED_EDIT_ID = "saved-edit"
const val SAVED_APPLY_CATALOG_ID = "saved-apply-catalog"
const val SAVED_OPEN_IN_SEARCH_ID = "saved-open-in-search"
const val SAVED_INDEX_ACTION_ID = "saved-index-action"
fun savedFilterChipId(name: String) = "saved-chip-$name"

/** What the Saved tab shows besides the list of searches: the results of the selected one. */
class SavedResults(val items: List<VodItem>, val total: Int, val sourceNote: String? = null)

/**
 * Saved searches: named searches over the on-device title index (genres, languages, a minimum rating, a year, a sort),
 * listed on the left; Select runs one and shows its titles as a poster grid. Edit changes it, "+ New search" makes another.
 * Needs the title index (Settings builds it); without it the screen says so.
 */
private sealed interface SavedEditorState {
    data object Closed : SavedEditorState
    data object Creating : SavedEditorState
    data class Editing(val search: SavedSearch) : SavedEditorState
}

@Composable
fun SavedSearchesScreen(
    searches: List<SavedSearch>,
    selectedId: String?,
    results: SavedResults?,
    loading: Boolean,
    indexReady: Boolean,
    portalUrl: String,
    memory: FocusMemory,
    isFavorite: (VodItem) -> Boolean,
    onSelect: (SavedSearch) -> Unit,
    onOpen: (VodItem) -> Unit,
    onSave: (SavedSearch) -> Unit,
    onDelete: (SavedSearch) -> Unit,
    newId: () -> String,
    modifier: Modifier = Modifier,
    indexComplete: Boolean = indexReady,
    indexBuilding: Boolean = false,
    indexPercent: Int = 0,
    indexTitles: Int = 0,
    onApplyWholeCatalog: ((SavedSearch) -> Unit)? = null,
    onOpenInSearch: ((SavedSearch) -> Unit)? = null,
    onEnableIndex: (() -> Unit)? = null,
) {
    var editorState by remember { mutableStateOf<SavedEditorState>(SavedEditorState.Closed) }
    var inlinePicker by remember { mutableStateOf<Picker?>(null) }
    val selected = searches.firstOrNull { it.id == selectedId }

    fun saveInlineUpdate(base: SavedSearch, mutate: (SavedSearch) -> SavedSearch) {
        val wasAuto = base.name == base.autoName()
        val updated = mutate(base)
        val finalName = if (wasAuto || updated.name.isBlank()) updated.autoName().ifBlank { updated.name } else updated.name
        onSave(updated.copy(name = finalName))
    }

    Box(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxSize().enterAt(memory, setOf(androidx.compose.ui.focus.FocusDirection.Down, androidx.compose.ui.focus.FocusDirection.Right)) { savedRailFocusId(searches.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)).takeIf { searches.isNotEmpty() } ?: SAVED_NEW_ID }
                .padding(horizontal = Spacing.SafeHorizontal, vertical = Spacing.S2),
            horizontalArrangement = Arrangement.spacedBy(Spacing.S4),
        ) {
            Column(Modifier.width(360.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Spacing.S1)) {
                Text("Saved searches", style = Tokens.TitleMedium, color = Tokens.TextPrimary, modifier = Modifier.padding(bottom = Spacing.S1))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(Spacing.S1), modifier = Modifier.weight(1f, fill = false)) {
                    itemsIndexed(searches, key = { _, s -> s.id }) { i, s ->
                        OsFocusable(id = savedRailFocusId(i), memory = memory, variant = FocusVariant.ROW, modifier = Modifier.fillMaxWidth(), onSelect = { onSelect(s) }) { _ ->
                            Text(
                                s.name,
                                style = Tokens.BodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (s.id == selectedId) Tokens.AccentPrimary else Tokens.TextPrimary,
                                modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1 + 4.dp),
                            )
                        }
                    }
                }
                OsFocusable(id = SAVED_NEW_ID, memory = memory, variant = FocusVariant.ROW, modifier = Modifier.fillMaxWidth(), onSelect = { editorState = SavedEditorState.Creating }) { _ ->
                    Text("+  New search", style = Tokens.BodyLarge, color = Tokens.TextPrimary, modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1 + 4.dp))
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Spacing.S2)) {
                when {
                    searches.isEmpty() -> Text(
                        "No saved searches yet. Choose \"+ New search\" to save one, for example comedy or sci-fi in English with a rating of 6 or more.",
                        style = Tokens.BodyLarge, color = Tokens.TextSecondary,
                    )
                    selected == null -> Text("Choose a search on the left.", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                    else -> SavedResultsPane(
                        search = selected,
                        results = results,
                        loading = loading,
                        portalUrl = portalUrl,
                        memory = memory,
                        isFavorite = isFavorite,
                        onOpen = onOpen,
                        onOpenPicker = { inlinePicker = it },
                        onApplyWholeCatalog = onApplyWholeCatalog?.let { fn -> { fn(selected) } },
                        onOpenInSearch = onOpenInSearch?.let { fn -> { fn(selected) } },
                        onEdit = { editorState = SavedEditorState.Editing(selected) },
                        indexComplete = indexComplete,
                        indexBuilding = indexBuilding,
                        indexPercent = indexPercent,
                        indexTitles = indexTitles,
                        onEnableIndex = onEnableIndex,
                    )
                }
            }
        }
        val activeForPicker = selected
        if (editorState is SavedEditorState.Closed && activeForPicker != null) {
            when (inlinePicker) {
                Picker.KIND -> ChoicePicker(
                    "Look in",
                    listOf(Choice("both", "Movies and shows"), Choice("movies", "Movies"), Choice("shows", "Shows")),
                    setOf(activeForPicker.kind.name.lowercase()),
                    multi = false,
                    note = null,
                    memory = memory,
                    returnFocusId = savedFilterChipId("kind"),
                    onToggle = { id -> saveInlineUpdate(activeForPicker) { it.copy(kind = SavedKind.valueOf(id.uppercase())) } },
                    onClose = { inlinePicker = null },
                )
                Picker.LANGUAGES -> ChoicePicker(
                    "Languages",
                    SAVED_LANGUAGES.map { Choice(it.first, it.second) },
                    activeForPicker.languages,
                    multi = true,
                    note = "Matches tagged language and portal category names. Pick up to four.",
                    memory = memory,
                    returnFocusId = savedFilterChipId("languages"),
                    clearLabel = "Any language",
                    onClear = { saveInlineUpdate(activeForPicker) { it.copy(languages = emptySet()) } },
                    onToggle = { id ->
                        saveInlineUpdate(activeForPicker) { s ->
                            val next = if (id in s.languages) s.languages - id else if (s.languages.size < 4) s.languages + id else s.languages
                            s.copy(languages = next)
                        }
                    },
                    onClose = { inlinePicker = null },
                )
                Picker.GENRES -> ChoicePicker(
                    "Genres",
                    SAVED_GENRES.map { Choice(it, it) },
                    activeForPicker.genres,
                    multi = true,
                    note = "Pick up to four genres.",
                    memory = memory,
                    returnFocusId = savedFilterChipId("genres"),
                    clearLabel = "Any genre",
                    onClear = { saveInlineUpdate(activeForPicker) { it.copy(genres = emptySet()) } },
                    onToggle = { id ->
                        saveInlineUpdate(activeForPicker) { s ->
                            val next = if (id in s.genres) s.genres - id else if (s.genres.size < 4) s.genres + id else s.genres
                            s.copy(genres = next)
                        }
                    },
                    onClose = { inlinePicker = null },
                )
                Picker.RATING -> ChoicePicker(
                    "Rating of at least",
                    listOf(Choice("any", "Any rating")) + SAVED_RATINGS.map { Choice("$it", "%.0f".format(it)) },
                    setOf(activeForPicker.minRating?.toString() ?: "any"),
                    multi = false,
                    note = "IMDb when available, else Kinopoisk or online tag rating.",
                    memory = memory,
                    returnFocusId = savedFilterChipId("rating"),
                    onToggle = { id -> saveInlineUpdate(activeForPicker) { it.copy(minRating = id.toDoubleOrNull()) } },
                    onClose = { inlinePicker = null },
                )
                Picker.YEAR -> ChoicePicker(
                    "Released since",
                    listOf(Choice("any", "Any year")) + SAVED_YEARS.map { Choice("$it", "$it") },
                    setOf(activeForPicker.yearFrom?.toString() ?: "any"),
                    multi = false,
                    note = null,
                    memory = memory,
                    returnFocusId = savedFilterChipId("year"),
                    onToggle = { id -> saveInlineUpdate(activeForPicker) { it.copy(yearFrom = id.toIntOrNull()) } },
                    onClose = { inlinePicker = null },
                )
                Picker.SORT -> ChoicePicker(
                    "Order",
                    BrowseSort.entries.map { Choice(it.name, it.label) },
                    setOf(activeForPicker.sort.name),
                    multi = false,
                    note = null,
                    memory = memory,
                    returnFocusId = savedFilterChipId("sort"),
                    onToggle = { id -> saveInlineUpdate(activeForPicker) { it.copy(sort = BrowseSort.valueOf(id)) } },
                    onClose = { inlinePicker = null },
                )
                null -> Unit
            }
        }
        when (val state = editorState) {
            SavedEditorState.Closed -> Unit
            SavedEditorState.Creating -> SavedSearchEditor(
                initial = SavedSearch(id = newId(), name = ""), isNew = true, memory = memory,
                onSave = { onSave(it); editorState = SavedEditorState.Closed }, onCancel = { editorState = SavedEditorState.Closed }, onDelete = {},
            )
            is SavedEditorState.Editing -> SavedSearchEditor(
                initial = state.search, isNew = false, memory = memory,
                onSave = { onSave(it); editorState = SavedEditorState.Closed }, onCancel = { editorState = SavedEditorState.Closed }, onDelete = { onDelete(state.search); editorState = SavedEditorState.Closed },
            )
        }
    }
}

@Composable
private fun SavedInlineChip(
    id: String,
    label: String,
    active: Boolean,
    memory: FocusMemory,
    onSelect: () -> Unit,
) {
    OsFocusable(id = id, memory = memory, variant = FocusVariant.BUTTON, onSelect = onSelect) { focused ->
        Text(
            text = label,
            style = Tokens.Body.copy(fontSize = 16.sp, lineHeight = 20.sp),
            color = when {
                focused -> Tokens.TextPrimary
                active -> Tokens.AccentPrimary
                else -> Tokens.TextSecondary
            },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = 6.dp),
        )
    }
}

@Composable
private fun SavedResultsPane(
    search: SavedSearch,
    results: SavedResults?,
    loading: Boolean,
    portalUrl: String,
    memory: FocusMemory,
    isFavorite: (VodItem) -> Boolean,
    onOpen: (VodItem) -> Unit,
    onOpenPicker: (Picker) -> Unit,
    onApplyWholeCatalog: (() -> Unit)?,
    onOpenInSearch: (() -> Unit)?,
    onEdit: () -> Unit,
    indexComplete: Boolean,
    indexBuilding: Boolean,
    indexPercent: Int,
    indexTitles: Int,
    onEnableIndex: (() -> Unit)?,
) {
    val countPart = when {
        loading -> "searching…"
        results != null -> buildString {
            append("%,d titles".format(results.total))
            if (results.total > results.items.size) append(" (first %,d shown)".format(results.items.size))
            results.sourceNote?.let { append("  ·  $it") }
        }
        else -> ""
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(search.name, style = Tokens.TitleMedium, color = Tokens.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOf(search.summary(), countPart).filter { it.isNotEmpty() }.joinToString("  ·  "),
            style = Tokens.Body.copy(fontSize = 17.sp, lineHeight = 22.sp),
            color = Tokens.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }

    // Inline editable filter chips right above the results.
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.S1), verticalAlignment = Alignment.CenterVertically) {
        val kindLabel = when (search.kind) {
            SavedKind.BOTH -> "Type"
            SavedKind.MOVIES -> "Movies"
            SavedKind.SHOWS -> "Shows"
        }
        val langLabel = when (search.languages.size) {
            0 -> "Language"
            1 -> SavedLanguages.nameOf(search.languages.first())
            else -> "${SavedLanguages.nameOf(search.languages.first())} +${search.languages.size - 1}"
        }
        val genreLabel = when (search.genres.size) {
            0 -> "Genre"
            1 -> search.genres.first()
            else -> "${search.genres.first()} +${search.genres.size - 1}"
        }
        val ratingLabel = search.minRating?.let { "Rating ${"%.0f".format(it)}+" } ?: "Rating"
        val yearLabel = search.yearFrom?.let { "From $it" } ?: "Year"
        SavedInlineChip(savedFilterChipId("kind"), kindLabel, search.kind != SavedKind.BOTH, memory) { onOpenPicker(Picker.KIND) }
        SavedInlineChip(savedFilterChipId("languages"), langLabel, search.languages.isNotEmpty(), memory) { onOpenPicker(Picker.LANGUAGES) }
        SavedInlineChip(savedFilterChipId("genres"), genreLabel, search.genres.isNotEmpty(), memory) { onOpenPicker(Picker.GENRES) }
        SavedInlineChip(savedFilterChipId("rating"), ratingLabel, search.minRating != null, memory) { onOpenPicker(Picker.RATING) }
        SavedInlineChip(savedFilterChipId("year"), yearLabel, search.yearFrom != null, memory) { onOpenPicker(Picker.YEAR) }
        SavedInlineChip(savedFilterChipId("sort"), "Sort: ${search.sort.label}", search.sort != BrowseSort.BEST, memory) { onOpenPicker(Picker.SORT) }
    }

    // Primary action row: clear Apply to whole catalog button, Open in Search, and full Edit / Delete.
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.S2), verticalAlignment = Alignment.CenterVertically) {
        if (onApplyWholeCatalog != null) {
            OsFocusable(id = SAVED_APPLY_CATALOG_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onApplyWholeCatalog) { focused ->
                Text(
                    text = if (loading) "Searching catalog…" else "Apply to whole catalog",
                    style = Tokens.Body.copy(fontSize = 18.sp, lineHeight = 22.sp),
                    color = Tokens.TextPrimary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .background(
                            if (focused) Tokens.AccentPrimary else Tokens.AccentPrimary.copy(alpha = 0.24f),
                            RoundedCornerShape(Radii.Sm),
                        )
                        .padding(horizontal = Spacing.S3, vertical = 8.dp),
                )
            }
        }
        if (onOpenInSearch != null) {
            OsFocusable(id = SAVED_OPEN_IN_SEARCH_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onOpenInSearch) { _ ->
                Text(
                    "Open in Search",
                    style = Tokens.Body.copy(fontSize = 18.sp, lineHeight = 22.sp),
                    color = Tokens.TextPrimary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = Spacing.S2, vertical = 8.dp),
                )
            }
        }
        OsFocusable(id = SAVED_EDIT_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onEdit) { _ ->
            Text(
                "Edit / Delete",
                style = Tokens.Body.copy(fontSize = 18.sp, lineHeight = 22.sp),
                color = Tokens.TextPrimary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = Spacing.S2, vertical = 8.dp),
            )
        }
    }

    if (!indexComplete) {
        val formattedTitles = "%,d".format(indexTitles)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Tokens.Surface1, RoundedCornerShape(Radii.Md))
                .padding(horizontal = Spacing.S2, vertical = Spacing.S1),
            horizontalArrangement = Arrangement.spacedBy(Spacing.S2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (indexBuilding) {
                    "Building title index: $indexPercent% ($formattedTitles titles) — live catalog still works above."
                } else {
                    "Title index paused at $indexPercent% ($formattedTitles titles)."
                },
                style = Tokens.Body.copy(fontSize = 16.sp, lineHeight = 20.sp),
                color = Tokens.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!indexBuilding && onEnableIndex != null) {
                OsFocusable(id = SAVED_INDEX_ACTION_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onEnableIndex) { _ ->
                    Text(
                        text = if (indexTitles > 0) "Resume title index" else "Build title index",
                        style = Tokens.Body.copy(fontSize = 16.sp, lineHeight = 20.sp),
                        color = Tokens.AccentPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = 6.dp),
                    )
                }
            }
        }
    }

    val upTargetFromGrid = if (onApplyWholeCatalog != null) SAVED_APPLY_CATALOG_ID else SAVED_EDIT_ID
    when {
        results == null -> Text(if (loading) "Searching…" else "", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
        results.items.isEmpty() -> Text(
            "No matches in the local index yet. Press “Apply to whole catalog” above to search live portal categories, or adjust a filter chip.",
            style = Tokens.BodyLarge,
            color = Tokens.TextSecondary,
        )
        else -> {
            val gridState = remember(search.id) { LazyGridState() }
            val scope = rememberCoroutineScope()
            val pending = remember { GridMove() }
            LazyVerticalGrid(
                columns = GridCells.Fixed(COLUMNS), state = gridState, contentPadding = Spacing.CardRow,
                modifier = Modifier.fillMaxSize().enterAt(memory) { titleFocusId(gridState.firstVisibleItemIndex) },
                horizontalArrangement = Arrangement.spacedBy(Spacing.S2), verticalArrangement = Arrangement.spacedBy(Spacing.S2),
            ) {
                itemsIndexed(results.items, key = { _, t -> t.id }) { index, item ->
                    TitleCard(
                        index, item, portalUrl, memory, { _, it -> onOpen(it) }, isFavorite(item),
                        // Up from the first row goes to the action bar above the grid (Compose's own search picks the rail on the left).
                        onVertical = { from, down -> if (!down && from < COLUMNS) { memory.tryFocus(upTargetFromGrid); true } else moveInGrid(from, down, results.items.lastIndex, gridState, memory, scope, pending) },
                    )
                }
            }
        }
    }
}

private val SAVED_GENRES = listOf("Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy", "History", "Horror", "Music", "Mystery", "Romance", "Sci-Fi", "Thriller", "War", "Western")
private val SAVED_LANGUAGES = listOf("en" to "English", "hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu", "ml" to "Malayalam", "kn" to "Kannada", "bn" to "Bengali", "pa" to "Punjabi", "mr" to "Marathi",
    "ko" to "Korean", "ja" to "Japanese", "zh" to "Chinese", "es" to "Spanish", "fr" to "French", "de" to "German", "it" to "Italian", "pt" to "Portuguese", "ru" to "Russian", "tr" to "Turkish", "ar" to "Arabic")
private val SAVED_RATINGS = listOf(5.0, 6.0, 7.0, 8.0)
private val SAVED_YEARS = listOf(2020, 2010, 2000, 1990, 1980)

private enum class Picker { KIND, GENRES, LANGUAGES, RATING, YEAR, SORT }

/** The form for one saved search: every choice is a row; Select opens its picker. Back cancels. */
@Composable
private fun SavedSearchEditor(initial: SavedSearch, isNew: Boolean, memory: FocusMemory, onSave: (SavedSearch) -> Unit, onCancel: () -> Unit, onDelete: () -> Unit) {
    // A name that is just the automatic one is shown empty, so it keeps following the choices when they change.
    var s by remember { mutableStateOf(initial.copy(name = if (initial.name == initial.autoName()) "" else initial.name)) }
    var picker: Picker? by remember { mutableStateOf(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    BackHandler(enabled = picker == null && !confirmDelete) {
        if (!memory.justFinishedEditing()) onCancel()
    }
    LaunchedEffect(Unit) { withFrameNanos { }; memory.tryFocus("ss-name") }

    Box(Modifier.fillMaxSize().trapFocus(memory).background(Tokens.BgCanvas)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.SafeHorizontal, vertical = Spacing.S3), verticalArrangement = Arrangement.spacedBy(Spacing.S1)) {
            Text(if (isNew) "New saved search" else "Edit saved search", style = Tokens.TitleLarge, color = Tokens.TextPrimary)
            OsTextField(
                id = "ss-name", memory = memory, value = s.name, onValueChange = { s = s.copy(name = it) }, label = "Name",
                hint = "Leave empty for an automatic name from the choices below.", downId = "ss-kind",
            )
            @Composable fun Row_(id: String, title: String, value: String, p: Picker, down: String? = null) {
                OsFocusable(id = id, memory = memory, variant = FocusVariant.ROW, modifier = Modifier.fillMaxWidth().then(if (down != null) Modifier.focusProperties { this.down = memory.requesterFor(down) } else Modifier), onSelect = { picker = p }) { _ ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.S2, vertical = Spacing.S1), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = Tokens.BodyLarge, color = Tokens.TextPrimary, maxLines = 1, modifier = Modifier.width(420.dp))
                        Text(value, style = Tokens.Body, color = Tokens.TextSecondary, maxLines = 1, modifier = Modifier.weight(1f))
                        Text("Change", style = Tokens.Body, color = Tokens.AccentPrimary)
                    }
                }
            }
            Row_("ss-kind", "Look in", when (s.kind) { SavedKind.BOTH -> "Movies and shows"; SavedKind.MOVIES -> "Movies"; SavedKind.SHOWS -> "Shows" }, Picker.KIND)
            Row_("ss-genres", "Genres", if (s.genres.isEmpty()) "Any" else s.genres.sorted().joinToString(if (s.allGenres) " + " else " / "), Picker.GENRES)
            OsFocusable(id = "ss-match", memory = memory, variant = FocusVariant.ROW, modifier = Modifier.fillMaxWidth(), onSelect = { s = s.copy(allGenres = !s.allGenres) }) { _ ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.S2, vertical = Spacing.S1), verticalAlignment = Alignment.CenterVertically) {
                    Text("Several genres", style = Tokens.BodyLarge, color = Tokens.TextPrimary, maxLines = 1, modifier = Modifier.width(420.dp))
                    Text(if (s.allGenres) "A title must have all of them" else "A title may have any of them", style = Tokens.Body, color = Tokens.TextSecondary, maxLines = 1, modifier = Modifier.weight(1f))
                    Text("Switch", style = Tokens.Body, color = Tokens.AccentPrimary)
                }
            }
            Row_("ss-lang", "Languages", if (s.languages.isEmpty()) "Any" else SAVED_LANGUAGES.filter { it.first in s.languages }.joinToString(" / ") { it.second }, Picker.LANGUAGES)
            Row_("ss-rating", "Rating of at least", s.minRating?.let { "%.0f".format(it) } ?: "Any", Picker.RATING)
            Row_("ss-year", "Released since", s.yearFrom?.toString() ?: "Any year", Picker.YEAR)
            Row_("ss-sort", "Order", s.sort.label, Picker.SORT, down = "ss-save")   // Down lands on Save, not on the nearest button (Delete)
            Text("Genre, language and rating come from the online tags and the portal's lists; titles without them cannot match those choices.", style = Tokens.Body, color = Tokens.TextSecondary, modifier = Modifier.padding(vertical = Spacing.S1))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.S3)) {
                OsFocusable(id = "ss-save", memory = memory, variant = FocusVariant.BUTTON, onSelect = { onSave(s.copy(name = s.name.trim().ifBlank { s.autoName() })) }) { _ ->
                    Text("Save", style = Tokens.BodyLarge, color = Tokens.TextPrimary, modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S1))
                }
                OsFocusable(id = "ss-cancel", memory = memory, variant = FocusVariant.BUTTON, onSelect = onCancel) { _ ->
                    Text("Cancel", style = Tokens.BodyLarge, color = Tokens.TextPrimary, modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S1))
                }
                if (!isNew) OsFocusable(id = "ss-delete", memory = memory, variant = FocusVariant.BUTTON, onSelect = { confirmDelete = true }) { _ ->
                    Text("Delete this search", style = Tokens.BodyLarge, color = Tokens.StatusError, modifier = Modifier.padding(horizontal = Spacing.S3, vertical = Spacing.S1))
                }
            }
        }
        when (picker) {
            Picker.KIND -> ChoicePicker("Look in", listOf(Choice("both", "Movies and shows"), Choice("movies", "Movies"), Choice("shows", "Shows")), setOf(s.kind.name.lowercase()), multi = false, note = null,
                memory = memory, returnFocusId = "ss-kind", onToggle = { id -> s = s.copy(kind = SavedKind.valueOf(id.uppercase())) }, onClose = { picker = null })
            Picker.GENRES -> ChoicePicker("Genres", SAVED_GENRES.map { Choice(it, it) }, s.genres, multi = true, note = "Pick up to four. The switch below decides whether a title needs all of them or any.",
                memory = memory, returnFocusId = "ss-genres", clearLabel = "Any genre", onClear = { s = s.copy(genres = emptySet()) },
                onToggle = { id -> s = s.copy(genres = if (id in s.genres) s.genres - id else if (s.genres.size < 4) s.genres + id else s.genres) }, onClose = { picker = null })
            Picker.LANGUAGES -> ChoicePicker("Languages", SAVED_LANGUAGES.map { Choice(it.first, it.second) }, s.languages, multi = true, note = "The language the title was made in (from the online tags). Pick up to four.",
                memory = memory, returnFocusId = "ss-lang", clearLabel = "Any language", onClear = { s = s.copy(languages = emptySet()) },
                onToggle = { id -> s = s.copy(languages = if (id in s.languages) s.languages - id else if (s.languages.size < 4) s.languages + id else s.languages) }, onClose = { picker = null })
            Picker.RATING -> ChoicePicker("Rating of at least", listOf(Choice("any", "Any rating")) + SAVED_RATINGS.map { Choice("$it", "%.0f".format(it)) }, setOf(s.minRating?.toString() ?: "any"), multi = false,
                note = "IMDb when the title has one, else Kinopoisk, else the online tags' score. Titles with no rating are left out once a minimum is set.",
                memory = memory, returnFocusId = "ss-rating", onToggle = { id -> s = s.copy(minRating = id.toDoubleOrNull()) }, onClose = { picker = null })
            Picker.YEAR -> ChoicePicker("Released since", listOf(Choice("any", "Any year")) + SAVED_YEARS.map { Choice("$it", "$it") }, setOf(s.yearFrom?.toString() ?: "any"), multi = false, note = null,
                memory = memory, returnFocusId = "ss-year", onToggle = { id -> s = s.copy(yearFrom = id.toIntOrNull()) }, onClose = { picker = null })
            Picker.SORT -> ChoicePicker("Order", BrowseSort.entries.map { Choice(it.name, it.label) }, setOf(s.sort.name), multi = false, note = null,
                memory = memory, returnFocusId = "ss-sort", onToggle = { id -> s = s.copy(sort = BrowseSort.valueOf(id)) }, onClose = { picker = null })
            null -> Unit
        }
        if (confirmDelete) ChoicePicker("Delete \"${s.name.ifBlank { s.autoName() }}\"?", listOf(Choice("yes", "Yes, delete"), Choice("no", "Cancel")), emptySet(), multi = false, note = null,
            memory = memory, returnFocusId = "ss-delete", onToggle = { id -> if (id == "yes") onDelete() }, onClose = { confirmDelete = false })
    }
}
