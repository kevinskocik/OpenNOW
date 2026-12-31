package com.opencloudgaming.opennow

import org.junit.Assert.*
import org.junit.Test

class NvstVideoPipelineTest {
    @Test fun feedbackUsesCorrectedMatchesAndDecaysAfterOnTimeFrames() {
        val trace = NvstVideoPipeline(60)
        val timing = SurfaceRenderTiming(trace, 60, "AFTKRT", 30, "OMX.MTK.VIDEO.DECODER.HEVC")
        val p = 16_683_350L
        fun report(i: Long, extra: Long) {
            timing.schedule(i, i*p, periodNs = p)
            timing.rendered(i, (i + 2 + extra)*p)
        }
        report(1, 0)
        assertEquals(0L, timing.releaseAdvanceNs)
        report(2, 1)
        assertEquals(250_000L, timing.releaseAdvanceNs)
        timing.rendered(2, 12*p)
        assertEquals(250_000L, timing.releaseAdvanceNs)
        for (i in 3L..8L) report(i, 1)
        assertEquals(0L, timing.releaseAdvanceNs)
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        assertTrue(row, " vsyncLate=7 " in row)
        assertTrue(row, " lateSteadyCadence=6 lateWithGap=1 " in row)
        report(10, 1)
        report(9, 1)
        assertEquals(250_000L, timing.releaseAdvanceNs)
        assertTrue(" renderOutOfOrder=1 " in trace.report(parseNvstNetworkMetrics("1,0,32,0")))
        for (i in 11L..14L) report(i, i - 9)
        assertEquals(1_000_000L, timing.releaseAdvanceNs)
        for (i in 15L..35L) report(i, 0)
        assertEquals(0L, timing.releaseAdvanceNs)
    }

    @Test fun mediaAndArrivalSpansExcludeDiscontinuitiesAndWrap() {
        val trace = NvstVideoPipeline(60)
        trace.incoming(0, true, 0)
        trace.incoming(19_000_000, true, 19_000_000)
        trace.incoming(35_000_000, true, 40_000_000)
        trace.incoming(55_000_000, true, 56_000_000)
        trace.incoming(0, true, 70_000_000)
        trace.incoming(16_000_000, false, 90_000_000)
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        for (value in listOf("cadencePairs=3", "cadenceResets=2", "rtpSpanUs=55000",
            "arrivalSpanUs=56000", "slowRtp=2", "slowArrival=2", "slowBoth=1", "arrivalSlipUs=5000")) {
            assertTrue(row, " $value " in row)
        }
    }

    @Test fun tightMissCountersUseAdjustedRenderTime() {
        val trace = NvstVideoPipeline(60)
        val timing = SurfaceRenderTiming(trace, 60, "AFTKRT", 30, "OMX.MTK.VIDEO.DECODER.HEVC")
        val p = 16_683_350L
        for (i in 1L..2L) {
            timing.schedule(i, 4*p, 3*p, p, 3*p)
            timing.rendered(i, (5+i)*p)
        }
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        assertTrue(row, "tightReleases=2 lateTightReleases=1" in row)
    }

    @Test fun nativeArrivalCountersAreOptionalAndSeparateFromDecoderQueue() {
        val old = "0.1,0,20,0,123,123,5,0,0"
        val trace = NvstVideoPipeline(60)
        assertNull(parseNvstNetworkMetrics(old).arrival)
        assertNull(parseNvstNetworkMetrics("$old,5,1,2,-10,50,0").arrival)
        val row = trace.report(parseNvstNetworkMetrics("$old,5,1,2,3000,50,0"))
        assertTrue(row, "nativeFrames=5 firstPacketGaps=1 assemblyGaps=2 assemblyUs=3000 handoffUs=50 handoffOver4ms=0" in row)
    }

    @Test fun decoderSubIntervalsDoNotChangeQueueToOutputTiming() {
        val trace = NvstVideoPipeline(60)
        trace.queued(180_000, 90_000)
        trace.output(1_000_000, 30_000_000, callbackNs = 29_950_000, laterInputQueued = true)
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        for (counter in listOf("queueUs=180", "codecUs=29000", "callbackWaitUs=50",
            "inputCallUs=90", "outputWithLaterInput=1")) assertTrue(row, " $counter " in row)
    }

