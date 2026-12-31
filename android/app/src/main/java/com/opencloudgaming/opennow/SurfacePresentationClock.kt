package com.opencloudgaming.opennow

internal enum class SurfacePresentationMode {
    Immediate,
    MediaCadence,
    DisplaySync,
    AdaptiveDisplaySync,
    BufferedDisplaySync,
    ResponsiveDisplaySync,
    LowLatencyDisplaySync,
    FireTvAdaptive;

    // Both paced profiles retain compact buffers, boost and the same codec priority.
    val lowLatencyDecoder: Boolean get() = this == LowLatencyDisplaySync || this == FireTvAdaptive
    val immediateRelease: Boolean get() = this == Immediate

    val responsive: Boolean get() = this == ResponsiveDisplaySync || lowLatencyDecoder

    val buffered: Boolean get() = this == BufferedDisplaySync || responsive
    val adaptive: Boolean get() = this == AdaptiveDisplaySync || buffered
}

internal fun fireTvPresentationMode(fps: Int, testProfile: Boolean, model: String): SurfacePresentationMode = when {
    !testProfile || fps != 60 -> SurfacePresentationMode.DisplaySync
    model == "AFTKRT" -> SurfacePresentationMode.FireTvAdaptive
    else -> SurfacePresentationMode.ResponsiveDisplaySync
}

internal data class DisplayRefresh(val vsyncNs: Long, val periodNs: Long)

