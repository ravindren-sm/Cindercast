package io.github.ravindren_sm.openstream

import io.github.ravindren_sm.openstream.data.SportsGuideJob
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsGuideJobTest {
    private val hour = 3_600_000L
    private val noon = 12

    @Test fun `reads the guide when it is old or missing and the app is not on screen`() {
        assertTrue(SportsGuideJob.shouldRun(false, 0L, 100 * hour, noon))
        assertTrue(SportsGuideJob.shouldRun(false, 99 * hour - 1, 100 * hour, noon))
    }

    @Test fun `leaves the portal alone while the app is on screen or the guide is fresh`() {
        assertFalse(SportsGuideJob.shouldRun(true, 0L, 100 * hour, noon))
        assertFalse(SportsGuideJob.shouldRun(false, 100 * hour - 10 * 60_000L, 100 * hour, noon))
    }

    @Test fun `reads only from 7 am until 11 pm`() {
        for (h in listOf(0, 1, 6, 23)) assertFalse("hour $h", SportsGuideJob.shouldRun(false, 0L, 100 * hour, h))
        for (h in listOf(7, 12, 17, 20, 22)) assertTrue("hour $h", SportsGuideJob.shouldRun(false, 0L, 100 * hour, h))
    }
}
