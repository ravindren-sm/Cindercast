package io.github.ravindren_sm.cindercast.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.ravindren_sm.cindercast.profiles.ProfileSnapshot
import io.github.ravindren_sm.cindercast.ui.screens.BrowseViewStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Prevents silent backup/restore regressions: every `getSharedPreferences(...)` store in production source must be
 * explicitly classified as backed up or intentionally device-local.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class BackupPrefsInventoryTest {

    private val backedUpPrefs = setOf(
        "appearance",       // pref:appearance (AppearanceSettings.encode/decode)
        "browse",           // pref:live_group + bv:* (BrowseViewStore)
        "player",           // pref:fewer_stalls
        "player_prefs",     // tp:* (TrackPreferencesStore)
        "profiles",         // lastProfileId in BackupPayload
        "saved_searches",   // savedSearches in BackupPayload
        "search",           // contentPolicies, flags, pref:autoplay_next, pref:title_index_enabled, pref:default_filters, pref:tagging_*
        "sports_job",       // pref:background_sports_guide
    )

    private val deviceLocalPrefs = setOf(
        "resume",           // device-local mirror; Room HistoryEntity is the backed-up source of truth
        "updates",          // version check timestamps and last-known-good version for this install
        "weather_cache",    // ephemeral 30-minute Open-Meteo cache
    )

    @Test
    fun `every SharedPreferences store in app main sources is classified`() {
        val mainDir = sequenceOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/java from cwd=${File(".").absolutePath}")
        val literalPrefs = Regex("""getSharedPreferences\(\s*"([^"]+)"""")
        val constPrefs = Regex("""(?:PREFS_NAME|CACHE_PREFS)\s*=\s*"([^"]+)"""")
        val found = sortedSetOf<String>()
        mainDir.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val text = file.readText()
            literalPrefs.findAll(text).forEach { found += it.groupValues[1] }
            constPrefs.findAll(text).forEach { found += it.groupValues[1] }
        }
        assertTrue("Expected to discover SharedPreferences files", found.isNotEmpty())
        val classified = backedUpPrefs + deviceLocalPrefs
        val unclassified = found - classified
        assertTrue(
            "Unclassified SharedPreferences file(s) found: $unclassified. Classify them as backed up or device-local in BackupPrefsInventoryTest.",
            unclassified.isEmpty(),
        )
    }

    @Test
    fun `AppearanceSettings encode and decode round-trips all fields and tolerates unknown enums`() {
        val custom = AppearanceSettings(
            navLayout = NavLayout.LEFT_RAIL_MANTLE,
            homeLayout = HomeLayout.MANTLE_SPOTLIGHT,
            theme = ThemePreset.OLED_WARM,
            font = FontPreset.ATKINSON,
            textScale = TextScalePreset.LARGE,
            clockWeatherPlacement = ClockWeatherPlacement.RAIL_BOTTOM,
            idleTimeout = IdleTimeoutPreset.THREE_MIN,
            weatherLocation = "90210",
            weatherUnitFahrenheit = false,
            posterMoodWash = false,
        )
        assertEquals(custom, AppearanceSettings.decode(custom.encode()))

        val legacy = AppearanceSettings.decode("""{"nav_layout":"UNKNOWN_FUTURE_LAYOUT","weather_location":"Seattle","weather_fahrenheit":false}""")
        assertNotNull(legacy)
        assertEquals(AppearanceSettings.DEFAULT.navLayout, legacy!!.navLayout)
        assertEquals("Seattle", legacy.weatherLocation)
        assertEquals(false, legacy.weatherUnitFahrenheit)
    }

    @Test
    fun `BrowseViewStore exportAll and importAll round-trip saved views`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("browse_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = BrowseViewStore(prefs)
        store.put(VodKind.MOVIES, "42", BrowseViewStore.View(BrowseSort.BEST, "Action", 2020, "English"))
        store.put(VodKind.SHOWS, "9", BrowseViewStore.View(BrowseSort.NAME, null, null, "Hindi"))
        prefs.edit().putString("live_group", "5").apply() // unrelated key must be preserved

        val exported = store.exportAll()
        assertEquals(2, exported.size)
        assertTrue(exported.keys.all { it.startsWith(BrowseViewStore.PREFIX) })

        val dstPrefs = ctx.getSharedPreferences("browse_dst_${System.nanoTime()}", Context.MODE_PRIVATE)
        dstPrefs.edit().putString("live_group", "99").apply()
        val dst = BrowseViewStore(dstPrefs)
        dst.put(VodKind.MOVIES, "7", BrowseViewStore.View(BrowseSort.NEWEST, "Drama", null, null))

        dst.importAll(exported, replaceExisting = true)
        assertEquals("99", dstPrefs.getString("live_group", null))
        assertEquals(null, dst.get(VodKind.MOVIES, "7"))
        val restoredMovies = dst.get(VodKind.MOVIES, "42")
        assertNotNull(restoredMovies)
        assertEquals(BrowseSort.BEST, restoredMovies!!.sort)
        assertEquals("Action", restoredMovies.genre)
        assertEquals(2020, restoredMovies.yearFrom)
        assertEquals("English", restoredMovies.language)
    }

    @Test
    fun `BackupCodec round-trips newly backed-up preference keys`() {
        val appearance = AppearanceSettings.DEFAULT.withPreset(StylePreset.OPTION_B_HYPERLEGIBLE).copy(weatherLocation = "Austin")
        val payload = BackupPayload(
            exportedAtMs = 1_700_000_000_000L,
            profileSnapshot = ProfileSnapshot(emptyList(), null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
            playerPrefs = mapOf(
                "pref:appearance" to appearance.encode(),
                "pref:tagging_on" to "true",
                "pref:tagging_auto_follow" to "true",
                "pref:background_sports_guide" to "true",
                "pref:fewer_stalls" to "101\n202",
                "bv:browse-view-MOVIES-42" to "BEST|Action|2020|English",
            ),
        )
        val sealed = BackupCodec.seal(payload, "correct-horse-battery", iterations = 1_000)
        val opened = BackupCodec.open(sealed, "correct-horse-battery", minIterations = 1_000)
        assertEquals(appearance, AppearanceSettings.decode(opened.playerPrefs.getValue("pref:appearance")))
        assertEquals("true", opened.playerPrefs["pref:tagging_on"])
        assertEquals("true", opened.playerPrefs["pref:tagging_auto_follow"])
        assertEquals("true", opened.playerPrefs["pref:background_sports_guide"])
        assertEquals("101\n202", opened.playerPrefs["pref:fewer_stalls"])
        assertEquals("BEST|Action|2020|English", opened.playerPrefs["bv:browse-view-MOVIES-42"])
    }
}
