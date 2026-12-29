package com.opencloudgaming.opennow

import com.opencloudgaming.opennow.SurfaceBufferingPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class SurfaceBufferingPolicyTest {
    private val policy = SurfaceBufferingPolicy()
    private fun buffered(n: Int = 180) = repeat(n) { policy.output(30_000_000, true) }

    @Test fun requiresTwoConsecutiveWindowsAfterWarmup() {
        buffered(179)
        assertEquals(Action.NONE, policy.input(false))
        buffered(1)
        assertEquals(Action.REAPPLY, policy.input(false))
        buffered()
        assertEquals(Action.REQUEST_IDR, policy.input(false))
        repeat(15) { assertEquals(Action.NONE, policy.input(false)) }
        assertEquals(Action.RESTART, policy.input(true))
        policy.reset()
        buffered(600)
        assertEquals(Action.NONE, policy.input(true))
    }

    @Test fun ignoresIsolatedBurstsAndSlowOutputWithoutLookahead() {
        buffered(120)
        repeat(60) { policy.output(7_000_000, true) }
        buffered(60)
        repeat(120) { policy.output(31_000_000, false) }
        assertEquals(Action.NONE, policy.input(false))
    }

    @Test fun missingIdrExpiresWithoutAnotherRequest() {
        buffered()
        assertEquals(Action.REAPPLY, policy.input(false))
        buffered()
        assertEquals(Action.REQUEST_IDR, policy.input(false))
        repeat(120) { assertEquals(Action.NONE, policy.input(false)) }
        buffered()
        assertEquals(Action.NONE, policy.input(true))
    }

    @Test fun resetDropsOldSamplesAndExistingKeyframeNeedsNoRequest() {
        buffered()
        assertEquals(Action.REAPPLY, policy.input(false))
        buffered(160)
        policy.reset()
        buffered(20)
        assertEquals(Action.NONE, policy.input(false))
        buffered(160)
        assertEquals(Action.RESTART, policy.input(true))
    }
}
