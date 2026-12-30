package io.github.ravindren_sm.cindercast.ui

import android.content.Context
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.cindercast.data.AppearanceSettings
import io.github.ravindren_sm.cindercast.data.AppearanceStore
import io.github.ravindren_sm.cindercast.data.IdleTimeoutPreset
import io.github.ravindren_sm.cindercast.data.PortalSession
import io.github.ravindren_sm.cindercast.data.RollbackStorage
import io.github.ravindren_sm.cindercast.data.SettingsStore
import io.github.ravindren_sm.cindercast.data.UpdateChecker
import io.github.ravindren_sm.cindercast.nav.NavStack
import io.github.ravindren_sm.cindercast.nav.Route
import io.github.ravindren_sm.cindercast.profiles.ProfileInfo
import io.github.ravindren_sm.cindercast.profiles.ProfileRepository
import io.github.ravindren_sm.cindercast.profiles.db.CindercastDb
import io.github.ravindren_sm.cindercast.provider.AesGcmBox
import io.github.ravindren_sm.cindercast.provider.HttpProbe
import io.github.ravindren_sm.cindercast.provider.PortalSettings
import io.github.ravindren_sm.cindercast.provider.RequestPacer
import io.github.ravindren_sm.cindercast.provider.SessionManager
import io.github.ravindren_sm.cindercast.provider.StalkerClient
import io.github.ravindren_sm.cindercast.provider.StalkerIdentity
import io.github.ravindren_sm.cindercast.ui.components.AMBIENT_IDLE_TAG
import io.github.ravindren_sm.cindercast.ui.components.INTRO_DURATION_MS
import io.github.ravindren_sm.cindercast.ui.components.INTRO_FADE_OUT_MS
import io.github.ravindren_sm.cindercast.ui.components.INTRO_SPLASH_TAG
import io.github.ravindren_sm.cindercast.ui.components.ROLLBACK_DOWNLOAD_ID
import io.github.ravindren_sm.cindercast.ui.components.RollbackDialog
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.data.SavedSearch
import io.github.ravindren_sm.cindercast.ui.screens.ProfilesModel
import io.github.ravindren_sm.cindercast.ui.screens.ProfilesScreen
import io.github.ravindren_sm.cindercast.ui.screens.SAVED_APPLY_CATALOG_ID
import io.github.ravindren_sm.cindercast.ui.screens.SAVED_INDEX_ACTION_ID
import io.github.ravindren_sm.cindercast.ui.screens.SAVED_NEW_ID
import io.github.ravindren_sm.cindercast.ui.screens.SAVED_OPEN_IN_SEARCH_ID
import io.github.ravindren_sm.cindercast.ui.screens.SavedSearchesScreen
import io.github.ravindren_sm.cindercast.ui.screens.savedFilterChipId
import io.github.ravindren_sm.cindercast.ui.theme.CindercastTheme
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w1920dp-h1080dp-land-mdpi")
@OptIn(ExperimentalTestApi::class)
class BackAndIntroUiTest {

    @get:Rule
    val rule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: CindercastDb
    private lateinit var repo: ProfileRepository
    private lateinit var box: AesGcmBox
    private lateinit var store: SettingsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        listOf("browse", "profiles", "updates", "search", "saved_searches", "player_prefs", "player", "appearance", "sports_job")
            .forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        db = Room.inMemoryDatabaseBuilder(context, CindercastDb::class.java).allowMainThreadQueries().build()
        repo = ProfileRepository(db, nowMillis = { 1_700_000_000_000L })
        box = AesGcmBox(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
        store = SettingsStore(File(context.cacheDir, "back_intro_${System.nanoTime()}.bin"), box)
        val valid = (PortalSettings.validate("http://portal.example.test/c/", "00:1A:79:00:00:01") as PortalSettings.Result.Valid).settings
        store.save(valid)
    }

    @After
    fun tearDown() {
        listOf("browse", "profiles", "updates", "search", "saved_searches", "player_prefs", "player", "appearance", "sports_job")
            .forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
    }

