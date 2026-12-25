package io.github.ravindren_sm.openstream.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.openstream.profiles.db.OpenStreamDb
import io.github.ravindren_sm.openstream.provider.HttpProbe
import io.github.ravindren_sm.openstream.provider.PortalSettings
import io.github.ravindren_sm.openstream.provider.RequestGate
import io.github.ravindren_sm.openstream.provider.SessionManager
import io.github.ravindren_sm.openstream.provider.StalkerClient
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class TitleIndexerRefreshTest {

    private lateinit var context: Context
    private lateinit var db: OpenStreamDb
    private val jsonType = "application/json".toMediaType()
    private val portalUrl = "http://portal.example.test/stalker_portal/c/"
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
        val settings = (PortalSettings.validate(portalUrl, mac) as PortalSettings.Result.Valid).settings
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
    fun incrementalRefreshAddsNewTitlesAndStopsEarly() = runBlocking {
        val prefs = context.getSharedPreferences("idx_inc_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val dao = db.catalogIndex()
        dao.putTitles(
            listOf(
                TitleIndexer.entityOf(
                    io.github.ravindren_sm.openstream.provider.VodItem(
                        id = "1", name = "Old Movie", isSeries = false, isSeason = false, isEpisode = false,
                        cmd = "/m/1", episodeNumbers = emptyList(),
                    ),
                    categoryId = "10",
                ),
            ),
        )
        val requestedPages = mutableListOf<String>()
        val session = createSession { u ->
            when {
                "type=vod" in u && "action=get_categories" in u -> """{"js":[{"id":"10","title":"Movies"}]}"""
                "category=10" in u && "p=1" in u -> {
                    requestedPages += "p=1"
                    """{"js":{"total_items":"4","max_page_items":"2","data":[{"id":"2","name":"New Movie","cmd":"/m/2"},{"id":"1","name":"Old Movie","cmd":"/m/1"}]}}"""
                }
                "category=10" in u && "p=2" in u -> {
                    requestedPages += "p=2"
                    """{"js":{"total_items":"4","max_page_items":"2","data":[{"id":"1","name":"Old Movie","cmd":"/m/1"}]}}"""
                }
                else -> """{"js":{"total_items":"0","max_page_items":"2","data":[]}}"""
            }
        }
        try {
            var newCallbackCount = 0
            val indexer = TitleIndexer(
                VodCatalog(session), dao, prefs,
                nowMillis = { 5_000L },
                pauseBetweenMillis = 0L,
                onNewTitles = { newCallbackCount += it },
            )
            indexer.enable()
            val added = indexer.runIncrementalRefresh(canWork = { true }, categories = listOf(VodCategory("10", "Movies")))
            assertEquals(1, added)
            assertEquals(1, newCallbackCount)
            assertEquals(5_000L, prefs.getLong(TitleIndexer.KEY_INCREMENTAL_AT, 0L))
            assertEquals(setOf("1", "2"), dao.idsInCategory("10").toSet())
            assertEquals(listOf("p=1", "p=2"), requestedPages)
        } finally {
            session.shutdown()
        }
    }

    @Test
    fun fullRefreshPrunesRemovedIdsAndRemovedCategories() = runBlocking {
        val prefs = context.getSharedPreferences("idx_prune_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val dao = db.catalogIndex()
        dao.putTitles(
            listOf(
                TitleIndexer.entityOf(
                    io.github.ravindren_sm.openstream.provider.VodItem(
                        id = "stale-id", name = "Removed Title", isSeries = false, isSeason = false, isEpisode = false,
                        cmd = "/m/stale", episodeNumbers = emptyList(),
                    ),
                    categoryId = "10",
                ),
                TitleIndexer.entityOf(
                    io.github.ravindren_sm.openstream.provider.VodItem(
                        id = "gone-cat-item", name = "Old Cat Movie", isSeries = false, isSeason = false, isEpisode = false,
                        cmd = "/m/oldcat", episodeNumbers = emptyList(),
                    ),
                    categoryId = "99",
                ),
            ),
        )
        val session = createSession { u ->
            when {
                "type=vod" in u && "action=get_categories" in u -> """{"js":[{"id":"10","title":"Movies"}]}"""
                "type=series" in u && "action=get_categories" in u -> """{"js":[]}"""
                "category=10" in u && "p=1" in u ->
                    """{"js":{"total_items":"1","max_page_items":"14","data":[{"id":"fresh-id","name":"Fresh Title","cmd":"/m/fresh"}]}}"""
                else -> """{"js":{"total_items":"0","max_page_items":"14","data":[]}}"""
            }
        }
        try {
            val now = 100_000_000L
            prefs.edit().putInt(TitleIndexer.KEY_VERSION, TitleIndexer.INDEX_VERSION).apply()
            var notified = false
            val indexer = TitleIndexer(
                VodCatalog(session), dao, prefs,
                nowMillis = { now },
                pauseBetweenMillis = 0L,
                onNewTitles = { notified = true },
            )
            indexer.enable()
            withTimeout(10_000L) {
                val job = launch { indexer.run(canWork = { true }) }
                while (prefs.getLong(TitleIndexer.KEY_COMPLETED_AT, 0L) == 0L) kotlinx.coroutines.delay(25)
                indexer.pause()
                job.cancel()
            }
            assertEquals(listOf("fresh-id"), dao.idsInCategory("10"))
            assertEquals(listOf("10"), dao.indexedCategoryIds())
            assertTrue(notified)
            assertEquals(now, prefs.getLong(TitleIndexer.KEY_COMPLETED_AT, 0L))
            assertEquals(now, prefs.getLong(TitleIndexer.KEY_INCREMENTAL_AT, 0L))
        } finally {
            session.shutdown()
        }
    }
}