    @Test fun shortLeadAndSlotReuseAreCountedSeparately() {
        val trace = NvstVideoPipeline(60)
        val p = 16_683_350L
        trace.submitted(p, 0, p, p + p/2)
        trace.submitted(p, p/2, p, p + p/2)
        trace.submitted(2*p, p + 1, p, 2*p + p/2)
        trace.submitted(3*p, 3*p)
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        assertTrue(row, " shortLead=2 " in row && " sharedSlots=1 " in row)
    }

    @Test fun fireTvReportOffsetKeepsActualOneRefreshMissAndEarlyFrameVisible() {
        val trace = NvstVideoPipeline(60)
        val timing = SurfaceRenderTiming(trace, 60, "AFTKRT", 30, "OMX.MTK.VIDEO.DECODER.HEVC")
        val period = 16_683_350L
        for (id in 1L..3L) timing.schedule(id, id * period, periodNs = period)
        timing.schedule(4, 4 * period, periodNs = 16_666_667L)
        timing.rendered(1, period + 33_701_400L)
        timing.rendered(3, 6 * period)
        timing.rendered(2, 3 * period)
        timing.rendered(4, 6 * period)
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        for (key in listOf("vsyncMatched=4", "vsyncAdjusted=3", "vsyncRawLate=4", "vsyncLate=2", "vsyncEarly=1")) {
            assertTrue(row, " $key " in row)
        }
    }

    @Test fun otherDevicesAndCodecsRetainRawTiming() {
        val trace = NvstVideoPipeline(60)
        val codec = "OMX.MTK.VIDEO.DECODER.HEVC"
        for (timing in listOf(SurfaceRenderTiming(trace, 60, "Other", 30, codec),
            SurfaceRenderTiming(trace, 60, "AFTKRT", 31, codec),
            SurfaceRenderTiming(trace, 60, "AFTKRT", 30, "AVC"))) {
            timing.schedule(1, 100_000_000, periodNs = 16_683_350)
            timing.rendered(1, 133_700_000)
        }
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        assertTrue(row, " vsyncAdjusted=0 " in row && " vsyncLate=3 " in row)
    }

    @Test fun renderTimingMatchesBatchedCallbacksAndExpiresMissingFrames() {
        val trace = NvstVideoPipeline(60)
        val timing = SurfaceRenderTiming(trace, 60)
        repeat(66) { timing.schedule(it.toLong(), 100_000_000L) }
        timing.rendered(65, 83_333_333)
        timing.rendered(64, 100_000_000)
        timing.rendered(63, 116_666_667)
        timing.rendered(0, 133_333_333)
        timing.rendered(65, 150_000_000)
        val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
        for (counter in listOf("vsyncMatched=3", "vsyncLate=1", "vsyncEarly=1", "vsyncUnmatched=2")) {
            assertTrue(row, " $counter " in row)
        }
    }

    @Test fun networkExtensionIsOptionalAndRejectsPartialCounters() {
        assertNull(parseNvstNetworkMetrics("1,0,32,0").pipeline)
        assertNull(parseNvstNetworkMetrics("1,0,32,0,2,2,-1,1,2").pipeline)
        assertEquals(NvstPipelineCounters(20, 19, 5, 1, 2),
            parseNvstNetworkMetrics("1,0,32,0,20,19,5,1,2").pipeline)
    }

    @Test fun cumulativeStageCountsSurviveReportsWithSeparateIntervalMaxima() {
        val trace = NvstVideoPipeline(60)
        val network = parseNvstNetworkMetrics("1,0,32,0,20,19,5,1,2")
        trace.incoming(0, true, 1_000_000)
        trace.incoming(16_666_666, false, 32_000_000)
        trace.queued(2_000_000)
        trace.output(5_000_000, 12_000_000)
        trace.submitted(16_000_000, 13_000_000)
        trace.rendered(18_000_000)
        val first = trace.report(network)
        for (value in listOf("assembled=5", "discontinuity=1", "arrivalGaps=1", "ptsGaps=0",
            "queueUs=2000", "codecUs=7000", "maxCodecUs=7000", "leadUs=3000", "rendered=1")) {
            assertTrue(first, " $value " in first)
        }
        trace.incoming(60_000_000, true, 48_000_000)
        val second = trace.report(network)
        for (value in listOf("incoming=3", "arrivalGaps=1", "ptsGaps=1", "maxCodecUs=0", "codecUs=7000")) {
            assertTrue(second, " $value " in second)
        }
    }
}
