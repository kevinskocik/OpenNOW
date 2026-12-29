package com.opencloudgaming.opennow

/** Owned by the audio worker. Only an immutable, cumulative report crosses threads. */
internal class NvstAudioTiming {
    private var previousWorkerNs = Long.MIN_VALUE
    private var previousPacketNs = Long.MIN_VALUE
    private var previousPtsNs = Long.MIN_VALUE
    private var nextReportNs = Long.MIN_VALUE
    private var packets = 0L
    private var workerGaps = 0L
    var feedGaps = 0L
        private set
    private var ptsGaps = 0L
    private var discontinuities = 0L
    private var shortWrites = 0L
    private var writtenFrames = 0L
    private var slowWrites = 0L

    // The native worker ticks every 5 ms while idle. A gap across both packets
    // and ticks is different from a supply gap with uninterrupted worker ticks.
    fun observe(nowNs: Long, ptsNs: Long?, contiguous: Boolean = true): Boolean {
        if (previousWorkerNs != Long.MIN_VALUE && nowNs - previousWorkerNs > GAP_NS) workerGaps++
        previousWorkerNs = nowNs
        if (ptsNs != null) {
            packets++
            if (!contiguous) discontinuities++
            if (previousPacketNs != Long.MIN_VALUE && nowNs - previousPacketNs > GAP_NS) feedGaps++
            if (previousPtsNs != Long.MIN_VALUE && ptsNs - previousPtsNs > GAP_NS) ptsGaps++
            previousPacketNs = nowNs
            previousPtsNs = ptsNs
        }
        if (nowNs < nextReportNs) return false
        nextReportNs = nowNs + 1_000_000_000L
        return true
    }

    fun write(requested: Int, written: Int, durationNs: Long) {
        if (written < requested) shortWrites++
        if (durationNs > 5_000_000L) slowWrites++
        writtenFrames += written / 4
    }

    fun report(underruns: Int, droppedBytes: Long, droppedOpus: Long, peakPending: Int) =
        "audioPackets=$packets audioWorkerGaps=$workerGaps audioFeedGaps=$feedGaps " +
            "audioPtsGaps=$ptsGaps audioDiscontinuities=$discontinuities audioShortWrites=$shortWrites " +
            "audioWrittenFrames=$writtenFrames audioSlowWrites=$slowWrites audioUnderrunEvents=$underruns " +
            "audioDroppedBytes=$droppedBytes audioDroppedOpus=$droppedOpus audioPeakPendingBytes=$peakPending"

    private companion object {
        const val GAP_NS = 25_000_000L
    }
}

/** One sample per audio report. Allow bursts to refill the track without pausing playback. */
internal class NvstAudioReserve {
    private var lastUnderruns = -1
    private var lastGaps = 0L
    private var quietReports = 0
    private var extraFrames = 0

    // Reuse the existing device reserve before the pending PCM queue overflows.
    // Re-arm only after normal quiet-report decay has freed some capacity.
    fun expandForPressure(): Boolean {
        quietReports = 0
        if (extraFrames == MAX_EXTRA) return false
        extraFrames = MAX_EXTRA
        return true
    }

    fun update(underruns: Int, gaps: Long): Int {
        val starved = lastUnderruns >= 0 && underruns > lastUnderruns
        if (underruns >= 0) lastUnderruns = underruns
        val burst = gaps - lastGaps >= 3
        lastGaps = gaps
        if (starved || burst) {
            quietReports = 0
            extraFrames = if (starved) MAX_EXTRA else maxOf(extraFrames, MAX_EXTRA / 2)
        } else if (extraFrames > 0 && ++quietReports >= 5) {
            quietReports = 0
            extraFrames -= 240 // 5 ms at 48 kHz
        }
        return extraFrames
    }

    companion object {
        const val MAX_EXTRA = 960 // 20 ms
    }
}
