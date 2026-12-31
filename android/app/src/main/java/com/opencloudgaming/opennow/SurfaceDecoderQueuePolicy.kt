package com.opencloudgaming.opennow

/** Codec priming and WebRTC catch-up arrive in bursts, not at the negotiated frame interval. */
internal class SurfaceDecoderQueuePolicy(fps: Int, private val fireTvNvst: Boolean = false) {
    private val maximumFrames = maxOf(32, (fps.coerceAtLeast(1) + 1) / 2)
    // Fire TV's HEVC decoder can take longer than 32 frames to produce its first
    // picture. Allow the existing one-second startup window, still capped at 16 MiB.
    private val startupFrames = if (fireTvNvst) maxOf(maximumFrames, fps.coerceAtMost(60)) else maximumFrames
    private var firstOutputAtMs: Long? = null
    private var lastOutputAtMs: Long = 0
    private var latestOutputPtsUs = Long.MIN_VALUE
    private var recoveryAvailable = true
    private var outputsSinceReset = 0

    // Called under the decoder lock, alongside queue checks and codec resets.
    fun outputProduced(nowMs: Long, ptsUs: Long = Long.MIN_VALUE) {
        latestOutputPtsUs = maxOf(latestOutputPtsUs, ptsUs)
        if (firstOutputAtMs == null) firstOutputAtMs = nowMs
        lastOutputAtMs = nowMs
        if (!recoveryAvailable && ++outputsSinceReset >= RECOVERY_OUTPUTS) recoveryAvailable = true
    }

    fun reset() {
        latestOutputPtsUs = Long.MIN_VALUE
        firstOutputAtMs = null
        outputsSinceReset = 0
    }

    // A submitted frame can be skipped by the codec. Its metadata must not
    // trip the age watchdog after newer timestamps have already rendered.
    // Never apply this to pending input or to a decoder with stalled output.
    fun canRetireSubmitted(ptsUs: Long, queuedAtMs: Long, nowMs: Long): Boolean {
        val first = firstOutputAtMs ?: return false
        if (!fireTvNvst || ptsUs >= latestOutputPtsUs || nowMs - lastOutputAtMs !in 0L..RECENT_OUTPUT_MS)
            return false
        // Priming can skip old input. Retire only its tracking record while
        // newer output is flowing, before the tighter playback limits apply.
        val primingRecord = queuedAtMs <= first && nowMs - first in 0L..STARTUP_TIMEOUT_MS
        return nowMs - queuedAtMs > if (primingRecord) ACTIVE_TIMEOUT_MS else FIRE_TV_MAX_AGE_MS
    }

    // Keep the budget across codec resets. A broken decoder must not loop on IDRs.
    fun takeDirectRecovery(): Boolean {
        if (!fireTvNvst || firstOutputAtMs == null || !recoveryAvailable) return false
        recoveryAvailable = false
        return true
    }

    // Drop only unsent delta chains left over from a slow first output. NVST
    // can request a new IDR while MediaCodec drains its already submitted frames.
    fun staleStartupQueue(oldestPendingMs: Long, nowMs: Long): Boolean {
        val first = firstOutputAtMs ?: return false
        return fireTvNvst && nowMs - first < STARTUP_TIMEOUT_MS &&
            nowMs - oldestPendingMs >= 120L
    }

    // Count both queued codec input and unsent frames. Preserve priming and
    // the independent stall watchdog, even when an input slot never returns.
    fun atPlaybackLimit(submitted: Int, pending: Int, nowMs: Long): Boolean {
        val first = firstOutputAtMs ?: return false
        return fireTvNvst && nowMs - first >= STARTUP_TIMEOUT_MS &&
            (pending >= 3 || submitted + pending >= 6)
    }

    fun failure(inFlightFrames: Int, queuedBytes: Long, oldestAgeMs: Long, nowMs: Long): String? {
        val firstOutput = firstOutputAtMs
        val priming = firstOutput == null
        val warming = firstOutput == null || nowMs - firstOutput < STARTUP_TIMEOUT_MS
        val limit = if (warming) startupFrames else maximumFrames
        // A few frames can remain inside the HEVC decoder during an input gap.
        // Allow another input to unblock it, but bound both silence and frame age.
        val activeFireTv = fireTvNvst && !warming
        val timeoutMs = when {
            priming -> STARTUP_TIMEOUT_MS
            fireTvNvst -> FIRE_TV_SILENCE_MS
            else -> ACTIVE_TIMEOUT_MS
        }
        val stalledAgeMs = when {
            firstOutput == null -> oldestAgeMs
            fireTvNvst -> minOf(oldestAgeMs, nowMs - lastOutputAtMs)
            else -> minOf(oldestAgeMs, (nowMs - firstOutput).coerceAtLeast(0))
        }
        return when {
            queuedBytes > MAX_QUEUED_BYTES -> "surface queue memory limit bytes=$queuedBytes"
            inFlightFrames >= limit -> "surface queue frame limit frames=$inFlightFrames limit=$limit"
            inFlightFrames > 0 && (stalledAgeMs > timeoutMs || (activeFireTv && oldestAgeMs > FIRE_TV_MAX_AGE_MS)) ->
                "surface queue stalled ageMs=$oldestAgeMs priming=$priming frames=$inFlightFrames"
            else -> null
        }
    }

    private companion object {
        const val MAX_QUEUED_BYTES = 16L * 1024 * 1024
        const val STARTUP_TIMEOUT_MS = 1000L
        const val ACTIVE_TIMEOUT_MS = 250L
        const val FIRE_TV_SILENCE_MS = 500L
        const val FIRE_TV_MAX_AGE_MS = 750L
        const val RECENT_OUTPUT_MS = 100L
        const val RECOVERY_OUTPUTS = 120
    }
}
