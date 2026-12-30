package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.AesGcmBox
import io.github.ravindren_sm.cindercast.provider.EpgProgramme
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Encrypted on-disk snapshot of recent short-EPG rows so Live TV and TV Guide can render Now & Next instantly on cold start.
 */
class GuideCacheStore(
    private val file: File,
    private val box: AesGcmBox,
    private val maxChannels: Int = 30,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private val lock = Any()

    fun save(
        portalFp: String,
        entries: List<Pair<LiveChannel, List<EpgProgramme>>>,
        nowMs: Long = System.currentTimeMillis(),
        ttlOverrideMs: Long? = null,
        maxChannelsOverride: Int? = null,
    ) {
        if (portalFp.isEmpty() || entries.isEmpty()) return
        val nowSec = nowMs / 1000L
        val cap = (maxChannelsOverride ?: maxChannels).coerceAtLeast(1)
        val trimmed = entries.mapNotNull { (ch, progs) ->
            val live = progs.filter { it.stopSec > nowSec - 6L * 3600L }
            if (live.isEmpty()) null else ch to live
        }.take(cap)
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val json = buildJsonObject {
                put("portalFp", portalFp)
                put("savedAtMs", nowMs)
                ttlOverrideMs?.let { put("ttlMs", it.coerceIn(1L, MAX_OVERRIDE_TTL_MS)) }
                put("entries", buildJsonArray {
                    for ((ch, progs) in trimmed) {
                        add(buildJsonObject {
                            put("ch", buildJsonObject {
                                put("id", ch.id)
                                put("number", ch.number)
                                put("name", ch.name)
                                ch.cmd?.let { put("cmd", it) }
                                ch.logo?.let { put("logo", it) }
                                if (ch.tvArchive) put("tvArchive", true)
                                if (ch.tvArchiveDurationHours > 0) put("tvArchiveDurationHours", ch.tvArchiveDurationHours)
                            })
                            put("progs", buildJsonArray {
                                for (p in progs) {
                                    add(buildJsonObject {
                                        p.id?.let { put("id", it) }
                                        put("name", p.name)
                                        put("startSec", p.startSec)
                                        put("stopSec", p.stopSec)
                                        p.description?.let { put("description", it) }
                                        p.category?.let { put("category", it) }
                                        if (p.markArchive) put("markArchive", true)
                                    })
                                }
                            })
                        })
                    }
                })
            }.toString()
            val sealed = box.seal(json.toByteArray(Charsets.UTF_8), AAD)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(sealed)
            if (!tmp.renameTo(file)) {
                file.writeBytes(sealed)
                tmp.delete()
            }
        }
    }

    fun load(
        portalFp: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, Pair<LiveChannel, List<EpgProgramme>>> = loadWithRemainingTtl(portalFp, nowMs).first

    fun loadWithRemainingTtl(
        portalFp: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<Map<String, Pair<LiveChannel, List<EpgProgramme>>>, Long> {
        if (portalFp.isEmpty() || !file.isFile) return emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
        val nowSec = nowMs / 1000L
        return synchronized(lock) {
            try {
                val plain = box.open(file.readBytes(), AAD) ?: return@synchronized emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
                val root = Json.parseToJsonElement(String(plain, Charsets.UTF_8)) as? JsonObject ?: return@synchronized emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
                if ((root["portalFp"] as? JsonPrimitive)?.contentOrNull != portalFp) return@synchronized emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
                val savedAt = (root["savedAtMs"] as? JsonPrimitive)?.longOrNull ?: return@synchronized emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
                val effectiveTtl = ((root["ttlMs"] as? JsonPrimitive)?.longOrNull ?: ttlMs).coerceIn(1L, MAX_OVERRIDE_TTL_MS)
                val ageMs = nowMs - savedAt
                if (ageMs >= effectiveTtl || savedAt > nowMs + 60_000L) return@synchronized emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
                val remainingTtl = (effectiveTtl - ageMs.coerceAtLeast(0L)).coerceAtLeast(1L)
                val arr = root["entries"] as? JsonArray ?: return@synchronized emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
                val out = LinkedHashMap<String, Pair<LiveChannel, List<EpgProgramme>>>()
                for (el in arr) {
                    val o = el as? JsonObject ?: continue
                    val co = o["ch"] as? JsonObject ?: continue
                    val id = (co["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val name = (co["name"] as? JsonPrimitive)?.contentOrNull ?: continue
                    val ch = LiveChannel(
                        id = id,
                        number = (co["number"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                        name = name,
                        cmd = (co["cmd"] as? JsonPrimitive)?.contentOrNull,
                        logo = (co["logo"] as? JsonPrimitive)?.contentOrNull,
                        tvArchive = (co["tvArchive"] as? JsonPrimitive)?.booleanOrNull ?: false,
                        tvArchiveDurationHours = (co["tvArchiveDurationHours"] as? JsonPrimitive)?.intOrNull ?: 0,
                    )
                    val progs = (o["progs"] as? JsonArray)?.mapNotNull { pe ->
                        val po = pe as? JsonObject ?: return@mapNotNull null
                        val pname = (po["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                        val startSec = (po["startSec"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                        val stopSec = (po["stopSec"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                        if (stopSec <= nowSec) return@mapNotNull null
                        EpgProgramme(
                            id = (po["id"] as? JsonPrimitive)?.contentOrNull,
                            name = pname,
                            startSec = startSec,
                            stopSec = stopSec,
                            description = (po["description"] as? JsonPrimitive)?.contentOrNull,
                            category = (po["category"] as? JsonPrimitive)?.contentOrNull,
                            markArchive = (po["markArchive"] as? JsonPrimitive)?.booleanOrNull ?: false,
                        )
                    }.orEmpty()
                    if (progs.isNotEmpty()) out[id] = ch to progs
                }
                out to remainingTtl
            } catch (_: Exception) {
                emptyMap<String, Pair<LiveChannel, List<EpgProgramme>>>() to 0L
            }
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 2L * 3600 * 1000
        const val MAX_OVERRIDE_TTL_MS = 48L * 3600 * 1000
        private val AAD = "cindercast.guide.v1".toByteArray(Charsets.UTF_8)
    }
}
