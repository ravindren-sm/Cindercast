package io.github.ravindren_sm.openstream.provider

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Optional serial number and device ID: validated, sealed with the settings, and sent only when set. */
class DeviceIdentityTest {

    private val portal = "http://portal.example.test/stalker_portal/c/"
    private val mac = "00:1A:79:00:00:01"

    @Test fun `request carries sn and device_id only when set`() {
        val bare = StalkerRequests.profile(StalkerRequests.Context(portal, mac))
        assertFalse("sn=" in bare.url || "device_id=" in bare.url || "device_id2=" in bare.url)

        val full = StalkerRequests.Context(portal, mac, serial = "SN123", deviceId = "ABCDEF")
        for (req in listOf(StalkerRequests.handshake(full), StalkerRequests.profile(full))) {
            assertTrue("sn=SN123" in req.url)
            assertTrue("device_id=ABCDEF" in req.url)
            assertTrue("device_id2=ABCDEF" in req.url)
        }
    }

    @Test fun `settings round trip keeps serial and device id`() {
        val s = (PortalSettings.validate(portal, mac, " SN123 ", "ABCDEF") as PortalSettings.Result.Valid).settings
        val back = PortalSettings.fromBytes(s.toBytes())!!
        assertEquals("SN123", back.serial)
        assertEquals("ABCDEF", back.deviceId)
        assertFalse("SN123" in s.toString())
    }

    @Test fun `old settings without the fields still load`() {
        val old = """{"portalUrl":"$portal","mac":"$mac"}""".toByteArray()
        val s = PortalSettings.fromBytes(old)!!
        assertEquals("", s.serial)
        assertEquals("", s.deviceId)
    }

    @Test fun `bad serial is rejected`() {
        val r = PortalSettings.validate(portal, mac, "bad serial!", "")
        assertIs<PortalSettings.Result.Invalid>(r)
        assertTrue(PortalSettings.Problem.SERIAL_BAD in r.problems)
    }

    @Test fun `advanced identity fields round trip, redact, and apply to requests`() {
        val s = (PortalSettings.validate(
            portal, mac,
            serial = "SN123",
            deviceId = "DEV1",
            deviceId2 = "DEV2",
            stbType = "MAG254",
            signature = "SIG999",
        ) as PortalSettings.Result.Valid).settings
        val back = PortalSettings.fromBytes(s.toBytes())!!
        assertEquals("DEV2", back.deviceId2)
        assertEquals("MAG254", back.stbType)
        assertEquals("SIG999", back.signature)
        assertFalse("DEV2" in s.toString())
        assertFalse("SIG999" in s.toString())
        assertEquals("DEV2", s.secrets()["EMU_DEVICE_ID2"])
        assertEquals("SIG999", s.secrets()["EMU_SIGNATURE"])

        val ctx = StalkerRequests.Context(
            portal, mac,
            serial = "SN123", deviceId = "DEV1",
            deviceId2 = "DEV2", stbType = "MAG254", signature = "SIG999",
        )
        val profile = StalkerRequests.profile(ctx)
        assertTrue("device_id=DEV1" in profile.url)
        assertTrue("device_id2=DEV2" in profile.url)
        assertTrue("stb_type=MAG254" in profile.url)
        assertTrue("signature=SIG999" in profile.url)

        val defaultProfile = StalkerRequests.profile(StalkerRequests.Context(portal, mac))
        assertTrue("stb_type=MAG250" in defaultProfile.url)
        assertFalse("signature=" in defaultProfile.url)
    }

    @Test fun `invalid advanced identity fields are rejected`() {
        val r = PortalSettings.validate(portal, mac, deviceId2 = "bad id!", stbType = "x", signature = "bad sig!")
        assertIs<PortalSettings.Result.Invalid>(r)
        assertTrue(PortalSettings.Problem.DEVICE_ID2_BAD in r.problems)
        assertTrue(PortalSettings.Problem.STB_TYPE_BAD in r.problems)
        assertTrue(PortalSettings.Problem.SIGNATURE_BAD in r.problems)
    }

    @Test fun `session manager classifies profile rejection reasons`() {
        assertEquals("device_id mismatch (status 1)", SessionManager.classifyProfileRejection("1", "Device conflict - device_id mismatch", null))
        assertEquals("account expired (status 1)", SessionManager.classifyProfileRejection("1", "Your tariff expired", null))
        assertEquals("account blocked (status 2)", SessionManager.classifyProfileRejection("2", null, "Account blocked"))
        assertEquals("session limit (status 1)", SessionManager.classifyProfileRejection("1", "Max connection limit reached", null))
        assertEquals("account not authorized (status 1)", SessionManager.classifyProfileRejection("1", "Unknown", null))
    }

    @Test fun `session manager records watchdog timeout, redirect location, and refreshes session`() {
        val redirectProbe = HttpProbe(object : RequestGate { override fun acquire() = Unit }, 4096, listOf(okhttp3.Interceptor { chain ->
            okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(301)
                .message("Moved Permanently")
                .header("Location", "http://edge.example.test/stalker_portal/server/load.php")
                .body(okhttp3.ResponseBody.create(null, ""))
                .build()
        }))
        val redirectMgr = SessionManager(StalkerClient(portal, mac, redirectProbe))
        assertEquals(SessionManager.State.FAILED, redirectMgr.start())
        assertEquals(301, redirectMgr.lastHandshakeStatus)
        assertEquals("http://edge.example.test/stalker_portal/server/load.php", redirectMgr.redirectLocation)

        var handshakes = 0
        val okProbe = HttpProbe(object : RequestGate { override fun acquire() = Unit }, 4096, listOf(okhttp3.Interceptor { chain ->
            val url = chain.request().url.toString()
            val body = if ("action=handshake" in url) {
                handshakes++
                """{"js":{"token":"tok$handshakes"}}"""
            } else {
                """{"js":{"status":0,"watchdog_timeout":90,"expire_billing_date":"2028-01-01 00:00:00"}}"""
            }
            okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(okhttp3.ResponseBody.create(null, body))
                .build()
        }))
        val okMgr = SessionManager(StalkerClient(portal, mac, okProbe))
        assertEquals(SessionManager.State.READY, okMgr.start())
        assertEquals(90, okMgr.watchdogTimeoutSeconds)
        assertEquals(1, handshakes)
        assertTrue(okMgr.refreshSession())
        assertEquals(2, handshakes)
    }
}
