package io.github.ravindren_sm.openstream.data

import java.util.concurrent.atomic.AtomicLong

/** Tracks recent user portal activity so background indexing/sports scans yield to interactive Search/Browse/Zap. */
class PortalActivityGate(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val lastInteractiveAt = AtomicLong(0L)

    fun markInteractive() { lastInteractiveAt.set(nowMillis()) }

    fun isQuiet(): Boolean {
        val last = lastInteractiveAt.get()
        return last == 0L || (nowMillis() - last) >= cooldownMs
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 10_000L
    }
}
