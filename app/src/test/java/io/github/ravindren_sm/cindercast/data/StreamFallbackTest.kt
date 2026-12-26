package io.github.ravindren_sm.cindercast.data

import io.github.ravindren_sm.cindercast.provider.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamFallbackTest {

    private fun ch(id: String, num: String, name: String) =
        LiveChannel(id, num, name, "ffmpeg http://127.0.0.1/$id")

    @Test fun `ranks candidates 4K to FHD to HD to SD and skips broken feeds`() {
        val sd = ch("sd", "10", "Sports SD")
        val hd = ch("hd", "11", "Sports HD")
        val fhd = ch("fhd", "12", "Sports FHD")
        val k4 = ch("4k", "13", "Sports 4K")

        val health = StreamHealthRegistry()
        health.markFailed("4k")

        val controller = StreamFallbackController(listOf(sd, hd, fhd, k4), health)
        // 4K is already broken in registry, so current() starts on FHD.
        assertEquals("fhd", controller.current()?.id)
        assertTrue(controller.hasAlternate())

        // FHD fails -> marks broken, advances to HD.
        val next = controller.advanceOnFailure("fhd")
        assertEquals("hd", next?.id)
        assertTrue(health.isBroken("fhd"))
        assertTrue(controller.hasAlternate())

        // HD fails -> advances to SD (no remaining alternates).
        val last = controller.advanceOnFailure("hd")
        assertEquals("sd", last?.id)
        assertFalse(controller.hasAlternate())

        // SD fails -> exhausted.
        assertNull(controller.advanceOnFailure("sd"))
        assertNull(controller.current())
        assertTrue(health.isBroken("sd"))
    }

    @Test fun `stall constant, qualityRank tiers, and terminal HTTP check match spec`() {
        assertEquals(12_000L, StreamFallbackController.STALL_TIMEOUT_MS)
        assertEquals(4, StreamFallbackController.qualityRank("ESPN 4K"))
        assertEquals(4, StreamFallbackController.qualityRank("ESPN UHD"))
        assertEquals(4, StreamFallbackController.qualityRank("ESPN 2160p"))
        assertEquals(3, StreamFallbackController.qualityRank("ESPN FHD"))
        assertEquals(3, StreamFallbackController.qualityRank("ESPN 1080p"))
        assertEquals(2, StreamFallbackController.qualityRank("ESPN HD"))
        assertEquals(2, StreamFallbackController.qualityRank("ESPN 720p"))
        assertEquals(1, StreamFallbackController.qualityRank("ESPN SD"))
        assertEquals(1, StreamFallbackController.qualityRank("ESPN 480p"))
        assertEquals(0, StreamFallbackController.qualityRank("ESPN"))
        assertEquals(0, StreamFallbackController.qualityRank(""))
        assertTrue(StreamFallbackController.isTerminalHttpStatus(403))
        assertTrue(StreamFallbackController.isTerminalHttpStatus(404))
        assertTrue(StreamFallbackController.isTerminalHttpStatus(500))
        assertFalse(StreamFallbackController.isTerminalHttpStatus(200))
        assertFalse(StreamFallbackController.isTerminalHttpStatus(null))
    }

    @Test fun `VideoFreezeWatchdog recovers on first freeze, falls back on repeat within window, and ignores joint stalls`() {
        val w = VideoFreezeWatchdog(freezeTimeoutMs = 8_000L, recoveryWindowMs = 120_000L)

        // Normal playback: both frames and position advance.
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 10, positionMs = 1_000, nowMs = 1_000))
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 40, positionMs = 2_000, nowMs = 2_000))

        // Both audio position and rendered frames stop -> not a decoder freeze (left to buffering watchdog).
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 40, positionMs = 2_000, nowMs = 12_000))

        // Frames stay flat while audio position advances: < 8s is NONE, >= 8s triggers RECOVER.
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 40, positionMs = 3_000, nowMs = 13_000))
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 40, positionMs = 10_000, nowMs = 20_000))
        assertEquals(FreezeAction.RECOVER, w.sample(renderedFrames = 40, positionMs = 11_000, nowMs = 21_000))

        // resetProgress preserves the recent-recovery timestamp, so a repeat freeze within 120s escalates to FALLBACK.
        w.resetProgress()
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 50, positionMs = 20_000, nowMs = 30_000))
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 50, positionMs = 21_000, nowMs = 31_000))
        assertEquals(FreezeAction.FALLBACK, w.sample(renderedFrames = 50, positionMs = 29_000, nowMs = 39_000))

        // After the recovery window expires (> 120s from recovery at 21_000), a new freeze recovers again.
        w.resetProgress()
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 60, positionMs = 140_000, nowMs = 150_000))
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 60, positionMs = 141_000, nowMs = 151_000))
        assertEquals(FreezeAction.RECOVER, w.sample(renderedFrames = 60, positionMs = 149_000, nowMs = 159_000))

        // resetForNewStream clears the recovery timestamp so the next freeze starts with RECOVER.
        w.resetForNewStream()
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 1, positionMs = 1_000, nowMs = 160_000))
        assertEquals(FreezeAction.NONE, w.sample(renderedFrames = 1, positionMs = 2_000, nowMs = 161_000))
        assertEquals(FreezeAction.RECOVER, w.sample(renderedFrames = 1, positionMs = 10_000, nowMs = 169_000))
    }
}
