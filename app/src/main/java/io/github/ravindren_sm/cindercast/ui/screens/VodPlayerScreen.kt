package io.github.ravindren_sm.cindercast.ui.screens

import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import io.github.ravindren_sm.cindercast.data.CatalogResult
import io.github.ravindren_sm.cindercast.data.CatchUpPlayback
import io.github.ravindren_sm.cindercast.data.EpisodeBrowser
import io.github.ravindren_sm.cindercast.data.HistoryRecorder
import io.github.ravindren_sm.cindercast.data.NextEpisodeLogic
import io.github.ravindren_sm.cindercast.data.NoHistory
import io.github.ravindren_sm.cindercast.data.PlayTarget
import io.github.ravindren_sm.cindercast.data.PlaybackMessages
import io.github.ravindren_sm.cindercast.data.PlaybackRecovery
import io.github.ravindren_sm.cindercast.data.PlaybackSpeeds
import io.github.ravindren_sm.cindercast.data.PosterUrl
import io.github.ravindren_sm.cindercast.data.ResumeKeys
import io.github.ravindren_sm.cindercast.data.ResumePolicy
import io.github.ravindren_sm.cindercast.data.ResumeStore
import io.github.ravindren_sm.cindercast.data.SeekRamp
import io.github.ravindren_sm.cindercast.data.SleepTimerController
import io.github.ravindren_sm.cindercast.data.SleepTimerPreset
import io.github.ravindren_sm.cindercast.data.StreamLink
import io.github.ravindren_sm.cindercast.data.SubtitleMime
import io.github.ravindren_sm.cindercast.data.TimeText
import io.github.ravindren_sm.cindercast.data.TrackLabels
import io.github.ravindren_sm.cindercast.data.TrackMatcher
import io.github.ravindren_sm.cindercast.data.TrackPrefKey
import io.github.ravindren_sm.cindercast.data.TrackPreferencesStore
import io.github.ravindren_sm.cindercast.data.VideoZoomMode
import io.github.ravindren_sm.cindercast.data.VodPlayback
import io.github.ravindren_sm.cindercast.provider.PortalText
import io.github.ravindren_sm.cindercast.provider.VodItem
import io.github.ravindren_sm.cindercast.ui.components.FocusVariant
import io.github.ravindren_sm.cindercast.ui.components.LanguageSubtitlesOverlay
import io.github.ravindren_sm.cindercast.ui.components.OsFocusable
import io.github.ravindren_sm.cindercast.ui.components.OsHeartIcon
import io.github.ravindren_sm.cindercast.ui.components.Poster
import io.github.ravindren_sm.cindercast.ui.components.SleepTimerOverlay
import io.github.ravindren_sm.cindercast.ui.components.audioChoices
import io.github.ravindren_sm.cindercast.ui.components.subtitleChoices
import io.github.ravindren_sm.cindercast.ui.focus.FocusMemory
import io.github.ravindren_sm.cindercast.ui.focus.keepHorizontalFocus
import io.github.ravindren_sm.cindercast.ui.focus.trapFocus
import io.github.ravindren_sm.cindercast.ui.theme.Radii
import io.github.ravindren_sm.cindercast.ui.theme.Spacing
import io.github.ravindren_sm.cindercast.ui.theme.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val VOD_SPEED_BADGE_TAG = "vod-speed-badge"
const val VOD_ZOOM_BADGE_TAG = "vod-zoom-badge"
const val VOD_QUICK_BAR_TAG = "vod-quick-bar"
const val VOD_SPEED_BTN_ID = "vod-quick-speed"
const val VOD_SLEEP_BTN_ID = "vod-quick-sleep"
const val VOD_ZOOM_BTN_ID = "vod-quick-zoom"
const val VOD_TRACKS_BTN_ID = "vod-quick-tracks"
const val VOD_FAVORITE_BTN_ID = "vod-quick-favorite"
const val VOD_RESTART_BTN_ID = "vod-quick-restart"
const val VOD_SKIP_INTRO_BTN_ID = "vod-quick-skip-intro"
const val VOD_PREV_EPISODE_BTN_ID = "vod-quick-prev"
const val VOD_EPISODES_BTN_ID = "vod-quick-episodes"
const val VOD_NEXT_EPISODE_BTN_ID = "vod-quick-next"
const val VOD_EPISODES_OVERLAY_TAG = "vod-episodes-overlay"
const val VOD_OPEN_SHOW_PAGE_ID = "vod-ov-show-page"
const val VOD_UP_NEXT_CARD_TAG = "vod-up-next-card"
const val VOD_NEXT_THUMB_TAG = "vod-next-thumb"
const val VOD_QUICK_CLOSE_ID = "vod-quick-close"
fun vodOverlaySeasonId(index: Int) = "vod-ov-season-$index"
fun vodOverlayEpisodeId(index: Int) = "vod-ov-ep-$index"

private sealed interface VodPlaybackState {
    data object Resolving : VodPlaybackState
    data object Playing : VodPlaybackState
    data object Recovering : VodPlaybackState
    data object Ended : VodPlaybackState
    data class Failed(val message: String) : VodPlaybackState
}

private sealed interface UpNextState {
    data object Idle : UpNextState
    data object Prefetching : UpNextState
    data class Ready(val next: PlayTarget) : UpNextState
    data class Countdown(val next: PlayTarget, val secondsLeft: Int) : UpNextState
    data object None : UpNextState
}

private sealed interface VodOverlay {
    data object None : VodOverlay
    data object Tracks : VodOverlay
    data object SleepTimer : VodOverlay
    data object QuickBar : VodOverlay
    data object Episodes : VodOverlay
}

private fun isUpNextVisible(
    playbackState: VodPlaybackState,
    upNext: UpNextState,
    duration: Long,
    position: Long,
): Boolean {
    if (upNext !is UpNextState.Ready && upNext !is UpNextState.Countdown) return false
    return playbackState is VodPlaybackState.Ended ||
        (playbackState is VodPlaybackState.Playing && duration > 0 && duration - position <= UP_NEXT_MILLIS)
}

