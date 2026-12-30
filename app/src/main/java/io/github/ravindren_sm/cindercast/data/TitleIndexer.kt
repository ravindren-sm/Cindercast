package io.github.ravindren_sm.cindercast.data

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ravindren_sm.cindercast.profiles.CategoryRules
import io.github.ravindren_sm.cindercast.profiles.db.CatalogIndexDao
import io.github.ravindren_sm.cindercast.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.cindercast.profiles.db.IndexProgressEntity
import io.github.ravindren_sm.cindercast.provider.VodItem
import kotlinx.coroutines.delay

/** What the Search screen shows about the local title index. */
class IndexStatus(val enabled: Boolean, val titles: Int, val percent: Int, val complete: Boolean, val message: String? = null) {
    companion object { val OFF = IndexStatus(false, 0, 0, false) }
}

/** Explicit state machine for [TitleIndexer]. */
sealed interface IndexerState {
    data class Off(val titles: Int = 0, val percent: Int = 0) : IndexerState
    data class Paused(val titles: Int, val percent: Int, val message: String? = null) : IndexerState
    data class Building(val titles: Int, val percent: Int) : IndexerState
    data class Complete(val titles: Int) : IndexerState
    data class Failed(val titles: Int, val percent: Int, val message: String) : IndexerState

    fun toStatus(): IndexStatus = when (this) {
        is Off -> IndexStatus(enabled = false, titles = titles, percent = percent, complete = false)
        is Paused -> IndexStatus(enabled = false, titles = titles, percent = percent, complete = false, message = message)
        is Building -> IndexStatus(enabled = true, titles = titles, percent = percent, complete = false)
        is Complete -> IndexStatus(enabled = true, titles = titles, percent = 100, complete = true)
        is Failed -> IndexStatus(enabled = false, titles = titles, percent = percent, complete = false, message = message)
    }
}

/**
 * Builds a lean local copy of the portal's title names, one catalog page at a time, so search can suggest instantly.
 * Opt-in: nothing is downloaded until [enable] is called. Gentle by design: one request at a time through the shared portal
 * session, a pause between requests, no work while the app is playing or the portal is not connected, adult categories
 * skipped, and resumable (progress is kept per category, so a restart carries on). When finished it refreshes itself after
 * [REFRESH_MILLIS]: the lists are re-read and rows replaced in place.
 */
