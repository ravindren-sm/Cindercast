package io.github.ravindren_sm.openstream.data

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource

/**
 * Keeps a small live picture (mini-player, Multi-view) going: after a momentary failure, or when the live window has moved past
 * the playhead, it joins the stream again at its live edge. [onGiveUp] is called when that is not worth trying any more.
 * Add it to [player] as a listener; [stop] removes it and anything still waiting.
 */
@OptIn(UnstableApi::class)
class LiveRejoin(private val player: Player, private val recovery: PlaybackRecovery = PlaybackRecovery(), private val onGiveUp: () -> Unit = {}) : Player.Listener {
    private val handler = Handler(player.applicationLooper)
    private var played = player.playbackState == Player.STATE_READY

    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) played = true }

    override fun onPlayerError(error: PlaybackException) {
        val http = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        val again = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
            recovery.shouldRejoin(http, played) || (http == null && recovery.shouldRecover(error.errorCode))
        if (!again) { onGiveUp(); return }
        handler.postDelayed({ player.seekToDefaultPosition(); player.prepare() }, PlaybackRecovery.RETRY_DELAY_MILLIS)
    }

    /** Another channel goes into the same player. */
    fun newStream() { played = false; recovery.reset(); handler.removeCallbacksAndMessages(null) }

    fun stop() { handler.removeCallbacksAndMessages(null); player.removeListener(this) }
}
