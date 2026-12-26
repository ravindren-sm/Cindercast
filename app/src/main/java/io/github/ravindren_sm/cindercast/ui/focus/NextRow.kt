package io.github.ravindren_sm.cindercast.ui.focus

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusProperties
import androidx.compose.ui.focus.FocusPropertiesModifierNode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.platform.InspectorInfo
import kotlin.math.abs

/**
 * One focusable element's place on the screen, as [NextRow] sees it. [visible] is the part not scrolled out of its list; for
 * an element wholly out of view it is the full [bounds].
 */
internal class RowSpot(val id: String, val bounds: Rect, val visible: Rect = bounds)

/**
 * Up and Down never jump over a row.
 *
 * Compose's own search weighs how far an element's centre is to the side. A full-width element (a text field, a list row)
 * has its centre in the middle of the screen, so from a small button at the left edge it loses to another small button one
 * row further on, and the remote skips it: Down from the filter buttons went past the search field to the Search button, and
 * Up from the Search button went past it again. This rule applies only where a wide and a narrow element meet; everywhere
 * else Compose's choice stands. Plain Kotlin, tested without Android.
 */
internal object NextRow {
    /** How many times wider one element must be than the other for the rule to step in. */
    private const val WIDE_RATIO = 1.5f
    /** Rounding and borders may make neighbouring rows touch or overlap by this much. */
    private const val SLACK_PX = 4f

    /**
     * The element Up or Down should reach from [from], or null to leave the choice to Compose. It is always in the nearest row
     * that lies directly above or below. From a wide element into a row of small ones it is the first of them: the one nearest
     * the middle would often be the last button of the row, which in the forms is Delete.
     */
    fun target(from: Rect, others: List<RowSpot>, down: Boolean): String? {
        fun gap(r: Rect) = if (down) r.top - from.bottom else from.top - r.bottom
        val inPath = others.filter { it.bounds.width > 0f && it.bounds.height > 0f && gap(it.bounds) >= -SLACK_PX && it.bounds.left < from.right && it.bounds.right > from.left }
        val nearest = inPath.minByOrNull { gap(it.bounds) } ?: return null
        // The same row: the parts in view lie mostly side by side (cards in a row can differ in height). Full bounds would not do:
        // tall cards scrolled partly under the tab bar reach behind it, and the bar would count as part of their row.
        val row = inPath.filter { sideBySide(it.visible, nearest.visible) }
        fun wider(a: Rect, b: Rect) = b.width > 0f && a.width >= b.width * WIDE_RATIO
        val first = row.minByOrNull { it.bounds.left } ?: return null
        if (wider(from, first.bounds)) return first.id
        val pick = row.minByOrNull { abs(it.bounds.center.x - from.center.x) } ?: return null
        return pick.id.takeIf { wider(pick.bounds, from) }
    }

    private fun sideBySide(a: Rect, b: Rect): Boolean =
        minOf(a.bottom, b.bottom) - maxOf(a.top, b.top) >= minOf(a.height, b.height) / 2
}

/**
 * Makes Up and Down from this element follow [NextRow]. Focus properties set by the caller (outside this modifier) win.
 * [inLazyList] is true for an element hosted by a lazy list: its next row may not exist yet, so a vertical list is left to
 * Compose, which scrolls to it. A horizontal row ([keepHorizontalFocus]) has no such rows and is covered.
 */
internal fun Modifier.neverSkipARow(id: String, memory: FocusMemory, inLazyList: Boolean): Modifier = this then NextRowElement(id, memory, inLazyList)

private data class NextRowElement(val id: String, val memory: FocusMemory, val inLazyList: Boolean) : ModifierNodeElement<NextRowNode>() {
    override fun create() = NextRowNode(id, memory, inLazyList)
    override fun update(node: NextRowNode) {
        if (node.memory !== memory) { node.memory.spots -= node; memory.spots += node }
        node.id = id; node.memory = memory; node.inLazyList = inLazyList
    }
    override fun InspectorInfo.inspectableProperties() { name = "neverSkipARow" }
}

internal class NextRowNode(var id: String, var memory: FocusMemory, var inLazyList: Boolean) :
    Modifier.Node(), FocusPropertiesModifierNode, GlobalPositionAwareModifierNode {
    private var coordinates: LayoutCoordinates? = null

    override fun onAttach() { memory.spots += this }
    override fun onDetach() { memory.spots -= this; coordinates = null }
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) { this.coordinates = coordinates }

    /** Where the element is, without the enlargement a focused card has. */
    private fun bounds(): Rect? {
        val c = coordinates?.takeIf { it.isAttached } ?: return null
        val half = Offset(c.size.width / 2f, c.size.height / 2f)
        val centre = c.localToRoot(half)
        return Rect(centre - half, centre + half)
    }

    /** The part of the element its list shows, or [full] when none of it is in view. */
    private fun visible(full: Rect): Rect = coordinates?.takeIf { it.isAttached }?.boundsInRoot()?.takeIf { it.width > 0f && it.height > 0f } ?: full

    private fun layer(): Any? = findNearestAncestor(LAYER_KEY)
    private fun inRow(): Boolean = findNearestAncestor(ROW_KEY) != null

    override fun applyFocusProperties(focusProperties: FocusProperties) {
        // Asked about every element during a focus search; only the one focus leaves from needs the answer.
        if (memory.focusedId != id || (inLazyList && !inRow())) return
        val from = bounds() ?: return
        val layer = layer()
        val others = memory.spots.mapNotNull { n -> if (n === this || n.id == id || n.layer() !== layer) null else n.bounds()?.let { RowSpot(n.id, it, n.visible(it)) } }
        NextRow.target(from, others, down = true)?.let { focusProperties.down = memory.requesterFor(it) }
        NextRow.target(from, others, down = false)?.let { focusProperties.up = memory.requesterFor(it) }
    }
}

private const val LAYER_KEY = "io.github.ravindren_sm.cindercast.focus.layer"
private const val ROW_KEY = "io.github.ravindren_sm.cindercast.focus.row"

/** Marks a layer drawn over the screen, so [neverSkipARow] never pairs an element in it with one underneath. */
fun Modifier.focusLayer(): Modifier = this then MarkerElement(LAYER_KEY)

/** Marks a horizontal row of items (see [neverSkipARow]). */
internal fun Modifier.focusRow(): Modifier = this then MarkerElement(ROW_KEY)

private data class MarkerElement(val key: String) : ModifierNodeElement<MarkerNode>() {
    override fun create() = MarkerNode(key)
    override fun update(node: MarkerNode) { node.traverseKey = key }
    override fun InspectorInfo.inspectableProperties() { name = "focusMarker" }
}

private class MarkerNode(override var traverseKey: Any) : Modifier.Node(), TraversableNode