private const val UP_NEXT_MILLIS = 30_000L          // "Up next" shows in the last 30 s
private const val PREFETCH_MILLIS = 150_000L       // the next episode is looked up in the last 2.5 minutes
private const val AUTO_NEXT_SECONDS = 8            // and starts this long after the end
private const val BIG_SEEK_MILLIS = 30_000L
private const val SKIP_INTRO_MILLIS = 85_000L
private const val SKIP_INTRO_WINDOW_MILLIS = 300_000L

/**
 * Full-screen movie, episode, and catch-up playback. Left and Right seek by 10 s (rewind and fast-forward
 * keys by 30 s), Down opens the playback speed / sleep timer quick bar, Key.S opens the sleep timer,
 * Menu opens audio & subtitles (persisted per series/movie), and Select or play/pause toggles pause.
 *
 * When [target.kind] is `"CATCHUP"`, stream links resolve via [catchUpPlayback] and resume/history
 * writes are skipped so catch-up streams never pollute Continue Watching.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VodPlayerScreen(
    target: PlayTarget?,
    playback: VodPlayback,
    resume: ResumeStore,
    memory: FocusMemory,
    portalUrl: String,
    history: HistoryRecorder = NoHistory,
    /** Finds and prepares the episode after the one playing (blocking; null if there is none). Set for episodes only. */
    findNext: ((PlayTarget) -> PlayTarget?)? = null,
    onPlayNext: (PlayTarget) -> Unit = {},
    /** Start the next episode by itself 8 s after the end (the Settings choice). */
    autoPlayNext: Boolean = true,
    modifier: Modifier = Modifier,
    catchUpPlayback: CatchUpPlayback? = null,
    trackPrefs: TrackPreferencesStore? = null,
    sleepTimer: SleepTimerController? = null,
    episodeBrowser: EpisodeBrowser? = null,
    completedKeys: Set<String> = emptySet(),
    onOpenShowDetail: ((PlayTarget) -> Unit)? = null,
    findPrevious: ((PlayTarget) -> PlayTarget?)? = null,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember { createStreamPlayer(context) }
    val recovery = remember { PlaybackRecovery() }
    // The pending automatic restart after a stream error, cancelled when the title changes or the viewer retries.
    val recoveryJob = remember { arrayOfNulls<Job>(1) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var vodOverlay by remember { mutableStateOf<VodOverlay>(VodOverlay.None) }
    var playbackState: VodPlaybackState by remember { mutableStateOf(VodPlaybackState.Resolving) }
    var buffering by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var overlayTick by remember { mutableIntStateOf(0) }
    var overlayVisible by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var notice: String? by remember { mutableStateOf(null) }
    var resumeApplied by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var zoomMode by remember { mutableStateOf(VideoZoomMode.FIT) }
    // The episode that follows: looked for near the end, offered in the last 30 s, started 8 s after the end.
    var upNextState: UpNextState by remember { mutableStateOf(UpNextState.Idle) }
    val id = target?.resumeKey
    var prevEpisode: PlayTarget? by remember(id) { mutableStateOf(null) }
    var hadPlayed by remember(id) { mutableStateOf(false) }
    var rejoinNeedsReauth by remember(id) { mutableStateOf(false) }
    // The title playing now. The player listener and the save-on-exit code below are set up once, when the player opens; the
    // next episode changes [target] without reopening the player, so they read this instead of the first title's values
    // (otherwise the next episode's position was saved under the previous episode's name).
    val playing by rememberUpdatedState(target)

    val activeSleepTimer = sleepTimer ?: remember { SleepTimerController() }
    LaunchedEffect(activeSleepTimer, activeSleepTimer.preset) {
        if (activeSleepTimer.preset == SleepTimerPreset.OFF) return@LaunchedEffect
        while (activeSleepTimer.preset != SleepTimerPreset.OFF) {
            delay(1_000L)
            if (activeSleepTimer.tick(1_000L)) {
                player.playWhenReady = false
                paused = true
                notice = SleepTimerController.STOPPED_MESSAGE
                break
            }
        }
    }

    LaunchedEffect(speed) {
        player.setPlaybackSpeed(speed)
    }

    fun knownDuration(): Long = player.duration.takeIf { it > 0 } ?: 0L

    /** Saves the position, or forgets it when the title was watched to the end (skipped for CATCHUP). */
    fun savePosition() {
        val t = playing ?: return
        if (t.kind == CatchUpPlayback.KIND_CATCHUP) return
        val key = t.resumeKey
        if (playbackState !is VodPlaybackState.Playing && playbackState !is VodPlaybackState.Recovering) return
        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val pos = if (onMain) player.currentPosition else position
        val dur = if (onMain) knownDuration() else duration
        if (pos > 0) history.record(t, pos, dur)   // Home's Continue watching
        when {
            ResumePolicy.shouldSave(pos, dur) -> resume.put(key, pos)
            dur > 0 && pos > dur - ResumePolicy.NEAR_END_MILLIS -> resume.clear(key)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    hadPlayed = true
                    if (playbackState is VodPlaybackState.Recovering) playbackState = VodPlaybackState.Playing
                    if (!resumeApplied) {
                        resumeApplied = true
                        val t = playing
                        if (t != null && t.kind != CatchUpPlayback.KIND_CATCHUP) {
                            val start = ResumePolicy.startPosition(resume.get(t.resumeKey), knownDuration())
                            if (start > 0) { player.seekTo(start); notice = "Resumed at ${TimeText.format(start)}" }
                        }
                    }
                }
                if (state == Player.STATE_ENDED) {
                    playbackState = VodPlaybackState.Ended
                    val done = playing
                    if (done != null && done.kind != CatchUpPlayback.KIND_CATCHUP) {
                        resume.clear(done.resumeKey)
                        history.record(done, knownDuration(), knownDuration())   // finished: leaves Continue watching
                    }
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { paused = !playWhenReady }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlayerError(error: PlaybackException) {
                io.github.ravindren_sm.cindercast.data.AppDiagnostics.log(
                    io.github.ravindren_sm.cindercast.data.DiagCategory.PLAYBACK,
                    "vod error code=${error.errorCodeName}",
                )
                val http = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                if (recovery.shouldRejoin(http, hadPlayed)) {
                    savePosition()
                    rejoinNeedsReauth = (http == 401 || http == 403)
                    playbackState = VodPlaybackState.Recovering
                    attempt++
                    return
                }
                if (recovery.shouldRecover(error.errorCode)) {
                    // A momentary failure: pick up again from where it stopped, without the viewer doing anything.
                    playbackState = VodPlaybackState.Recovering
                    recoveryJob[0]?.cancel()
                    recoveryJob[0] = scope.launch { delay(PlaybackRecovery.RETRY_DELAY_MILLIS); player.prepare() }
                    return
                }
                playbackState = VodPlaybackState.Failed(PlaybackMessages.forError(error.errorCode, http))
            }
        }
        player.addListener(listener)
        onDispose { savePosition(); player.removeListener(listener); player.release() }
    }

    // Leaving the app: save, and stop the sound. The viewer presses Select to carry on.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { savePosition(); player.pause() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Apply per-series / per-movie audio & subtitle preference once per MediaItem when tracks first arrive.
    val trackKey = target?.let(TrackPrefKey::forTarget)
    var trackPrefApplied by remember(id, attempt) { mutableStateOf(false) }
    LaunchedEffect(tracks, trackKey, id, attempt) {
        if (trackPrefs != null && trackKey != null && !trackPrefApplied && tracks.groups.isNotEmpty()) {
            trackPrefApplied = true
            trackPrefs.get(trackKey)?.let { pref ->
                TrackMatcher.apply(player, tracks, pref)
            }
        }
    }

    LaunchedEffect(id, attempt) {   // id is the resume key
        recoveryJob[0]?.cancel(); recoveryJob[0] = null
        if (target == null) { playbackState = VodPlaybackState.Failed("This title is not available."); return@LaunchedEffect }
        upNextState = UpNextState.Idle
        playbackState = VodPlaybackState.Resolving
        resumeApplied = false
        recovery.reset()
        player.stop()
        val forceReauth = rejoinNeedsReauth
        rejoinNeedsReauth = false
        val link = withContext(Dispatchers.IO) {
            if (target.kind == CatchUpPlayback.KIND_CATCHUP) {
                catchUpPlayback?.resolve(target) ?: StreamLink.Failed(CatchUpPlayback.UNAVAILABLE)
            } else {
                playback.resolve(target.file, forceReauth = forceReauth)
            }
        }
        when (link) {
            is StreamLink.Failed -> withContext(Dispatchers.Main.immediate) {
                playbackState = VodPlaybackState.Failed(link.message)
            }
            is StreamLink.Ok -> withContext(Dispatchers.Main.immediate) {
                // External subtitle files from the portal ride along with the stream; their addresses never leave memory.
                val subtitles = link.subtitles.mapNotNull { s ->
                    val url = PosterUrl.resolve(s.url, portalUrl) ?: return@mapNotNull null
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
                        .setMimeType(SubtitleMime.forUrl(url))
                        .setLabel(s.language?.takeIf { it.length > 3 } ?: TrackLabels.languageName(s.language))
                        .setLanguage(s.language?.takeIf { it.length in 2..3 })
                        .build()
                }
                player.setMediaItem(MediaItem.Builder().setUri(link.url).setSubtitleConfigurations(subtitles).build())
                player.prepare()
                player.setPlaybackSpeed(speed)
                player.playWhenReady = true
                paused = false
                playbackState = VodPlaybackState.Playing
            }
        }
    }

    // Progress for the bar; the saved position every 5 s.
    LaunchedEffect(Unit) {
        while (true) { position = player.currentPosition.coerceAtLeast(0); duration = knownDuration(); delay(500) }
    }
    LaunchedEffect(playbackState) {
        if (playbackState is VodPlaybackState.Playing || playbackState is VodPlaybackState.Recovering) {
            while (true) { delay(5_000); savePosition() }
        }
    }

    // Eagerly look for the next episode once playback starts (after a brief delay so startup isn't slowed),
    // or immediately when the quick bar opens or the episode ends.
    val isEnded = playbackState is VodPlaybackState.Ended
    val isEpisode = target?.kind == "EPISODE"
    val lookForNext = findNext != null && isEpisode && (playbackState is VodPlaybackState.Playing || isEnded || vodOverlay == VodOverlay.QuickBar)
    LaunchedEffect(id, lookForNext) {
        val finder = findNext ?: return@LaunchedEffect
        val current = target ?: return@LaunchedEffect
        if (!lookForNext || upNextState !is UpNextState.Idle) return@LaunchedEffect
        if (!isEnded && vodOverlay != VodOverlay.QuickBar) delay(2_000)
        upNextState = UpNextState.Prefetching
        val found = withContext(Dispatchers.IO) { finder(current) }
        upNextState = if (found != null) UpNextState.Ready(found) else UpNextState.None
        if (findPrevious != null && isEpisode) {
            prevEpisode = withContext(Dispatchers.IO) { findPrevious(current) }
        }
    }
    val readyNext = when (val s = upNextState) {
        is UpNextState.Ready -> s.next
        is UpNextState.Countdown -> s.next
        else -> null
    }
    fun switchEpisode(next: PlayTarget) {
        savePosition()
        vodOverlay = VodOverlay.None
        onPlayNext(next)
    }
    LaunchedEffect(isEnded, readyNext?.resumeKey) {
        val next = readyNext ?: return@LaunchedEffect
        if (!isEnded || !autoPlayNext) return@LaunchedEffect
        for (s in AUTO_NEXT_SECONDS downTo 1) {
            upNextState = UpNextState.Countdown(next, s)
            delay(1_000)
        }
        switchEpisode(next)
    }

    LaunchedEffect(overlayTick, paused) { overlayVisible = true; if (!paused) { delay(4_000); overlayVisible = false } }
    LaunchedEffect(notice) { if (notice != null) { delay(3_000); notice = null } }

    LaunchedEffect(playbackState is VodPlaybackState.Failed) {
        withFrameNanos { }
        memory.tryFocus(if (playbackState is VodPlaybackState.Failed) PLAYER_RETRY_ID else PLAYER_SURFACE_ID)
    }

    fun seekBy(delta: Long) {
        val dur = knownDuration()
        var seekTarget = (player.currentPosition + delta).coerceAtLeast(0)
        if (dur > 0) seekTarget = seekTarget.coerceAtMost((dur - 1_000).coerceAtLeast(0))
        player.seekTo(seekTarget)
    }

    // Back closes any overlay first and hands focus back to the player.
    fun closeOverlay() {
        vodOverlay = VodOverlay.None
        scope.launch { withFrameNanos { }; memory.tryFocus(PLAYER_SURFACE_ID) }
    }
    BackHandler(enabled = vodOverlay != VodOverlay.None) { closeOverlay() }

    val requester = remember { memory.requesterFor(PLAYER_SURFACE_ID) }
    DisposableEffect(Unit) { memory.retain(PLAYER_SURFACE_ID, requester); onDispose { memory.release(PLAYER_SURFACE_ID) } }

    Box(
        modifier
            .testTag(PLAYER_SURFACE_ID)
            .fillMaxSize()
            .background(Tokens.BgCanvas)
            .focusRequester(requester)
            .onFocusChanged { if (it.isFocused) memory.focusedId = PLAYER_SURFACE_ID }
            .focusable()
            .onKeyEvent { e ->
                if (vodOverlay != VodOverlay.None && e.key == Key.Back) {
                    if (e.type == KeyEventType.KeyUp) closeOverlay()
                    return@onKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                if (vodOverlay != VodOverlay.None) return@onKeyEvent false
                overlayTick++
                when (e.key) {
                    Key.Menu, Key.Captions, Key.L -> { vodOverlay = VodOverlay.Tracks; true }
                    Key.S -> { vodOverlay = VodOverlay.SleepTimer; true }
                    Key.DirectionDown -> { vodOverlay = VodOverlay.QuickBar; true }
                    Key.DirectionLeft -> { seekBy(-SeekRamp.stepMillis(e.nativeKeyEvent.repeatCount)); true }
                    Key.DirectionRight -> { seekBy(SeekRamp.stepMillis(e.nativeKeyEvent.repeatCount)); true }
                    Key.MediaRewind -> { seekBy(-BIG_SEEK_MILLIS); true }
                    Key.MediaFastForward -> { seekBy(BIG_SEEK_MILLIS); true }
                    Key.MediaNext -> {
                        val upNext = readyNext
                        if (isEpisode && upNext != null) switchEpisode(upNext)
                        else if (isEpisode) notice = "No next episode"
                        true
                    }
                    Key.MediaPrevious -> {
                        val prev = prevEpisode
                        if (isEpisode && prev != null) switchEpisode(prev)
                        else { player.seekTo(0L); notice = "Restarted" }
                        true
                    }
                    Key.MediaPlayPause, Key.P, Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        // With "Up next" showing, Select starts the next episode instead of pausing.
                        val upNext = readyNext
                        if (upNext != null && isUpNextVisible(playbackState, upNextState, duration, position)) onPlayNext(upNext)
                        else player.playWhenReady = !player.playWhenReady
                        true
                    }
                    Key.MediaPlay -> { player.playWhenReady = true; true }
                    Key.MediaPause -> { player.playWhenReady = false; true }
                    else -> false   // Back and everything else still reach the shell
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    this.player = player
                }
            },
            // Keep the screen on only while a title plays or is starting: paused, failed or finished, the screensaver may start.
            update = { view ->
                view.keepScreenOn = playbackState !is VodPlaybackState.Failed &&
                    playbackState !is VodPlaybackState.Ended && !paused
                view.resizeMode = when (zoomMode) {
                    VideoZoomMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    VideoZoomMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    VideoZoomMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            },
        )

        val showOsd = overlayVisible && target != null && (playbackState is VodPlaybackState.Playing || playbackState is VodPlaybackState.Recovering || playbackState is VodPlaybackState.Ended)
        AnimatedVisibility(
            visible = showOsd,
            modifier = Modifier.align(Alignment.TopStart).padding(Spacing.SafeHorizontal, Spacing.SafeVertical),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160)),
        ) {
            target?.let { t ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.S2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        PortalText.decodeEntities(t.title), style = Tokens.TitleMedium, color = Tokens.TextPrimary, maxLines = 1,
                        modifier = Modifier.background(Tokens.BgCanvas.copy(alpha = 0.7f)).padding(Spacing.S2),
                    )
                    if (speed != 1.0f) {
                        Text(
                            PlaybackSpeeds.label(speed),
                            style = Tokens.Mono,
                            color = Tokens.AccentPrimary,
                            modifier = Modifier
                                .testTag(VOD_SPEED_BADGE_TAG)
                                .background(Tokens.BgCanvas.copy(alpha = 0.78f), RoundedCornerShape(Radii.Sm))
                                .padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                    if (zoomMode != VideoZoomMode.FIT) {
                        Text(
                            zoomMode.label,
                            style = Tokens.Mono,
                            color = Tokens.AccentPrimary,
                            modifier = Modifier
                                .testTag(VOD_ZOOM_BADGE_TAG)
                                .background(Tokens.BgCanvas.copy(alpha = 0.78f), RoundedCornerShape(Radii.Sm))
                                .padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                    activeSleepTimer.formatRemaining()?.let { rem ->
                        Text(
                            "Sleep $rem",
                            style = Tokens.Mono,
                            color = Tokens.TextSecondary,
                            modifier = Modifier
                                .background(Tokens.BgCanvas.copy(alpha = 0.78f), RoundedCornerShape(Radii.Sm))
                                .padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = showOsd && vodOverlay == VodOverlay.None,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(160)) + slideInVertically(tween(160, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f))) { it / 6 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f))) { it / 6 },
        ) {
            ProgressBar(position, duration, isEpisode = isEpisode)
        }

        if (readyNext != null && isUpNextVisible(playbackState, upNextState, duration, position)) {
            val countdown = (upNextState as? UpNextState.Countdown)?.secondsLeft ?: 0
            val thumbUrl = PosterUrl.resolve(readyNext.posterUri, portalUrl)
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Spacing.SafeHorizontal, Spacing.SafeVertical + 96.dp)
                    .testTag(VOD_UP_NEXT_CARD_TAG)
                    .background(Tokens.BgCanvas.copy(alpha = 0.88f), RoundedCornerShape(Radii.Md))
                    .padding(Spacing.S2),
                horizontalArrangement = Arrangement.spacedBy(Spacing.S2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (thumbUrl != null) {
                    Poster(
                        thumbUrl,
                        Modifier
                            .size(width = 52.dp, height = 78.dp)
                            .clip(RoundedCornerShape(Radii.Sm)),
                        targetWidthPx = 160,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.S1)) {
                    Text("Up next", style = Tokens.Body, color = Tokens.TextSecondary)
                    Text(PortalText.decodeEntities(readyNext.subtitle ?: readyNext.title), style = Tokens.BodyLarge, color = Tokens.TextPrimary, maxLines = 1)
                    Text(if (isEnded && countdown > 0 && autoPlayNext) "Starting in $countdown s · Back to stay out" else "OK to play now", style = Tokens.Body, color = Tokens.AccentPrimary)
                }
            }
        }

        when (val state = playbackState) {
            VodPlaybackState.Resolving -> Status("Starting…")
            VodPlaybackState.Recovering -> Status(notice ?: "Recovering…")
            VodPlaybackState.Playing, VodPlaybackState.Ended -> when {
                notice != null -> Status(notice!!)
                paused -> Status("Paused")
                buffering -> Status("Buffering…")
            }
            is VodPlaybackState.Failed -> Column(
                Modifier.align(Alignment.Center).background(Tokens.BgCanvas.copy(alpha = 0.85f)).padding(Spacing.S3),
                verticalArrangement = Arrangement.spacedBy(Spacing.S2),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(state.message, style = Tokens.BodyLarge, color = Tokens.StatusError)
                OsFocusable(id = PLAYER_RETRY_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = { attempt++ }) { _ ->
                    Text("Select to try again", style = Tokens.BodyLarge, color = Tokens.TextPrimary,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1))
                }
                Text("Back returns to the title.", style = Tokens.Body, color = Tokens.TextSecondary)
            }
        }

        when (vodOverlay) {
            VodOverlay.None -> {}
            VodOverlay.Tracks -> LanguageSubtitlesOverlay(
                audio = audioChoices(player, tracks) { lang, label ->
                    if (trackPrefs != null && trackKey != null) {
                        trackPrefs.saveAudio(trackKey, lang, label)
                    }
                },
                subtitles = subtitleChoices(player, tracks) { lang, label, disabled ->
                    if (trackPrefs != null && trackKey != null) {
                        trackPrefs.saveSubtitle(trackKey, lang, label, disabled)
                    }
                },
                memory = memory,
                onDone = ::closeOverlay,
                onOpenSleepTimer = { vodOverlay = VodOverlay.SleepTimer },
                sleepTimerLabel = activeSleepTimer.preset.label,
                speedLabel = PlaybackSpeeds.label(speed),
                onCycleSpeed = {
                    speed = PlaybackSpeeds.next(speed)
                    overlayTick++
                },
                zoomLabel = zoomMode.label,
                onCycleZoom = {
                    zoomMode = zoomMode.next()
                    overlayTick++
                },
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite?.let { toggle ->
                    {
                        val was = isFavorite
                        toggle()
                        notice = if (was) "Removed from favorites" else "Added to favorites"
                    }
                },
            )
            VodOverlay.SleepTimer -> SleepTimerOverlay(
                controller = activeSleepTimer,
                memory = memory,
                onClose = ::closeOverlay,
            )
            VodOverlay.QuickBar -> VodQuickBarOverlay(
                speed = speed,
                sleepLabel = activeSleepTimer.preset.label,
                zoomMode = zoomMode,
                isFavorite = isFavorite,
                position = position,
                isEpisode = isEpisode,
                memory = memory,
                portalUrl = portalUrl,
                canBrowseEpisodes = isEpisode && episodeBrowser != null,
                prevEpisode = if (isEpisode) prevEpisode else null,
                nextEpisode = if (isEpisode) readyNext else null,
                onCycleSpeed = {
                    speed = PlaybackSpeeds.next(speed)
                    overlayTick++
                },
                onCycleZoom = {
                    zoomMode = zoomMode.next()
                    overlayTick++
                },
                onOpenSleepTimer = { vodOverlay = VodOverlay.SleepTimer },
                onOpenTracks = { vodOverlay = VodOverlay.Tracks },
                onToggleFavorite = onToggleFavorite?.let { toggle ->
                    {
                        val was = isFavorite
                        toggle()
                        notice = if (was) "Removed from favorites" else "Added to favorites"
                    }
                },
                onRestart = {
                    player.seekTo(0L)
                    notice = "Restarted"
                    closeOverlay()
                },
                onSkipIntro = {
                    seekBy(SKIP_INTRO_MILLIS)
                    notice = "Skipped 1:25"
                    closeOverlay()
                },
                onPlayPrevEpisode = { prev -> switchEpisode(prev) },
                onOpenEpisodes = { vodOverlay = VodOverlay.Episodes },
                onPlayNextEpisode = { next -> switchEpisode(next) },
                onClose = ::closeOverlay,
            )
            VodOverlay.Episodes -> {
                val browser = episodeBrowser
                val current = target
                if (browser != null && current != null) {
                    VodEpisodesOverlay(
                        current = current,
                        browser = browser,
                        resume = resume,
                        completedKeys = completedKeys,
                        memory = memory,
                        onSelectEpisode = { next -> switchEpisode(next) },
                        onOpenShowDetail = onOpenShowDetail?.let { cb ->
                            {
                                savePosition()
                                vodOverlay = VodOverlay.None
                                cb(current)
                            }
                        },
                        onClose = ::closeOverlay,
                    )
                } else {
                    LaunchedEffect(Unit) { closeOverlay() }
                }
            }
        }
    }
}

