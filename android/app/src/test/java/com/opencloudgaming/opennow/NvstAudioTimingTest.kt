package com.opencloudgaming.opennow

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class NvstAudioTimingTest {
    @Test fun pressureUsesExistingReserveOnceAndDecaysAfterPlaybackSettles() {
        val reserve = NvstAudioReserve()
        assertEquals(480, reserve.update(0, 3))
        assertTrue(reserve.expandForPressure())
        repeat(4) { assertEquals(960, reserve.update(0, 3)) }
        assertFalse(reserve.expandForPressure())
        repeat(4) { assertEquals(960, reserve.update(0, 3)) }
        assertEquals(720, reserve.update(0, 3))
        assertTrue(reserve.expandForPressure())
    }

    @Test fun reserveIsBoundedAndDecaysAfterQuietPlayback() {
        val reserve = NvstAudioReserve()
        assertEquals(0, reserve.update(3, 0))
        assertEquals(480, reserve.update(3, 3))
        assertEquals(960, reserve.update(4, 4))
        assertEquals(960, reserve.update(9, 10))
        repeat(4) { step ->
            repeat(4) { assertEquals(960 - step * 240, reserve.update(9, 10)) }
            assertEquals(720 - step * 240, reserve.update(9, 10))
        }
        assertEquals(0, reserve.update(-1, 11))
        assertEquals(0, reserve.update(9, 11))
    }

    @Test fun idleTicksSeparateFeedStarvationFromWorkerPauses() {
        val timing = NvstAudioTiming()
        assertTrue(timing.observe(0, 0))
        for (i in 1..5) assertFalse(timing.observe(i * 5_000_000L, null))
        timing.observe(30_000_000, 5_000_000)
        timing.observe(60_000_000, 35_000_000, false)
        timing.write(480, 240, 6_000_000)
        val report = timing.report(2, 0, 0, 240)
        for (field in listOf("audioPackets=3", "audioFeedGaps=2", "audioWorkerGaps=1",
            "audioPtsGaps=1", "audioDiscontinuities=1", "audioShortWrites=1",
            "audioWrittenFrames=60", "audioSlowWrites=1", "audioUnderrunEvents=2")) {
            assertTrue(report, field in report)
        }
    }

    @Test fun reusedDirectBufferCopiesOnlyUnwrittenPcm() {
        val pool = MediaBufferPool(direct = true, maxBytes = 19200)
        val src = ByteBuffer.allocateDirect(16)
        src.putInt(8, 42)
        src.position(8)
        val first = pool.copy(src)
        src.putInt(8, 77)
        assertTrue(first.isDirect)
        assertEquals(42, first.int)
        pool.recycle(first)
        src.limit(12)
        val second = pool.copy(src)
        assertSame(first, second)
        assertEquals(4, second.remaining())
        assertEquals(77, second.int)
    }
}