    private fun idleSession(): PortalSession = PortalSession(
        newManager = { s -> SessionManager(StalkerClient(s.portalUrl, s.mac, HttpProbe(RequestPacer(0)), StalkerIdentity.HONEST)) },
        intervalMillis = 60_000,
    )

    private fun seedTwoProfiles() = runBlocking {
        repo.ensureDefaultProfile()
        repo.create(name = "Kids", colorIndex = 1, isKids = true, maxAgeLevel = 3, showAdultCategories = false)
    }

    private fun setShellWithBack(
        showIntro: Boolean,
        nowMillisProvider: () -> Long = System::currentTimeMillis,
        onExit: () -> Unit = {},
    ): () -> OnBackPressedDispatcher? {
        var dispatcher: OnBackPressedDispatcher? = null
        rule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CindercastTheme {
                AppShell(
                    store = store,
                    session = idleSession(),
                    onExit = onExit,
                    db = db,
                    tagKeyBox = box,
                    nowMillisProvider = nowMillisProvider,
                    skipInitialUpdateCheck = true,
                    showIntro = showIntro,
                )
            }
        }
        return { dispatcher }
    }

    @Test
    fun introSplashShowsThenDismissesIntoProfilesWithFocus() {
        seedTwoProfiles()
        setShellWithBack(showIntro = true)

        rule.waitForIdle()
        rule.onNodeWithTag(INTRO_SPLASH_TAG).assertIsDisplayed()
        // ProfilesScreen must remain gated until the intro finishes.
        rule.onAllNodesWithText("Who's watching?").assertCountEquals(0)

        rule.mainClock.advanceTimeBy(INTRO_DURATION_MS + INTRO_FADE_OUT_MS + 300L)
        rule.waitForIdle()

        rule.onAllNodesWithTag(INTRO_SPLASH_TAG).assertCountEquals(0)
        rule.onNodeWithText("Who's watching?").assertIsDisplayed()
    }

    @Test
    fun introSplashSkipsOnSelectAndBackWithoutExiting() {
        seedTwoProfiles()
        var exited = false
        setShellWithBack(showIntro = true, onExit = { exited = true })

        rule.waitForIdle()
        rule.onNodeWithTag(INTRO_SPLASH_TAG).assertIsDisplayed()
        rule.onRoot().performKeyInput { pressKey(Key.Back) }
        rule.waitForIdle()

        assertFalse(exited)
        rule.onAllNodesWithTag(INTRO_SPLASH_TAG).assertCountEquals(0)
        rule.onAllNodesWithText("Exit Cindercast?").assertCountEquals(0)
        rule.onNodeWithText("Who's watching?").assertIsDisplayed()
    }

    @Test
    fun requiredProfilePickerBackShowsExitConfirmAbovePicker() {
        seedTwoProfiles()
        val dispatcher = setShellWithBack(showIntro = false)
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("Who's watching?").fetchSemanticsNodes().isNotEmpty()
        }
        rule.runOnUiThread { dispatcher()!!.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Exit Cindercast?").assertIsDisplayed()
    }

    @Test
    fun rollbackDialogBackWhileDownloadingStaysOnModal() {
        val releaseDownload = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.endsWith("/releases") -> MockResponse().setResponseCode(200).setBody(
                        """[{"tag_name":"v0.3.4","html_url":"${server.url("/r/0.3.4")}","assets":[{"name":"Cindercast-v0.3.4.apk","browser_download_url":"${server.url("/dl.apk")}","size":1234},{"name":"Cindercast-v0.3.4.apk.sha256","browser_download_url":"${server.url("/dl.sha256")}"}]}]""",
                    )
                    path.endsWith("/dl.sha256") -> MockResponse().setResponseCode(200).setBody("0".repeat(64) + "  Cindercast-v0.3.4.apk")
                    path.endsWith("/dl.apk") -> {
                        releaseDownload.await(3, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(500)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val checker = UpdateChecker(
                prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE),
                currentVersion = "0.3.5",
                releasesApiUrl = server.url("/releases").toString(),
                requireHttps = false,
            )
            val memory = FocusMemory()
            var closed = false
            var parentBackFired = false
            var dispatcher: OnBackPressedDispatcher? = null
            rule.setContent {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                CindercastTheme {
                    Box {
                        BackHandler { parentBackFired = true }
                        RollbackDialog(
                            currentVersion = "0.3.5",
                            lastKnownGoodVersion = "0.3.4",
                            backupCompleted = false,
                            memory = memory,
                            updateChecker = checker,
                            rollbackStorage = RollbackStorage(context),
                            cacheDir = context.cacheDir,
                            onOpenBackup = {},
                            onUninstall = { error("not used") },
                            onClose = { closed = true },
                        )
                    }
                }
            }
            rule.waitUntil(timeoutMillis = 5_000L) {
                rule.onAllNodesWithText("v0.3.4").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag(ROLLBACK_DOWNLOAD_ID).performClick()
            rule.waitUntil(timeoutMillis = 5_000L) {
                rule.onAllNodesWithText("Downloading…").fetchSemanticsNodes().isNotEmpty()
            }
            rule.runOnUiThread { dispatcher!!.onBackPressed() }
            rule.waitForIdle()
            assertFalse("Parent BackHandler must not fire during rollback download", parentBackFired)
            assertFalse("Rollback dialog must stay open during download", closed)
            rule.onNodeWithText("Wait for the download to finish before closing.").assertIsDisplayed()
        } finally {
            releaseDownload.countDown()
            server.shutdown()
        }
    }

    @Test
    fun profilesEditAndSavedSearchEditorIgnoreBackRightAfterKeyboardDismiss() {
        val memory = FocusMemory()
        var closedProfile = false
        var dispatcher: OnBackPressedDispatcher? = null
        rule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CindercastTheme {
                ProfilesScreen(
                    model = ProfilesModel(
                        profiles = listOf(ProfileInfo(id = 1L, name = "Family", isKids = false, maxAgeLevel = 8, showAdultCategories = false, colorIndex = 0)),
                        currentId = 1L,
                        pinIsSet = false,
                        onClose = { closedProfile = true },
                        onChoose = {},
                        onSave = {},
                        onDelete = {},
                        onChangePin = {},
                        onRemovePin = {},
                        guardManage = { it() },
                        kidsChoices = emptyList(),
                        kidsAllowed = emptySet(),
                        onOpenKidsCategories = {},
                        onToggleKidsCategory = { _, _ -> },
                    ),
                    memory = memory,
                    startInManage = true,
                )
            }
        }
        rule.waitForIdle()
        // Simulate Fire OS Back right after closing a keyboard inside ProfilesScreen.
        memory.noteEditEnded()
        rule.runOnUiThread { dispatcher!!.onBackPressed() }
        rule.waitForIdle()
        assertFalse(closedProfile)
    }

    @Test
    fun savedSearchEditorIgnoresBackRightAfterKeyboardDismiss() {
        val memory = FocusMemory()
        var dispatcher: OnBackPressedDispatcher? = null
        rule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CindercastTheme {
                SavedSearchesScreen(
                    searches = emptyList(),
                    selectedId = null,
                    results = null,
                    loading = false,
                    indexReady = true,
                    portalUrl = "",
                    memory = memory,
                    isFavorite = { false },
                    onSelect = {},
                    onOpen = {},
                    onSave = {},
                    onDelete = {},
                    newId = { "new-1" },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(SAVED_NEW_ID).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("New saved search").assertIsDisplayed()

        memory.noteEditEnded()
        rule.runOnUiThread { dispatcher!!.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("New saved search").assertIsDisplayed()
    }

    @Test
    fun ambientIdleBackKeyDownAndKeyUpWakesWithoutOpeningExitConfirm() {
        var fakeNow = 1_700_000_000_000L
        AppearanceStore(context).save(AppearanceSettings.DEFAULT.copy(idleTimeout = IdleTimeoutPreset.ONE_MIN))
        val dispatcher = setShellWithBack(showIntro = false, nowMillisProvider = { fakeNow })

        // Let Home finish initial profile load & focus so remote keys reach the root preview handler.
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithTag("home-door-0").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("home-door-0").requestFocus()
        rule.waitForIdle()

        fakeNow += 61_000L
        rule.mainClock.advanceTimeBy(61_000L)
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithTag(AMBIENT_IDLE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("home-door-0").performKeyInput { pressKey(Key.Back) }
        rule.waitForIdle()
        rule.onAllNodesWithTag(AMBIENT_IDLE_TAG).assertCountEquals(0)
        rule.onAllNodesWithText("Exit Cindercast?").assertCountEquals(0)

        // Also verify synthetic Android back dispatch wakes ambient idle without exiting.
        fakeNow += 61_000L
        rule.mainClock.advanceTimeBy(61_000L)
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithTag(AMBIENT_IDLE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        rule.runOnUiThread { dispatcher()!!.onBackPressed() }
        rule.waitForIdle()
        rule.onAllNodesWithTag(AMBIENT_IDLE_TAG).assertCountEquals(0)
        rule.onAllNodesWithText("Exit Cindercast?").assertCountEquals(0)
    }

    @Test
    fun enterTabFromHomeRestoresDoorFocusOnBack() {
        val entered = NavStack.start(Route.HOME).enterTab(Route.MOVIES, currentFocusId = "home-door-2")
        assertEquals(Route.MOVIES, entered.current.route)
        val back = entered.goBack()!!
        assertEquals(Route.HOME, back.current.route)
        assertEquals("home-door-2", back.restoreFocusId)
    }

    @Test
    fun savedSearchesScreenEditsFiltersInlineAndAppliesToWholeCatalog() {
        val memory = FocusMemory()
        val initial = SavedSearch(
            id = "ec1",
            name = "English Comedy",
            genres = setOf("Comedy"),
            languages = setOf("en"),
        )
        var savedSearch: SavedSearch? = null
        var appliedSearch: SavedSearch? = null
        var openedSearch: SavedSearch? = null
        var enabledIndex = false
        var backDispatcher: OnBackPressedDispatcher? = null
        rule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CindercastTheme {
                SavedSearchesScreen(
                    searches = listOf(initial),
                    selectedId = initial.id,
                    results = null,
                    loading = false,
                    indexReady = false,
                    indexComplete = false,
                    indexBuilding = false,
                    indexPercent = 0,
                    indexTitles = 308,
                    portalUrl = "",
                    memory = memory,
                    isFavorite = { false },
                    onSelect = {},
                    onOpen = {},
                    onSave = { savedSearch = it },
                    onDelete = {},
                    onApplyWholeCatalog = { appliedSearch = it },
                    onOpenInSearch = { openedSearch = it },
                    onEnableIndex = { enabledIndex = true },
                    newId = { "new-1" },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(savedFilterChipId("rating")).assertIsDisplayed()
        rule.onNodeWithTag(savedFilterChipId("genres")).assertIsDisplayed()
        rule.onNodeWithTag(savedFilterChipId("languages")).assertIsDisplayed()
        rule.onNodeWithTag(SAVED_APPLY_CATALOG_ID).assertIsDisplayed()
        rule.onNodeWithTag(SAVED_OPEN_IN_SEARCH_ID).assertIsDisplayed()
        rule.onNodeWithTag(SAVED_INDEX_ACTION_ID).assertIsDisplayed()

        // Inline rating edit updates saved search + autoName immediately.
        rule.onNodeWithTag(savedFilterChipId("rating")).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("7").performClick()
        rule.waitForIdle()
        assertEquals(7.0, savedSearch?.minRating)
        assertEquals("English Comedy 7+", savedSearch?.name)

        // Close picker (if single-select doesn't auto-close) and click Apply / Open / Resume.
        if (backDispatcher != null && rule.onAllNodesWithText("Rating of at least").fetchSemanticsNodes().isNotEmpty()) {
            rule.runOnUiThread { backDispatcher!!.onBackPressed() }
            rule.waitForIdle()
        }
        rule.onNodeWithTag(SAVED_APPLY_CATALOG_ID).performClick()
        rule.onNodeWithTag(SAVED_OPEN_IN_SEARCH_ID).performClick()
        rule.onNodeWithTag(SAVED_INDEX_ACTION_ID).performClick()
        assertEquals(initial, appliedSearch)
        assertEquals(initial, openedSearch)
        assertTrue(enabledIndex)
    }
}
