package com.opencloudgaming.opennow

/** One instance per test transport, retained across decoder restarts. No frame payloads
 * or identifiers are logged. Cumulative values allow lost log lines to be skipped. */
internal class NvstVideoPipeline(fps: Int) {
    // Optional device-test probe. Timing only, no media or session identifiers.
    var renderProbe: ((targetNs: Long, predictedNs: Long, renderedNs: Long) -> Unit)? = null
    @Volatile var hevcInput: HevcPrecision? = null
    @Volatile var audioReport: String? = null
    @Volatile var lastQueueRestart: String? = null
    @Volatile var codecOutput = "outputBits=unknown"

    enum class Count {
        incoming, discontinuity, keyWait, accepted, rejected, queued, output, decoded,
        texture, submitted, discarded, rendered, stale, flushed, starts, unmatched,
        ptsGaps, arrivalGaps, outputGaps, targetGaps, renderGaps, immediate, listenerError,
        vsyncMatched, vsyncEarly, vsyncLate, vsyncUnmatched, vsyncAdjusted, vsyncRawLate, extendedLead, shortLead, sharedSlots,
        callbackWaitUs, inputCallUs, outputWithLaterInput, boostStarts, boostReapplies, bufferIdrs, bufferRestarts,
        retiredInputs, queueRestarts,
        cadencePairs, cadenceResets, rtpSpanUs, arrivalSpanUs, slowRtp, slowArrival,
        slowBoth, arrivalSlipUs, tightReleases, lateTightReleases, queueLimitHits,
        lateSteadyCadence, lateWithGap, renderOutOfOrder
    }

    // Written and consumed on the NVST video handoff thread.
    var requestBufferingIdr = false

    private val counts = LongArray(Count.entries.size)
    // A 52 Hz source has 19.2 ms spacing, below the existing 25 ms gap threshold.
    private val slowNs = 1_100_000_000L / fps.coerceAtLeast(1)
    private val gapNs = 1_500_000_000L / fps.coerceAtLeast(1)
    private val last = LongArray(Count.entries.size) { Long.MIN_VALUE }
    private val startNs = System.nanoTime()
    private var queueNs = 0L
    private var codecNs = 0L
    private var leadNs = 0L
    private var previousVsyncNs = 0L
    private var maxQueueNs = 0L
    private var maxCodecNs = 0L

    @Synchronized fun count(stage: Count, n: Int = 1) {
        counts[stage.ordinal] += n.toLong()
    }

    // Compare only timestamps from the same clock. RTP and device time have
    // unrelated origins, and the RTP timestamp can wrap.
    private fun spacing(stage: Count, timeNs: Long) {
        val previous = last[stage.ordinal]
        if (previous != Long.MIN_VALUE && timeNs - previous > gapNs) counts[stage.ordinal]++
        last[stage.ordinal] = timeNs
    }

    @Synchronized fun incoming(ptsNs: Long, contiguous: Boolean, nowNs: Long = System.nanoTime()) {
        counts[Count.incoming.ordinal]++
        if (!contiguous) counts[Count.discontinuity.ordinal]++
        val priorPts = last[Count.ptsGaps.ordinal]
        if (priorPts != Long.MIN_VALUE) {
            val media = ptsNs - priorPts
            val arrival = nowNs - last[Count.arrivalGaps.ordinal]
            // Only compare paired deltas. Skip timestamp wraps, resets and
            // discontinuities rather than treating them as network delays.
            if (contiguous && media in 1L..1_000_000_000L && arrival in 0L..1_000_000_000L) {
                counts[Count.cadencePairs.ordinal]++
                counts[Count.rtpSpanUs.ordinal] += media / 1000
                counts[Count.arrivalSpanUs.ordinal] += arrival / 1000
                counts[Count.arrivalSlipUs.ordinal] += (arrival - media).coerceAtLeast(0L) / 1000
                if (media > slowNs) counts[Count.slowRtp.ordinal]++
                if (arrival > slowNs) counts[Count.slowArrival.ordinal]++
                if (media > slowNs && arrival > slowNs) counts[Count.slowBoth.ordinal]++
            } else counts[Count.cadenceResets.ordinal]++
        }
        spacing(Count.ptsGaps, ptsNs)
        spacing(Count.arrivalGaps, nowNs)
    }

    @Synchronized fun queued(waitNs: Long, inputCallNs: Long = 0L) {
        counts[Count.inputCallUs.ordinal] += inputCallNs.coerceAtLeast(0L) / 1000
        counts[Count.queued.ordinal]++
        queueNs += waitNs
        maxQueueNs = maxOf(maxQueueNs, waitNs)
    }

