package io.github.ravindren_sm.cindercast.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ravindren_sm.cindercast.provider.LiveChannel

/** Strictly 2-up multi-view panes (never 4-up, matching Fire TV 192 MB heap limits). */
enum class MultiViewPane { LEFT, RIGHT }

/**
 * State holder for 2-up split-screen Multi-view. Tracks the channels assigned to [LEFT] and
 * [RIGHT], which pane currently owns audio output (`volume = 1f` vs `0f`), and pane zapping/swapping.
 */
class MultiViewState(
    initialLeft: LiveChannel,
    initialRight: LiveChannel? = null,
) {
    var leftChannel: LiveChannel by mutableStateOf(initialLeft)
        private set
    var rightChannel: LiveChannel? by mutableStateOf(initialRight)
        private set
    var activeAudio: MultiViewPane by mutableStateOf(MultiViewPane.LEFT)
        private set

    fun switchAudio(pane: MultiViewPane) {
        activeAudio = pane
    }

    fun toggleAudio(): MultiViewPane {
        activeAudio = if (activeAudio == MultiViewPane.LEFT) MultiViewPane.RIGHT else MultiViewPane.LEFT
        return activeAudio
    }

    fun volumeFor(pane: MultiViewPane): Float = if (activeAudio == pane) 1f else 0f

    fun channelFor(pane: MultiViewPane): LiveChannel? = when (pane) {
        MultiViewPane.LEFT -> leftChannel
        MultiViewPane.RIGHT -> rightChannel
    }

    fun setChannel(pane: MultiViewPane, channel: LiveChannel) {
        when (pane) {
            MultiViewPane.LEFT -> leftChannel = channel
            MultiViewPane.RIGHT -> rightChannel = channel
        }
    }

    /** Swaps the left and right channels when both panes are populated. */
    fun swapPanes(): Boolean {
        val right = rightChannel ?: return false
        val prevLeft = leftChannel
        leftChannel = right
        rightChannel = prevLeft
        return true
    }

    /**
     * Advances or rewinds the channel on the currently active audio pane within [channels].
     * Returns the newly selected channel, or `null` if [channels] is empty or already at the edge.
     */
    fun zapActive(channels: List<LiveChannel>, forward: Boolean): LiveChannel? {
        if (channels.isEmpty()) return null
        val current = channelFor(activeAudio)
        val next = if (current == null) {
            if (forward) channels.first() else channels.last()
        } else {
            val idx = channels.indexOfFirst { it.id == current.id }
            if (idx < 0) {
                if (forward) channels.first() else channels.last()
            } else {
                val targetIdx = if (forward) idx + 1 else idx - 1
                if (targetIdx !in channels.indices) return null
                channels[targetIdx]
            }
        }
        setChannel(activeAudio, next)
        return next
    }
}

/**
 * What the Multi-view picker offers. A channel opened from Search, a game or a favorite comes with its own versions only, which
 * leaves nothing to watch beside it; then the [favorites] and the group last [loaded] in Live TV are offered too.
 */
fun multiViewChoices(given: List<LiveChannel>, favorites: List<LiveChannel>, loaded: List<LiveChannel>): List<LiveChannel> =
    if (given.distinctBy { ChannelVersions.key(it.name).ifEmpty { it.id } }.size > 1) given else (given + favorites + loaded).distinctBy { it.id }
