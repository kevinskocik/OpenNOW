package com.opencloudgaming.opennow

import org.junit.Assert.*
import org.junit.Test

class SurfaceDecoderQueuePolicyTest {
    @Test fun onlySupersededPrimingRecordsRetireEarlyWithFreshOutput() {
        val policy = SurfaceDecoderQueuePolicy(60, true)
        policy.outputProduced(400, 10)
        assertTrue(policy.canRetireSubmitted(9, 100, 401))
        assertFalse(policy.canRetireSubmitted(10, 100, 401))
        assertFalse(policy.canRetireSubmitted(9, 100, 501))
        policy.outputProduced(750, 20)
        assertFalse(policy.canRetireSubmitted(14, 410, 751))
        assertTrue(policy.canRetireSubmitted(9, 100, 751))
        policy.reset()
        assertFalse(policy.canRetireSubmitted(9, 100, 752))
    }

    @Test fun playbackLimitProtectsPrimingAndBoundsBothQueuesAfterWarmup() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        assertFalse(policy.atPlaybackLimit(6, 3, 2000))
        policy.outputProduced(100)
        assertFalse(policy.atPlaybackLimit(6, 3, 1099))
        assertFalse(policy.atPlaybackLimit(3, 2, 1100))
        assertTrue(policy.atPlaybackLimit(4, 2, 1100))
        assertTrue(policy.atPlaybackLimit(6, 0, 1100))
        assertTrue(policy.atPlaybackLimit(0, 3, 1100))
        policy.reset()
        assertFalse(policy.atPlaybackLimit(6, 3, 2000))
        val other = SurfaceDecoderQueuePolicy(60)
        other.outputProduced(0)
        assertFalse(other.atPlaybackLimit(6, 3, 2000))
    }

    @Test fun skippedInputDoesNotRestartAProducingDecoder() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        policy.outputProduced(0, 1)
        repeat(46) { policy.outputProduced(1000L + it * 17, 3L + it) }
        // One input still tracked after 766 ms, with newer matched output.
        assertTrue(policy.canRetireSubmitted(2, 1000, 1766))
        assertFalse(policy.canRetireSubmitted(49, 1000, 1766))
        assertNull(policy.failure(0, 0, 0, 1766))
        assertTrue(policy.takeDirectRecovery())
    }

    @Test fun retirementRequiresFreshProgressBeyondTheMissingTimestamp() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        policy.outputProduced(0, 1)
        policy.outputProduced(1750, 5)
        assertFalse(policy.canRetireSubmitted(4, 1000, 1750))
        assertFalse(policy.canRetireSubmitted(5, 1000, 1766))
        assertFalse(policy.canRetireSubmitted(6, 1000, 1766))
        assertFalse(policy.canRetireSubmitted(4, 1000, 1900))
        assertNotNull(policy.failure(1, 1000, 900, 1900))
        policy.reset()
        policy.outputProduced(2000, 2)
        assertFalse(policy.canRetireSubmitted(4, 1000, 2000))
        val normal = SurfaceDecoderQueuePolicy(60)
        normal.outputProduced(2000, 8)
        assertFalse(normal.canRetireSubmitted(4, 1000, 2000))
    }

    @Test fun fireTvAllowsObservedTwoFrameGapButBoundsSilenceAndAge() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        policy.outputProduced(0)
        policy.outputProduced(5000)
        assertNull(policy.failure(2, 1000, 267, 5267))
        assertNull(policy.failure(2, 1000, 500, 5500))
        assertNotNull(policy.failure(2, 1000, 501, 5501))
        policy.outputProduced(5600)
        assertNull(policy.failure(2, 1000, 610, 5610))
        assertNotNull(policy.failure(2, 1000, 751, 5751))
        assertNotNull(policy.failure(32, 1000, 30, 5751))
        assertNotNull(policy.failure(2, 17_000_000, 30, 5751))
    }

    @Test fun directRestartRequiresOutputAndRearmsOnlyAfterSustainedRecovery() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        assertFalse(policy.takeDirectRecovery())
        policy.outputProduced(100)
        assertTrue(policy.takeDirectRecovery())
        policy.reset()
        repeat(119) { policy.outputProduced(2000L + it * 17) }
        assertFalse(policy.takeDirectRecovery())
        policy.outputProduced(4100)
        assertTrue(policy.takeDirectRecovery())
        val normal = SurfaceDecoderQueuePolicy(60)
        normal.outputProduced(0)
        assertFalse(normal.takeDirectRecovery())
    }

    @Test fun fireTvStartupAllowsColdDecoderThenRestoresNormalLimit() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        assertNull(policy.failure(32, 1_000_000, 530, 530))
        assertNotNull(policy.failure(60, 1_000_000, 990, 990))
        assertNotNull(policy.failure(32, 17_000_000, 530, 530))
        assertNotNull(policy.failure(32, 1_000_000, 1001, 1001))
        policy.outputProduced(650)
        assertNull(policy.failure(40, 1_000_000, 680, 680))
        assertNotNull(policy.failure(32, 1_000_000, 100, 1651))
        policy.outputProduced(820)
        assertNull(policy.failure(10, 1000, 800, 920))
        assertNull(policy.failure(10, 1000, 800, 1071))
        assertNotNull(policy.failure(10, 1000, 800, 1321))
        policy.outputProduced(1650)
        assertNotNull(policy.failure(10, 1000, 800, 1651))
    }

    @Test fun onlyStaleUnsubmittedFireTvStartupFramesNeedNewKeyframe() {
        val policy = SurfaceDecoderQueuePolicy(60, fireTvNvst = true)
        assertFalse(policy.staleStartupQueue(10, 720))
        policy.outputProduced(730)
        assertTrue(policy.staleStartupQueue(10, 740))
        assertFalse(policy.staleStartupQueue(700, 740))
        assertTrue(policy.staleStartupQueue(755, 1100))
        assertFalse(policy.staleStartupQueue(1550, 1800))
        val normal = SurfaceDecoderQueuePolicy(60)
        normal.outputProduced(730)
        assertFalse(normal.staleStartupQueue(10, 740))
    }

    @Test fun observedEightFrameStartupBurstIsNotDecoderFailure() {
        assertNull(SurfaceDecoderQueuePolicy(60).failure(8, 800_000, 28, nowMs = 28))
    }

    @Test fun activeCatchUpBurstIsAllowedWhileAgeRemainsShort() {
        val policy = SurfaceDecoderQueuePolicy(60)
        policy.outputProduced(0)
        assertNull(policy.failure(16, 2_000_000, 100, nowMs = 1000))
    }

    @Test fun startupAndActiveStallsHaveBoundedGrace() {
        val policy = SurfaceDecoderQueuePolicy(60)
        assertNull(policy.failure(8, 1000, 500, nowMs = 500))
        assertNotNull(policy.failure(8, 1000, 1001, nowMs = 1001))
        policy.outputProduced(1001)
        assertNotNull(policy.failure(8, 1000, 251, nowMs = 1252))
        assertNull(policy.failure(0, 0, 2000, nowMs = 3001))
    }

    @Test fun observedGoogleTvFirstOutputDoesNotImmediatelyTriggerTextureFallback() {
        val policy = SurfaceDecoderQueuePolicy(60)
        assertNull(policy.failure(13, 800_000, 515, nowMs = 1515))
        policy.outputProduced(1515)
        assertNull(policy.failure(13, 800_000, 517, nowMs = 1517))
        assertNull(policy.failure(8, 500_000, 765, nowMs = 1765))
        assertNotNull(policy.failure(8, 500_000, 766, nowMs = 1766))
    }

    @Test fun drainingStartupQueueReturnsToOrdinaryActiveAgeLimit() {
        val policy = SurfaceDecoderQueuePolicy(60)
        policy.outputProduced(1515)
        assertNull(policy.failure(1, 1000, 16, nowMs = 1800))
        assertNotNull(policy.failure(1, 1000, 251, nowMs = 2035))
    }

    @Test fun continuingOutputDoesNotExtendStartupGraceForAnAgingQueue() {
        val policy = SurfaceDecoderQueuePolicy(60)
        policy.outputProduced(1515)
        policy.outputProduced(1765)
        assertNotNull(policy.failure(8, 500_000, 766, nowMs = 1766))
    }

    @Test fun codecResetRestoresStartupGrace() {
        val policy = SurfaceDecoderQueuePolicy(60)
        policy.outputProduced(1000)
        policy.reset()
        assertNull(policy.failure(13, 800_000, 517, nowMs = 2517))
        assertNotNull(policy.failure(13, 800_000, 1001, nowMs = 3001))
        policy.outputProduced(3001)
        assertNull(policy.failure(13, 800_000, 1003, nowMs = 3003))
        assertNotNull(policy.failure(13, 800_000, 1252, nowMs = 3252))
    }

    @Test fun frameCountRemainsBoundedAndScalesWithHighFps() {
        assertNotNull(SurfaceDecoderQueuePolicy(60).failure(32, 1000, 28, nowMs = 28))
        for (fps in listOf(120, 240, 360)) {
            val policy = SurfaceDecoderQueuePolicy(fps)
            assertNull(policy.failure(fps / 2 - 1, 1000, 28, nowMs = 28))
            assertNotNull(policy.failure(fps / 2, 1000, 28, nowMs = 28))
        }
    }

    @Test fun encodedMemoryCannotGrowWithoutLimitAtHighFrameRates() {
        val policy = SurfaceDecoderQueuePolicy(360)
        assertNotNull(policy.failure(10, 16L * 1024 * 1024 + 1, 28, nowMs = 28))
        policy.outputProduced(28)
        assertNotNull(policy.failure(10, 16L * 1024 * 1024 + 1, 28, nowMs = 29))
        assertNotNull(policy.failure(180, 1000, 28, nowMs = 29))
    }
}
