package io.github.ravindren_sm.cindercast.ui.focus

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Search screen's real places on the 1920-pixel canvas, where the remote used to skip the text field. */
class NextRowTest {
    private val type = RowSpot("type", Rect(48f, 102f, 131f, 150f))
    private val rating = RowSpot("rating", Rect(807f, 102f, 907f, 150f))
    private val input = RowSpot("input", Rect(48f, 241f, 1872f, 301f))
    private val go = RowSpot("go", Rect(48f, 325f, 184f, 374f))
    private val browse = RowSpot("browse", Rect(200f, 325f, 700f, 374f))
    private val suggestion = RowSpot("sug-0", Rect(48f, 430f, 1872f, 480f))
    private val all = listOf(type, rating, input, go, browse, suggestion)
    private fun from(s: RowSpot, down: Boolean) = NextRow.target(s.bounds, all - s, down)

    @Test fun downFromAFilterReachesTheFieldNotTheButtonBelowIt() = assertEquals("input", from(type, down = true))
    @Test fun upFromTheSearchButtonReachesTheField() = assertEquals("input", from(go, down = false))
    @Test fun downFromTheFieldReachesTheFirstButtonNotTheSuggestionBelow() = assertEquals("go", from(input, down = true))
    @Test fun upFromASuggestionReachesTheFirstButton() = assertEquals("go", from(suggestion, down = false))

    @Test fun aFormRowLeadsToSaveNotToDelete() {
        val form = Rect(48f, 500f, 1872f, 560f)
        val buttons = listOf(RowSpot("save", Rect(48f, 580f, 180f, 640f)), RowSpot("cancel", Rect(210f, 580f, 360f, 640f)), RowSpot("delete", Rect(390f, 580f, 540f, 640f)))
        assertEquals("save", NextRow.target(form, buttons, down = true))
    }

    @Test fun elementsOfLikeWidthAreLeftToCompose() {
        val a = RowSpot("a", Rect(0f, 0f, 200f, 50f)); val b = RowSpot("b", Rect(20f, 60f, 260f, 110f))
        assertNull(NextRow.target(a.bounds, listOf(b), down = true))
    }

    @Test fun anElementToTheSideIsNotInThePath() {
        val rail = Rect(0f, 100f, 300f, 150f)
        assertNull(NextRow.target(rail, listOf(RowSpot("pane", Rect(320f, 200f, 1900f, 260f))), down = true))
    }

    @Test fun nothingBelowLeavesFocusToCompose() = assertNull(from(suggestion, down = true))

    /** Home, scrolled: the Continue watching cards reach behind the tab bar, which must not count as part of their row. */
    @Test fun aTallRowPartlyUnderTheTabBarDoesNotBringTheBarIntoItsRow() {
        val watched = Rect(64f, 381f, 234f, 710f)
        val spots = listOf(
            RowSpot("nav-home", Rect(32f, 16f, 139f, 72f)), RowSpot("nav-live", Rect(147f, 16f, 273f, 72f)),
            RowSpot("cw-0", Rect(64f, -145f, 284f, 261f), visible = Rect(64f, 64f, 284f, 261f)),
        )
        assertNull(NextRow.target(watched, spots, down = false))
    }
}
