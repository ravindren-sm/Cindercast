package io.github.ravindren_sm.openstream.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ravindren_sm.openstream.provider.HttpProbe
import io.github.ravindren_sm.openstream.provider.PortalSettings
import io.github.ravindren_sm.openstream.provider.RequestPacer
import io.github.ravindren_sm.openstream.provider.SessionManager
import io.github.ravindren_sm.openstream.provider.StalkerClient
import io.github.ravindren_sm.openstream.provider.StalkerIdentity
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Scheduling lane for [PortalSession] requests so user actions always jump ahead of background work. */
enum class PortalPriority { INTERACTIVE, BACKGROUND }

/**
 * Single-threaded serial executor backed by a [PriorityBlockingQueue]: guarantees one request at a time
 * while letting [PortalPriority.INTERACTIVE] tasks jump ahead of queued [PortalPriority.BACKGROUND] tasks.
 */
private class PrioritySerialExecutor {
    private class Task(
        val priority: PortalPriority,
        val seq: Long,
        val runBlock: () -> Unit,
    ) : Comparable<Task> {
        override fun compareTo(other: Task): Int {
            val p = priority.ordinal.compareTo(other.priority.ordinal)
            return if (p != 0) p else seq.compareTo(other.seq)
        }
    }

    private val queue = PriorityBlockingQueue<Task>()
    private val seq = AtomicLong(0L)
    private val closed = AtomicBoolean(false)
    private val worker = Thread({
        while (!closed.get() || queue.isNotEmpty()) {
            val task = try {
                queue.take()
            } catch (_: InterruptedException) {
                if (closed.get()) break else continue
            }
            if (closed.get()) break
            try { task.runBlock() } catch (_: Exception) { }
        }
    }, "portal-session").apply {
        isDaemon = true
        start()
    }

    fun execute(priority: PortalPriority, block: () -> Unit) {
        if (closed.get()) throw RejectedExecutionException("portal-session shut down")
        queue.put(Task(priority, seq.getAndIncrement(), block))
    }

    fun <T> submit(priority: PortalPriority, block: () -> T): Future<T> {
        val future = CompletableFuture<T>()
        execute(priority) {
            try { future.complete(block()) } catch (t: Throwable) { future.completeExceptionally(t) }
        }
        return future
    }

    fun shutdownNow() {
        closed.set(true)
        queue.clear()
        worker.interrupt()
    }
}

/** What the app shows about the portal connection. Messages are fixed text: no addresses, MACs or tokens. */
sealed interface SessionStatus {
    /** No portal configured, or the app is in the background. */
    data object Idle : SessionStatus
    data object Connecting : SessionStatus
    class Ready(val expiry: String?) : SessionStatus
    /** The last keep-alive got no usable answer; the session is retried at the next interval. */
    data object Degraded : SessionStatus
    class Failed(val message: String) : SessionStatus
}

/**
 * The app's one portal session: connects when the app is in the foreground and a portal is
 * configured, then sends the watchdog keep-alive every [SessionManager.WATCHDOG_INTERVAL_MILLIS]
 * (inside this portal's 180 s watchdog timeout). In the background it stops entirely, so a TV left
 * on the home screen does not hold the MAC's single session or poll the portal.
 *
 * All portal work runs on one background thread, so calls are serialized (the portal expects one
 * request at a time per device). [status] is Compose state and safe to read from the UI.
 * Nothing here is logged.
 */
