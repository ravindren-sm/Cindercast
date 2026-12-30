package io.github.ravindren_sm.cindercast.data

import android.content.Context
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.cindercast.data.tmdb.TaggerCounts
import io.github.ravindren_sm.cindercast.data.tmdb.TaggerStatus
import io.github.ravindren_sm.cindercast.profiles.db.CatalogTitleEntity
import io.github.ravindren_sm.cindercast.profiles.db.CindercastDb
import io.github.ravindren_sm.cindercast.profiles.db.IndexProgressEntity
import io.github.ravindren_sm.cindercast.profiles.db.TitleTagEntity
import io.github.ravindren_sm.cindercast.provider.AesGcmBox
import io.github.ravindren_sm.cindercast.provider.EpgProgramme
import io.github.ravindren_sm.cindercast.provider.LiveChannel
import io.github.ravindren_sm.cindercast.provider.LiveGenre
import io.github.ravindren_sm.cindercast.provider.StalkerIdentity
import io.github.ravindren_sm.cindercast.ui.components.CatalogTransferDialog
import io.github.ravindren_sm.cindercast.ui.components.CatalogTransferMode
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.screens.SettingsModel
import io.github.ravindren_sm.cindercast.ui.screens.SettingsScreen
import io.github.ravindren_sm.cindercast.ui.theme.CindercastTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.GZIPOutputStream
import javax.crypto.KeyGenerator

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w1920dp-h1080dp-land-mdpi")
class CatalogSnapshotAndXmltvTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val rule = createComposeRule()

    private fun testBox(): AesGcmBox {
        val kg = KeyGenerator.getInstance("AES").apply { init(256) }
        return AesGcmBox(kg.generateKey())
    }

    @Test
    fun `CatalogSnapshotCodec round-trips titles, FTS4, tags, progress, categories, channels, and guides`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val srcDb = CindercastDb.inMemory(ctx)
        val dstDb = CindercastDb.inMemory(ctx)
        val nowMs = 1_800_000_000_000L
        val nowSec = nowMs / 1000L

        val vodCats = listOf(VodCategory("10", "ENGLISH MOVIES"), VodCategory("20", "ENGLISH SERIES"))
        val liveGenres = listOf(LiveGenre("*", "All channels"), LiveGenre("5", "SPORTS"))
        val channels = listOf(
            LiveChannel("ch1", "101", "ESPN HD", cmd = "ffmpeg http://example.test/1", logo = "espn.png", tvArchive = true, tvArchiveDurationHours = 48),
            LiveChannel("ch2", "102", "CNN HD", cmd = "ffmpeg http://example.test/2"),
        )
        val guides = listOf(
            GuideLoader.CachedGuide(
                channels[0],
                listOf(EpgProgramme("SportsCenter", "Daily highlights", "Sports", nowSec - 600, nowSec + 3000, id = "ep1", markArchive = true)),
            ),
        )

        srcDb.catalogIndex().putTitles(
            listOf(
                CatalogTitleEntity("MOVIE", "m1", "The Lord of the Rings: The Return of the King", "the lord of the rings: the return of the king", "2003", "p1.jpg", "c1", "PG-13", "10", 9.0, 8.6, "Fantasy", 0),
                CatalogTitleEntity("SHOW", "s1", "Planet Earth", "planet earth", "2006", "p2.jpg", "c2", "TV-G", "20", 9.4, null, "Documentary", 1),
            ),
        )
        srcDb.catalogIndex().putProgressAll(
            listOf(
                IndexProgressEntity("10", 5, 60, true),
                IndexProgressEntity("20", 2, 14, true),
            ),
        )
        srcDb.titleTags().putAll(
            listOf(
                TitleTagEntity("MOVIE", "m1", 122L, "PG-13", 13, "Fantasy", "en", 8.5, "epic", false, nowMs, "tt0167260", 9.0, 2_000_000),
            ),
        )

        val snapshotFile = File(tmp.root, "export.cindercast-catalog.gz")
        val exported = CatalogSnapshotCodec.exportToFile(
            targetFile = snapshotFile,
            catalogDao = srcDb.catalogIndex(),
            tagDao = srcDb.titleTags(),
            vodCategories = vodCats,
            liveGenres = liveGenres,
            channels = channels,
            guides = guides,
            portalFp = "fp-portal-a",
            complete = true,
            nowMs = nowMs,
        )
        assertEquals(2, exported.titles)
        assertEquals(1, exported.tags)
        assertEquals(2, exported.channels)
        assertEquals(1, exported.guideProgrammes)
        assertTrue(snapshotFile.length() > 0L)

        var importedVodCats = emptyList<VodCategory>()
        var importedLiveGenres = emptyList<LiveGenre>()
        var importedChannels = emptyList<LiveChannel>()
        var importedGuides = emptyList<Pair<LiveChannel, List<EpgProgramme>>>()

        var txWrapped = false
        val result = CatalogSnapshotCodec.importFromFile(
            sourceFile = snapshotFile,
            catalogDao = dstDb.catalogIndex(),
            tagDao = dstDb.titleTags(),
            mode = CatalogImportMode.REPLACE,
            expectedPortalFp = "fp-portal-a",
            nowSec = nowSec,
            runInTransaction = { block -> txWrapped = true; block() },
            onVodCategories = { importedVodCats = it },
            onLiveGenres = { importedLiveGenres = it },
            onChannels = { importedChannels = it },
            onGuides = { entries ->
                importedGuides = entries
                entries.size to entries.sumOf { it.second.size }
            },
        )
        assertTrue(result.isSuccess)
        assertTrue(txWrapped)
        val summary = result.getOrThrow()
        assertEquals(2, summary.titles)
        assertEquals(1, summary.tags)
        assertEquals(2, summary.vodCategories)
        assertEquals(2, summary.liveGenres)
        assertEquals(2, summary.channels)
        assertEquals(1, summary.guideChannels)
        assertEquals(1, summary.guideProgrammes)
        assertTrue(summary.complete)
        assertFalse(summary.portalFpMismatch)

        // FTS4 index is populated immediately after import.
        val hits = dstDb.catalogIndex().matchFts("return* king*", 10)
        assertEquals(1, hits.size)
        assertEquals("m1", hits.first().id)

        assertEquals(vodCats, importedVodCats)
        assertEquals(liveGenres, importedLiveGenres)
        assertEquals(2, importedChannels.size)
        assertEquals("SportsCenter", importedGuides.single().second.single().name)
        assertEquals("tt0167260", dstDb.titleTags().byIds(listOf("m1")).single().imdbId)

        srcDb.close()
        dstDb.close()
    }

    @Test
    fun `CatalogSnapshotCodec REPLACE preserves existing tags when snapshot has none, MERGE keeps existing titles`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = CindercastDb.inMemory(ctx)
        db.catalogIndex().putTitles(
            listOf(CatalogTitleEntity("MOVIE", "old1", "Old Movie", "old movie", "1999", null, null, null, "1", null, null, null, 0)),
        )
        db.titleTags().put(TitleTagEntity("MOVIE", "old1", 55L, "PG", 10, "Drama", "en", 7.0, null, false, 100L))

        val snap = File(tmp.root, "tagless.cindercast-catalog.gz")
        GZIPOutputStream(snap.outputStream()).bufferedWriter(Charsets.UTF_8).use { out ->
            out.write("""{"t":"meta","v":1,"complete":true}""" + "\n")
            out.write("""{"t":"title","k":"MOVIE","id":"new1","n":"New Movie","y":"2024","cat":"2"}""" + "\n")
        }

        // MERGE keeps old1 and adds new1.
        val mergeRes = CatalogSnapshotCodec.importFromFile(snap, db.catalogIndex(), db.titleTags(), mode = CatalogImportMode.MERGE).getOrThrow()
        assertEquals(1, mergeRes.titles)
        assertEquals(2, db.catalogIndex().titleCount())

        // REPLACE removes old1, inserts new1, synthesizes progress for cat "2", and keeps existing tag rows.
        val replaceRes = CatalogSnapshotCodec.importFromFile(snap, db.catalogIndex(), db.titleTags(), mode = CatalogImportMode.REPLACE).getOrThrow()
        assertEquals(1, replaceRes.titles)
        assertEquals(1, db.catalogIndex().titleCount())
        assertEquals(1, db.titleTags().checked())
        assertTrue(db.catalogIndex().progress().any { it.categoryId == "2" && it.done })

        db.close()
    }

    @Test
    fun `CatalogSnapshotCodec rejects missing meta, unsupported version, and decompressed bomb without clearing DB`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = CindercastDb.inMemory(ctx)
        db.catalogIndex().putTitles(
            listOf(CatalogTitleEntity("MOVIE", "keep1", "Keep Me", "keep me", "2020", null, null, null, "1", null, null, null, 0)),
        )

        val noMeta = File(tmp.root, "no-meta.ndjson").apply {
            writeText("""{"t":"title","k":"MOVIE","id":"x","n":"X","cat":"1"}""" + "\n")
        }
        assertTrue(CatalogSnapshotCodec.importFromFile(noMeta, db.catalogIndex(), db.titleTags()).isFailure)
        assertEquals(1, db.catalogIndex().titleCount())

        val badVersion = File(tmp.root, "bad-v.ndjson").apply {
            writeText("""{"t":"meta","v":99}""" + "\n")
        }
        assertTrue(CatalogSnapshotCodec.importFromFile(badVersion, db.catalogIndex(), db.titleTags()).isFailure)
        assertEquals(1, db.catalogIndex().titleCount())

        val huge = File(tmp.root, "huge.ndjson").apply {
            writeText("""{"t":"meta","v":1}""" + "\n" + " ".repeat(2048))
        }
        assertTrue(
            CatalogSnapshotCodec.importFromFile(
                sourceFile = huge,
                catalogDao = db.catalogIndex(),
                tagDao = db.titleTags(),
                maxDecompressedBytes = 256L,
            ).isFailure,
        )
        assertEquals(1, db.catalogIndex().titleCount())
        db.close()
    }

    @Test
    fun `TitleIndexer markImported marks complete and sets readyCategories`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = CindercastDb.inMemory(ctx)
        val prefs = ctx.getSharedPreferences("idx_import_${System.nanoTime()}", Context.MODE_PRIVATE)
        val session = PortalSession(newManager = { error("unused") })
        val vodCatalog = VodCatalog(session)
        val indexer = TitleIndexer(vodCatalog, db.catalogIndex(), prefs)

        db.catalogIndex().putTitles(
            listOf(CatalogTitleEntity("MOVIE", "m1", "Heat", "heat", "1995", null, null, null, "catA", 8.3, null, "Crime", 0)),
        )
        db.catalogIndex().putProgress(IndexProgressEntity("catA", 3, 25, true))

        indexer.markImported(completed = true, portalUrl = "http://portal.example.test/c/")
        assertTrue(indexer.state is IndexerState.Complete)
        assertTrue("catA" in indexer.readyCategories)
        assertEquals(1, indexer.status.titles)
        assertTrue(indexer.status.complete)
        db.close()
    }

    @Test
    fun `XmltvCodec parses timezones, ignores DOCTYPE, matches by id and folded name, and round-trips`() {
        assertEquals(1700000000L, XmltvCodec.parseXmltvTime("20231114221320 +0000"))
        assertEquals(1700000000L, XmltvCodec.parseXmltvTime("20231114221320 Z"))
        assertEquals(1700000000L, XmltvCodec.parseXmltvTime("20231114171320 -0500"))
        assertEquals(1700000000L, XmltvCodec.parseXmltvTime("20231115034320 +0530"))
        assertEquals(1699999980L, XmltvCodec.parseXmltvTime("202311142213"))

        val nowSec = 1_700_000_000L
        val channels = listOf(
            LiveChannel("101", "10", "ESPN HD", null),
            LiveChannel("202", "20", "BBC World News", null),
        )
        val xmlFile = File(tmp.root, "guide.xml").apply {
            writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE tv [<!ENTITY boom "evil">]>
                <tv>
                  <channel id="bbc.uk"><display-name>BBC World News</display-name></channel>
                  <channel id="unknown.ch"><display-name>Mystery Channel</display-name></channel>
                  <programme start="20231114220000 +0000" stop="20231114230000 +0000" channel="101">
                    <title>Monday Night Football</title>
                    <desc>Live coverage</desc>
                    <category>Sports</category>
                  </programme>
                  <programme start="20231114223000 +0000" stop="20231114233000 +0000" channel="bbc.uk">
                    <title>World Report</title>
                  </programme>
                  <programme start="20231114220000 +0000" stop="20231114230000 +0000" channel="unknown.ch">
                    <title>Ignored Show</title>
                  </programme>
                </tv>
                """.trimIndent(),
            )
        }
        assertTrue(XmltvCodec.looksLikeXml(xmlFile))
        val (entries, summary) = XmltvCodec.importFromFile(xmlFile, channels, nowSec = nowSec).getOrThrow()
        assertEquals(2, summary.matchedChannels)
        assertEquals(1, summary.unmatchedChannels)
        assertEquals(2, summary.programmes)
        assertEquals("Monday Night Football", entries.first { it.first.id == "101" }.second.single().name)
        assertEquals("World Report", entries.first { it.first.id == "202" }.second.single().name)

        // Export gzipped XMLTV and re-import.
        val gzOut = File(tmp.root, "out.xml.gz")
        val written = XmltvCodec.exportToFile(gzOut, entries.map { GuideLoader.CachedGuide(it.first, it.second) }, gzip = true)
        assertEquals(2, written)
        assertTrue(XmltvCodec.looksLikeXml(gzOut))
        val (_, reSummary) = XmltvCodec.importFromFile(gzOut, channels, nowSec = nowSec).getOrThrow()
        assertEquals(2, reSummary.matchedChannels)
        assertEquals(2, reSummary.programmes)
    }

    @Test
    fun `GuideLoader importGuides persists across warmFromDisk with extended TTL`() {
        var nowMs = 1_800_000_000_000L
        val nowSec = nowMs / 1000L
        val file = File(tmp.root, "guide.sealed")
        val store = GuideCacheStore(file, testBox(), maxChannels = 20, ttlMs = 60_000L)
        val ch = LiveChannel("espn", "1", "ESPN", null)
        val progs = listOf(EpgProgramme("Game Time", null, "Sports", nowSec, nowSec + 7200))

        val loader1 = GuideLoader(PortalSession(newManager = { error("unused") }), ttlMillis = 10 * 60_000L, nowMillis = { nowMs }, guideStore = store, portalFp = "fp1")
        val (chImported, progImported) = loader1.importGuides(listOf(ch to progs), ttlMs = 12 * 3600_000L)
        assertEquals(1, chImported)
        assertEquals(1, progImported)

        // Advance past default 10-minute short-EPG TTL; imported guide must remain fresh.
        nowMs += 30 * 60_000L
        assertNotNull(loader1.peek("espn"))

        val loader2 = GuideLoader(PortalSession(newManager = { error("unused") }), ttlMillis = 10 * 60_000L, nowMillis = { nowMs }, guideStore = store, portalFp = "fp1")
        loader2.warmFromDisk()
        assertEquals("Game Time", loader2.peek("espn")?.single()?.name)
    }

    @Test
    fun `CatalogTransferDialog shows pairing info, toggles mode, and stops CompanionServer on close`() {
        val memory = FocusMemory()
        var closed = false
        var activeServer: CompanionServer? = null
        val openState = androidx.compose.runtime.mutableStateOf(true)
        rule.setContent {
            CindercastTheme {
                if (openState.value) {
                    CatalogTransferDialog(
                        mode = CatalogTransferMode.IMPORT,
                        memory = memory,
                        cacheDir = tmp.root,
                        summaryLine = "On device: 0 titles cached.",
                        onImportFile = { _, _, _, _ -> Result.success("ok") },
                        onExportFile = { Result.failure(IllegalStateException("none")) },
                        onClose = { closed = true; openState.value = false },
                        companionPort = 0,
                        onCompanionServerChange = { if (it != null) activeServer = it },
                    )
                }
            }
        }
        rule.waitForIdle()
        assertNotNull(activeServer)
        val srv = activeServer!!
        val status = srv.status as CompanionStatus.Running
        rule.onNodeWithText("Code: ${status.pairingCode}").assertIsDisplayed()
        rule.onNodeWithText("Replace local index (recommended)").assertIsDisplayed()

        rule.onNodeWithTag("catalog-import-mode").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Merge into existing index").assertIsDisplayed()

        rule.onNodeWithTag("catalog-transfer-close").performClick()
        rule.waitForIdle()
        assertTrue(closed)
        assertEquals(CompanionStatus.Stopped, srv.status)
    }

    @Test
    fun `SettingsScreen Search and Index exposes Import and Export rows`() {
        val memory = FocusMemory()
        val model = SettingsModel(
            portalStatus = "Connected",
            index = IndexStatus.OFF,
            defaultFilters = null,
            autoPlayNext = true,
            posterCacheMb = 0,
            version = "0.3.8",
            onChangePortal = {},
            onBuildIndex = {},
            onPauseIndex = {},
            onClearIndex = {},
            onClearDefaultFilters = {},
            onClearRecentSearches = {},
            onClearHistory = {},
            onClearFavorites = {},
            onToggleAutoPlay = {},
            onClearPosterCache = {},
            contentPolicy = ContentPolicy(),
            onSetMinRating = {},
            onToggleHideUnrated = {},
            orderByStats = true,
            statsSummary = "Nothing yet",
            onToggleOrderByStats = {},
            onResetStats = {},
            applyDefaultsEverywhere = false,
            defaultsSummary = "None",
            onToggleApplyDefaults = {},
            profileSummary = "Family (Adult)",
            onSwitchProfile = {},
            onManageProfiles = {},
            tagStatus = TaggerStatus(false, false, TaggerCounts(0, 0, 0), null),
            onSetTagKey = {},
            onToggleTagging = {},
            onClearTags = {},
            imdbWithId = 0,
            imdbScored = 0,
            imdbBusy = false,
            imdbMessage = null,
            onDownloadImdb = {},
            onClearImdb = {},
        )
        rule.setContent { CindercastTheme { SettingsScreen(model, memory) } }
        rule.onNodeWithTag("setting-rail-4").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Import catalog or TV guide").assertIsDisplayed()
        rule.onNodeWithText("Export catalog or TV guide").assertIsDisplayed()
        rule.onNodeWithTag("setting-rail-7").assertIsDisplayed()
        rule.onNodeWithTag("setting-rail-9").assertIsDisplayed()
    }
}
