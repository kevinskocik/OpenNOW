package com.opencloudgaming.opennow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfacePresentationClockTest {
    @Test fun lateContiguousOutputKeepsDistinctSlotsForTheFollowingBurst() {
        val p = 16_683_350L
        for (gap in listOf(3L, 4L, 10L)) {
            val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
            clock.next(0, p / 2, DisplayRefresh(0, p))
            val now = gap * p + p * 94 / 100
            val first = clock.next(p, now, DisplayRefresh(gap * p, p))
            assertEquals((gap + 2) * p, clock.expectedVsyncNs)
            assertTrue(first in now..(now + p))
            val follow = now + p / 10
            val second = clock.next(2 * p, follow, DisplayRefresh((gap + 1) * p, p))
            assertEquals((gap + 3) * p, clock.expectedVsyncNs)
            assertTrue(second in (first + 1)..(follow + 2 * p))
        }
    }

    @Test fun catchUpDoesNotPullForwardANewMediaTimeline() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0, p / 2, DisplayRefresh(0, p))
        clock.next(5 * p, 5 * p + p * 94 / 100, DisplayRefresh(5 * p, p))
        assertEquals(8 * p, clock.expectedVsyncNs)
    }

    @Test fun adaptiveReleaseRepaysExcessAfterBurstsWithoutMovingBackwards() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.FireTvAdaptive, true)
        var previous = 0L
        repeat(120) { i ->
            val now = i * p + if (i == 1) 14_000_000L else 0L
            val target = clock.next(i * p, now, DisplayRefresh(i * p, p))
            assertTrue(target >= previous)
            assertTrue(target - now <= p * 3 / 2)
            if (i >= 10) assertTrue("lead ${target-now}", target - now in 16_000_000L..18_000_000L)
            previous = target
        }
    }

    @Test fun stableFireTvOutputImprovesLatchMarginWithinTheSameRefresh() {
        val p = 16_683_350L
        val tuned = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        val reference = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync)
        repeat(60) { i ->
            val now = i * p + p / 2
            val refresh = DisplayRefresh(i * p, p)
            val old = reference.next(i * p, now, refresh)
            val release = tuned.next(i * p, now, refresh)
            assertEquals(reference.expectedVsyncNs, tuned.expectedVsyncNs)
            assertTrue(release in now..old)
            if (i > 0) assertEquals(p * 3 / 16 - p / 8, old - release)
        }
    }

    @Test fun tinyEarlyCrossingPreservesCadenceOnlyForTransientOvershoot() {
        val p = 16_666_660L
        fun slots(lastPhase: Int): List<Long> {
            val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
            return listOf(90, 79, 76, lastPhase).mapIndexed { i, phase ->
                clock.next(i * p, i * p + p * phase / 100, DisplayRefresh(i * p, p))
                clock.expectedVsyncNs
            }
        }
        assertEquals(listOf(3*p, 4*p, 5*p, 6*p), slots(79))
        assertEquals(listOf(3*p, 4*p, 5*p, 5*p), slots(76))
    }

    @Test fun smallEarlyCrossingKeepsOneDistinctSlotWithoutExtendingTheHorizon() {
        val p = 16_666_660L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        val phases = listOf(90, 79, 71, 71)
        val slots = phases.mapIndexed { i, phase ->
            val now = i * p + p * phase / 100
            val release = clock.next(i * p, now, DisplayRefresh(i * p, p))
            assertTrue(release - now in 0L..2*p)
            clock.expectedVsyncNs
        }
        assertEquals(listOf(3 * p, 4 * p, 5 * p, 5 * p), slots)
    }

    @Test fun earlyCrossingOutsideOneSixteenthOfATickStillSharesSlot() {
        val p = 16_666_660L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        listOf(90, 79, 70).forEachIndexed { i, phase ->
            clock.next(i * p, i * p + p * phase / 100, DisplayRefresh(i * p, p))
        }
        assertEquals(4 * p, clock.expectedVsyncNs)
    }

    @Test fun isolatedStallKeepsOneFullTickOfRunwayWithoutSkippingTwoSlots() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0, p / 2, DisplayRefresh(0, p))
        val now = 3 * p - p / 20
        val release = clock.next(p, now, DisplayRefresh(2 * p, p))
        assertEquals(4 * p, clock.expectedVsyncNs)
        assertTrue(clock.expectedVsyncNs - now >= p)
        assertTrue(release >= now)
        val next = clock.next(2 * p, 3 * p + p / 4, DisplayRefresh(3 * p, p))
        assertEquals(5 * p, clock.expectedVsyncNs)
        assertTrue(next > release)
    }

    @Test fun pairedEarlyOutputsReturnToBaselineHorizonAfterFirstException() {
        val p = 16_666_660L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        repeat(12) {
            val now = it * p + if (it in 5..6) 3 * p / 10 else 9 * p / 10
            val release = clock.next(it * p, now, DisplayRefresh(it * p, p))
            // The first early callback keeps its slot. The next one must
            // respect the normal horizon instead of extending the queue.
            if (it == 5) assertEquals(8 * p, clock.expectedVsyncNs)
            if (it == 6) assertEquals(8 * p, clock.expectedVsyncNs)
            assertTrue(release - now in 0L..2*p)
        }
    }

    @Test fun fireTvTightReleaseNeverDelaysOrChangesRefresh() {
        val p = 16_683_350L
        val reference = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync)
        val tuned = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        var earlier = 0
        var previous = 0L
        repeat(180) {
            val now = it * p + p * 7 / 10
            val refresh = DisplayRefresh(it * p, p)
            val old = reference.next(it * p, now, refresh)
            val target = tuned.next(it * p, now, refresh)
            assertEquals(reference.expectedVsyncNs, tuned.expectedVsyncNs)
            assertTrue(target in maxOf(previous, now)..old)
            if (target < old) {
                earlier++
                assertEquals(tuned.expectedVsyncNs - p / 2 - p / 3, target)
            }
            previous = target
        }
        assertTrue(earlier > 0)
    }

    @Test fun isolatedMidpointMissUsesRemainingLatchTimeAndKeepsNextRefresh() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0, p / 2, DisplayRefresh(0, p))
        val late = 2 * p + p / 2 + p / 16
        assertEquals(late, clock.next(p, late, DisplayRefresh(2 * p, p)))
        assertEquals(3 * p, clock.expectedVsyncNs)
        val next = clock.next(2 * p, late + p / 3, DisplayRefresh(2 * p, p))
        assertTrue(next > late)
        assertEquals(4 * p, clock.expectedVsyncNs)
    }

    @Test fun repeatedMidpointMissStillRecovers() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0, p / 2, DisplayRefresh(0, p))
        val late = 2 * p + p / 2 + p / 20
        clock.next(p, late, DisplayRefresh(2 * p, p))
        clock.next(2 * p, late + p, DisplayRefresh(3 * p, p))
        assertEquals(5 * p, clock.expectedVsyncNs)
    }

    @Test fun contiguousFramesAfterAStallKeepBaselineLatchMargin() {
        val p = 16_683_350L
        for (gap in listOf(3L, 4L, 7L)) {
            val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
            clock.next(0, 0, DisplayRefresh(0, p))
            val now = gap * p
            val first = clock.next(16_666_667L, now, DisplayRefresh(now, p))
            assertEquals(now + 2 * p, clock.expectedVsyncNs)
            val second = clock.next(33_333_334L, now + p / 2, DisplayRefresh(now, p))
            assertEquals(now + 3 * p, clock.expectedVsyncNs)
            assertTrue(second > first)
        }
    }

    @Test fun catchUpKeepsTheGuardAndIgnoresMediaDiscontinuities() {
        val p = 16_683_350L
        fun slot(media: Long, now: Long): Long {
            val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
            clock.next(0, 0, DisplayRefresh(0, p))
            clock.next(media, now, DisplayRefresh(4 * p, p))
            return clock.expectedVsyncNs
        }
        assertEquals(6 * p, slot(p, 4 * p + p / 3))
        assertEquals(6 * p, slot(4 * p, 4 * p))
        assertEquals(6 * p, slot(0, 4 * p))
    }

    @Test fun missedSlotKeepsNextRefreshWhenSteadyRunwayFits() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0, p / 2, DisplayRefresh(0, p))
        val late = 2 * p + p * 85 / 100
        val release = clock.next(p, late, DisplayRefresh(2 * p, p))
        assertEquals(4 * p, clock.expectedVsyncNs)
        assertTrue(release in late..(late + p))
        val catchUp = clock.next(2 * p, 3 * p, DisplayRefresh(3 * p, p))
        assertEquals(5 * p, clock.expectedVsyncNs)
        assertTrue(catchUp > release)
    }

    @Test fun burstRecoveryLimitsReleasePhaseChangeWithoutDelayingTheNextRefresh() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        val first = clock.next(0L, 0L, DisplayRefresh(0L, p))
        val second = clock.next(p, p + p / 2, DisplayRefresh(p, p))
        assertEquals(3 * p, clock.expectedVsyncNs)
        assertEquals(p + p / 16, second - first)
        clock.reset()
        assertEquals(p + p / 2, clock.next(0L, p / 2, DisplayRefresh(0L, p)))
    }

    @Test fun marginalCallbacksDoNotBorrowAndThenShareARefresh() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        repeat(150) {
            val delay = if (it == 5 || it == 17) p / 8 else 0L
            val now = it * p + p * 4 / 5 + delay
            val release = clock.next(it * p, now, DisplayRefresh(it * p, p))
            assertEquals((it + 2) * p, clock.expectedVsyncNs)
            assertTrue(release - now in 0L..p)
        }
    }

    @Test fun sustainedPhaseChangeStillRestoresRunwayAfterFourShortFrames() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        repeat(24) {
            val now = it * p + p * 4 / 5 + if (it >= 5) p / 8 else 0L
            clock.next(it * p, now, DisplayRefresh(it * p, p))
            assertEquals((it + if (it >= 8) 3 else 2) * p, clock.expectedVsyncNs)
        }
    }

    @Test fun jitterPeakDoesNotForceExtraRefreshAfterStableCallbacks() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        // Steady lead is 0.8 ticks. One delayed callback raises the old
        // adaptive floor above that lead even after delivery normalizes.
        repeat(90) {
            val now = it * p + 7 * p / 10 + if (it == 5) p / 2 else 0L
            val release = clock.next(it * p, now, DisplayRefresh(now - now % p, p))
            assertEquals((it + 2) * p, clock.expectedVsyncNs)
            assertTrue(release >= now)
            if (it > 0) assertTrue(clock.expectedVsyncNs - release >= p / 2 + p / 8)
        }
    }

    @Test fun veryLateOutputReleasesImmediatelyWithoutMovingTheNextSlot() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0L, p / 2, DisplayRefresh(0L, p))
        val late = 2 * p + p / 2 - 100_000L
        assertEquals(late, clock.next(p, late, DisplayRefresh(2 * p, p)))
        assertEquals(3 * p, clock.expectedVsyncNs)
        val next = clock.next(2 * p, 2 * p + p / 2, DisplayRefresh(2 * p, p))
        assertEquals(4 * p, clock.expectedVsyncNs)
        assertEquals(3 * p + p / 2 - p / 8, next)
    }

    @Test fun irregularBurstsStayMonotonicAndBoundedAcrossRefreshDrift() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        val jitter = longArrayOf(0, 7_000_000, -5_000_000, 3_000_000, 0, -4_000_000, 10_000_000)
        var last = 0L
        repeat(3600) {
            val media = it * 16_666_667L
            val now = media + p + jitter[it % jitter.size]
            val release = clock.next(media, now, DisplayRefresh(now - now % p, p))
            assertTrue(release >= last)
            assertTrue(release - now in 0L..2 * p)
            last = release
        }
    }

    @Test fun isolatedEarlyOutputKeepsDistinctSlotsWithinRecoveryCap() {
        val p = 16_666_660L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        repeat(12) {
            val now = it * p + 9 * p / 10 - if (it == 5) p / 2 else 0L
            val target = clock.next(it * p, now, DisplayRefresh(it * p, p))
            assertEquals((it + 3) * p, clock.expectedVsyncNs)
            assertTrue(target - now in 0L..2*p)
        }
    }

    @Test fun smallMissSkipsOnlyOneTickEvenWithRaisedFloor() {
        val p = 16_666_660L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        clock.next(0, p / 2, DisplayRefresh(0, p))
        clock.next(p, 26 * p / 10, DisplayRefresh(2 * p, p))
        assertEquals(4 * p, clock.expectedVsyncNs)
    }

    @Test fun fireTvStick60UsesBoundedTimestampedReleaseWithDecoderBoostEligible() {
        val mode = fireTvPresentationMode(60, testProfile = true, model = "AFTKRT")
        assertEquals(SurfacePresentationMode.FireTvAdaptive, mode)
        assertTrue(mode.lowLatencyDecoder)
        assertTrue(mode.adaptive)
        assertTrue(!mode.immediateRelease)
        val clock = SurfacePresentationClock(60, mode, fireTvNvst = true)
        val p = 16_683_350L
        for (now in listOf(p, p + 500_000L, 3*p, 4*p + 1_000_000L)) {
            val target = clock.next(now + p, now, DisplayRefresh(now - 1L, p))
            assertTrue(target in (now + 1)..(now + p * 2))
            assertTrue(clock.expectedVsyncNs > target)
        }
        assertEquals(SurfacePresentationMode.ResponsiveDisplaySync, fireTvPresentationMode(60, true, "other"))
        assertTrue(mode.responsive)
        assertEquals(SurfacePresentationMode.DisplaySync, fireTvPresentationMode(60, testProfile = false, model = "AFTKRT"))
        assertEquals(SurfacePresentationMode.DisplaySync, fireTvPresentationMode(30, testProfile = true, model = "AFTKRT"))
    }

    @Test fun adaptiveReleaseRetainsBufferedSlotsAcrossTwoMinutesOfDrift() {
        val p = 16_683_350L
        val baseline = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.FireTvAdaptive, true)
        var previous = 0L
        var total = 0L
        repeat(7200) { i ->
            val media = i * 16_666_666L
            val now = media + (i % 5) * 100_000L
            val sample = DisplayRefresh(now / p * p, p)
            baseline.next(media, now, sample)
            val target = clock.next(media, now, sample)
            assertEquals(baseline.expectedVsyncNs, clock.expectedVsyncNs)
            assertTrue(target >= previous && target in (now + 1)..(now + p * 2))
            assertTrue(target - now !in 8_000_000L..12_000_000L)
            total += target - now
            previous = target
        }
        assertTrue("mean lead ${total / 7200}", total / 7200 in 16_000_000L..18_000_000L)
        val now = 130_000_000_000L
        assertEquals(now + 16_666_666L, clock.next(0, now, DisplayRefresh(0, p)))
        assertEquals(0L, clock.expectedVsyncNs)
        repeat(10) {
            val target = clock.next(it * p, now, DisplayRefresh(now, p))
            assertTrue(target >= previous && target <= now + 2*p)
            previous = target
        }
    }

    @Test fun feedbackAdvancesWithinSlotAndJitterAddsBoundedReserve() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.FireTvAdaptive, true)
        val now = p / 3
        assertEquals(now + p, clock.next(0, now, DisplayRefresh(0, p)))
        val late = now + p + 800_000L
        assertEquals(late + p + 200_000L, clock.next(p, late, DisplayRefresh(p, p)))
        assertEquals(late + p + 16_000_000L,
            clock.next(2*p, late + p, DisplayRefresh(2*p, p), 1_000_000L))
    }

    @Test fun shortLeadAveragesOneRefreshAcrossCallbackPhases() {
        val period = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        val leads = (0 until 100).map { phase ->
            clock.reset()
            val now = phase * period / 100
            val target = clock.next(0, now, DisplayRefresh(0, period))
            assertTrue(clock.expectedVsyncNs - target in period / 2 until period)
            target - now
        }
        assertTrue(leads.average() in 16_000_000.0..18_000_000.0)
    }

    @Test fun shortLeadAbsorbsIsolatedJitterAndReanchorsAfterStalls() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        var last = 0L
        repeat(600) {
            val now = it * p + p / 2 + if (it % 60 == 5) 8_000_000L else 0L
            val target = clock.next(it * p, now, DisplayRefresh(it * p, p))
            if (it > 0) assertEquals(p, clock.expectedVsyncNs - last)
            assertTrue(target - now in 0L..2*p)
            last = clock.expectedVsyncNs
        }
        val now = 650*p
        assertTrue(clock.next(0, now, DisplayRefresh(now, p)) - now in 1..2*p)
    }

    @Test fun repeatingTightSlotsRestoreOneRefreshOfReserve() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        var last = 0L
        repeat(160) {
            val now = it * p + p / 2 + if (it % 12 == 5) 8_000_000L else 0L
            clock.next(it * p, now, DisplayRefresh(it * p, p))
            if (it > 0) assertEquals(if (it == 17) 2*p else p, clock.expectedVsyncNs - last)
            last = clock.expectedVsyncNs
        }
    }

    @Test fun shortLeadReleasesReserveAfterTheBurst() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        repeat(150) {
            val now = it * p + p * 9 / 20 + if (it == 5 || it == 17) 8_000_000L else 0L
            val target = clock.next(it * p, now, DisplayRefresh(it * p, p))
            if (it == 40) assertTrue(target - now > p)
            if (it == 149) {
                // Reserve expired. The same logical refresh is now made
                // eligible one eighth of a period before its midpoint.
                assertEquals((it + 2) * p, clock.expectedVsyncNs)
                assertEquals(clock.expectedVsyncNs - p / 2 - p / 8, target)
            }
        }
    }

    @Test fun responsiveClockUsesEarlierWholeTickDuringStableDelivery() {
        val p = 16_683_350L
        val old = SurfacePresentationClock(60, SurfacePresentationMode.BufferedDisplaySync, true)
        val new = SurfacePresentationClock(60, SurfacePresentationMode.ResponsiveDisplaySync, true)
        val refresh = DisplayRefresh(0, p)
        repeat(45) {
            val now = it * p + 3 * p / 5
            val earlier = new.next(it * p, now, refresh)
            assertEquals(old.next(it * p, now, refresh) - p, earlier)
            assertTrue(earlier - now in (p * 4 / 5)..p)
            assertEquals(earlier + p / 2, new.expectedVsyncNs)
        }
    }

    @Test fun responsiveClockBoundsJitterAndRestoresLeadOnStalls() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.ResponsiveDisplaySync, true)
        var last = 0L
        repeat(300) {
            val now = it * p + if (it % 10 == 4) p * 3 / 4 else 0L
            val target = clock.next(it * p, now, DisplayRefresh(it * p, p))
            assertTrue(target >= last && target - now in 0L..(2*p + p*3/4))
            last = target
        }
        val now = 301*p
        assertTrue(clock.next(300*p, now, DisplayRefresh(now, p)) >= now)
        clock.reset()
        assertEquals(0L, clock.expectedVsyncNs)
    }

    @Test fun bufferedStartsOneToTwoTicksAheadAcrossPhasesAndResets() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.BufferedDisplaySync, true)
        for (p in listOf(16_683_350L, 16_666_666L)) {
            for (i in 0..32) {
                clock.reset()
                val now = i * p / 32
                val target = clock.next(0, now, DisplayRefresh(0, p))
                assertTrue(target - now in p..2 * p)
                assertEquals(0L, (target + p / 2) % p)
                assertEquals(target + p / 2, clock.expectedVsyncNs)
            }
        }
        clock.next(1, 5_000_000_000, DisplayRefresh(0, 16_666_666))
        assertEquals(0L, clock.expectedVsyncNs)
    }

    @Test fun bufferedAbsorbsLateEarlyPairWithoutMovingFollowingSlots() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.BufferedDisplaySync, true)
        val refresh = DisplayRefresh(0, p)
        val first = clock.next(0, 0, refresh)
        for ((i, now) in listOf(p + p * 3 / 4, 2 * p, 3 * p, 4 * p).withIndex()) {
            assertEquals(first + (i + 1) * p, clock.next((i + 1) * p, now, refresh))
        }
    }

    @Test fun bufferedReplenishesAfterPersistentShortLeadAndRecoversFromPause() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.BufferedDisplaySync, true)
        val refresh = DisplayRefresh(0, p)
        clock.next(0, 0, refresh)
        for (i in 1..9) {
            val now = i * p + p * 3 / 4
            val lead = clock.next(i * p, now, refresh) - now
            if (i < 4) assertTrue(lead in 1L until p) else assertTrue(lead in p..2*p)
        }
        val now = 25 * p
        assertTrue(clock.next(10 * p, now, refresh) - now in p..2*p)
    }

    @Test fun bufferedPreservesDistinctBurstSlotsUntilBoundedHorizon() {
        val p = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.BufferedDisplaySync, true)
        val refresh = DisplayRefresh(0, p)
        val first = clock.next(0, 0, refresh)
        var prev = clock.next(p, p / 4, refresh)
        assertEquals(first + p, prev)
        for (i in 2..120) {
            val now = p / 4 + i * 100_000L
            val target = clock.next(i * p, now, refresh)
            assertTrue(target >= prev && target - now in 0..(2 * p + p * 3 / 4))
            prev = target
        }
    }

    @Test fun adaptiveClockAbsorbsCatchupThenReturnsToNormalLimit() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.AdaptiveDisplaySync, true)
        val period = 16_666_666L
        val refresh = DisplayRefresh(0, period)
        clock.next(0, 1_000_000, refresh)
        clock.next(period, period + 10_000_000, refresh)
        val early = 2 * period - 3_000_000
        val target = clock.next(2 * period, early, refresh)
        assertTrue(target - early > period * 3 / 2)
        assertEquals(4 * period, clock.expectedVsyncNs)
        var previous = target
        repeat(100) {
            val now = early + (it + 1) * period
            val next = clock.next((it + 3) * period, now, DisplayRefresh(now + 3_000_000 - period, period))
            assertTrue(next in previous..(now + 2 * period))
            if (it > 32) assertTrue(next <= now + period * 3 / 2)
            previous = next
        }
    }

    @Test fun adaptiveClockLimitsPhaseCorrectionsAndClearsStalePredictions() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.AdaptiveDisplaySync, true)
        val period = 16_683_350L
        val first = clock.next(0, 0, DisplayRefresh(0, period))
        val second = clock.next(period, period, DisplayRefresh(3_000_000, period))
        assertEquals(first + period + period / 32, second)
        clock.next(2 * period, 2 * period, null)
        assertEquals(0L, clock.expectedVsyncNs)
        clock.next(3 * period, 3 * period, DisplayRefresh(3 * period, period))
        assertEquals(4 * period, clock.expectedVsyncNs)
        clock.reset()
        assertEquals(0L, clock.expectedVsyncNs)
    }

    @Test fun adaptiveClockBoundsBurstsAndDoesNotReorderReleases() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.AdaptiveDisplaySync, true)
        val period = 16_666_666L
        var last = 0L
        repeat(300) {
            val now = it * 100_000L
            val target = clock.next(it * period, now, DisplayRefresh(0, period))
            assertTrue(target in maxOf(last, now)..(now + 2 * period))
            last = target
        }
    }

    @Test fun displayClockTracks5994HzThroughJitterAndBoundsCatchup() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.DisplaySync, true)
        val period = 16_683_350L
        val base = 1_000_000_000L
        val sample = DisplayRefresh(base, period)
        repeat(60) { frame ->
            val now = base + frame * period + (frame % 3) * 2_000_000L
            assertEquals(base + (frame + 1) * period - period / 2,
                clock.next(frame * 16_666_667L, now, sample))
        }
        val now = base + period * 60
        var previous = now
        repeat(100) {
            val target = clock.next((60 + it) * 16_666_667L, now, sample)
            assertTrue(target in previous..(now + period * 3 / 2))
            previous = target
        }
    }

    @Test fun displayClockFallsBackWhenStaleOrMismatchedAndResetsAfterPause() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.DisplaySync, true)
        val frame = 1_000_000_000L / 60
        val base = 4_000_000_000L
        assertEquals(base + frame, clock.next(0, base, DisplayRefresh(0, frame)))
        clock.reset()
        assertEquals(base + frame, clock.next(0, base, DisplayRefresh(base, frame * 2)))
        assertEquals(base + frame - frame / 2, clock.next(frame, base, DisplayRefresh(base, frame)))
        val later = base + 5_000_000_000L
        assertEquals(later + frame - frame / 2, clock.next(0, later, DisplayRefresh(later, frame)))
        assertEquals(later + 2 * frame, clock.next(frame, later + frame))
    }

    @Test fun displayClockAvoidsAnotherRefreshForSlightlyLateCallback() {
        val period = 16_683_350L
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.DisplaySync, true)
        val sample = DisplayRefresh(0, period)
        clock.next(0, 0, sample)
        val late = 2 * period - 1_000_000
        assertEquals(late, clock.next(period, late, sample))
        assertEquals(3 * period - period / 2, clock.next(2 * period, late + 200_000, sample))
    }

    @Test fun fireTvMinorMissKeepsCadenceButPauseAndResetReanchor() {
        val clock = SurfacePresentationClock(60, fireTvNvst = true)
        val interval = 1_000_000_000L / 60
        val start = 40_000_000_000L
        assertEquals(start + interval, clock.next(0, start))
        val late = start + 2 * interval + 5_000_000
        assertEquals(late, clock.next(interval, late))
        assertEquals(start + 3 * interval, clock.next(2 * interval, late + 1_000_000))
        val pause = start + 10 * interval
        assertEquals(pause + interval, clock.next(3 * interval, pause))
        clock.reset()
        assertEquals(pause + 2 * interval, clock.next(0, pause + interval))
    }

    @Test fun minorMissDoesNotChangeOtherDecoderModes() {
        val interval = 1_000_000_000L / 60
        val clock = SurfacePresentationClock(60)
        clock.next(0, 0)
        assertEquals(3 * interval + 1, clock.next(interval, 2 * interval + 1))
        val immediate = SurfacePresentationClock(60, SurfacePresentationMode.Immediate, fireTvNvst = true)
        assertEquals(1000L, immediate.next(0, 1000))
    }

    @Test fun webRtcPacedFramesDoNotGainAnotherFrameOfPresentationDelay() {
        for (fps in listOf(30, 60, 120, 240, 360)) {
            val clock = SurfacePresentationClock(fps, SurfacePresentationMode.Immediate)
            val interval = 1_000_000_000L / fps
            val now = 40_000_000_000_000L
            val media = 100_000_000_000L
            assertEquals(now, clock.next(media, now))
            assertEquals(now + interval + 4_000_000,
                clock.next(media + interval, now + interval + 4_000_000))
            assertEquals(now + 2 * interval - 4_000_000,
                clock.next(media + 2 * interval, now + 2 * interval - 4_000_000))
        }
    }

    @Test fun webRtcCatchupPauseAndResetNeverBuildAnotherPresentationQueue() {
        val clock = SurfacePresentationClock(60, SurfacePresentationMode.Immediate)
        val interval = 1_000_000_000L / 60
        for (frame in 0..100) {
            val now = 1000L + frame * 100_000L
            assertEquals(now, clock.next(frame * interval, now))
        }
        assertEquals(1_000_000_000L, clock.next(0, 1_000_000_000L))
        clock.reset()
        assertEquals(2_000_000_000L, clock.next(100, 2_000_000_000L))
    }

    @Test fun callbackJitterDoesNotChangeMediaCadence() {
        val clock = SurfacePresentationClock(60)
        val interval = 1_000_000_000L / 60
        val now = 40_000_000_000_000L
        val media = 100_000_000_000L
        val first = clock.next(media, now)
        val second = clock.next(media + interval, now + interval + 4_000_000)
        val third = clock.next(media + 2 * interval, now + 2 * interval - 4_000_000)
        assertEquals(interval, second - first)
        assertEquals(interval, third - second)
    }

    @Test fun pauseAndBackwardTimestampReanchorWithoutAccumulatedDelay() {
        val clock = SurfacePresentationClock(60)
        val interval = 1_000_000_000L / 60
        clock.next(0, 0)
        assertEquals(1_000_000_000L + interval, clock.next(interval, 1_000_000_000L))
        assertEquals(1_010_000_000L + interval, clock.next(0, 1_010_000_000L))
        clock.reset()
        assertEquals(2_000_000_000L + interval, clock.next(100, 2_000_000_000L))
    }

    @Test fun catchupCannotQueueUnboundedFutureFrames() {
        val clock = SurfacePresentationClock(60)
        val interval = 1_000_000_000L / 60
        for (frame in 0..500) {
            val target = clock.next(frame * interval, 1000)
            assertTrue(target >= 1000)
            assertTrue(target <= 1000 + 2 * interval)
        }
    }

    @Test fun catchupBurstNeverSchedulesANewerFrameBeforeAnOlderFrame() {
        val clock = SurfacePresentationClock(60)
        val interval = 1_000_000_000L / 60
        var previous = 0L
        for (frame in 0..100) {
            val now = 1000L + frame * 100_000L
            val target = clock.next(frame * interval, now)
            assertTrue("frame $frame: $target before $previous", target >= previous)
            assertTrue(target <= now + 2 * interval)
            previous = target
        }
    }

    @Test fun highFpsRetainsItsOwnSchedulingInterval() {
        for (fps in listOf(120, 240, 360)) {
            val clock = SurfacePresentationClock(fps)
            val interval = 1_000_000_000L / fps
            val first = clock.next(100, 1000)
            assertEquals(1000 + interval, first)
            assertEquals(interval, clock.next(100 + interval, 1000 + interval) - first)
        }
    }
}
