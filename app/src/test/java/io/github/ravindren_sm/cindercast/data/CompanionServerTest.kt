package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.AesGcmBox
import io.github.ravindren_sm.cindercast.provider.PortalSettings
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator

class CompanionServerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private var server: CompanionServer? = null

    @After
    fun tearDown() {
        server?.stop()
    }

    private fun testBox(): AesGcmBox {
        val kg = KeyGenerator.getInstance("AES").apply { init(256) }
        return AesGcmBox(kg.generateKey())
    }

    @Test
    fun `GET root renders HTML form in PORTAL and TMDB modes`() {
        val portalServer = CompanionServer(
            mode = CompanionMode.PORTAL,
            port = 0,
            initialPairingCode = "482109",
        ).also { server = it }
        val status = portalServer.start() as CompanionStatus.Running
        assertEquals("482109", status.pairingCode)

        val portalHtml = client.newCall(
            Request.Builder().url("http://127.0.0.1:${portalServer.actualPort}/").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("nosniff", resp.header("X-Content-Type-Options"))
            assertEquals("DENY", resp.header("X-Frame-Options"))
            assertEquals("no-store", resp.header("Cache-Control"))
            resp.body!!.string()
        }
        assertTrue(portalHtml.contains("name=\"portalUrl\""))
        assertTrue(portalHtml.contains("name=\"mac\""))
        assertTrue(portalHtml.contains("name=\"pairingCode\""))
        assertTrue(portalHtml.contains("maxlength=\"6\""))
        portalServer.stop()

        val tmdbServer = CompanionServer(
            mode = CompanionMode.TMDB,
            port = 0,
            initialPairingCode = "913742",
        ).also { server = it }
        tmdbServer.start()
        val tmdbHtml = client.newCall(
            Request.Builder().url("http://127.0.0.1:${tmdbServer.actualPort}/").get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            resp.body!!.string()
        }
        assertTrue(tmdbHtml.contains("name=\"tmdbKey\""))
        assertTrue(tmdbHtml.contains("name=\"pairingCode\""))
    }

    @Test
    fun `PORTAL submit verifies connection before saving via SettingsStore and never echoes secrets`() {
        val store = SettingsStore(File(tmp.root, "settings.bin"), testBox())
        val verifierCalls = AtomicInteger()
        var allowVerify = false

        val s = CompanionServer(
            mode = CompanionMode.PORTAL,
            port = 0,
            initialPairingCode = "246813",
            verifyPortal = {
                verifierCalls.incrementAndGet()
                if (allowVerify) TestResult.Success("2028-01-01", 42L)
                else TestResult.Failure("The portal refused the connection (HTTP 403).")
            },
            onPortalAccepted = { settings, _ ->
                store.save(settings)
                Result.success(Unit)
            },
        ).also { server = it }
        s.start()
        val baseUrl = "http://127.0.0.1:${s.actualPort}"

        // 1. Invalid URL/MAC -> 422, verifier not called, nothing saved.
        val badInputResp = client.newCall(
            Request.Builder().url("$baseUrl/submit").post(
                FormBody.Builder()
                    .add("pairingCode", "246813")
                    .add("portalUrl", "ftp://bad.example.test")
                    .add("mac", "bad")
                    .build(),
            ).build(),
        ).execute()
        assertEquals(422, badInputResp.code)
        assertEquals(0, verifierCalls.get())
        assertTrue(store.load() is SettingsStore.Loaded.None)

        // 2. Valid input but ConnectionTester fails -> 422, nothing saved.
        val failVerifyResp = client.newCall(
            Request.Builder().url("$baseUrl/submit").post(
                FormBody.Builder()
                    .add("pairingCode", "246813")
                    .add("portalUrl", "http://portal.example.test/c/")
                    .add("mac", "00:1A:79:00:00:01")
                    .build(),
            ).build(),
        ).execute()
        val failBody = failVerifyResp.body!!.string()
        assertEquals(422, failVerifyResp.code)
        assertEquals(1, verifierCalls.get())
        assertFalse(failBody.contains("portal.example.test"))
        assertFalse(failBody.contains("00:1A:79:00:00:01"))
        assertTrue(store.load() is SettingsStore.Loaded.None)

        // 3. Valid input + verified -> 200, sealed in SettingsStore, secrets never echoed.
        allowVerify = true
        val okResp = client.newCall(
            Request.Builder().url("$baseUrl/submit").post(
                FormBody.Builder()
                    .add("pairingCode", "246813")
                    .add("portalUrl", "http://portal.example.test/c/")
                    .add("mac", "00:1a:79:00:00:01")
                    .build(),
            ).build(),
        ).execute()
        val okBody = okResp.body!!.string()
        assertEquals(200, okResp.code)
        assertEquals(2, verifierCalls.get())
        assertFalse(okBody.contains("portal.example.test"))
        assertFalse(okBody.contains("00:1A:79:00:00:01"))
        val loaded = store.load() as SettingsStore.Loaded.Found
        assertEquals("http://portal.example.test/c/", loaded.settings.portalUrl)
        assertEquals("00:1A:79:00:00:01", loaded.settings.mac)
    }

    @Test
    fun `TMDB submit validates non-blank key and invokes callback without echoing`() {
        var accepted: String? = null
        val s = CompanionServer(
            mode = CompanionMode.TMDB,
            port = 0,
            initialPairingCode = "135792",
            onTmdbAccepted = { key ->
                accepted = key
                Result.success(Unit)
            },
        ).also { server = it }
        s.start()
        val baseUrl = "http://127.0.0.1:${s.actualPort}"

        val blankResp = client.newCall(
            Request.Builder().url("$baseUrl/submit").post(
                FormBody.Builder().add("pairingCode", "135792").add("tmdbKey", "   ").build(),
            ).build(),
        ).execute()
        assertEquals(422, blankResp.code)
        assertEquals(null, accepted)

        val badCharsResp = client.newCall(
            Request.Builder().url("$baseUrl/submit").post(
                FormBody.Builder().add("pairingCode", "135792").add("tmdbKey", "bad key with spaces!").build(),
            ).build(),
        ).execute()
        assertEquals(422, badCharsResp.code)
        assertEquals(null, accepted)

        val okResp = client.newCall(
            Request.Builder().url("$baseUrl/submit").post(
                FormBody.Builder().add("pairingCode", "135792").add("tmdbKey", "example-tmdb-key-123").build(),
            ).build(),
        ).execute()
        val okBody = okResp.body!!.string()
        assertEquals(200, okResp.code)
        assertEquals("example-tmdb-key-123", accepted)
        assertFalse(okBody.contains("example-tmdb-key-123"))
    }

    @Test
    fun `pairing code locks out for 60s with HTTP 429, rotates after cooldown, and rejects cross-origin CSRF`() {
        val now = AtomicLong(1_000_000L)
        val s = CompanionServer(
            mode = CompanionMode.TMDB,
            port = 0,
            initialPairingCode = "777777",
            nowMillis = { now.get() },
        ).also { server = it }
        s.start()
        val submitUrl = "http://127.0.0.1:${s.actualPort}/submit"

        // Cross-origin Origin header is blocked with 403.
        val csrfResp = client.newCall(
            Request.Builder().url(submitUrl)
                .header("Origin", "http://evil.example.test")
                .post(FormBody.Builder().add("pairingCode", "777777").add("tmdbKey", "example-valid-tmdb-key-01").build())
                .build(),
        ).execute()
        assertEquals(403, csrfResp.code)

        // Mismatched Host header is blocked with 403 (DNS rebinding guard).
        Socket("127.0.0.1", s.actualPort).use { raw ->
            raw.soTimeout = 3_000
            val body = "pairingCode=777777&tmdbKey=example-valid-tmdb-key-01"
            val req = "POST /submit HTTP/1.1\r\nHost: attacker.example.test\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.length}\r\n\r\n$body"
            raw.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            raw.getOutputStream().flush()
            val statusLine = raw.getInputStream().bufferedReader().readLine().orEmpty()
            assertTrue("Expected 403 for bad Host, got: $statusLine", statusLine.contains("403"))
        }

        repeat(4) {
            val r = client.newCall(
                Request.Builder().url(submitUrl).post(
                    FormBody.Builder().add("pairingCode", "000000").add("tmdbKey", "example-valid-tmdb-key-01").build(),
                ).build(),
            ).execute()
            assertEquals(403, r.code)
        }
        // 5th wrong attempt triggers 60s lockout (429).
        val fifth = client.newCall(
            Request.Builder().url(submitUrl).post(
                FormBody.Builder().add("pairingCode", "000000").add("tmdbKey", "example-valid-tmdb-key-01").build(),
            ).build(),
        ).execute()
        assertEquals(429, fifth.code)

        // Even the right code is blocked during the 60s cooldown.
        now.addAndGet(30_000L)
        val locked = client.newCall(
            Request.Builder().url(submitUrl).post(
                FormBody.Builder().add("pairingCode", "777777").add("tmdbKey", "example-valid-tmdb-key-01").build(),
            ).build(),
        ).execute()
        assertEquals(429, locked.code)

        // After 60s cooldown expires, pairing code rotates and the rotated code succeeds.
        now.addAndGet(31_000L)
        client.newCall(
            Request.Builder().url(submitUrl).post(
                FormBody.Builder().add("pairingCode", "000000").add("tmdbKey", "example-valid-tmdb-key-01").build(),
            ).build(),
        ).execute().close()
        val rotated = s.pairingCode
        assertEquals(6, rotated.length)
        val unlocked = client.newCall(
            Request.Builder().url(submitUrl).post(
                FormBody.Builder().add("pairingCode", rotated).add("tmdbKey", "example-valid-tmdb-key-01").build(),
            ).build(),
        ).execute()
        assertEquals(200, unlocked.code)
    }

    @Test
    fun `oversized headers and bodies are rejected cleanly`() {
        val s = CompanionServer(mode = CompanionMode.TMDB, port = 0, initialPairingCode = "111111").also { server = it }
        s.start()

        // Oversized body (> 16 KB) -> 413.
        val bigBody = "x".repeat(CompanionServer.MAX_BODY_BYTES + 128)
        val bodyResp = client.newCall(
            Request.Builder()
                .url("http://127.0.0.1:${s.actualPort}/submit")
                .post(bigBody.toRequestBody("text/plain".toMediaType()))
                .build(),
        ).execute()
        assertEquals(413, bodyResp.code)

        // Oversized header block (> 8 KB) -> 431.
        Socket("127.0.0.1", s.actualPort).use { raw ->
            raw.soTimeout = 3_000
            val out = raw.getOutputStream()
            val header = "GET / HTTP/1.1\r\nHost: localhost\r\nX-Pad: " + "a".repeat(CompanionServer.MAX_HEADER_BYTES + 64) + "\r\n\r\n"
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.flush()
            val reply = raw.getInputStream().bufferedReader().readLine().orEmpty()
            assertTrue("Expected 431, got: $reply", reply.contains("431"))
        }
    }

    @Test
    fun `BindException produces PortBusy status without crashing`() {
        ServerSocket(0).use { occupied ->
            val busy = CompanionServer(mode = CompanionMode.PORTAL, port = occupied.localPort).also { server = it }
            val status = busy.start()
            assertTrue(status is CompanionStatus.PortBusy)
            assertEquals(CompanionServer.PORT_BUSY_MESSAGE, (status as CompanionStatus.PortBusy).message)
        }
    }

    @Test
    fun `BACKUP_UPLOAD authenticates pairing code, validates magic and size, and delivers bytes`() {
        var uploadedName: String? = null
        var uploadedBytes: ByteArray? = null
        val s = CompanionServer(
            mode = CompanionMode.BACKUP_UPLOAD,
            port = 0,
            initialPairingCode = "654321",
            onBackupUploaded = { name, bytes ->
                uploadedName = name
                uploadedBytes = bytes
                Result.success(Unit)
            },
        ).also { server = it }
        s.start()
        val baseUrl = "http://127.0.0.1:${s.actualPort}"

        // GET / serves upload form with file picker and 6-digit pairing input.
        val html = client.newCall(Request.Builder().url("$baseUrl/").get().build()).execute().use { resp ->
            assertEquals(200, resp.code)
            resp.body!!.string()
        }
        assertTrue(html.contains("type=\"file\""))
        assertTrue(html.contains("X-Pairing-Code"))

        val validPayload = "CCBK2".toByteArray(Charsets.US_ASCII) + ByteArray(64) { it.toByte() }

        // Wrong pairing code is rejected with 403 before accepting upload.
        val wrongCode = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .header("X-Pairing-Code", "000000")
                .header("X-Backup-Name", "household.cindercast")
                .post(validPayload.toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(403, wrongCode.code)
        assertEquals(null, uploadedBytes)

        // Invalid magic header is rejected with 422.
        val badMagic = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .header("X-Pairing-Code", "654321")
                .header("X-Backup-Name", "fake.cindercast")
                .post("NOT_A_CINDERCAST_BACKUP_FILE_DATA".toByteArray().toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(422, badMagic.code)
        assertEquals(null, uploadedBytes)

        // Oversized Content-Length (> 16 MB) is rejected with 413.
        Socket("127.0.0.1", s.actualPort).use { raw ->
            raw.soTimeout = 3_000
            val req = "POST /submit HTTP/1.1\r\nHost: 127.0.0.1:${s.actualPort}\r\nX-Pairing-Code: 654321\r\nContent-Length: ${CompanionServer.MAX_BACKUP_UPLOAD_BYTES + 1}\r\n\r\n"
            raw.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            raw.getOutputStream().flush()
            val statusLine = raw.getInputStream().bufferedReader().readLine().orEmpty()
            assertTrue("Expected 413, got: $statusLine", statusLine.contains("413"))
        }

        // Valid upload succeeds, sanitizes path traversal, delivers exact bytes, and stops accepting.
        val ok = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .header("X-Pairing-Code", "654321")
                .header("X-Backup-Name", "../../my backup.cindercast")
                .post(validPayload.toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(200, ok.code)
        assertEquals("my_backup.cindercast", uploadedName)
        assertTrue(validPayload.contentEquals(uploadedBytes))
    }

    @Test
    fun `BACKUP_DOWNLOAD requires pairing code and serves attachment bytes`() {
        val sample = "CCBK2".toByteArray(Charsets.US_ASCII) + ByteArray(40) { (it + 7).toByte() }
        val s = CompanionServer(
            mode = CompanionMode.BACKUP_DOWNLOAD,
            port = 0,
            initialPairingCode = "891234",
            backupDownloadProvider = { "export-2026.cindercast" to sample },
        ).also { server = it }
        s.start()
        val baseUrl = "http://127.0.0.1:${s.actualPort}"

        val wrong = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .post(FormBody.Builder().add("pairingCode", "000000").build())
                .build(),
        ).execute()
        assertEquals(403, wrong.code)

        client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .post(FormBody.Builder().add("pairingCode", "891234").build())
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("attachment; filename=\"export-2026.cindercast\"", resp.header("Content-Disposition"))
            assertEquals("nosniff", resp.header("X-Content-Type-Options"))
            assertTrue(sample.contentEquals(resp.body!!.bytes()))
        }
    }

    @Test
    fun `CATALOG_IMPORT streams gzip and XMLTV, checks pairing first, and honors X-Import-Mode`() {
        var capturedName = ""
        var capturedReplace: Boolean? = null
        var capturedBytes = ByteArray(0)
        val gzPayload = java.io.ByteArrayOutputStream().apply {
            java.util.zip.GZIPOutputStream(this).use { it.write("{\"t\":\"meta\",\"v\":1}\n".toByteArray(Charsets.UTF_8)) }
        }.toByteArray()

        val s = CompanionServer(
            mode = CompanionMode.CATALOG_IMPORT,
            port = 0,
            initialPairingCode = "135790",
            uploadTempDir = tmp.root,
            onCatalogUploaded = { name, file, replace ->
                capturedName = name
                capturedReplace = replace
                capturedBytes = file.readBytes()
                Result.success("Imported 12 titles.")
            },
        ).also { server = it }
        s.start()
        val baseUrl = "http://127.0.0.1:${s.actualPort}"

        val html = client.newCall(Request.Builder().url("$baseUrl/").get().build()).execute().use { it.body!!.string() }
        assertTrue(html.contains("Import Catalog or Guide"))
        assertTrue(html.contains("importMode"))

        // Wrong pairing code rejected before reading upload.
        val wrong = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .header("X-Pairing-Code", "000000")
                .post(gzPayload.toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(403, wrong.code)

        // Invalid magic rejected with 422.
        val badMagic = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .header("X-Pairing-Code", "135790")
                .post("not-valid-data".toByteArray(Charsets.UTF_8).toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(422, badMagic.code)

        // Valid gzip upload with X-Import-Mode: merge.
        val ok = client.newCall(
            Request.Builder().url("$baseUrl/submit")
                .header("X-Pairing-Code", "135790")
                .header("X-Catalog-Name", "../../portal-snap.cindercast-catalog.gz")
                .header("X-Import-Mode", "merge")
                .post(gzPayload.toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(200, ok.code)
        assertEquals("Imported 12 titles.", ok.body!!.string())
        assertEquals("portal-snap.cindercast-catalog.gz", capturedName)
        assertEquals(false, capturedReplace)
        assertTrue(gzPayload.contentEquals(capturedBytes))
        s.stop()

        // Valid XMLTV upload uses defaultCatalogReplaceExisting when header omitted.
        val xmlPayload = "<?xml version=\"1.0\"?><tv></tv>".toByteArray(Charsets.UTF_8)
        var xmlAccepted = false
        val s2 = CompanionServer(
            mode = CompanionMode.CATALOG_IMPORT,
            port = 0,
            initialPairingCode = "246801",
            uploadTempDir = tmp.root,
            defaultCatalogReplaceExisting = { false },
            onCatalogUploaded = { _, file, replace ->
                xmlAccepted = file.readBytes().contentEquals(xmlPayload) && !replace
                Result.success("Imported guide.")
            },
        ).also { server = it }
        s2.start()
        val okXml = client.newCall(
            Request.Builder().url("http://127.0.0.1:${s2.actualPort}/submit")
                .header("X-Pairing-Code", "246801")
                .header("X-Catalog-Name", "guide.xml")
                .post(xmlPayload.toRequestBody("application/octet-stream".toMediaType()))
                .build(),
        ).execute()
        assertEquals(200, okXml.code)
        assertTrue(xmlAccepted)
    }

    @Test
    fun `CATALOG_EXPORT serves requested format and deletes temp file afterwards`() {
        val catFile = File(tmp.root, "cat.cindercast-catalog.gz").apply { writeBytes(byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00, 0x01)) }
        val xmlFile = File(tmp.root, "guide.xml.gz").apply { writeBytes(byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00, 0x02)) }
        val requestedFormats = mutableListOf<CatalogExportFormat>()

        val s = CompanionServer(
            mode = CompanionMode.CATALOG_EXPORT,
            port = 0,
            initialPairingCode = "975310",
            catalogExportProvider = { fmt ->
                requestedFormats += fmt
                if (fmt == CatalogExportFormat.XMLTV) Result.success("epg.xml.gz" to xmlFile)
                else Result.success("snap.cindercast-catalog.gz" to catFile)
            },
        ).also { server = it }
        s.start()

        client.newCall(
            Request.Builder().url("http://127.0.0.1:${s.actualPort}/submit")
                .post(FormBody.Builder().add("pairingCode", "975310").add("format", "xmltv").build())
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("attachment; filename=\"epg.xml.gz\"", resp.header("Content-Disposition"))
            assertEquals(5, resp.body!!.bytes().size)
        }
        fun waitUntilDeleted(file: File, timeoutMs: Long = 2_000L) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (file.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
        }

        assertEquals(listOf(CatalogExportFormat.XMLTV), requestedFormats)
        waitUntilDeleted(xmlFile)
        assertFalse("Expected temp export file to be deleted", xmlFile.exists())
        s.stop()

        val s2 = CompanionServer(
            mode = CompanionMode.CATALOG_EXPORT,
            port = 0,
            initialPairingCode = "864209",
            catalogExportProvider = { Result.success("snap.cindercast-catalog.gz" to catFile) },
        ).also { server = it }
        s2.start()
        client.newCall(
            Request.Builder().url("http://127.0.0.1:${s2.actualPort}/submit")
                .post(FormBody.Builder().add("pairingCode", "864209").add("format", "catalog").build())
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("attachment; filename=\"snap.cindercast-catalog.gz\"", resp.header("Content-Disposition"))
            assertEquals(5, resp.body!!.bytes().size)
        }
        waitUntilDeleted(catFile)
        assertFalse("Expected temp catalog export file to be deleted", catFile.exists())
    }

    @Test
    fun `CATALOG_IMPORT finishes active upload cleanly when stop() is called mid-transfer`() {
        val started = java.util.concurrent.CountDownLatch(1)
        val allowFinish = java.util.concurrent.CountDownLatch(1)
        val gzPayload = java.io.ByteArrayOutputStream().apply {
            java.util.zip.GZIPOutputStream(this).use { it.write("{\"t\":\"meta\",\"v\":1}\n".toByteArray(Charsets.UTF_8)) }
        }.toByteArray()
        val s = CompanionServer(
            mode = CompanionMode.CATALOG_IMPORT,
            port = 0,
            initialPairingCode = "314159",
            uploadTempDir = tmp.root,
            onCatalogUploaded = { _, _, _ ->
                started.countDown()
                allowFinish.await(5, TimeUnit.SECONDS)
                Result.success("Completed gracefully.")
            },
        ).also { server = it }
        s.start()
        val port = s.actualPort
        val respFuture = java.util.concurrent.CompletableFuture.supplyAsync {
            client.newCall(
                Request.Builder().url("http://127.0.0.1:$port/submit")
                    .header("X-Pairing-Code", "314159")
                    .post(gzPayload.toRequestBody("application/octet-stream".toMediaType()))
                    .build(),
            ).execute().use { it.code to it.body!!.string() }
        }
        assertTrue("Upload handler should start", started.await(5, TimeUnit.SECONDS))
        // Stop server while upload handler is in flight (simulates ON_STOP / sleep).
        s.stop()
        assertEquals(CompanionStatus.Stopped, s.status)
        allowFinish.countDown()
        val (code, body) = respFuture.get(5, TimeUnit.SECONDS)
        assertEquals(200, code)
        assertEquals("Completed gracefully.", body)
    }

    @Test
    fun `discoverLanIpv4 never returns loopback`() {
        val ip = CompanionServer.discoverLanIpv4()
        if (ip != null) {
            assertNotEquals("127.0.0.1", ip)
            assertFalse(ip.startsWith("127."))
        }
    }
}
