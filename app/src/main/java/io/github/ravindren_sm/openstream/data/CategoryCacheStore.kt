package io.github.ravindren_sm.openstream.data

import io.github.ravindren_sm.openstream.provider.AesGcmBox
import io.github.ravindren_sm.openstream.provider.LiveGenre
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Encrypted, TTL-bounded on-disk cache for VOD categories and Live TV genres, keyed by portal host fingerprint.
 */
class CategoryCacheStore(
    private val file: File,
    private val box: AesGcmBox,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private val lock = Any()

    private class Snapshot(
        val portalFp: String,
        val vodSavedAtMs: Long = 0L,
        val vod: List<VodCategory> = emptyList(),
        val liveSavedAtMs: Long = 0L,
        val live: List<LiveGenre> = emptyList(),
    )

    fun saveVodCategories(portalFp: String, categories: List<VodCategory>, nowMs: Long = System.currentTimeMillis()) {
        if (portalFp.isEmpty() || categories.isEmpty()) return
        synchronized(lock) {
            val prev = readSnapshot(portalFp)
            writeSnapshot(
                Snapshot(
                    portalFp = portalFp,
                    vodSavedAtMs = nowMs,
                    vod = categories,
                    liveSavedAtMs = prev?.liveSavedAtMs ?: 0L,
                    live = prev?.live.orEmpty(),
                ),
            )
        }
    }

    fun loadVodCategories(portalFp: String, nowMs: Long = System.currentTimeMillis()): List<VodCategory>? {
        if (portalFp.isEmpty()) return null
        return synchronized(lock) {
            val snap = readSnapshot(portalFp) ?: return@synchronized null
            if (snap.vod.isEmpty() || snap.vodSavedAtMs <= 0L || nowMs - snap.vodSavedAtMs >= ttlMs || snap.vodSavedAtMs > nowMs + 60_000L) null
            else snap.vod
        }
    }

    fun saveLiveGenres(portalFp: String, genres: List<LiveGenre>, nowMs: Long = System.currentTimeMillis()) {
        if (portalFp.isEmpty() || genres.isEmpty()) return
        synchronized(lock) {
            val prev = readSnapshot(portalFp)
            writeSnapshot(
                Snapshot(
                    portalFp = portalFp,
                    vodSavedAtMs = prev?.vodSavedAtMs ?: 0L,
                    vod = prev?.vod.orEmpty(),
                    liveSavedAtMs = nowMs,
                    live = genres,
                ),
            )
        }
    }

    fun loadLiveGenres(portalFp: String, nowMs: Long = System.currentTimeMillis()): List<LiveGenre>? {
        if (portalFp.isEmpty()) return null
        return synchronized(lock) {
            val snap = readSnapshot(portalFp) ?: return@synchronized null
            if (snap.live.isEmpty() || snap.liveSavedAtMs <= 0L || nowMs - snap.liveSavedAtMs >= ttlMs || snap.liveSavedAtMs > nowMs + 60_000L) null
            else snap.live
        }
    }

    private fun readSnapshot(expectedFp: String): Snapshot? {
        if (!file.isFile) return null
        return try {
            val plain = box.open(file.readBytes(), AAD) ?: return null
            val root = Json.parseToJsonElement(String(plain, Charsets.UTF_8)) as? JsonObject ?: return null
            val fp = (root["portalFp"] as? JsonPrimitive)?.contentOrNull ?: return null
            if (fp != expectedFp) return null
            val vodAt = (root["vodSavedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L
            val liveAt = (root["liveSavedAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L
            val vod = (root["vod"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val title = (o["title"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                VodCategory(id, title)
            }.orEmpty()
            val live = (root["live"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val title = (o["title"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                LiveGenre(id, title)
            }.orEmpty()
            Snapshot(fp, vodAt, vod, liveAt, live)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeSnapshot(s: Snapshot) {
        val json = buildJsonObject {
            put("portalFp", s.portalFp)
            put("vodSavedAtMs", s.vodSavedAtMs)
            put("vod", buildJsonArray {
                for (c in s.vod) add(buildJsonObject { put("id", c.id); put("title", c.title) })
            })
            put("liveSavedAtMs", s.liveSavedAtMs)
            put("live", buildJsonArray {
                for (g in s.live) add(buildJsonObject { put("id", g.id); put("title", g.title) })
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

    companion object {
        const val DEFAULT_TTL_MS = 12L * 3600 * 1000
        private val AAD = "cindercast.categories.v1".toByteArray(Charsets.UTF_8)
    }
}
