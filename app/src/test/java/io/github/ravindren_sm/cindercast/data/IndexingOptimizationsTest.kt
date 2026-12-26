package io.github.ravindren_sm.cindercast.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.cindercast.profiles.db.IndexProgressEntity
import io.github.ravindren_sm.cindercast.profiles.db.CindercastDb
import io.github.ravindren_sm.cindercast.provider.AesGcmBox
import io.github.ravindren_sm.cindercast.provider.HttpProbe
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import io.github.ravindren_sm.cindercast.provider.PortalSettings
import io.github.ravindren_sm.cindercast.provider.RequestGate
import io.github.ravindren_sm.cindercast.provider.SessionManager
import io.github.ravindren_sm.cindercast.provider.StalkerClient
import io.github.ravindren_sm.cindercast.provider.VodItem
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class IndexingOptimizationsTest {

    private lateinit var context: Context
    private lateinit var db: CindercastDb
    private val jsonType = "application/json".toMediaType()
    private val portalA = "http://portal-a.example.test/stalker_portal/c/"
    private val portalB = "http://portal-b.example.test/stalker_portal/c/"
    private val mac = "00:1A:79:00:00:01"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, CindercastDb::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun testBox(): AesGcmBox {
        val kg = KeyGenerator.getInstance("AES").apply { init(256) }
        return AesGcmBox(kg.generateKey())
    }

    private fun jsonResponse(chain: Interceptor.Chain, body: String): Response =
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody(jsonType))
            .build()

    private fun createSession(url: String = portalA, handler: (String) -> String): PortalSession {
        val interceptor = Interceptor { chain ->
            val u = chain.request().url.toString()
            val body = when {
                "action=handshake" in u -> """{"js":{"token":"tok"}}"""
                "action=get_profile" in u -> """{"js":{"status":0,"expire_billing_date":"2028-01-01"}}"""
                else -> handler(u)
            }
            jsonResponse(chain, body)
        }
        val settings = (PortalSettings.validate(url, mac) as PortalSettings.Result.Valid).settings
        val session = PortalSession(
            newManager = { s ->
                SessionManager(
                    StalkerClient(
                        s.portalUrl, s.mac,
                        HttpProbe(object : RequestGate { override fun acquire() = Unit }, 1_000_000, listOf(interceptor)),
                    ),
                )
            },
            intervalMillis = 600_000L,
        )
        session.configure(settings)
        session.onForeground()
        var tries = 0
        while (session.status !is SessionStatus.Ready && tries++ < 50) Thread.sleep(20)
        check(session.status is SessionStatus.Ready) { "mock session failed to connect" }
        return session
    }

    @Test
    fun portalFingerprintRetainsIndexOnSameHostAndClearsOnDifferentHost() = runBlocking {
        val prefs = context.getSharedPreferences("idx_fp_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val dao = db.catalogIndex()
        val session = createSession { """{"js":{"total_items":"0","max_page_items":"14","data":[]}}""" }
        try {
            val indexer = TitleIndexer(VodCatalog(session), dao, prefs)
            dao.putTitles(listOf(TitleIndexer.entityOf(VodItem("1", "Kept", false, false, false, "/m/1", emptyList()), "10")))
            // First time: records fingerprint without wiping.
            indexer.onPortalChanged(portalA)
            assertEquals(1, dao.titleCount())
            // Same host with different path: keeps all indexed titles.
            indexer.onPortalChanged("http://portal-a.example.test/c/")
            assertEquals(1, dao.titleCount())
            // Different host: wipes index and records new fingerprint.
            indexer.onPortalChanged(portalB)
            assertEquals(0, dao.titleCount())
            assertEquals(TitleIndexer.portalFingerprint(portalB), prefs.getString(TitleIndexer.KEY_PORTAL_FP, null))
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun backgroundFullRefreshKeepsReadyCategoriesSkipsUnchangedAndPrunesChanged() = runBlocking {
        val prefs = context.getSharedPreferences("idx_bg_refresh", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val dao = db.catalogIndex()
        dao.putTitles(
            listOf(
                TitleIndexer.entityOf(VodItem("u1", "Unchanged 1", false, false, false, "/m/u1", emptyList()), "10"),
                TitleIndexer.entityOf(VodItem("u2", "Unchanged 2", false, false, false, "/m/u2", emptyList()), "10"),
                TitleIndexer.entityOf(VodItem("c-stale", "Stale", false, false, false, "/m/cs", emptyList()), "20"),
                TitleIndexer.entityOf(VodItem("rm1", "Removed Cat", false, false, false, "/m/rm", emptyList()), "99"),
            ),
        )
        dao.putProgress(IndexProgressEntity("10", 3, 2, done = true))
        dao.putProgress(IndexProgressEntity("20", 2, 1, done = true))
        prefs.edit()
            .putInt(TitleIndexer.KEY_VERSION, TitleIndexer.INDEX_VERSION)
            .putLong(TitleIndexer.KEY_COMPLETED_AT, 1_000L)
            .apply()

        val cat10Pages = mutableListOf<String>()
        val session = createSession { u ->
            when {
                "category=10" in u && "p=1" in u -> {
                    cat10Pages += "p=1"
                    """{"js":{"total_items":"2","max_page_items":"1","data":[{"id":"u1","name":"Unchanged 1","cmd":"/m/u1"}]}}"""
                }
                "category=10" in u && "p=2" in u -> {
                    cat10Pages += "p=2"
                    """{"js":{"total_items":"2","max_page_items":"1","data":[{"id":"u2","name":"Unchanged 2","cmd":"/m/u2"}]}}"""
                }
                "category=20" in u && "p=1" in u ->
                    """{"js":{"total_items":"1","max_page_items":"14","data":[{"id":"c-new","name":"Fresh","cmd":"/m/cn"}]}}"""
                else -> """{"js":{"total_items":"0","max_page_items":"14","data":[]}}"""
            }
        }
        try {
            var notified = 0
            val indexer = TitleIndexer(
                VodCatalog(session), dao, prefs,
                nowMillis = { 999_999L },
                pauseBetweenMillis = 0L,
                onNewTitles = { notified += it },
            )
            indexer.enable()
            indexer.refreshStatus()
            assertTrue(indexer.status.complete)
            assertEquals(setOf("10", "20"), indexer.readyCategories)

            val added = indexer.runBackgroundFullRefresh({ true }, listOf(VodCategory("10", "Same"), VodCategory("20", "Changed")))
            assertEquals(1, added)
            assertEquals(1, notified)
            assertEquals(listOf("p=1"), cat10Pages) // page 2 skipped!
            assertEquals(listOf("c-new"), dao.idsInCategory("20")) // stale pruned!
            assertEquals(setOf("10", "20"), dao.indexedCategoryIds().toSet()) // category 99 pruned!
            assertTrue(indexer.status.complete)
            assertEquals(setOf("10", "20"), indexer.readyCategories)
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun portalActivityGateCoolsDownAfterInteractiveAction() {
        var now = 1_000L
        val gate = PortalActivityGate(cooldownMs = 10_000L, nowMillis = { now })
        assertTrue(gate.isQuiet())
        gate.markInteractive()
        assertFalse(gate.isQuiet())
        now = 10_999L
        assertFalse(gate.isQuiet())
        now = 11_000L
        assertTrue(gate.isQuiet())
    }

    @Test
    fun searchCatalogSkipsRemoteVodWhenTrustEmptyLocalIsTrue() {
        var vodCalls = 0
        val session = createSession { u ->
            if ("action=get_ordered_list" in u && "type=vod" in u) vodCalls++
            """{"js":{"total_items":"0","max_page_items":"14","data":[]}}"""
        }
        try {
            val catalog = SearchCatalog(session)
            val result = catalog.search(
                query = "nonexistent",
                filters = SearchFilters(scope = SearchScope.MOVIES),
                localVodLookup = { _, _, _, _ -> emptyList() },
                trustEmptyLocal = true,
            )
            assertTrue(result is CatalogResult.Ok)
            assertEquals(0, vodCalls)
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun channelCacheStorePersistsAcrossColdStartsAndExpiresByTtlOrPortal() {
        val file = File(context.cacheDir, "test-channels-cache.sealed").apply { delete() }
        val store = ChannelCacheStore(file, testBox(), ttlMs = 60_000L)
        val fpA = TitleIndexer.portalFingerprint(portalA)
        val fpB = TitleIndexer.portalFingerprint(portalB)

        var allChannelsCalls = 0
        val session = createSession { u ->
            if ("action=get_all_channels" in u) {
                allChannelsCalls++
                """{"js":{"data":[{"id":"101","number":"5","name":"News HD","cmd":"ffrt http://localhost/ch/101_","tv_archive":"1","tv_archive_duration":"24"}]}}"""
            } else {
                """{"js":{}}"""
            }
        }
        try {
            val cold1 = SearchCatalog(session, channelStore = store, portalFp = fpA, nowMillis = { 10_000L })
            cold1.warmChannels()
            assertEquals(1, allChannelsCalls)
            assertEquals(1, cold1.cachedChannels().size)

            // Fresh instance hits encrypted disk cache: zero network calls!
            val cold2 = SearchCatalog(session, channelStore = store, portalFp = fpA, nowMillis = { 20_000L })
            cold2.warmChannels()
            assertEquals(1, allChannelsCalls)
            assertEquals("News HD", cold2.cachedChannels().first().name)
            assertTrue(cold2.cachedChannels().first().tvArchive)
            assertEquals(24, cold2.cachedChannels().first().tvArchiveDurationHours)

            // Different portal fingerprint misses cache.
            assertNull(store.load(fpB, nowMs = 20_000L))
            // Expired TTL misses cache.
            assertNull(store.load(fpA, nowMs = 80_000L))
            // Fresh before TTL hits cache.
            assertNotNull(store.load(fpA, nowMs = 69_999L))
        } finally {
            file.delete()
            session.shutdown()
        }
    }
}