@Composable
private fun VodQuickBarOverlay(
    speed: Float,
    sleepLabel: String,
    zoomMode: VideoZoomMode,
    isFavorite: Boolean,
    position: Long,
    isEpisode: Boolean,
    memory: FocusMemory,
    portalUrl: String,
    canBrowseEpisodes: Boolean,
    prevEpisode: PlayTarget?,
    nextEpisode: PlayTarget?,
    onCycleSpeed: () -> Unit,
    onCycleZoom: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenTracks: () -> Unit,
    onToggleFavorite: (() -> Unit)?,
    onRestart: () -> Unit,
    onSkipIntro: () -> Unit,
    onPlayPrevEpisode: (PlayTarget) -> Unit,
    onOpenEpisodes: () -> Unit,
    onPlayNextEpisode: (PlayTarget) -> Unit,
    onClose: () -> Unit,
) {
    LaunchedEffect(Unit) {
        withFrameNanos { }
        memory.tryFocus(VOD_SPEED_BTN_ID)
    }

    Box(
        modifier = Modifier
            .testTag(VOD_QUICK_BAR_TAG)
            .fillMaxSize()
            .trapFocus(memory)
            .onPreviewKeyEvent { e ->
                when {
                    e.key == Key.Back -> {
                        if (e.type == KeyEventType.KeyUp) onClose()
                        true
                    }
                    e.key == Key.DirectionUp -> {
                        if (e.type == KeyEventType.KeyDown) onClose()
                        true
                    }
                    else -> false
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.SafeHorizontal, Spacing.SafeVertical)
                .background(Tokens.Surface1.copy(alpha = 0.96f), RoundedCornerShape(Radii.Lg))
                .padding(Spacing.S2),
            horizontalArrangement = Arrangement.spacedBy(Spacing.S2, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = VOD_SPEED_BTN_ID) {
                OsFocusable(id = VOD_SPEED_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onCycleSpeed) { _ ->
                    Text(
                        "Speed: ${PlaybackSpeeds.label(speed)}",
                        style = Tokens.BodyLarge,
                        color = if (speed != 1.0f) Tokens.AccentPrimary else Tokens.TextPrimary,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                    )
                }
            }
            item(key = VOD_SLEEP_BTN_ID) {
                OsFocusable(id = VOD_SLEEP_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onOpenSleepTimer) { _ ->
                    Text(
                        "Sleep: $sleepLabel",
                        style = Tokens.BodyLarge,
                        color = Tokens.TextPrimary,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                    )
                }
            }
            item(key = VOD_ZOOM_BTN_ID) {
                OsFocusable(id = VOD_ZOOM_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onCycleZoom) { _ ->
                    Text(
                        "Zoom: ${zoomMode.label}",
                        style = Tokens.BodyLarge,
                        color = if (zoomMode != VideoZoomMode.FIT) Tokens.AccentPrimary else Tokens.TextPrimary,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                    )
                }
            }
            item(key = VOD_TRACKS_BTN_ID) {
                OsFocusable(id = VOD_TRACKS_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onOpenTracks) { _ ->
                    Text(
                        "Audio & Subtitles",
                        style = Tokens.BodyLarge,
                        color = Tokens.TextPrimary,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                    )
                }
            }
            if (onToggleFavorite != null) {
                item(key = VOD_FAVORITE_BTN_ID) {
                    OsFocusable(id = VOD_FAVORITE_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onToggleFavorite) { _ ->
                        Row(
                            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.S1),
                        ) {
                            OsHeartIcon(
                                tint = if (isFavorite) Tokens.StatusError else Tokens.TextSecondary,
                                size = 18.dp,
                            )
                            Text(
                                if (isFavorite) "Favorited" else "Favorite",
                                style = Tokens.BodyLarge,
                                color = if (isFavorite) Tokens.StatusError else Tokens.TextPrimary,
                            )
                        }
                    }
                }
            }
            if (position >= ResumePolicy.MIN_MILLIS) {
                item(key = VOD_RESTART_BTN_ID) {
                    OsFocusable(id = VOD_RESTART_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onRestart) { _ ->
                        Text(
                            "Restart",
                            style = Tokens.BodyLarge,
                            color = Tokens.TextPrimary,
                            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                }
            }
            if (isEpisode && position <= SKIP_INTRO_WINDOW_MILLIS) {
                item(key = VOD_SKIP_INTRO_BTN_ID) {
                    OsFocusable(id = VOD_SKIP_INTRO_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onSkipIntro) { _ ->
                        Text(
                            "Skip +85s",
                            style = Tokens.BodyLarge,
                            color = Tokens.TextPrimary,
                            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                }
            }
            if (isEpisode && prevEpisode != null) {
                item(key = VOD_PREV_EPISODE_BTN_ID) {
                    OsFocusable(id = VOD_PREV_EPISODE_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = { onPlayPrevEpisode(prevEpisode) }) { _ ->
                        Text(
                            "Prev ep",
                            style = Tokens.BodyLarge,
                            color = Tokens.TextPrimary,
                            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                }
            }
            if (canBrowseEpisodes) {
                item(key = VOD_EPISODES_BTN_ID) {
                    OsFocusable(id = VOD_EPISODES_BTN_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onOpenEpisodes) { _ ->
                        Text(
                            "Episodes",
                            style = Tokens.BodyLarge,
                            color = Tokens.TextPrimary,
                            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                }
            }
            if (nextEpisode != null) {
                item(key = VOD_NEXT_EPISODE_BTN_ID) {
                    val thumbUrl = PosterUrl.resolve(nextEpisode.posterUri, portalUrl)
                    OsFocusable(
                        id = VOD_NEXT_EPISODE_BTN_ID,
                        memory = memory,
                        variant = FocusVariant.CARD,
                        onSelect = { onPlayNextEpisode(nextEpisode) },
                    ) { _ ->
                        Row(
                            modifier = Modifier
                                .background(Tokens.Surface2, RoundedCornerShape(Radii.Sm))
                                .padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.S2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (thumbUrl != null) {
                                Poster(
                                    thumbUrl,
                                    Modifier
                                        .testTag(VOD_NEXT_THUMB_TAG)
                                        .size(width = 44.dp, height = 66.dp)
                                        .clip(RoundedCornerShape(Radii.Sm)),
                                    targetWidthPx = 140,
                                )
                            }
                            Column(
                                modifier = Modifier.widthIn(max = 280.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text("Next episode", style = Tokens.Body, color = Tokens.AccentPrimary, maxLines = 1)
                                Text(
                                    PortalText.decodeEntities(nextEpisode.subtitle ?: nextEpisode.title),
                                    style = Tokens.BodyLarge,
                                    color = Tokens.TextPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            item(key = VOD_QUICK_CLOSE_ID) {
                OsFocusable(id = VOD_QUICK_CLOSE_ID, memory = memory, variant = FocusVariant.BUTTON, onSelect = onClose) { _ ->
                    Text(
                        "Done",
                        style = Tokens.BodyLarge,
                        color = Tokens.TextSecondary,
                        modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                    )
                }
            }
        }
    }
}

@Composable
private fun VodEpisodesOverlay(
    current: PlayTarget,
    browser: EpisodeBrowser,
    resume: ResumeStore,
    completedKeys: Set<String>,
    memory: FocusMemory,
    onSelectEpisode: (PlayTarget) -> Unit,
    onOpenShowDetail: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val parsedCurrent = remember(current.resumeKey) { NextEpisodeLogic.parseKey(current.resumeKey) }
    val showId = parsedCurrent?.first ?: current.titleId
    val currentSeasonId = parsedCurrent?.second
    val currentEpisodeId = parsedCurrent?.third

    var seasons by remember(showId) { mutableStateOf<List<VodItem>?>(null) }
    var seasonsError by remember(showId) { mutableStateOf<String?>(null) }
    var selectedSeasonIdx by remember(showId) { mutableIntStateOf(0) }
    var episodes by remember(showId) { mutableStateOf<List<VodItem>?>(null) }
    var episodesError by remember(showId) { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var resolveError by remember { mutableStateOf<String?>(null) }
    var focusedInitialEpisode by remember(showId) { mutableStateOf(false) }
    val episodeListState = rememberLazyListState()

    LaunchedEffect(showId) {
        when (val r = withContext(Dispatchers.IO) { browser.seasons(showId, current.historyTitle) }) {
            is CatalogResult.Ok -> {
                seasons = r.value
                selectedSeasonIdx = r.value.indexOfFirst { it.id == currentSeasonId }.coerceAtLeast(0)
            }
            is CatalogResult.Failed -> seasonsError = r.message
        }
    }

    val selectedSeason = seasons?.getOrNull(selectedSeasonIdx)
    LaunchedEffect(showId, selectedSeason?.id) {
        val season = selectedSeason ?: return@LaunchedEffect
        episodes = null
        episodesError = null
        resolveError = null
        when (val r = withContext(Dispatchers.IO) { browser.episodes(showId, current.historyTitle, season) }) {
            is CatalogResult.Ok -> episodes = r.value
            is CatalogResult.Failed -> episodesError = r.message
        }
    }

    LaunchedEffect(episodes, selectedSeason?.id) {
        val eps = episodes ?: return@LaunchedEffect
        if (focusedInitialEpisode || eps.isEmpty()) return@LaunchedEffect
        val curIdx = if (selectedSeason?.id == currentSeasonId) {
            eps.indexOfFirst { it.id == currentEpisodeId }.coerceAtLeast(0)
        } else 0
        episodeListState.scrollToItem((curIdx - 2).coerceAtLeast(0))
        val targetId = vodOverlayEpisodeId(curIdx)
        repeat(10) {
            withFrameNanos { }
            if (memory.tryFocus(targetId)) {
                focusedInitialEpisode = true
                return@LaunchedEffect
            }
        }
        focusedInitialEpisode = true
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (memory.focusedId?.startsWith("vod-ov-") != true) {
            if (onOpenShowDetail != null) memory.tryFocus(VOD_OPEN_SHOW_PAGE_ID)
        }
    }

    Box(
        modifier = Modifier
            .testTag(VOD_EPISODES_OVERLAY_TAG)
            .fillMaxSize()
            .trapFocus(memory)
            .background(Tokens.BgCanvas.copy(alpha = 0.88f))
            .onPreviewKeyEvent { e ->
                if (e.key == Key.Back) {
                    if (e.type == KeyEventType.KeyUp) onClose()
                    true
                } else false
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(980.dp)
                .heightIn(max = 760.dp)
                .background(Tokens.Surface1, RoundedCornerShape(Radii.Lg))
                .padding(Spacing.S3),
            verticalArrangement = Arrangement.spacedBy(Spacing.S2),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.S2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    PortalText.decodeEntities(current.historyTitle),
                    style = Tokens.TitleMedium,
                    color = Tokens.TextPrimary,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (onOpenShowDetail != null) {
                    OsFocusable(
                        id = VOD_OPEN_SHOW_PAGE_ID,
                        memory = memory,
                        variant = FocusVariant.BUTTON,
                        onSelect = onOpenShowDetail,
                    ) { _ ->
                        Text(
                            "Show page",
                            style = Tokens.BodyLarge,
                            color = Tokens.TextPrimary,
                            modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                        )
                    }
                }
            }

            val currentSeasonsError = seasonsError
            val currentSeasons = seasons
            val currentResolveError = resolveError
            val currentEpisodesError = episodesError
            val currentEpisodes = episodes

            when {
                currentSeasonsError != null -> Text(currentSeasonsError, style = Tokens.BodyLarge, color = Tokens.StatusError)
                currentSeasons == null -> Text("Loading seasons…", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                currentSeasons.isEmpty() -> Text("No seasons.", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                else -> {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.S1),
                        modifier = Modifier.keepHorizontalFocus(memory, vodOverlaySeasonId(selectedSeasonIdx)),
                    ) {
                        itemsIndexed(currentSeasons, key = { _, s -> s.id }) { idx, season ->
                            OsFocusable(
                                id = vodOverlaySeasonId(idx),
                                memory = memory,
                                variant = FocusVariant.TAB,
                                onSelect = {
                                    if (selectedSeasonIdx != idx) {
                                        selectedSeasonIdx = idx
                                    }
                                },
                            ) { _ ->
                                Text(
                                    PortalText.decodeEntities(season.name),
                                    style = Tokens.BodyLarge,
                                    color = if (idx == selectedSeasonIdx) Tokens.AccentPrimary else Tokens.TextPrimary,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = Spacing.S2, vertical = Spacing.S1),
                                )
                            }
                        }
                    }

                    if (resolving) {
                        Text("Loading…", style = Tokens.Body, color = Tokens.TextSecondary)
                    } else if (currentResolveError != null) {
                        Text(currentResolveError, style = Tokens.Body, color = Tokens.StatusError)
                    }

                    when {
                        currentEpisodesError != null -> Text(currentEpisodesError, style = Tokens.BodyLarge, color = Tokens.StatusError)
                        currentEpisodes == null -> Text("Loading episodes…", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                        currentEpisodes.isEmpty() -> Text("No episodes in this season.", style = Tokens.BodyLarge, color = Tokens.TextSecondary)
                        else -> LazyColumn(
                            state = episodeListState,
                            verticalArrangement = Arrangement.spacedBy(Spacing.S1),
                            modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                        ) {
                            itemsIndexed(currentEpisodes, key = { _, ep -> ep.id }) { idx, ep ->
                                val season = selectedSeason ?: return@itemsIndexed
                                val key = ResumeKeys.episode(showId, season.id, ep.id)
                                val isPlaying = key == current.resumeKey
                                val isWatched = key in completedKeys
                                val saved = resume.get(key)
                                OsFocusable(
                                    id = vodOverlayEpisodeId(idx),
                                    memory = memory,
                                    variant = FocusVariant.ROW,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (idx == 0) {
                                                Modifier.focusProperties {
                                                    up = memory.requesterFor(vodOverlaySeasonId(selectedSeasonIdx))
                                                }
                                            } else Modifier,
                                        ),
                                    onSelect = {
                                        if (isPlaying) {
                                            onClose()
                                        } else if (!resolving) {
                                            resolving = true
                                            resolveError = null
                                            scope.launch {
                                                when (val r = withContext(Dispatchers.IO) { browser.resolvePlayTarget(current, season, ep) }) {
                                                    is CatalogResult.Ok -> {
                                                        resolving = false
                                                        onSelectEpisode(r.value)
                                                    }
                                                    is CatalogResult.Failed -> {
                                                        resolving = false
                                                        resolveError = r.message
                                                    }
                                                }
                                            }
                                        }
                                    },
                                ) { _ ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = Spacing.S2, vertical = Spacing.S1 + 2.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            PortalText.decodeEntities(ep.name),
                                            style = Tokens.BodyLarge,
                                            color = if (isPlaying) Tokens.AccentPrimary else Tokens.TextPrimary,
                                            maxLines = 1,
                                            modifier = Modifier.weight(1f),
                                        )
                                        when {
                                            isPlaying -> Text("Playing", style = Tokens.Mono, color = Tokens.AccentPrimary, maxLines = 1)
                                            isWatched -> Text("Watched", style = Tokens.Mono, color = Tokens.StatusSuccess, maxLines = 1)
                                            saved != null -> Text("Resume ${TimeText.format(saved)}", style = Tokens.Mono, color = Tokens.AccentPrimary, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressBar(position: Long, duration: Long, isEpisode: Boolean = false, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(Spacing.SafeHorizontal, Spacing.SafeVertical).background(Tokens.BgCanvas.copy(alpha = 0.7f)).padding(Spacing.S2),
        verticalArrangement = Arrangement.spacedBy(Spacing.S1),
    ) {
        // The position bar with a marker, so it is clear where in the title the viewer is (and where a skip will land).
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(20.dp)) {
            val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(8.dp).background(Tokens.Surface3)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Tokens.AccentPrimary))
            }
            Box(
                Modifier.align(Alignment.CenterStart).offset(x = (maxWidth * fraction - 10.dp).coerceAtLeast(0.dp)).size(20.dp)
                    .background(Tokens.TextPrimary, androidx.compose.foundation.shape.CircleShape),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(TimeText.format(position), style = Tokens.Mono, color = Tokens.TextPrimary)
            Text(
                if (isEpisode) "Left / Right: skip · Down: controls & episodes · Menu: audio & subtitles"
                else "Left / Right: skip · Down: speed & timer · Menu: audio & subtitles",
                style = Tokens.Body,
                color = Tokens.TextSecondary,
            )
            Text(if (duration > 0) "-" + TimeText.format((duration - position).coerceAtLeast(0)) + "  of  " + TimeText.format(duration) else "", style = Tokens.Mono, color = Tokens.TextSecondary)
        }
    }
}

@Composable
private fun BoxScope.Status(text: String) {
    Text(
        text, style = Tokens.BodyLarge, color = Tokens.TextPrimary,
        modifier = Modifier.align(Alignment.Center).background(Tokens.BgCanvas.copy(alpha = 0.7f)).padding(Spacing.S2),
    )
}
