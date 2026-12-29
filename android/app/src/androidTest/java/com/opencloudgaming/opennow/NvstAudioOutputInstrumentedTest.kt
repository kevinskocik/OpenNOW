package com.opencloudgaming.opennow

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NvstAudioOutputInstrumentedTest {
    @Test fun fireTvLowLatencyPcmPlayback() = verifyFireTvPlayback(FireTvAudio)

    @Test fun startupStarvationKeepsTheSameMmapStream() {
        org.junit.Assume.assumeTrue(android.os.Build.MODEL == "AFTKRT")
        var opens = 0
        var simulatedXruns = 0
        val device = object : NvstAudioDevice by FireTvAudio {
            override fun tryOpen(capacity: Int): Long {
                opens++
                return FireTvAudio.tryOpen(capacity)
            }
            override fun xruns(handle: Long) = FireTvAudio.xruns(handle) + simulatedXruns
        }
        val trace = NvstVideoPipeline(60)
        val output = NvstAudioOutput(false, adaptivePcm = true, preferAAudio = true, device = device) {}
        try {
            val pcm = ByteBuffer.allocateDirect(960)
            val start = SystemClock.elapsedRealtimeNanos()
            repeat(900) { i ->
                val wait = start + i * 5_000_000L - SystemClock.elapsedRealtimeNanos()
                if (wait > 0) java.util.concurrent.locks.LockSupport.parkNanos(wait)
                // Three 180 ms delivery gaps. Simulate the accompanying
                // counter jumps independently of how much silence was needed.
                if (i == 100 || i == 300 || i == 500) simulatedXruns += 45
                if (i in 100..135 || i in 300..335 || i in 500..535) {
                    output.observe(trace, null)
                    output.drain()
                } else {
                    output.observe(trace, i * 5_000_000L)
                    output.feedPcm(pcm.apply { clear() }, true)
                }
            }
            val report = requireNotNull(trace.audioReport)
            android.util.Log.i("OpenNOWAudio", "simulated starvation $report")
            assertEquals(1, opens)
            assertTrue(report, "audioAAudio=1 audioRetries=0" in report)
            assertTrue(report, "audioGapBursts=3 " in report)
            assertTrue(report, report.substringAfter("audioSilenceFrames=").substringBefore(' ').toLong() > 0)
            assertTrue(report, report.substringAfter("audioWrittenFrames=").substringBefore(' ').toInt() > 150000)
        } finally { output.close() }
    }

    @Test fun fireTvRecoversFromOneDisconnectedWrite() {
        var writes = 0
        val device = object : NvstAudioDevice by FireTvAudio {
            override fun write(handle: Long, pcm: ByteBuffer, offset: Int, bytes: Int, muted: Boolean): Int {
                if (++writes == 100) return -899
                return FireTvAudio.write(handle, pcm, offset, bytes, muted)
            }
        }
        verifyFireTvPlayback(device, expectedRetries = 1)
    }

    @Test fun permanentOpenFailureFallsBackOnceAndPreservesPcm() {
        var attempts = 0
        val device = object : NvstAudioDevice by FireTvAudio {
            override fun tryOpen(capacity: Int): Long {
                attempts++
                return 0
            }
        }
        val output = NvstAudioOutput(false, adaptivePcm = true, preferAAudio = true, device = device) {}
        val trace = NvstVideoPipeline(60)
        try {
            val pcm = ByteBuffer.allocateDirect(960)
            output.observe(trace, 0L)
            repeat(7) { output.feedPcm(pcm.apply { clear() }, true) }
            assertEquals(1, attempts)
            repeat(40) {
                output.drain()
                SystemClock.sleep(5)
            }
            assertEquals(3, attempts)
            SystemClock.sleep(1000)
            output.observe(trace, null)
            val report = requireNotNull(trace.audioReport)
            assertTrue(report, "audioWrittenFrames=1680 " in report)
            assertTrue(report, "audioTrackActive=1" in report)
        } finally { output.close() }
    }

    private fun verifyFireTvPlayback(device: NvstAudioDevice, expectedRetries: Int = 0) {
        org.junit.Assume.assumeTrue(android.os.Build.MODEL == "AFTKRT")
        val trace = NvstVideoPipeline(60)
        val output = NvstAudioOutput(false, adaptivePcm = true, preferAAudio = true, device = device) {}
        try {
            val pcm = ByteBuffer.allocateDirect(960)
            val start = SystemClock.elapsedRealtimeNanos()
            repeat(800) {
                // Pace 240 stereo frames against absolute 48 kHz time. Sleeping
                // 5 ms after processing each packet accumulates artificial drift.
                val waitNs = start + it * 5_000_000L - SystemClock.elapsedRealtimeNanos()
                if (waitNs > 0) java.util.concurrent.locks.LockSupport.parkNanos(waitNs)
                output.observe(trace, it * 5_000_000L)
                output.feedPcm(pcm.apply { clear() }, muted = it < 400)
            }
            val report = requireNotNull(trace.audioReport)
            android.util.Log.i("OpenNOWAudio", report)
            assertTrue(report, "audioAAudio=1" in report)
            assertTrue(report, "audioRetries=$expectedRetries " in report)
            assertTrue(report, "audioDroppedBytes=0 " in report)
            assertTrue(report, report.substringAfter("audioWrittenFrames=").substringBefore(' ').toInt() > 96000)
        } finally { output.close() }
    }

    @Test fun pcmReserveGrowsAfterRepeatedFeedGaps() {
        val trace = NvstVideoPipeline(60)
        val output = NvstAudioOutput(false, adaptivePcm = true) {}
        fun frames() = requireNotNull(trace.audioReport).substringAfter("audioBufferFrames=").substringBefore(' ').toInt()
        try {
            output.observe(trace, 0L)
            val base = frames()
            assertTrue(base > 0)
            repeat(3) {
                SystemClock.sleep(35)
                output.observe(trace, (it + 1) * 5_000_000L)
            }
            SystemClock.sleep(1000)
            output.observe(trace, null)
            assertTrue("base=$base expanded=${frames()}", frames() > base)
        } finally { output.close() }
    }

    @Test fun audioWorkerReportsProgressWhileDrainingPartialWrites() {
        val trace = NvstVideoPipeline(60)
        val output = NvstAudioOutput(false) {}
        try {
            val pcm = ByteBuffer.allocateDirect(960 * 4)
            repeat(5) { index ->
                output.observe(trace, index * 20_000_000L)
                output.feedPcm(pcm.apply { clear() }, true)
            }
            val deadline = SystemClock.elapsedRealtime() + 2500
            while (SystemClock.elapsedRealtime() < deadline) {
                output.drain()
                output.observe(trace, null)
                if (trace.audioReport?.contains("audioWrittenFrames=4800 ") == true) break
                SystemClock.sleep(5)
            }
            val row = trace.report(parseNvstNetworkMetrics("1,0,32,0"))
            for (field in listOf("audioPackets=5", "audioWrittenFrames=4800", "audioDroppedBytes=0",
                "audioDiscontinuities=0", "audioPtsGaps=0")) {
                assertTrue(row, " $field " in row)
            }
        } finally { output.close() }
    }

    @Test fun nativePcmAndPlatformFallbackShareTheSameTrack() {
        var bytes = 0
        val output = NvstAudioOutput(false) { bytes += it.remaining() }
        try {
            val pcm = ByteBuffer.allocateDirect(960 * 4)
            repeat(4) {
                pcm.clear()
                output.feedPcm(pcm, muted = true)
                SystemClock.sleep(20)
            }
            assertEquals(960 * 4 * 4, bytes)
            output.feed(ByteBuffer.wrap(byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())), 0, muted = true)
            val deadline = SystemClock.elapsedRealtime() + 2000
            while (bytes == 960 * 4 * 4 && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(5)
                output.drain()
            }
            assertTrue(bytes > 960 * 4 * 4)
        } finally { output.close() }
    }

    @Test fun burstDrainsDuringIdleTicksWithRecordingTap() {
        var decodedBytes = 0
        val output = NvstAudioOutput(lowLatencyGameAudio = true) { decodedBytes += it.remaining() }
        try {
            val packets = 6 // 120 ms fills the minimum track plus the bounded queue.
            repeat(packets) { index ->
                val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())
                output.feed(ByteBuffer.wrap(silence), index * 20_000L, muted = true)
            }
            val deadline = SystemClock.elapsedRealtime() + 1_000
            while (SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(5)
                output.drain()
            }
            assertEquals(packets * 960 * 4, decodedBytes)
        } finally { output.close() }
        val summary = NativeInputDiagnostics.snapshot().lineSequence().first { it.startsWith("nvst.audio-summary ") }
        assertTrue(summary, summary.contains("droppedOpusPackets=0 droppedPcmBytes=0 pendingPcmBytes=0 "))
    }

    @Test fun finalOpusPacketDrainsWithoutAnotherNetworkPacketAcrossRestart() {
        repeat(3) {
            var decodedBytes = 0
            // Standard 20 ms Opus silence packet. No server, video, or controller is required.
            val output = NvstAudioOutput(lowLatencyGameAudio = false) { decodedBytes += it.remaining() }
            try {
                output.feed(ByteBuffer.wrap(byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())), 0, muted = true)
                val deadline = SystemClock.elapsedRealtime() + 2_000
                while (decodedBytes == 0 && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(5)
                    output.drain()
                }
                assertTrue("Idle ticks must drain the final packet", decodedBytes > 0)
                assertEquals("PCM must contain complete 16-bit stereo frames", 0, decodedBytes % 4)
            } finally { output.close() }
        }
    }
}