/** WebRTC paces its sink callbacks; a direct NVST decoder needs its own bounded media clock. */
internal class SurfacePresentationClock(
    fps: Int,
    private val mode: SurfacePresentationMode = SurfacePresentationMode.MediaCadence,
    private val fireTvNvst: Boolean = false,
) {
    private val frameNs = 1_000_000_000L / fps.coerceAtLeast(1)
    private var mediaAnchorNs = 0L
    private var localAnchorNs = 0L
    private var lastMediaNs: Long? = null
    private var lastSlotNs = Long.MIN_VALUE
    private var lastPeriodNs = 0L

    private val adaptive = mode.adaptive
    private val buffered = mode.buffered
    private val lowLatency = mode.lowLatencyDecoder
    private var reserveUntilNs = 0L
    private var lastTightSlotNs = 0L
    private var shortLeadFrames = 0
    private var lastCallbackNs = 0L
    private var previousAdvanceNs = 0L
    private var lastTargetNs = 0L
    private var jitterNs = 0L
    var expectedVsyncNs = 0L
        private set

    fun next(mediaNs: Long, nowNs: Long, refresh: DisplayRefresh? = null, advanceNs: Long = 0L): Long {
        if (mode.immediateRelease) return nowNs
        if (adaptive || mode == SurfacePresentationMode.DisplaySync) {
            // One frame per refresh, including the 60 fps / 59.94 Hz pairing.
            // Keep media pacing for mismatched displays and stale vsync samples.
            if (refresh != null && refresh.periodNs in (frameNs - frameNs / 100)..(frameNs + frameNs / 100)
                && nowNs - refresh.vsyncNs in 0L..1_500_000_000L) {
                return displayTarget(mediaNs, nowNs, refresh, advanceNs)
            }
            if (lastPeriodNs != 0L) reset()
        }
        val previous = lastMediaNs
        val target = localAnchorNs + (mediaNs - mediaAnchorNs)
        // A slightly late Fire TV callback can still make the next refresh.
        // Present immediately and keep the original timeline for the next frame.
        // Re-anchoring here would add a full extra interval after a small miss.
        if (fireTvNvst && previous != null && mediaNs > previous &&
            target < nowNs && nowNs - target <= frameNs / 2) {
            lastMediaNs = mediaNs
            return nowNs
        }
        // One frame of headroom absorbs callback jitter. A pause or a backward timestamp
        // starts a fresh timeline rather than building a queue.
        val reset = previous == null || mediaNs <= previous || target < nowNs
        lastMediaNs = mediaNs
        if (reset) {
            mediaAnchorNs = mediaNs
            localAnchorNs = nowNs + frameNs
            return localAnchorNs
        }
        if (target - nowNs > 2 * frameNs) {
            // A catch-up burst must not move presentation backwards from two frames ahead
            // to one frame ahead. Clamp the newest frame to the same bounded horizon,
            // allowing the Surface to replace stale scheduled output without sawtooth pacing.
            mediaAnchorNs = mediaNs
            localAnchorNs = nowNs + 2 * frameNs
            return localAnchorNs
        }
        return target
    }

    // Keep the logical refresh grid for pacing. A distant midpoint must
    // not force a steady stream to accumulate another refresh of lead.
    private fun adaptiveRelease(slot: Long, now: Long, period: Long, advanceNs: Long): Long {
        // Allow short catch-up bursts to keep distinct timestamps. Pay down
        // excess lead by 1/8 refresh per regular frame, bounded at 1.5 ticks.
        val ceiling = (lastTargetNs + period * 7 / 8)
            .coerceIn(now + 18_000_000L, now + period * 3 / 2)
        val earliest = maxOf(now + period / 32, lastTargetNs, minOf(slot - period * 3 / 8, ceiling))
        val latest = maxOf(earliest, slot + period / 8)
        val reserve = minOf(jitterNs / 4, 1_000_000L)
        val lead = (period + reserve - advanceNs.coerceIn(0L, 1_000_000L))
            .coerceIn(16_000_000L, 18_000_000L)
        val wanted = (now + lead).coerceIn(earliest, latest)
        // If the slot is already tight, make the frame eligible earlier
        // instead of deferring by one refresh. Never cross a queued target.
        lastTargetNs = if (wanted - now in 8_000_000L..12_000_000L)
            maxOf(earliest, now + 7_500_000L) else wanted
        return lastTargetNs
    }

    private fun displayTarget(mediaNs: Long, nowNs: Long, refresh: DisplayRefresh, advanceNs: Long): Long {
        val period = refresh.periodNs
        val previous = lastMediaNs
        val restart = previous == null || mediaNs <= previous || mediaNs - previous > 3 * frameNs ||
            period != lastPeriodNs || (adaptive && nowNs - lastCallbackNs > 3 * period)
        lastMediaNs = mediaNs
        lastPeriodNs = period
        // Aim midway between refreshes so small phase errors do not move the
        // buffer into a neighboring slot. Start with at least half a period.
        val phase = refresh.vsyncNs - period / 2
        val next = phase + ((nowNs - phase) / period + 1) * period
        val deviation = nowNs - lastCallbackNs - period
        if (adaptive) {
            // Keep a decaying peak of callback jitter. Early output in a burst
            // needs extra runway too, even when the previous callback was on time.
            val peak = if (buffered) kotlin.math.abs(deviation).coerceAtMost(period * 3 / 4)
                else deviation.coerceIn(0L, period / 2)
            jitterNs = if (restart) 0L else maxOf(
                jitterNs - period / 60, peak
            )
            lastCallbackNs = nowNs
        }
        // Select an earlier *whole* refresh when callback timing is stable.
        // Allow a shorter runway on stable streams, with extra reserve for
        // late callbacks. Fire OS can miss a latch if lead falls below 10 ms.
        val floor = when {
            lowLatency -> period * 5 / 8 + minOf(period * 3 / 8, jitterNs * 2 / 3)
            mode.responsive -> period * 4 / 5 + minOf(period / 5, jitterNs / 2)
            buffered -> period
            else -> period / 2
        }
        // A delayed but contiguous frame is often followed by a catch-up
        // burst. After a real stall use the earlier midpoint only if the
        // latch is still at least one refresh away and the old slot is past.
        // Preserve startup, discontinuity and steady playback margins.
        val catchUp = fireTvNvst && lowLatency && previous != null &&
            mediaNs > previous && mediaNs - previous <= frameNs * 3 / 2 &&
            deviation >= period * 3 / 2 && lastSlotNs < nowNs &&
            next - nowNs > period / 2
        val initial = if (!catchUp && next - nowNs < floor) next + period else next
        var slot = initial
        if (restart) {
            reserveUntilNs = 0L
            shortLeadFrames = 0
            lastTightSlotNs = 0L
        }
        if (!restart) {
            val planned = lastSlotNs + period
            val measured = next + Math.round((planned - next).toDouble() / period) * period
            // Slew toward new Choreographer samples instead of applying a phase
            // jump to a single frame. Keep the old refresh grid on short bursts.
            val aligned = if (adaptive) planned + (measured - planned).coerceIn(-period / 32, period / 32)
                else measured
            // Keep the logical slot through a short burst. Clipping the release
            // timestamp must not shift all subsequent frames back one refresh.
            slot = if (buffered) bufferedSlot(aligned, initial, nowNs, period, floor, deviation) else when {
                aligned < nowNs - period / 2 -> next
                aligned > nowNs + 2 * period -> maxOf(aligned - period, lastSlotNs)
                else -> aligned
            }
        }
        lastSlotNs = slot
        if (!adaptive) return slot.coerceIn(nowNs, nowNs + period * 3 / 2)
        if (buffered) {
            expectedVsyncNs = slot + period / 2
            if (mode == SurfacePresentationMode.FireTvAdaptive) {
                return adaptiveRelease(slot, nowNs, period, advanceNs)
            }
            if (lowLatency) {
                // Make the buffer eligible earlier within its refresh interval.
                // Keep a phase guard on both sides and retain the logical slot
                // for the next frame. Never pull a burst ahead of queued work.
                // Late callbacks used to move the requested timestamp back
                // toward the midpoint just as the latch margin was shrinking.
                // After anchoring, keep at least 1/8 tick of advance (~2 ms
                // at 60 Hz), bounded by now and the previous release.
                // A late callback following an early one used to push the
                // release back by up to 3.5 ms. Limit this phase change to
                // 1/16 tick per frame without delaying any release or
                // changing the selected refresh.
                val minAdvance = if (restart) 0L else maxOf(period / 8, previousAdvanceNs - period / 16)
                val advance = (slot - nowNs - period).coerceIn(minAdvance, period / 3)
                val earliest = if (restart) nowNs else maxOf(nowNs, lastTargetNs)
                // Tight callbacks have less than one period to the midpoint.
                // Leave 1/6 tick between the previous refresh and eligibility.
                // Slew back over subsequent frames to avoid a sudden release
                // interval jump as callbacks alternate across the threshold.
                val releaseAdvance = when {
                    !fireTvNvst || restart -> advance
                    slot - nowNs < period -> period / 3
                    // Stable output near the midpoint can still miss the
                    // compositor latch. Move eligibility up by at most 1/16
                    // tick without changing the slot or buffering a frame.
                    kotlin.math.abs(deviation) <= period / 16 && slot - nowNs <= period + period / 32 ->
                        maxOf(advance, period * 3 / 16)
                    else -> advance
                }
                lastTargetNs = maxOf(earliest, slot - releaseAdvance)
                // A clipped release never used the full advance. Avoid carrying
                // a fictitious shift into the next frame after a stall.
                previousAdvanceNs = if (fireTvNvst) minOf(releaseAdvance, (slot - lastTargetNs).coerceAtLeast(0L))
                    else advance
                return lastTargetNs
            }
            return slot
        }
        val limit = nowNs + period * 3 / 2 + jitterNs
        val earliest = if (restart) nowNs else maxOf(nowNs, lastTargetNs)
        lastTargetNs = slot.coerceIn(earliest, maxOf(earliest, limit))
        expectedVsyncNs = slot + period / 2
        return lastTargetNs
    }

    private fun bufferedSlot(planned: Long, initial: Long, now: Long, period: Long, floor: Long, deviation: Long): Long {
        val lead = planned - now
        // A single late callback often has an early partner. Use the reserve
        // before adding a refresh, or each jitter spike would create a hitch.
        // A late/early pair raises the jitter floor for many callbacks.
        // Use that floor for startup, but don't skip a refresh after four
        // otherwise healthy callbacks just because the peak hasn't decayed.
        val recoveryFloor = if (lowLatency) period * 5 / 8 else floor
        shortLeadFrames = if (lead < recoveryFloor) shortLeadFrames + 1 else 0
        // Two marginal callbacks on a stable stream can add a tick that
        // has to be dropped again when reserve expires. Rebuild early only
        // for substantial jitter or less than half a tick of runway. The
        // four-frame check below still catches a sustained phase change.
        // The release midpoint precedes VSync by half a period. An isolated
        // callback just past it still has at least 7/16 tick to latch. Release
        // immediately instead of skipping a refresh and crowding the next one.
        // A second tight callback must use the normal recovery policy.
        if (lowLatency && shortLeadFrames == 1 && lead in -(period / 16)..0L) {
            return planned
        }
        val atRisk = lead < period / 2 || jitterNs >= period / 4
        if (lowLatency && lead < period * 3 / 5 && atRisk) {
            val recurring = lastTightSlotNs != 0L && now - lastTightSlotNs <= 30 * period
            lastTightSlotNs = now
            // If the next callback returns to cadence, the extra tick must
            // still fit. Otherwise we would immediately share a slot.
            val recoveredLead = lead + period + deviation.coerceAtLeast(0L)
            if (recurring && lead > 0L && now >= reserveUntilNs && recoveredLead <= period * 9 / 4) {
                reserveUntilNs = now + 60 * period
                lastTightSlotNs = 0L
                shortLeadFrames = 0
                return planned + period
            }
        }
        if (lead <= 0L || shortLeadFrames >= 4) {
            // An isolated output stall can miss the planned midpoint by
            // 3/8 to 1/2 tick. The next physical VSync still has a full
            // tick of runway. Avoid skipping two refreshes on this frame.
            val isolatedMiss = fireTvNvst && lowLatency && shortLeadFrames == 1 &&
                deviation > period && lead > -(period / 2) && lead < recoveryFloor - period
            shortLeadFrames = 0
            if (isolatedMiss) return planned + period
            // Use the same minimum runway as steady playback. Applying
            // the elevated startup floor after a stall skips an extra tick
            // even when one tick already restores enough latch time.
            if (lowLatency && lead in (recoveryFloor - period)..0L) return planned + period
            return initial
        }
        // Preserve whole refresh slots for catch-up frames. Bound the horizon
        // below three periods. Only a burst beyond that budget shares a slot.
        // Don't immediately discard the recovery slot on the early half of
        // a late/early pair. Release it after a second of stable callbacks.
        if (lowLatency && now < reserveUntilNs && jitterNs >= period * 2 / 5) {
            reserveUntilNs = now + 60 * period
        }
        val horizon = when {
            !lowLatency -> 2 * period + maxOf(period / 8, jitterNs)
            now < reserveUntilNs -> period * 9 / 4
            else -> period * 5 / 3 + maxOf(period / 16, jitterNs * 3 / 4)
        }
        // A single early callback can cross the decaying horizon even
        // though both adjacent frames fit. Keep the normal cadence within
        // the existing recovery cap, without starting a reserve interval.
        if (lowLatency && lead + deviation <= horizon && lead <= period * 9 / 4) {
            // A small early arrival can also cross the horizon. Absorb at
            // most 1/16 tick of overshoot on Fire TV. A sustained phase
            // shift fails the previous-lead check on the next callback.
            val smallCrossing = fireTvNvst && deviation < 0L &&
                lead <= horizon + period / 16
            if (deviation < -period / 8 || smallCrossing) return planned
        }
        return if (lead > horizon) lastSlotNs else planned
    }

    fun reset() {
        reserveUntilNs = 0L
        lastTightSlotNs = 0L
        shortLeadFrames = 0
        expectedVsyncNs = 0
        lastCallbackNs = 0
        jitterNs = 0
        previousAdvanceNs = 0
        lastTargetNs = 0
        lastMediaNs = null
        lastSlotNs = Long.MIN_VALUE
        lastPeriodNs = 0
    }
}
