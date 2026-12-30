package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.profiles.db.CatalogIndexDao
import io.github.ravindren_sm.cindercast.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.cindercast.profiles.db.IndexProgressEntity
import io.github.ravindren_sm.cindercast.profiles.db.TitleTagDao
import io.github.ravindren_sm.cindercast.profiles.db.TitleTagEntity
import io.github.ravindren_sm.cindercast.provider.EpgProgramme
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import io.github.ravindren_sm.cindercast.provider.LiveGenre
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class CatalogImportMode { REPLACE, MERGE }

data class CatalogSnapshotSummary(
    val titles: Int,
    val tags: Int,
    val vodCategories: Int,
    val liveGenres: Int,
    val channels: Int,
    val guideChannels: Int,
    val guideProgrammes: Int,
    val progressCategories: Int,
    val complete: Boolean,
    val portalFpMismatch: Boolean,
)

/**
 * Streaming NDJSON v1 codec (`.cindercast-catalog.gz`) for sharing or pre-seeding a Cindercast
 * VOD catalog, category lists, live channels, optional TMDB/IMDb tag rows, and EPG programmes
 * without ever including portal URLs, MAC addresses, or tokens.
 */
object CatalogSnapshotCodec {
    const val FORMAT_VERSION = 1
    const val FILE_EXTENSION = ".cindercast-catalog.gz"
    const val BATCH_SIZE = 2_000
    const val MAX_EPG_PER_CHANNEL = 120
    const val MAX_DECOMPRESSED_BYTES = 256L * 1024 * 1024
    private const val RECENT_EPG_LOOKBACK_SEC = 6L * 3600L

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun exportToFile(
        targetFile: File,
        catalogDao: CatalogIndexDao,
        tagDao: TitleTagDao,
        vodCategories: List<VodCategory>,
        liveGenres: List<LiveGenre>,
        channels: List<LiveChannel>,
        guides: List<GuideLoader.CachedGuide>,
        portalFp: String = "",
        complete: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        generator: String = "Cindercast",
    ): CatalogSnapshotSummary {
        targetFile.parentFile?.mkdirs()
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
        var titleCount = 0
        var tagCount = 0
        var guideChannels = 0
        var guideProgrammes = 0
        val progress = catalogDao.progress()
        val nowSec = nowMs / 1000L

        try {
            GZIPOutputStream(BufferedOutputStream(FileOutputStream(tmp), 32 * 1024)).use { gz ->
                BufferedWriter(OutputStreamWriter(gz, Charsets.UTF_8), 32 * 1024).use { out ->
                    fun writeLine(obj: JsonObject) {
                        out.write(obj.toString())
                        out.write('\n'.code)
                    }

                    writeLine(buildJsonObject {
                        put("t", "meta")
                        put("v", FORMAT_VERSION)
                        put("exportedAtMs", nowMs)
                        if (portalFp.isNotEmpty()) put("portalFp", portalFp)
                        put("generator", generator)
                        put("complete", complete)
                        put("vodCategories", vodCategories.size)
                        put("liveGenres", liveGenres.size)
                        put("channels", channels.size)
                    })

                    for (cat in vodCategories) {
                        writeLine(buildJsonObject {
                            put("t", "vcat")
                            put("id", cat.id)
                            put("title", cat.title)
                        })
                    }

                    for (g in liveGenres) {
                        writeLine(buildJsonObject {
                            put("t", "lgen")
                            put("id", g.id)
                            put("title", g.title)
                        })
                    }

                    for (ch in channels) {
                        writeLine(buildJsonObject {
                            put("t", "chan")
                            put("id", ch.id)
                            put("num", ch.number)
                            put("n", ch.name)
                            ch.cmd?.let { put("c", it) }
                            ch.logo?.let { put("logo", it) }
                            if (ch.tvArchive) put("arc", true)
                            if (ch.tvArchiveDurationHours > 0) put("arch", ch.tvArchiveDurationHours)
                        })
                    }

                    var lastTitleRow = 0L
                    while (true) {
                        val batch = catalogDao.titlesAfter(lastTitleRow, BATCH_SIZE)
                        if (batch.isEmpty()) break
                        for (row in batch) {
                            lastTitleRow = row.rowNumber
                            titleCount++
                            writeLine(buildJsonObject {
                                put("t", "title")
                                put("k", row.kind)
                                put("id", row.id)
                                put("n", row.name)
                                row.year?.let { put("y", it) }
                                row.posterUri?.let { put("p", it) }
                                row.cmd?.let { put("c", it) }
                                row.age?.let { put("a", it) }
                                put("cat", row.categoryId)
                                row.imdbRating?.let { put("imdb", it) }
                                row.kinopoiskRating?.let { put("kp", it) }
                                row.genres?.let { put("g", it) }
                                if (row.ord != 0) put("ord", row.ord)
                            })
                        }
                        if (batch.size < BATCH_SIZE) break
                    }

                    for (p in progress) {
                        writeLine(buildJsonObject {
                            put("t", "prog")
                            put("cat", p.categoryId)
                            put("next", p.nextPage)
                            put("total", p.totalItems)
                            put("done", p.done)
                        })
                    }

                    var lastTagRow = 0L
                    while (true) {
                        val batch = tagDao.tagsAfter(lastTagRow, BATCH_SIZE)
                        if (batch.isEmpty()) break
                        for (row in batch) {
                            lastTagRow = row.rowNumber
                            tagCount++
                            writeLine(buildJsonObject {
                                put("t", "tag")
                                put("k", row.kind)
                                put("id", row.id)
                                put("tmdb", row.tmdbId)
                                row.certLabel?.let { put("cl", it) }
                                row.certAge?.let { put("ca", it) }
                                row.genres?.let { put("g", it) }
                                row.language?.let { put("lang", it) }
                                row.rating?.let { put("r", it) }
                                row.keywords?.let { put("kw", it) }
                                if (row.flagged) put("fl", true)
                                put("at", row.taggedAt)
                                row.imdbId?.let { put("iid", it) }
                                row.imdbScore?.let { put("is", it) }
                                row.imdbVotes?.let { put("iv", it) }
                            })
                        }
                        if (batch.size < BATCH_SIZE) break
                    }

                    for (cg in guides) {
                        val recent = cg.programmes
                            .filter { it.stopSec > nowSec - RECENT_EPG_LOOKBACK_SEC && it.stopSec > it.startSec }
                            .sortedBy { it.startSec }
                            .take(MAX_EPG_PER_CHANNEL)
                        if (recent.isEmpty()) continue
                        guideChannels++
                        for (p in recent) {
                            guideProgrammes++
                            writeLine(buildJsonObject {
                                put("t", "epg")
                                put("ch", cg.channel.id)
                                p.id?.let { put("id", it) }
                                put("n", p.name)
                                put("s", p.startSec)
                                put("e", p.stopSec)
                                p.description?.let { put("d", it) }
                                p.category?.let { put("cat", it) }
                                if (p.markArchive) put("arc", true)
                            })
                        }
                    }
                    out.flush()
                }
            }
            if (!tmp.renameTo(targetFile)) {
                if (targetFile.exists()) targetFile.delete()
                if (!tmp.renameTo(targetFile)) {
                    tmp.delete()
                    throw IOException("Could not finalize catalog export file.")
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }

        return CatalogSnapshotSummary(
            titles = titleCount,
            tags = tagCount,
            vodCategories = vodCategories.size,
            liveGenres = liveGenres.size,
            channels = channels.size,
            guideChannels = guideChannels,
            guideProgrammes = guideProgrammes,
            progressCategories = progress.size,
            complete = complete,
            portalFpMismatch = false,
        )
    }

    suspend fun importFromFile(
        sourceFile: File,
        catalogDao: CatalogIndexDao,
        tagDao: TitleTagDao,
        mode: CatalogImportMode = CatalogImportMode.REPLACE,
        expectedPortalFp: String = "",
        knownChannels: List<LiveChannel> = emptyList(),
        nowSec: Long = System.currentTimeMillis() / 1000L,
        maxDecompressedBytes: Long = MAX_DECOMPRESSED_BYTES,
        runInTransaction: suspend (suspend () -> Unit) -> Unit = { it() },
        onProgress: (Int) -> Unit = {},
        onVodCategories: (List<VodCategory>) -> Unit = {},
        onLiveGenres: (List<LiveGenre>) -> Unit = {},
        onChannels: (List<LiveChannel>) -> Unit = {},
        onGuides: (List<Pair<LiveChannel, List<EpgProgramme>>>) -> Pair<Int, Int> = { 0 to 0 },
    ): Result<CatalogSnapshotSummary> {
        if (!sourceFile.isFile || sourceFile.length() == 0L) {
            return Result.failure(IllegalArgumentException("Catalog snapshot file is empty or missing."))
        }
        return try {
            openBoundedStream(sourceFile, maxDecompressedBytes).use { rawIn ->
                BufferedReader(InputStreamReader(rawIn, Charsets.UTF_8), 32 * 1024).use { reader ->
                    val firstLine = nextNonBlankLine(reader)
                        ?: return Result.failure(IllegalArgumentException("Not a valid Cindercast catalog snapshot."))
                    val meta = parseObject(firstLine)
                        ?: return Result.failure(IllegalArgumentException("Not a valid Cindercast catalog snapshot."))
                    if (meta.str("t") != "meta") {
                        return Result.failure(IllegalArgumentException("Snapshot is missing its header record."))
                    }
                    val version = meta.int("v") ?: 0
                    if (version <= 0 || version > FORMAT_VERSION) {
                        return Result.failure(IllegalArgumentException("Unsupported catalog snapshot version ($version)."))
                    }
                    val fileFp = meta.str("portalFp").orEmpty()
                    val fpMismatch = expectedPortalFp.isNotEmpty() && fileFp.isNotEmpty() && fileFp != expectedPortalFp
                    val metaComplete = meta.bool("complete") ?: true

                    val vodCategories = ArrayList<VodCategory>()
                    val liveGenres = ArrayList<LiveGenre>()
                    val channels = ArrayList<LiveChannel>()
                    val progressRows = ArrayList<IndexProgressEntity>()
                    val titleBatch = ArrayList<CatalogTitleEntity>(BATCH_SIZE)
                    val tagBatch = ArrayList<TitleTagEntity>(BATCH_SIZE)
                    val categoryCounts = LinkedHashMap<String, Int>()
                    val epgByChannel = LinkedHashMap<String, MutableList<EpgProgramme>>()

                    var titlesCount = 0
                    var tagsCount = 0

                    suspend fun flushTitles() {
                        if (titleBatch.isNotEmpty()) {
                            catalogDao.putTitles(titleBatch.toList())
                            titleBatch.clear()
                        }
                    }

                    suspend fun flushTags() {
                        if (tagBatch.isNotEmpty()) {
                            tagDao.putAll(tagBatch.toList())
                            tagBatch.clear()
                        }
                    }

                    suspend fun flushProgress() {
                        if (progressRows.isNotEmpty()) {
                            catalogDao.putProgressAll(progressRows.toList())
                            progressRows.clear()
                        }
                    }

                    var progressCount = 0
                    var allProgressDone = true
                    var finalProgressCount = 0

                    runInTransaction {
                        if (mode == CatalogImportMode.REPLACE) {
                            catalogDao.clearTitles()
                            catalogDao.clearProgress()
                        }

                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            val obj = parseObject(line) ?: continue
                            when (obj.str("t")) {
                                "vcat" -> {
                                    val id = obj.str("id") ?: continue
                                    val title = obj.str("title") ?: continue
                                    vodCategories += VodCategory(id, title)
                                }
                                "lgen" -> {
                                    val id = obj.str("id") ?: continue
                                    val title = obj.str("title") ?: continue
                                    liveGenres += LiveGenre(id, title)
                                }
                                "chan" -> {
                                    val id = obj.str("id") ?: continue
                                    val name = obj.str("n") ?: continue
                                    channels += LiveChannel(
                                        id = id,
                                        number = obj.str("num").orEmpty(),
                                        name = name,
                                        cmd = obj.str("c"),
                                        logo = obj.str("logo"),
                                        tvArchive = obj.bool("arc") ?: false,
                                        tvArchiveDurationHours = (obj.int("arch") ?: 0).coerceAtLeast(0),
                                    )
                                }
                                "title" -> {
                                    val id = obj.str("id") ?: continue
                                    val name = obj.str("n") ?: continue
                                    val kind = if (obj.str("k") == "SHOW") "SHOW" else "MOVIE"
                                    val catId = obj.str("cat").orEmpty()
                                    titleBatch += CatalogTitleEntity(
                                        kind = kind,
                                        id = id,
                                        name = name,
                                        nameKey = SearchRanking.normalize(name),
                                        year = obj.str("y"),
                                        posterUri = obj.str("p"),
                                        cmd = obj.str("c"),
                                        age = obj.str("a"),
                                        categoryId = catId,
                                        imdbRating = obj.dbl("imdb"),
                                        kinopoiskRating = obj.dbl("kp"),
                                        genres = obj.str("g"),
                                        ord = obj.int("ord") ?: 0,
                                    )
                                    if (catId.isNotEmpty()) {
                                        categoryCounts[catId] = (categoryCounts[catId] ?: 0) + 1
                                    }
                                    titlesCount++
                                    if (titlesCount % 10_000 == 0) onProgress(titlesCount)
                                    if (titleBatch.size >= BATCH_SIZE) flushTitles()
                                }
                                "prog" -> {
                                    val catId = obj.str("cat") ?: continue
                                    val done = obj.bool("done") ?: false
                                    if (!done) allProgressDone = false
                                    progressRows += IndexProgressEntity(
                                        categoryId = catId,
                                        nextPage = (obj.int("next") ?: 1).coerceAtLeast(1),
                                        totalItems = (obj.int("total") ?: 0).coerceAtLeast(0),
                                        done = done,
                                    )
                                    progressCount++
                                    if (progressRows.size >= BATCH_SIZE) flushProgress()
                                }
                                "tag" -> {
                                    val id = obj.str("id") ?: continue
                                    val kind = if (obj.str("k") == "SHOW") "SHOW" else "MOVIE"
                                    val tmdbId = obj.lng("tmdb") ?: continue
                                    tagBatch += TitleTagEntity(
                                        kind = kind,
                                        id = id,
                                        tmdbId = tmdbId,
                                        certLabel = obj.str("cl"),
                                        certAge = obj.int("ca"),
                                        genres = obj.str("g"),
                                        language = obj.str("lang"),
                                        rating = obj.dbl("r"),
                                        keywords = obj.str("kw"),
                                        flagged = obj.bool("fl") ?: false,
                                        taggedAt = obj.lng("at") ?: (nowSec * 1000L),
                                        imdbId = obj.str("iid"),
                                        imdbScore = obj.dbl("is"),
                                        imdbVotes = obj.int("iv"),
                                    )
                                    tagsCount++
                                    if (tagBatch.size >= BATCH_SIZE) flushTags()
                                }
                                "epg" -> {
                                    val chId = obj.str("ch") ?: continue
                                    val name = obj.str("n") ?: continue
                                    val start = obj.lng("s") ?: continue
                                    val stop = obj.lng("e") ?: continue
                                    if (stop <= start || stop <= nowSec - RECENT_EPG_LOOKBACK_SEC) continue
                                    val list = epgByChannel.getOrPut(chId) { ArrayList() }
                                    if (list.size < MAX_EPG_PER_CHANNEL) {
                                        list += EpgProgramme(
                                            id = obj.str("id"),
                                            name = name,
                                            description = obj.str("d"),
                                            category = obj.str("cat"),
                                            startSec = start,
                                            stopSec = stop,
                                            markArchive = obj.bool("arc") ?: false,
                                        )
                                    }
                                }
                            }
                        }

                        flushTitles()
                        flushTags()
                        flushProgress()

                        finalProgressCount = if (progressCount == 0 && titlesCount > 0 && categoryCounts.isNotEmpty()) {
                            val synthetic = categoryCounts.map { (catId, count) ->
                                IndexProgressEntity(categoryId = catId, nextPage = 2, totalItems = count, done = true)
                            }
                            synthetic.chunked(BATCH_SIZE).forEach { catalogDao.putProgressAll(it) }
                            synthetic.size
                        } else {
                            progressCount
                        }

                        if (titlesCount > 0) {
                            runCatching { catalogDao.optimizeFts() }
                        }
                    }

                    if (vodCategories.isNotEmpty()) onVodCategories(vodCategories)
                    if (liveGenres.isNotEmpty()) onLiveGenres(liveGenres)
                    if (channels.isNotEmpty()) onChannels(channels)

                    val channelLookup = HashMap<String, LiveChannel>()
                    for (ch in knownChannels) channelLookup[ch.id] = ch
                    for (ch in channels) channelLookup[ch.id] = ch

                    val guideEntries = epgByChannel.mapNotNull { (chId, progs) ->
                        val ch = channelLookup[chId] ?: return@mapNotNull null
                        val sorted = progs.sortedBy { it.startSec }
                        if (sorted.isEmpty()) null else ch to sorted
                    }
                    val (importedGuideChannels, importedGuideProgrammes) = if (guideEntries.isNotEmpty()) {
                        onGuides(guideEntries)
                    } else {
                        0 to 0
                    }

                    val completed = metaComplete && (progressCount == 0 || allProgressDone) && titlesCount > 0
                    Result.success(
                        CatalogSnapshotSummary(
                            titles = titlesCount,
                            tags = tagsCount,
                            vodCategories = vodCategories.size,
                            liveGenres = liveGenres.size,
                            channels = channels.size,
                            guideChannels = importedGuideChannels,
                            guideProgrammes = importedGuideProgrammes,
                            progressCategories = finalProgressCount,
                            complete = completed,
                            portalFpMismatch = fpMismatch,
                        ),
                    )
                }
            }
        } catch (e: IOException) {
            Result.failure(e)
        } catch (_: Exception) {
            Result.failure(IllegalArgumentException("Could not parse catalog snapshot file."))
        }
    }

    internal fun openBoundedStream(file: File, maxBytes: Long): InputStream {
        val raw = BufferedInputStream(FileInputStream(file), 32 * 1024)
        raw.mark(4)
        val b0 = raw.read()
        val b1 = raw.read()
        raw.reset()
        val decoded: InputStream = if (b0 == 0x1F && b1 == 0x8B) {
            GZIPInputStream(raw, 32 * 1024)
        } else {
            raw
        }
        return BoundedInputStream(decoded, maxBytes)
    }

    private fun nextNonBlankLine(reader: BufferedReader): String? {
        while (true) {
            val line = reader.readLine() ?: return null
            val cleaned = line.removePrefix("\uFEFF")
            if (cleaned.isNotBlank()) return cleaned
        }
    }

    private fun parseObject(line: String): JsonObject? = try {
        json.parseToJsonElement(line) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.lng(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.dbl(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    internal class BoundedInputStream(
        input: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(input) {
        private var bytesRead = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                bytesRead++
                if (bytesRead > maxBytes) throw IOException("File exceeds uncompressed size limit.")
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                bytesRead += n
                if (bytesRead > maxBytes) throw IOException("File exceeds uncompressed size limit.")
            }
            return n
        }
    }
}
