package com.opencloudgaming.opennow

/** Boosted AFTKRT HEVC sessions only. Called under the surface decoder lock. */
internal class SurfaceBufferingPolicy {
    enum class Action { NONE, REAPPLY, REQUEST_IDR, RESTART }
    private var warmup = 60
    private var samples = 0
    private var delayed = 0
    private var badWindows = 0
    private var reapplied = false
    private var restartSpent = false
    private var waiting = 0

    // Clear observations across codec generations, retaining the decoder's retry budget.
    fun reset() {
        warmup = 60
        samples = 0
        delayed = 0
        badWindows = 0
        waiting = 0
    }

    fun output(elapsedNs: Long, newerInput: Boolean) {
        if (restartSpent || badWindows == 2) return
        if (warmup > 0) {
            warmup--
            return
        }
        if (newerInput && elapsedNs >= 20_000_000L) delayed++
        if (++samples == 60) {
            badWindows = if (delayed >= 54) badWindows + 1 else 0
            samples = 0
            delayed = 0
        }
    }

    fun input(keyframe: Boolean): Action {
        if (waiting > 0) {
            waiting--
            if (!keyframe) return Action.NONE
            waiting = 0
            return Action.RESTART
        }
        if (badWindows < 2) return Action.NONE
        reset()
        if (!reapplied) {
            reapplied = true
            return Action.REAPPLY
        }
        restartSpent = true
        if (keyframe) return Action.RESTART
        // Keep decoding deltas. A missing or very late IDR must not interrupt playback.
        waiting = 120
        return Action.REQUEST_IDR
    }
}
