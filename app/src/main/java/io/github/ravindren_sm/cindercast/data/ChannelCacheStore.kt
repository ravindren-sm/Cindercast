package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.AesGcmBox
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
 * Encrypted, TTL-bounded on-disk cache of the live channel list keyed by portal host fingerprint.
 * Avoids re-fetching ~5,000 channels on every cold start while ensuring no portal URLs/cmds sit in plaintext.
 */
class ChannelCacheStore(
    private val file: File,
    private val box: AesGcmBox,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    fun save(portalFp: String, channels: List<LiveChannel>, nowMs: Long = System.currentTimeMillis()) {
        if (portalFp.isEmpty() || channels.isEmpty()) return
        val json = buildJsonObject {
            put("portalFp", portalFp)
            put("savedAtMs", nowMs)
            put("channels", buildJsonArray {
                for (ch in channels) {
                    add(buildJsonObject {
                        put("id", ch.id)
                        put("number", ch.number)
                        put("name", ch.name)
                        ch.cmd?.let { put("cmd", it) }
                        ch.logo?.let { put("logo", it) }
                        if (ch.tvArchive) put("tvArchive", true)
                        if (ch.tvArchiveDurationHours > 0) put("tvArchiveDurationHours", ch.tvArchiveDurationHours)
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

    fun load(portalFp: String, nowMs: Long = System.currentTimeMillis()): List<LiveChannel>? {
        if (portalFp.isEmpty() || !file.isFile) return null
        return try {
            val plain = box.open(file.readBytes(), AAD) ?: return null
            val root = Json.parseToJsonElement(String(plain, Charsets.UTF_8)) as? JsonObject ?: return null
            val savedFp = (root["portalFp"] as? JsonPrimitive)?.contentOrNull ?: return null
            if (savedFp != portalFp) return null
            val savedAt = (root["savedAtMs"] as? JsonPrimitive)?.longOrNull ?: return null
            if (nowMs - savedAt >= ttlMs || savedAt > nowMs + 60_000L) return null
            val arr = root["channels"] as? JsonArray ?: return null
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val number = (o["number"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val cmd = (o["cmd"] as? JsonPrimitive)?.contentOrNull
                val logo = (o["logo"] as? JsonPrimitive)?.contentOrNull
                val tvArchive = (o["tvArchive"] as? JsonPrimitive)?.booleanOrNull ?: false
                val archiveHours = (o["tvArchiveDurationHours"] as? JsonPrimitive)?.intOrNull ?: 0
                LiveChannel(
                    id = id,
                    number = number,
                    name = name,
                    cmd = cmd,
                    logo = logo,
                    tvArchive = tvArchive,
                    tvArchiveDurationHours = archiveHours,
                )
            }.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 6L * 3600 * 1000
        private val AAD = "cindercast.channels.v1".toByteArray(Charsets.UTF_8)
    }
}