    @Synchronized fun output(inputNs: Long, nowNs: Long = System.nanoTime(),
        callbackNs: Long = nowNs, laterInputQueued: Boolean = false) {
        // Keep codecUs comparable to earlier builds. These sub-intervals
        // are already included in the measured queue-to-output duration.
        counts[Count.callbackWaitUs.ordinal] += (nowNs - callbackNs).coerceAtLeast(0L) / 1000
        if (laterInputQueued) counts[Count.outputWithLaterInput.ordinal]++
        counts[Count.output.ordinal]++
        val duration = nowNs - inputNs
        codecNs += duration
        maxCodecNs = maxOf(maxCodecNs, duration)
        spacing(Count.outputGaps, nowNs)
    }

    @Synchronized fun submitted(targetNs: Long, nowNs: Long, periodNs: Long = 0L, vsyncNs: Long = 0L) {
        if (periodNs > 0 && vsyncNs > 0) {
            if (targetNs - nowNs < periodNs) counts[Count.shortLead.ordinal]++
            if (previousVsyncNs > 0 && kotlin.math.abs(vsyncNs - previousVsyncNs) < periodNs / 2) {
                counts[Count.sharedSlots.ordinal]++
            }
        }
        previousVsyncNs = vsyncNs
        counts[Count.submitted.ordinal]++
        if (targetNs <= nowNs) counts[Count.immediate.ordinal]++
        leadNs += (targetNs - nowNs).coerceAtLeast(0)
        spacing(Count.targetGaps, targetNs)
    }

    // MediaCodec callbacks can be batched or omitted. Actual displayed FPS is
    // measured separately from the SurfaceFlinger presentation timestamps.
    @Synchronized fun rendered(timeNs: Long) {
        counts[Count.rendered.ordinal]++
        spacing(Count.renderGaps, timeNs)
    }

    fun report(network: NvstNetworkMetrics): String {
        val row = synchronized(this) {
            val values = counts.copyOf(counts.size + 6)
            val i = counts.size
            values[i] = System.nanoTime()
            values[i + 1] = queueNs
            values[i + 2] = codecNs
            values[i + 3] = leadNs
            values[i + 4] = maxQueueNs
            values[i + 5] = maxCodecNs
            maxQueueNs = 0
            maxCodecNs = 0
            values
        }
        return buildString {
            val i = Count.entries.size
            append("sessionNs=$startNs timeNs=${row[i]}")
            lastQueueRestart?.let { append(" lastQueueRestart=$it") }
            network.pipeline?.let {
                append(" expected=${it.expected} packets=${it.received} assembled=${it.assembled}")
                append(" backpressure=${it.backpressure} recoveries=${it.recoveries}")
            }
            network.arrival?.let {
                append(" nativeFrames=${it.samples} firstPacketGaps=${it.firstGaps} assemblyGaps=${it.assemblyGaps}")
                append(" assemblyUs=${it.assemblyUs} handoffUs=${it.handoffUs} handoffOver4ms=${it.slowHandoffs}")
            }
            for (key in Count.entries) append(" ${key.name}=${row[key.ordinal]}")
            append(" queueUs=${row[i+1]/1000} codecUs=${row[i+2]/1000} leadUs=${row[i+3]/1000}")
            append(" maxQueueUs=${row[i+4]/1000} maxCodecUs=${row[i+5]/1000}")
            audioReport?.let { append(" $it") }
            hevcInput?.let {
                append(" spsLuma=${it.luma} spsChroma=${it.chroma} spsChromaIdc=${it.chromaFormatIdc}")
            }
            append(" $codecOutput")
            append(" jitterMs=${network.jitterMs} lossPct=${network.lossPct} pingMs=${network.pingMs}")
        }
    }
}

/** Per-codec window. Vendor callbacks may arrive in batches, out of order or
 * never. Match by codec PTS and expire old observations without retaining frames. */