class TitleIndexer(
    private val catalog: VodCatalog,
    private val dao: CatalogIndexDao,
    private val prefs: SharedPreferences,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val pauseBetweenMillis: Long = 300,
    private val onNewTitles: (Int) -> Unit = {},
) {
    var state: IndexerState by mutableStateOf(IndexerState.Off())
        private set

    val status: IndexStatus
        get() = state.toStatus()

    val enabled: Boolean get() = prefs.getBoolean(KEY_ENABLED, false)

    /** Categories whose every page is in the index with ratings and order, so they can be sorted and filtered on the device. */
    var readyCategories: Set<String> by mutableStateOf(emptySet())
        private set

    /** An index built before ratings were stored cannot sort by them: start the pass over (rows are replaced as pages come in). */
    private suspend fun ensureCurrentVersion() {
        if (prefs.getInt(KEY_VERSION, 0) >= INDEX_VERSION) return
        dao.clearProgress()
        prefs.edit().remove(KEY_COMPLETED_AT).putInt(KEY_VERSION, INDEX_VERSION).apply()
    }

    fun enable() { prefs.edit().putBoolean(KEY_ENABLED, true).apply() }
    fun pause() { prefs.edit().putBoolean(KEY_ENABLED, false).apply() }

    /**
     * Records that a catalog snapshot has been imported into the database so the UI updates immediately and
     * [run] either skips the initial crawl (when [completed]) or resumes from imported progress rows.
     */
    suspend fun markImported(completed: Boolean, portalUrl: String = "") {
        val now = nowMillis()
        val edit = prefs.edit()
            .putInt(KEY_VERSION, INDEX_VERSION)
            .putBoolean(KEY_ENABLED, true)
        if (portalUrl.isNotBlank()) {
            val fp = portalFingerprint(portalUrl)
            if (fp.isNotEmpty()) edit.putString(KEY_PORTAL_FP, fp)
        }
        if (completed) {
            edit.putLong(KEY_COMPLETED_AT, now)
                .putLong(KEY_INCREMENTAL_AT, now)
                .remove(KEY_REFRESHED_CATS)
        } else {
            edit.remove(KEY_COMPLETED_AT)
        }
        edit.apply()
        refreshStatus()
    }

    /** Forgets everything (the next [enable] starts over). */
    suspend fun clear() {
        pause(); dao.clearTitles(); dao.clearProgress()
        prefs.edit().remove(KEY_COMPLETED_AT).remove(KEY_INCREMENTAL_AT).remove(KEY_REFRESHED_CATS).apply()
        readyCategories = emptySet(); state = IndexerState.Off()
    }

    /**
     * Retains the existing local index when the portal host has not changed (e.g. re-saving settings or restoring a backup).
     * Clears only when switching to a genuinely different portal host.
     */
    suspend fun onPortalChanged(portalUrl: String) {
        val fp = portalFingerprint(portalUrl)
        if (fp.isEmpty()) return
        val saved = prefs.getString(KEY_PORTAL_FP, null)
        when {
            saved == null -> prefs.edit().putString(KEY_PORTAL_FP, fp).apply()
            saved != fp -> {
                clear()
                prefs.edit().putString(KEY_PORTAL_FP, fp).apply()
            }
        }
    }

    /** Reads the stored counts into [state] (and derived [status]; cheap; call when the screen opens). */
    suspend fun refreshStatus(message: String? = null) {
        val progress = dao.progress()
        readyCategories = if (prefs.getInt(KEY_VERSION, 0) >= INDEX_VERSION) progress.filter { it.done }.mapTo(HashSet()) { it.categoryId } else emptySet()
        val complete = prefs.getLong(KEY_COMPLETED_AT, 0) > 0
        val titles = dao.titleCount()
        val percent = percentOf(progress, knownCategories)
        state = when {
            message != null -> IndexerState.Failed(titles, percent, message)
            enabled && complete -> IndexerState.Complete(titles)
            enabled -> IndexerState.Building(titles, percent)
            titles > 0 || percent > 0 -> IndexerState.Paused(titles, percent)
            else -> IndexerState.Off(titles, percent)
        }
    }

    private var knownCategories: List<VodCategory> = emptyList()

    /**
     * Gentle daily incremental check across [categories]: reads only the newest pages (`sortby=added`) and stops early for
     * each category as soon as a page contains no previously unseen IDs. Returns the number of newly discovered titles.
     */
    internal suspend fun runIncrementalRefresh(canWork: () -> Boolean, categories: List<VodCategory>): Int {
        var totalNew = 0
        var failures = 0
        for (cat in categories) {
            if (!enabled) return totalNew
            while (!canWork()) {
                if (!enabled) return totalNew
                delay(2_000)
            }
            val existingIds = dao.idsInCategory(cat.id).toHashSet()
            for (page in 1..INCREMENTAL_MAX_PAGES) {
                if (!enabled) return totalNew
                while (!canWork()) {
                    if (!enabled) return totalNew
                    delay(2_000)
                }
                when (val r = catalog.titles(cat.id, page, priority = PortalPriority.BACKGROUND, writeThrough = false)) {
                    is CatalogResult.Ok -> {
                        failures = 0
                        val items = r.value.items
                        if (items.isEmpty()) break
                        val base = (page - 1) * r.value.pageSize.coerceAtLeast(1)
                        dao.putTitles(items.mapIndexed { i, item -> entityOf(it = item, categoryId = cat.id, ord = base + i) })
                        var addedOnPage = 0
                        for (item in items) {
                            if (existingIds.add(item.id)) addedOnPage++
                        }
                        totalNew += addedOnPage
                        if (addedOnPage == 0) break
                    }
                    is CatalogResult.Failed -> {
                        if (++failures >= MAX_FAILURES) return totalNew
                        delay(5_000)
                    }
                }
                if (pauseBetweenMillis > 0) delay(pauseBetweenMillis)
            }
        }
        if (enabled) {
            if (totalNew >= 25) runCatching { dao.optimizeFts() }
            prefs.edit().putLong(KEY_INCREMENTAL_AT, nowMillis()).apply()
            refreshStatus()
            if (totalNew > 0) onNewTitles(totalNew)
        }
        return totalNew
    }

    /**
     * Non-destructive 7-day full refresh: keeps [readyCategories] and [KEY_COMPLETED_AT] intact while refreshing categories
     * in the background. For each category, fetches page 1 first and skips pages 2..N when `totalItems` matches the stored
     * count and every page-1 title is already indexed.
     */
    internal suspend fun runBackgroundFullRefresh(canWork: () -> Boolean, categories: List<VodCategory>): Int {
        var totalNew = 0
        var failures = 0
        val doneCats = prefs.getStringSet(KEY_REFRESHED_CATS, emptySet()).orEmpty().toMutableSet()
        for (cat in categories) {
            if (cat.id in doneCats) continue
            if (!enabled) return totalNew
            while (!canWork()) {
                if (!enabled) return totalNew
                delay(2_000)
            }
            val firstRes = catalog.titles(cat.id, 1, priority = PortalPriority.BACKGROUND, writeThrough = false)
            when (firstRes) {
                is CatalogResult.Failed -> {
                    if (++failures >= MAX_FAILURES) return totalNew
                    delay(5_000)
                    continue
                }
                is CatalogResult.Ok -> {
                    failures = 0
                    val page1 = firstRes.value
                    val existingIds = dao.idsInCategory(cat.id).toHashSet()
                    val seen = HashSet<String>()
                    var newInCat = 0
                    val pageSize = page1.pageSize.coerceAtLeast(1)
                    if (page1.items.isNotEmpty()) {
                        dao.putTitles(page1.items.mapIndexed { i, item -> entityOf(it = item, categoryId = cat.id, ord = i) })
                        for (item in page1.items) {
                            seen += item.id
                            if (item.id !in existingIds) newInCat++
                        }
                    }
                    val unchanged = page1.totalItems == existingIds.size && newInCat == 0
                    if (!unchanged) {
                        val pages = pageCount(page1.totalItems, pageSize)
                        var completeCat = true
                        for (page in 2..pages) {
                            if (!enabled) return totalNew
                            while (!canWork()) {
                                if (!enabled) return totalNew
                                delay(2_000)
                            }
                            when (val pr = catalog.titles(cat.id, page, priority = PortalPriority.BACKGROUND, writeThrough = false)) {
                                is CatalogResult.Ok -> {
                                    failures = 0
                                    val items = pr.value.items
                                    if (items.isEmpty()) break
                                    val base = (page - 1) * pr.value.pageSize.coerceAtLeast(1)
                                    dao.putTitles(items.mapIndexed { i, item -> entityOf(it = item, categoryId = cat.id, ord = base + i) })
                                    for (item in items) {
                                        seen += item.id
                                        if (item.id !in existingIds) newInCat++
                                    }
                                }
                                is CatalogResult.Failed -> {
                                    completeCat = false
                                    if (++failures >= MAX_FAILURES) return totalNew
                                    delay(5_000)
                                    break
                                }
                            }
                            if (pauseBetweenMillis > 0) delay(pauseBetweenMillis)
                        }
                        if (!completeCat) continue
                        val stale = existingIds.filter { it !in seen }
                        stale.chunked(PRUNE_CHUNK_SIZE).forEach { chunk ->
                            dao.deleteIdsInCategory(cat.id, chunk)
                        }
                        dao.putProgress(IndexProgressEntity(cat.id, pages + 1, page1.totalItems, true))
                    }
                    totalNew += newInCat
                    doneCats += cat.id
                    prefs.edit().putStringSet(KEY_REFRESHED_CATS, HashSet(doneCats)).apply()
                    refreshStatus()
                }
            }
            if (pauseBetweenMillis > 0) delay(pauseBetweenMillis)
        }
        if (enabled && categories.all { it.id in doneCats }) {
            val activeCats = categories.mapTo(HashSet()) { it.id }
            for (catId in dao.indexedCategoryIds()) {
                if (catId !in activeCats) dao.deleteCategory(catId)
            }
            runCatching { dao.optimizeFts() }
            val now = nowMillis()
            prefs.edit()
                .putLong(KEY_COMPLETED_AT, now)
                .putLong(KEY_INCREMENTAL_AT, now)
                .remove(KEY_REFRESHED_CATS)
                .apply()
            refreshStatus()
            if (totalNew > 0) onNewTitles(totalNew)
        }
        return totalNew
    }

    /**
     * Runs until cancelled, finished or disabled. [canWork] says whether a request may be made right now (for example
     * not while a player is open). Blocking portal calls happen on the caller's dispatcher: use Dispatchers.IO.
     */
    suspend fun run(canWork: () -> Boolean) {
        var failures = 0
        var backoffStreak = 0
        val seenByCategory = HashMap<String, MutableSet<String>>()
        var passAddedNew = false
        ensureCurrentVersion()
        suspend fun sleepBackoff(message: String) {
            backoffStreak++
            failures = 0
            refreshStatus("Waiting to retry ($message)")
            var remaining = backoffDelayMillis(backoffStreak)
            while (enabled && remaining > 0L) {
                val step = minOf(2_000L, remaining)
                delay(step)
                remaining -= step
            }
        }
        while (enabled) {
            if (!canWork()) { delay(2_000); continue }
            if (knownCategories.isEmpty()) {
                when (val r = catalog.allCategories(priority = PortalPriority.BACKGROUND)) {
                    is CatalogResult.Ok -> { backoffStreak = 0; knownCategories = r.value.filterNot { CategoryRules.isAdult(it.title) } }
                    is CatalogResult.Failed -> {
                        if (++failures >= MAX_FAILURES) { sleepBackoff(r.message); continue }
                        delay(5_000); continue
                    }
                }
            }
            val progress = dao.progress().associateBy { it.categoryId }
            val finishedAt = prefs.getLong(KEY_COMPLETED_AT, 0)
            if (finishedAt > 0) {
                val now = nowMillis()
                if (now - finishedAt >= REFRESH_MILLIS) {
                    runBackgroundFullRefresh(canWork, knownCategories)
                    delay(60_000)
                    continue
                }
                val lastInc = prefs.getLong(KEY_INCREMENTAL_AT, finishedAt)
                if (now - lastInc >= INCREMENTAL_REFRESH_MILLIS) {
                    runIncrementalRefresh(canWork, knownCategories)
                    delay(60_000)
                    continue
                }
                refreshStatus(); delay(60_000); continue
            }
            val next = knownCategories.firstOrNull { progress[it.id]?.done != true }
            if (next == null) {
                val activeCats = knownCategories.mapTo(HashSet()) { it.id }
                for (catId in dao.indexedCategoryIds()) {
                    if (catId !in activeCats) dao.deleteCategory(catId)
                }
                runCatching { dao.optimizeFts() }
                val now = nowMillis()
                prefs.edit().putLong(KEY_COMPLETED_AT, now).putLong(KEY_INCREMENTAL_AT, now).apply()
                refreshStatus()
                if (passAddedNew) {
                    passAddedNew = false
                    onNewTitles(1)
                }
                continue
            }
            val page = progress[next.id]?.nextPage ?: 1
            if (page == 1) seenByCategory[next.id] = HashSet()
            when (val r = catalog.titles(next.id, page, priority = PortalPriority.BACKGROUND, writeThrough = false)) {
                is CatalogResult.Ok -> {
                    failures = 0
                    backoffStreak = 0
                    val items = r.value.items
                    val base = (page - 1) * r.value.pageSize.coerceAtLeast(1)
                    if (items.isNotEmpty()) {
                        seenByCategory[next.id]?.let { seen -> items.forEach { seen += it.id } }
                        passAddedNew = true
                    }
                    dao.putTitles(items.mapIndexed { i, item -> entityOf(it = item, categoryId = next.id, ord = base + i) })
                    val pages = pageCount(r.value.totalItems, r.value.pageSize)
                    val done = items.isEmpty() || page >= pages
                    if (done) {
                        val seen = seenByCategory.remove(next.id)
                        if (seen != null) {
                            val stale = dao.idsInCategory(next.id).filter { it !in seen }
                            stale.chunked(PRUNE_CHUNK_SIZE).forEach { chunk ->
                                dao.deleteIdsInCategory(next.id, chunk)
                            }
                        }
                    }
                    dao.putProgress(IndexProgressEntity(next.id, page + 1, r.value.totalItems, done))
                    refreshStatus()
                }
                is CatalogResult.Failed -> {
                    if (++failures >= MAX_FAILURES) { sleepBackoff(r.message); continue }
                    delay(5_000); continue
                }
            }
            delay(pauseBetweenMillis)
        }
        refreshStatus()
    }

    companion object {
        const val KEY_ENABLED = "index_enabled"
        const val KEY_COMPLETED_AT = "index_completed_at"
        const val KEY_INCREMENTAL_AT = "index_incremental_at"
        const val KEY_REFRESHED_CATS = "index_refreshed_cats"
        const val KEY_PORTAL_FP = "index_portal_fp"
        const val KEY_VERSION = "index_version"
        /** 2: rows carry ratings and the portal's order. */
        const val INDEX_VERSION = 2
        const val REFRESH_MILLIS = 7L * 24 * 3600 * 1000
        const val INCREMENTAL_REFRESH_MILLIS = 24L * 3600 * 1000
        const val INCREMENTAL_MAX_PAGES = 3
        private const val PRUNE_CHUNK_SIZE = 500
        const val MAX_FAILURES = 5

        /** Exponential backoff delay for auto-resume after repeated transient failures: 1 min → 5 min → 15 min cap. */
        internal fun backoffDelayMillis(streak: Int): Long = when {
            streak <= 1 -> 60_000L
            streak == 2 -> 300_000L
            else -> 900_000L
        }

        /** SHA-256 hex fingerprint of the normalized portal `scheme://authority` (never stores the raw URL). */
        fun portalFingerprint(portalUrl: String): String {
            val trimmed = portalUrl.trim()
            if (trimmed.isEmpty()) return ""
            val origin = try {
                val uri = java.net.URI(trimmed)
                val scheme = uri.scheme?.lowercase() ?: return ""
                val authority = uri.rawAuthority?.lowercase()?.takeIf { it.isNotBlank() } ?: return ""
                "$scheme://$authority"
            } catch (_: Exception) {
                return ""
            }
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(origin.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun pageCount(totalItems: Int, pageSize: Int): Int = if (totalItems <= 0 || pageSize <= 0) 0 else (totalItems + pageSize - 1) / pageSize

        /** Share of the catalog read, 0 to 100: each category counts equally, by the pages it has had. Unstarted categories count 0. */
        fun percentOf(progress: List<IndexProgressEntity>, categories: List<VodCategory>): Int {
            val byId = progress.associateBy { it.categoryId }
            val ids = if (categories.isEmpty()) byId.keys.toList() else categories.map { it.id }
            if (ids.isEmpty()) return 0
            var sum = 0.0
            for (id in ids) {
                val p = byId[id] ?: continue
                sum += if (p.done) 1.0 else {
                    // The portal's page size is not stored: 14 is what this portal uses, and the estimate only drives a progress label.
                    val pages = pageCount(p.totalItems, 14)
                    if (pages == 0) 0.0 else ((p.nextPage - 1).toDouble() / pages).coerceIn(0.0, 1.0)
                }
            }
            return (sum * 100 / ids.size).toInt().coerceIn(0, 100)
        }

        fun entityOf(it: VodItem, categoryId: String, ord: Int = 0): CatalogTitleEntity = entityOf0(it, categoryId, ord)

        private fun entityOf0(item: VodItem, categoryId: String, ord: Int) = CatalogTitleEntity(
            kind = if (item.isSeries) "SHOW" else "MOVIE", id = item.id, name = PortalText0.clean(item.name), nameKey = SearchRanking.normalize(item.name),
            year = item.year, posterUri = item.posterUri, cmd = item.cmd ?: item.fileCmds.firstOrNull(), age = item.age, categoryId = categoryId,
            imdbRating = item.imdbRating, kinopoiskRating = item.kinopoiskRating, ord = ord, genres = item.genres,
        )
    }
}

/** Name text kept as the portal sent it, minus the HTML entities. */
private object PortalText0 { fun clean(s: String) = io.github.ravindren_sm.cindercast.provider.PortalText.decodeEntities(s).trim() }
