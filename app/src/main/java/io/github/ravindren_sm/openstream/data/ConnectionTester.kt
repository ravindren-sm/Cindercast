package io.github.ravindren_sm.openstream.data

import android.os.SystemClock
import io.github.ravindren_sm.openstream.provider.HttpProbe
import io.github.ravindren_sm.openstream.provider.PortalSettings
import io.github.ravindren_sm.openstream.provider.RequestPacer
import io.github.ravindren_sm.openstream.provider.SessionManager
import io.github.ravindren_sm.openstream.provider.StalkerClient
import io.github.ravindren_sm.openstream.provider.StalkerIdentity
import io.github.ravindren_sm.openstream.provider.StalkerRequests
import java.net.URI

/** Outcome of "Test connection" on the setup screen. */
sealed interface TestResult {
    data object Idle : TestResult
    data object Testing : TestResult
    /** [expiry] is the account's end date (date part only), when the portal reports one. */
    class Success(val expiry: String?, val elapsedMillis: Long) : TestResult
    /** [message] is fixed, user-facing text: no addresses, MACs or tokens. [suggestedUrl] is populated for explicit user confirmation on redirects or alternate paths. */
    class Failure(val message: String, val suggestedUrl: String? = null, val suggestedLabel: String? = null) : TestResult
}

/**
 * Runs the portal's own start sequence (handshake, then profile) once, to tell the user whether
 * the address and MAC work. Two requests, paced, no retries. Blocking: call off the main thread.
 * Uses the honest client identity (CLAUDE.md, PHASE2 plan section 9).
 *
 * The caller should close other apps that use the same MAC first: a portal normally allows one
 * active session per MAC (CLAUDE.md rule 12).
 */
object ConnectionTester {

    fun run(settings: PortalSettings, interceptors: List<okhttp3.Interceptor> = PortalTransport.interceptors): TestResult {
        val started = SystemClock.elapsedRealtime()
        return try {
            val client = StalkerClient(
                settings.portalUrl, settings.mac,
                HttpProbe(RequestPacer(), 1_000_000, interceptors),
                StalkerIdentity.HONEST,
                settings.serial, settings.deviceId,
                settings.deviceId2, settings.stbType, settings.signature,
            )
            val session = SessionManager(client)
            if (session.start() == SessionManager.State.READY) {
                TestResult.Success(session.accountExpiry?.take(10), SystemClock.elapsedRealtime() - started)
            } else {
                val status = session.lastHandshakeStatus
                val location = session.redirectLocation
                if (status in REDIRECT_CODES && location != null) {
                    val target = resolveRedirectPortalUrl(settings.portalUrl, location)
                    if (target != null && !target.equals(settings.portalUrl.trim(), ignoreCase = true)) {
                        return TestResult.Failure(
                            "This portal address redirects to another location (HTTP $status). Choose “Use redirected address” below and test again.",
                            suggestedUrl = target,
                            suggestedLabel = "Use redirected address",
                        )
                    }
                }
                if (status == 404) {
                    val altUrl = alternatePortalUrl(settings.portalUrl)
                    if (altUrl != null) {
                        val altValid = (PortalSettings.validate(
                            altUrl, settings.mac, settings.serial, settings.deviceId,
                            settings.deviceId2, settings.stbType, settings.signature,
                        ) as? PortalSettings.Result.Valid)?.settings
                        if (altValid != null) {
                            val altClient = StalkerClient(
                                altValid.portalUrl, altValid.mac,
                                HttpProbe(RequestPacer(), 1_000_000, interceptors),
                                StalkerIdentity.HONEST,
                                altValid.serial, altValid.deviceId,
                                altValid.deviceId2, altValid.stbType, altValid.signature,
                            )
                            if (SessionManager(altClient).start() == SessionManager.State.READY) {
                                return TestResult.Failure(
                                    "No portal was found at that path (HTTP 404), but your portal answered at the alternate standard path. Choose “Use discovered address” below.",
                                    suggestedUrl = altUrl,
                                    suggestedLabel = "Use discovered address",
                                )
                            }
                        }
                    }
                }
                TestResult.Failure(friendly(session.failure))
            }
        } catch (e: Exception) {
            // The exception class name is safe; its message is not printed (it could hold a URL).
            TestResult.Failure("Something went wrong while testing (${e::class.simpleName}).")
        }
    }

    private val REDIRECT_CODES = setOf(301, 302, 307, 308)

    /** Resolves a redirect Location header against the handshake API URL and normalizes API paths back to client portal paths. */
    internal fun resolveRedirectPortalUrl(originalPortalUrl: String, location: String): String? {
        return try {
            val baseApi = URI(StalkerRequests.apiUrl(originalPortalUrl))
            val resolved = baseApi.resolve(location.trim())
            val scheme = resolved.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val authority = resolved.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
            val rawPath = resolved.rawPath.orEmpty()
            val normalizedPath = when {
                rawPath.endsWith("/stalker_portal/server/load.php") -> rawPath.removeSuffix("/server/load.php") + "/c/"
                rawPath.endsWith("/portal.php") -> rawPath.removeSuffix("/portal.php") + "/c/"
                rawPath.isEmpty() -> "/"
                else -> rawPath
            }
            "$scheme://$authority$normalizedPath"
        } catch (_: Exception) {
            null
        }
    }

    /** Returns the alternate standard same-host Stalker portal path (/c/ <-> /stalker_portal/c/). */
    internal fun alternatePortalUrl(portalUrl: String): String? {
        return try {
            val u = URI(portalUrl.trim())
            val scheme = u.scheme?.lowercase() ?: return null
            val authority = u.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
            val path = u.rawPath.orEmpty()
            val alt = if (path.contains("/stalker_portal")) "$scheme://$authority/c/" else "$scheme://$authority/stalker_portal/c/"
            alt.takeUnless { it.equals(portalUrl.trim(), ignoreCase = true) }
        } catch (_: Exception) {
            null
        }
    }

    /** Maps the session manager's fixed failure text to wording for the screen. Statuses are not secrets. */
    internal fun friendly(failure: String?): String = when {
        failure == null -> "The portal could not be reached."
        failure.contains("no response") ->
            "Could not reach the portal. Check the address and that this TV is online."
        failure.startsWith("device_id mismatch") ->
            "The portal rejected this device identity (device_id mismatch). Copy Serial number and Device ID from your previous app (or expand Advanced identity)."
        failure.startsWith("account expired") ->
            "The portal reports that this subscription has expired. Check with your provider."
        failure.startsWith("account blocked") ->
            "The portal reports that this account is blocked or suspended. Close other apps using this MAC or check with your provider."
        failure.startsWith("session limit") ->
            "Another device or app is already using this MAC. Force-stop other IPTV apps and try again."
        failure.startsWith("account not authorized") ->
            "The portal says this account is not authorized (${failure.substringAfter('(').trimEnd(')')}). " +
                "Confirm the MAC address is registered with your provider."
        failure.contains("(301)") || failure.contains("(302)") || failure.contains("(307)") || failure.contains("(308)") ->
            "This portal address redirects to another host (HTTP ${failure.substringAfter('(').substringBefore(')')}). Use the redirected address from your provider."
        failure.contains("(404)") ->
            "No portal endpoint was found at that address (HTTP 404). Check whether the URL should end in /c/ or /stalker_portal/c/."
        failure.contains("(403)") || failure.contains("(401)") ->
            "The portal refused the connection (HTTP ${failure.substringAfter('(').substringBefore(')')}). " +
                "Confirm this MAC address is registered with your provider, and close other apps that use it."
        else -> "The portal answered in an unexpected way ($failure)."
    }
}