class PortalSession(
    private val newManager: (PortalSettings) -> SessionManager = { defaultManager(it, PortalTransport.interceptors) },
    private val executor: ScheduledExecutorService? = null,
    private val intervalMillis: Long = SessionManager.WATCHDOG_INTERVAL_MILLIS,
) {
    private val priorityExecutor: PrioritySerialExecutor? = if (executor == null) PrioritySerialExecutor() else null
    private val timer: ScheduledExecutorService? = if (executor == null) {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "portal-watchdog-timer").apply { isDaemon = true } }
    } else null

    var status: SessionStatus by mutableStateOf(SessionStatus.Idle)
        private set

    // Touched only on the serial session thread.
    private var settings: PortalSettings? = null
    private var foreground = false
    private var manager: SessionManager? = null
    private var watchdog: Future<*>? = null

    private fun runSerial(priority: PortalPriority = PortalPriority.INTERACTIVE, block: () -> Unit) {
        try {
            if (priorityExecutor != null) priorityExecutor.execute(priority, block)
            else executor!!.execute(block)
        } catch (_: RejectedExecutionException) { }
    }

    /** Sets (or clears, with null) the portal to use. Replaces any session for a previous portal. */
    fun configure(settings: PortalSettings?) = runSerial(PortalPriority.INTERACTIVE) {
        this.settings = settings
        restart()
    }

    fun onForeground() = runSerial(PortalPriority.INTERACTIVE) { foreground = true; restart() }

    fun onBackground() = runSerial(PortalPriority.INTERACTIVE) { foreground = false; restart() }

    /**
     * Runs [block] on the session thread, so catalog calls stay serialized with the keep-alive (the
     * portal expects one request at a time per device), and waits for the answer. Blocking: call off
     * the main thread. Returns null if the session is not connected, the block threw, or the wait ran out.
     */
    fun <T : Any> withSession(timeoutMillis: Long = 30_000, block: (SessionManager) -> T): T? =
        withSession(PortalPriority.INTERACTIVE, timeoutMillis, block)

    fun <T : Any> withSession(priority: PortalPriority, timeoutMillis: Long = 30_000, block: (SessionManager) -> T): T? {
        val task = try {
            val work = {
                val m = manager
                if (m != null && m.state == SessionManager.State.READY) block(m) else null
            }
            if (priorityExecutor != null) priorityExecutor.submit(priority, work)
            else executor!!.submit(Callable<T?> { work() })
        } catch (_: RejectedExecutionException) {
            return null
        }
        return try { task.get(timeoutMillis, TimeUnit.MILLISECONDS) } catch (_: Exception) { task.cancel(false); null }
    }

    /** Stops the background thread for good (tests, process end). */
    fun shutdown() {
        watchdog?.cancel(false)
        timer?.shutdownNow()
        priorityExecutor?.shutdownNow()
        executor?.shutdownNow()
    }

    private fun restart() {
        watchdog?.cancel(false); watchdog = null
        manager = null
        val s = settings
        if (s == null || !foreground) { status = SessionStatus.Idle; return }
        status = SessionStatus.Connecting
        val m = try { newManager(s) } catch (e: Exception) { status = SessionStatus.Failed("Could not start the portal session."); return }
        manager = m
        if (m.start() == SessionManager.State.READY) {
            status = SessionStatus.Ready(m.accountExpiry?.take(10))
            val effectiveIntervalMs = m.watchdogTimeoutSeconds
                ?.takeIf { it >= 15 }
                ?.let { (it * 700L).coerceIn(15_000L, intervalMillis) }
                ?: intervalMillis
            watchdog = if (timer != null) {
                timer.scheduleWithFixedDelay(
                    { runSerial(PortalPriority.BACKGROUND) { tick(m) } },
                    effectiveIntervalMs, effectiveIntervalMs, TimeUnit.MILLISECONDS,
                )
            } else {
                executor!!.scheduleWithFixedDelay({ tick(m) }, effectiveIntervalMs, effectiveIntervalMs, TimeUnit.MILLISECONDS)
            }
        } else {
            status = SessionStatus.Failed(ConnectionTester.friendly(m.failure))
        }
    }

    private fun tick(m: SessionManager) {
        if (manager !== m) return
        val result = try { m.keepAlive() } catch (e: Exception) { null }
        status = when {
            m.state == SessionManager.State.FAILED -> SessionStatus.Failed(ConnectionTester.friendly(m.failure))
            result?.ok == true -> SessionStatus.Ready(m.accountExpiry?.take(10))
            else -> SessionStatus.Degraded
        }
    }

    companion object {
        private fun defaultManager(s: PortalSettings, interceptors: List<okhttp3.Interceptor>) =
            SessionManager(
                StalkerClient(
                    s.portalUrl, s.mac,
                    HttpProbe(RequestPacer(), 1_000_000, interceptors),
                    StalkerIdentity.HONEST,
                    s.serial, s.deviceId,
                    s.deviceId2, s.stbType, s.signature,
                ),
            )
    }
}
