package io.github.ravindren_sm.openstream.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.openstream.profiles.db.OpenStreamDb
import io.github.ravindren_sm.openstream.provider.AesGcmBox
import io.github.ravindren_sm.openstream.provider.EpgProgramme
import io.github.ravindren_sm.openstream.provider.HttpProbe
import io.github.ravindren_sm.openstream.provider.LiveChannel
import io.github.ravindren_sm.openstream.provider.LiveGenre
import io.github.ravindren_sm.openstream.provider.PortalSettings
import io.github.ravindren_sm.openstream.provider.RequestGate
import io.github.ravindren_sm.openstream.provider.SessionManager
import io.github.ravindren_sm.openstream.provider.StalkerClient
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class PartBLocalFirstTest {

    private lateinit var context: Context
    private lateinit var db: OpenStreamDb
    private val jsonType = "application/json".toMediaType()
    private val portalA = "http://portal-a.example.test/stalker_portal/c/"
    private val portalB = "http://portal-b.example.test/stalker_portal/c/"
    private val mac = "00:1A:79:00:00:01"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, OpenStreamDb::class.java).allowMainThreadQueries().build()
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

    private fun createSession(handler: (String) -> String): PortalSession {
        val interceptor = Interceptor { chain ->
            val u = chain.request().url.toString()
            val body = when {
                "action=handshake" in u -> """{"js":{"token":"tok"}}"""
                "action=get_profile" in u -> """{"js":{"status":0,"expire_billing_date":"2028-01-01"}}"""
                else -> handler(u)
            }
            jsonResponse(chain, body)
        }
        val settings = (PortalSettings.validate(portalA, mac) as PortalSettings.Result.Valid).settings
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
    fun categoryCacheStorePersistsVodAndLiveCategoriesAcrossColdStarts() {
        val file = File(context.cacheDir, "test-categories-cache.sealed").apply { delete() }
        val store = CategoryCacheStore(file, testBox(), ttlMs = 60_000L)
        val fpA = TitleIndexer.portalFingerprint(portalA)
        val fpB = TitleIndexer.portalFingerprint(portalB)

        var vodCalls = 0
        var liveCalls = 0
        val session = createSession { u ->
            when {
                "type=vod" in u && "action=get_categories" in u -> {
                    vodCalls++
                    """{"js":[{"id":"10","title":"English Movies"},{"id":"20","title":"Drama Series"}]}"""
                }
                "type=itv" in u && "action=get_genres" in u -> {
                    liveCalls++
                    """{"js":[{"id":"5","title":"News"}]}"""
                }
                else -> """{"js":{}}"""
            }
        }
        try {
            val vod1 = VodCatalog(session, categoryStore = store, portalFp = fpA, nowMillis = { 10_000L })
            val live1 = LiveCatalog(session, categoryStore = store, portalFp = fpA, nowMillis = { 10_000L })
            assertEquals(2, (vod1.allCategories() as CatalogResult.Ok).value.size)
            assertEquals(2, (live1.genres() as CatalogResult.Ok).value.size) // includes All channels (*)
            assertEquals(1, vodCalls)
            assertEquals(1, liveCalls)

            // Cold instances hit disk cache with zero network requests.
            val vod2 = VodCatalog(session, categoryStore = store, portalFp = fpA, nowMillis = { 20_000L })
            val live2 = LiveCatalog(session, categoryStore = store, portalFp = fpA, nowMillis = { 20_000L })
            assertEquals(1, (vod2.categories(VodKind.MOVIES) as CatalogResult.Ok).value.size)
            assertEquals(2, (live2.genres() as CatalogResult.Ok).value.size)
            assertEquals(1, vodCalls)
            assertEquals(1, liveCalls)

            assertNull(store.loadVodCategories(fpB, nowMs = 20_000L))
            assertNull(store.loadLiveGenres(fpA, nowMs = 80_000L))
            assertNotNull(store.loadVodCategories(fpA, nowMs = 69_999L))
        } finally {
            file.delete()
            session.shutdown()
        }
    }

    @Test
    fun vodTitlesWriteThroughFiresOnlyWhenEnabled() {
        val seen = mutableListOf<String>()
        val session = createSession {
            """{"js":{"total_items":"1","max_page_items":"14","data":[{"id":"77","name":"Browsed Film","cmd":"/m/77"}]}}"""
        }
        try {
            val catalog = VodCatalog(
                session = session,
                onTitlesFetched = { _, _, _, items -> items.forEach { seen += it.id } },
            )
            catalog.titles("10", 1, writeThrough = false)
            assertTrue(seen.isEmpty())
            catalog.titles("10", 1, writeThrough = true)
            assertEquals(listOf("77"), seen)
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun portalSessionPriorityLaneRunsInteractiveBeforeQueuedBackground() {
        val session = createSession { """{"js":{}}""" }
        val order = Collections.synchronizedList(mutableListOf<String>())
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val allDone = CountDownLatch(3)
        try {
            val tBlocker = Thread {
                session.withSession(PortalPriority.BACKGROUND) {
                    blockerStarted.countDown()
                    releaseBlocker.await(3, TimeUnit.SECONDS)
                    order += "blocker"
                    "ok"
                }
                allDone.countDown()
            }.apply { start() }

            assertTrue(blockerStarted.await(3, TimeUnit.SECONDS))

            val tBg = Thread {
                session.withSession(PortalPriority.BACKGROUND) {
                    order += "bg"
                    "ok"
                }
                allDone.countDown()
            }.apply { start() }
            Thread.sleep(30) // ensure bg is queued first

            val tInt = Thread {
                session.withSession(PortalPriority.INTERACTIVE) {
                    order += "interactive"
                    "ok"
                }
                allDone.countDown()
            }.apply { start() }
            Thread.sleep(30)

            releaseBlocker.countDown()
            assertTrue(allDone.await(5, TimeUnit.SECONDS))
            tBlocker.join(1000)
            tBg.join(1000)
            tInt.join(1000)
            assertEquals(listOf("blocker", "interactive", "bg"), order)
        } finally {
            releaseBlocker.countDown()
            session.shutdown()
        }
    }

    @Test
    fun guideCacheStorePersistsLiveProgrammesAndDropsEndedOnes() {
        val file = File(context.cacheDir, "test-guide-cache.sealed").apply { delete() }
        val store = GuideCacheStore(file, testBox(), maxChannels = 10, ttlMs = 3_600_000L)
        val fp = TitleIndexer.portalFingerprint(portalA)
        val ch = LiveChannel(id = "ch1", number = "1", name = "News", cmd = "ffrt http://localhost/ch/1_")
        val nowSec = 10_000L
        val ended = EpgProgramme(id = "p1", name = "Old Show", startSec = nowSec - 3600, stopSec = nowSec - 60, description = null, category = null)
        val current = EpgProgramme(id = "p2", name = "Live News", startSec = nowSec - 600, stopSec = nowSec + 1800, description = null, category = null)

        store.save(fp, listOf(ch to listOf(ended, current)), nowMs = nowSec * 1000L)
        val session = createSession { """{"js":[]}""" }
        try {
            val loader = GuideLoader(session, nowMillis = { nowSec * 1000L }, guideStore = store, portalFp = fp)
            loader.warmFromDisk()
            val cached = loader.peek("ch1")
            assertNotNull(cached)
            assertEquals(listOf("Live News"), cached!!.map { it.name })
        } finally {
            file.delete()
            session.shutdown()
        }
    }

    @Test
    fun optimizeFtsRunsCleanlyAndBackoffScales() = runBlocking {
        db.catalogIndex().optimizeFts()
        assertEquals(60_000L, TitleIndexer.backoffDelayMillis(1))
        assertEquals(300_000L, TitleIndexer.backoffDelayMillis(2))
        assertEquals(900_000L, TitleIndexer.backoffDelayMillis(3))
        assertEquals(900_000L, TitleIndexer.backoffDelayMillis(9))
    }
}
