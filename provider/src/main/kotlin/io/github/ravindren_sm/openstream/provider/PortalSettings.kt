package io.github.ravindren_sm.openstream.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI

/**
 * What the user types on the TV: the portal URL and the registered device MAC. Held in memory
 * and stored only sealed (see [AesGcmBox]). [toString] prints no values (CLAUDE.md rule 3).
 */
class PortalSettings private constructor(
    val portalUrl: String,
    val mac: String,
    /** Optional STB serial number; some portals bind the account to it as well as to the MAC. Empty = not sent. */
    val serial: String = "",
    /** Optional device ID; same purpose as [serial]. Empty = not sent. */
    val deviceId: String = "",
    /** Optional second device ID; defaults to [deviceId] on the wire when empty. */
    val deviceId2: String = "",
    /** Optional STB model string (e.g. MAG254); defaults to MAG250 on the wire when empty. */
    val stbType: String = "",
    /** Optional STB signature sent on handshake/get_profile when non-empty. */
    val signature: String = "",
) {

    override fun toString() = "PortalSettings(portalUrl=<redacted>, mac=<redacted>, serial=<redacted>, deviceId=<redacted>, deviceId2=<redacted>, stbType=<redacted>, signature=<redacted>)"

    /** For on-screen display: scheme, then the host with all but its last 5 characters hidden. */
    fun maskedUrl(): String {
        val uri = try { URI(portalUrl) } catch (_: Exception) { null }
        // rawAuthority is used (not host) because names with underscores leave URI.host null and
        // URI.port at -1; split user info and port off by hand.
        val authority = uri?.rawAuthority?.substringAfterLast('@') ?: return "••••••"
        val portText = authority.substringAfterLast(':', "").takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val host = if (portText != null) authority.substringBeforeLast(':') else authority
        return "${uri.scheme ?: "http"}://•••${host.takeLast(5)}${portText?.let { ":$it" } ?: ""}"
    }

    /** For on-screen display: only the last two bytes of the MAC are shown. */
    fun maskedMac(): String = mac.split(":").mapIndexed { i, b -> if (i < 4) "••" else b }.joinToString(":")

    /** True for plain-HTTP portals; the UI can say so (this provider has no HTTPS). */
    val isCleartext: Boolean get() = portalUrl.startsWith("http://", ignoreCase = true)

    /** Values the [Redactor] must mask, with the same labels the probe uses. */
    fun secrets(): Map<String, String> =
        mapOf("PORTAL_URL" to portalUrl, "EMU_MAC" to mac) +
            (if (serial.isNotEmpty()) mapOf("EMU_SERIAL" to serial) else emptyMap()) +
            (if (deviceId.isNotEmpty()) mapOf("EMU_DEVICE_ID" to deviceId) else emptyMap()) +
            (if (deviceId2.isNotEmpty()) mapOf("EMU_DEVICE_ID2" to deviceId2) else emptyMap()) +
            (if (signature.isNotEmpty()) mapOf("EMU_SIGNATURE" to signature) else emptyMap())

    fun toBytes(): ByteArray =
        Json.encodeToString(JsonObject.serializer(), JsonObject(mapOf(
            "portalUrl" to JsonPrimitive(portalUrl), "mac" to JsonPrimitive(mac),
            "serial" to JsonPrimitive(serial), "deviceId" to JsonPrimitive(deviceId),
            "deviceId2" to JsonPrimitive(deviceId2), "stbType" to JsonPrimitive(stbType),
            "signature" to JsonPrimitive(signature),
        ))).toByteArray(Charsets.UTF_8)

    sealed interface Result {
        class Valid(val settings: PortalSettings) : Result
        /** [problems] are short fixed messages, safe to show on screen and to log. */
        class Invalid(val problems: List<Problem>) : Result
    }

    enum class Problem(val message: String) {
        URL_EMPTY("Enter the portal address."),
        URL_BAD_SCHEME("The portal address must start with http:// or https://"),
        URL_NO_HOST("The portal address has no host name."),
        MAC_EMPTY("Enter the registered MAC address."),
        MAC_BAD("The MAC address must be 12 hexadecimal digits, like 00:1A:79:12:34:56."),
        SERIAL_BAD("The serial number may only contain letters and digits."),
        DEVICE_ID_BAD("The device ID may only contain letters and digits."),
        DEVICE_ID2_BAD("Device ID 2 may only contain letters and digits."),
        STB_TYPE_BAD("STB model must be 2–24 letters, digits, hyphens or underscores (e.g. MAG254)."),
        SIGNATURE_BAD("Signature may only contain letters and digits."),
    }

    companion object {
        fun validate(
            portalUrl: String,
            mac: String,
            serial: String = "",
            deviceId: String = "",
            deviceId2: String = "",
            stbType: String = "",
            signature: String = "",
        ): Result {
            val problems = mutableListOf<Problem>()
            val url = portalUrl.trim()
            var host: String? = null
            if (url.isEmpty()) problems += Problem.URL_EMPTY
            else {
                val uri = try { URI(url) } catch (_: Exception) { null }
                when {
                    uri?.scheme?.lowercase() !in setOf("http", "https") -> problems += Problem.URL_BAD_SCHEME
                    // Non-standard names (for example with underscores) leave URI.host null, so
                    // fall back to the raw authority.
                    (uri?.host ?: uri?.rawAuthority).isNullOrBlank() -> problems += Problem.URL_NO_HOST
                    else -> host = uri?.host ?: uri?.rawAuthority
                }
            }
            val normalizedMac = normalizeMac(mac)
            if (mac.isBlank()) problems += Problem.MAC_EMPTY else if (normalizedMac == null) problems += Problem.MAC_BAD
            val sn = serial.trim()
            val did = deviceId.trim()
            val did2 = deviceId2.trim()
            val stb = stbType.trim()
            val sig = signature.trim()
            if (sn.isNotEmpty() && !sn.all { it.isLetterOrDigit() }) problems += Problem.SERIAL_BAD
            if (did.isNotEmpty() && !did.all { it.isLetterOrDigit() }) problems += Problem.DEVICE_ID_BAD
            if (did2.isNotEmpty() && !did2.all { it.isLetterOrDigit() }) problems += Problem.DEVICE_ID2_BAD
            if (stb.isNotEmpty() && (stb.length !in 2..24 || !stb.all { it.isLetterOrDigit() || it == '-' || it == '_' })) problems += Problem.STB_TYPE_BAD
            if (sig.isNotEmpty() && !sig.all { it.isLetterOrDigit() }) problems += Problem.SIGNATURE_BAD
            if (problems.isNotEmpty() || host == null || normalizedMac == null) return Result.Invalid(problems)
            return Result.Valid(PortalSettings(url, normalizedMac, sn, did, did2, stb, sig))
        }

        /** Accepts "00:1a:79:..", "00-1A-79-..", or 12 digits without separators; returns AA:BB:CC:DD:EE:FF. */
        fun normalizeMac(input: String): String? {
            val hex = input.trim().filter { it != ':' && it != '-' && !it.isWhitespace() }
            if (hex.length != 12 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return hex.uppercase().chunked(2).joinToString(":")
        }

        /** Rebuilds settings from [toBytes] output; null if the bytes are not valid settings. */
        fun fromBytes(bytes: ByteArray): PortalSettings? = try {
            val o = Json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject
            val url = (o?.get("portalUrl") as? JsonPrimitive)?.contentOrNull
            val mac = (o?.get("mac") as? JsonPrimitive)?.contentOrNull
            val serial = (o?.get("serial") as? JsonPrimitive)?.contentOrNull
            val deviceId = (o?.get("deviceId") as? JsonPrimitive)?.contentOrNull
            val deviceId2 = (o?.get("deviceId2") as? JsonPrimitive)?.contentOrNull
            val stbType = (o?.get("stbType") as? JsonPrimitive)?.contentOrNull
            val signature = (o?.get("signature") as? JsonPrimitive)?.contentOrNull
            (validate(url ?: "", mac ?: "", serial ?: "", deviceId ?: "", deviceId2 ?: "", stbType ?: "", signature ?: "") as? Result.Valid)?.settings
        } catch (_: Exception) {
            null
        }
    }
}