internal class SurfaceRenderTiming(
    private val trace: NvstVideoPipeline,
    fps: Int,
    model: String = "",
    sdk: Int = 0,
    codec: String = "",
) {
    // On this Fire TV, matching release timestamps to SurfaceFlinger showed
    // ~33.7 ms of extra MediaCodec render time at 59.94 Hz. A fixed two-tick
    // correction keeps genuine extra-refresh misses visible. Never adjust release.
    private val delayedReport = model == "AFTKRT" && sdk == 30 && fps == 60 &&
        codec.equals("OMX.MTK.VIDEO.DECODER.HEVC", ignoreCase = true)
    private val toleranceNs = 500_000_000L / fps.coerceAtLeast(1)
    // Render callbacks run on the telemetry thread. Only publish a bounded
    // hint to the codec thread, never hold the timing lock during release.
    @Volatile var releaseAdvanceNs = 0L
        private set
    private var lastFeedbackPts = Long.MIN_VALUE
    private var lastExpected = 0L
    private var lastPresented = 0L
    private var lastLate = false

    // A persistent one-tick offset is different from a new missed refresh.
    // Keep the original late counter comparable across builds. Only a new
    // miss should increase the advance. Use render timestamps, not arrival
    // times of vendor callbacks, which may be batched.
    private fun feedback(ptsUs: Long, predicted: Long, rendered: Long, offset: Long, late: Boolean) {
        if (ptsUs <= lastFeedbackPts) {
            trace.count(NvstVideoPipeline.Count.renderOutOfOrder)
            return
        }
        lastFeedbackPts = ptsUs
        if (offset == 0L) {
            lastExpected = 0L
            lastLate = false
            releaseAdvanceNs = 0L
            return
        }
        val period = offset / 2
        val elapsed = rendered - lastPresented
        val consecutive = lastExpected != 0L &&
            kotlin.math.abs(predicted - lastExpected - period) < period / 4
        val steady = late && lastLate && consecutive && kotlin.math.abs(elapsed - period) < period / 4
        if (steady) trace.count(NvstVideoPipeline.Count.lateSteadyCadence)
        if (late && lastExpected != 0L && elapsed > period * 3 / 2)
            trace.count(NvstVideoPipeline.Count.lateWithGap)
        releaseAdvanceNs = if (late && !steady) minOf(1_000_000L, releaseAdvanceNs + 250_000L)
            else maxOf(0L, releaseAdvanceNs - 50_000L)
        lastPresented = rendered
        lastExpected = predicted
        lastLate = late
    }

    private val pts = LongArray(64)
    private val offsets = LongArray(pts.size)
    private val expected = LongArray(pts.size)
    private val targets = LongArray(pts.size)
    private val tight = BooleanArray(pts.size)
    private var cursor = 0

    @Synchronized fun schedule(ptsUs: Long, vsyncNs: Long, targetNs: Long = 0L, periodNs: Long = 0L, nowNs: Long = 0L) {
        tight[cursor] = nowNs > 0 && periodNs > 0 && vsyncNs > 0 && vsyncNs - nowNs < periodNs * 3 / 2
        // Use the refresh in effect at submission, even for batched callbacks.
        offsets[cursor] = if (delayedReport && periodNs in 16_680_000L..16_687_000L) 2 * periodNs else 0L
        targets[cursor] = targetNs
        pts[cursor] = ptsUs
        expected[cursor] = vsyncNs
        cursor = (cursor + 1) % pts.size
    }

    @Synchronized fun rendered(ptsUs: Long, timeNs: Long) {
        trace.rendered(timeNs)
        for (offset in 1..pts.size) {
            val index = (cursor + pts.size - offset) % pts.size
            if (pts[index] != ptsUs || expected[index] == 0L) continue
            trace.renderProbe?.invoke(targets[index], expected[index], timeNs)
            val rawDelta = timeNs - expected[index]
            val offset = offsets[index]
            val delta = rawDelta - offset
            if (delayedReport) feedback(ptsUs, expected[index], timeNs, offset, delta > toleranceNs)
            if (rawDelta > toleranceNs) trace.count(NvstVideoPipeline.Count.vsyncRawLate)
            if (offset != 0L) trace.count(NvstVideoPipeline.Count.vsyncAdjusted)
            expected[index] = 0L
            trace.count(NvstVideoPipeline.Count.vsyncMatched)
            if (tight[index]) {
                trace.count(NvstVideoPipeline.Count.tightReleases)
                if (delta > toleranceNs) trace.count(NvstVideoPipeline.Count.lateTightReleases)
            }
            if (delta > toleranceNs) trace.count(NvstVideoPipeline.Count.vsyncLate)
            if (delta < -toleranceNs) trace.count(NvstVideoPipeline.Count.vsyncEarly)
            return
        }
        trace.count(NvstVideoPipeline.Count.vsyncUnmatched)
    }
}
