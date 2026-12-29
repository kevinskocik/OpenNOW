package com.opencloudgaming.opennow

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val NVST_AUDIO_DIAGNOSTIC_INTERVAL_MS = 5_000L

/** Android's Opus decoder; partial writes retain PCM within a bounded 100 ms queue. */
internal class NvstAudioOutput(
    private val lowLatencyGameAudio: Boolean,
    private val adaptivePcm: Boolean = false,
    preferAAudio: Boolean = false,
    private val device: NvstAudioDevice = FireTvAudio,
    private val recordingAudio: (ByteBuffer) -> Unit,
) {
    private var decoder: MediaCodec? = null
    private var track: AudioTrack? = null
    private var stream = 0L
    private var started = false
    private var retryAtMs = 0L
    private var retries = 0
    private var blockedSinceMs = -1L
    private var observedXruns = 0
    private var lastReportXruns = 0
    private var refillPending = false
    private var silenceFrames = 0L
    private var gapBursts = 0
    private var lastPacketNs = 0L
    private var previousXruns = 0
    private val info = MediaCodec.BufferInfo()
    private val pending = java.util.ArrayDeque<ByteBuffer>()
    private val buffers = MediaBufferPool(direct = true, maxBytes = NVST_AUDIO_PENDING_LIMIT_BYTES)
    private var timing: NvstAudioTiming? = null
    private var pendingBytes = 0
    private var peakPendingBytes = 0
    private var droppedPcmBytes = 0L
    private var droppedOpusPackets = 0L
    private var lastPressureLoggedAtMs = -NVST_AUDIO_DIAGNOSTIC_INTERVAL_MS
    private var appliedMute: Boolean? = null

    private val reserve = if (adaptivePcm) NvstAudioReserve() else null
    private var baseFrames = 1920 // 40 ms of writable space, with a separate 20 ms adaptive reserve
    private var requestedFrames = 0
    private var effectiveFrames = 0

    private fun resize(frames: Int) {
        if (requestedFrames == frames) return
        val applied = if (stream != 0L) device.resize(stream, frames)
            else runCatching { requireNotNull(track).setBufferSizeInFrames(frames) }.getOrDefault(-1)
        if (applied > 0) {
            effectiveFrames = applied
            requestedFrames = frames
        }
    }

    init {
        if (preferAAudio && adaptivePcm) openStream() else useAudioTrack()
    }

    // Keep the reported counter monotonic across stream replacements.
    private fun underruns(): Int {
        if (stream != 0L) observedXruns = maxOf(observedXruns, device.xruns(stream))
        return previousXruns + observedXruns + (track?.underrunCount ?: 0)
    }

    private fun detachStream(): Long {
        val old = stream
        if (old == 0L) return 0L
        previousXruns = underruns()
        observedXruns = 0
        stream = 0L
        started = false
        refillPending = false
        requestedFrames = 0
        effectiveFrames = 0
        blockedSinceMs = -1L
        return old
    }

    private fun closeStream() {
        val old = detachStream()
        if (old != 0L) device.close(old)
    }

    private fun recover(reason: String) {
        val fallback = retries >= 2
        val old = detachStream()
        val detail = "AAudio failure=$reason retries=$retries xruns=$previousXruns fallback=$fallback"
        android.util.Log.w("OpenNOWAudio", detail)
        NativeInputDiagnostics.addRetained("nvst.audio-recovery", detail)
        try {
            if (fallback) {
                useAudioTrack()
            } else {
                retries++
                if (old != 0L) {
                    // Keep the shared MMAP endpoint alive while attaching the
                    // replacement. Closing the last client first can stall
                    // the next open for ~190 ms on the AFTKRT.
                    retryAtMs = 0L
                    openStream()
                } else {
                    retryAtMs = SystemClock.elapsedRealtime() + 15L * retries
                }
            }
        } finally {
            if (old != 0L) {
                // No further writes reference the old handle. Retire it off
                // the packet path, keeping normal shutdown synchronous.
                val owner = device
                Thread({ owner.close(old) }, "OpenNOW-audio-close").start()
            }
        }
    }

    private fun openStream() {
        stream = device.tryOpen(baseFrames + NvstAudioReserve.MAX_EXTRA)
        if (stream == 0L) {
            recover("open")
            return
        }
        resize(baseFrames)
        if (effectiveFrames < baseFrames) recover("buffer-$effectiveFrames")
    }

    private fun prepareOutput(): Boolean {
        if (track != null || started) return true
        // Prime 35 ms at 48 kHz before starting MMAP, including after a reset.
        if (pendingBytes < 1680 * 4 || SystemClock.elapsedRealtime() < retryAtMs) return false
        if (stream == 0L) openStream()
        if (stream != 0L) {
            val result = device.start(stream)
            if (result < 0) recover("start-$result") else {
                started = true
                android.util.Log.i("OpenNOWAudio", "AAudio started retry=$retries queuedBytes=$pendingBytes")
            }
        }
        return track != null || started
    }

    private fun useAudioTrack() {
        val muted = appliedMute ?: false
        closeStream()
        requestedFrames = 0
        effectiveFrames = 0
        var openedTrack: AudioTrack? = null
        try {
            val minimum = AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            // The AFTKRT mixer granted 2256 frames in the original configuration.
            baseFrames = maxOf(if (adaptivePcm) 2256 else 960, (minimum + 3) / 4)
            val capacity = baseFrames + if (adaptivePcm) NvstAudioReserve.MAX_EXTRA else 0
            openedTrack = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(streamAudioUsage(lowLatencyGameAudio)).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(capacity * 4)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .apply {
                    if (shouldUseLowLatencyStreamAudio(android.os.Build.VERSION.SDK_INT, lowLatencyGameAudio)) {
                        setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    }
                }
                .build()
            check(openedTrack.state == AudioTrack.STATE_INITIALIZED) { "NVST audio output unavailable" }
            track = openedTrack
            if (adaptivePcm) resize(baseFrames)
            appliedMute = null
            applyMute(muted)
            openedTrack.play()
        } catch (error: Exception) {
            track = null
            openedTrack?.release()
            throw error
        }
    }

    fun observe(trace: NvstVideoPipeline, ptsNs: Long?, contiguous: Boolean = true) {
        val stats = timing ?: NvstAudioTiming().also { timing = it }
        val now = System.nanoTime()
        val gapNs = if (lastPacketNs == 0L) 0L else now - lastPacketNs
        if (ptsNs != null) lastPacketNs = now
        // Keep MMAP alive during a break in packet delivery. Only bridge
        // missing playback time with silence. Real queued PCM always wins.
        if (started && pending.isEmpty() && (refillPending || gapNs >= 15_000_000L)) bridgeGap()
        if (stats.observe(now, ptsNs, contiguous)) {
            val underruns = runCatching { underruns() }.getOrDefault(-1)
            // XRuns count missed bursts, not failed devices. A healthy
            // writer can rack up hundreds during a single startup pause.
            // Preserve the retry budget for failed or stalled output.
            if (started && underruns - lastReportXruns >= 24) {
                gapBursts++
                if (pending.isEmpty()) bridgeGap()
            }
            if (underruns >= 0) lastReportXruns = underruns
            if (track != null || stream != 0L) {
                reserve?.let { resize(baseFrames + it.update(underruns, stats.feedGaps)) }
            }
            trace.audioReport = stats.report(underruns, droppedPcmBytes, droppedOpusPackets, peakPendingBytes) +
                if (reserve != null) " audioBufferFrames=$effectiveFrames audioAAudio=${if (stream != 0L) 1 else 0} audioRetries=$retries audioSilenceFrames=$silenceFrames audioGapBursts=$gapBursts audioTrackActive=${if (track != null) 1 else 0}" else ""
        }
    }

    private fun bridgeGap() {
        val written = device.bridgeGap(stream)
        if (written < 0) recover("gap-write-$written")
        else {
            silenceFrames += written
            // A full write may leave the reader ahead after a worker stall.
            // Check again on the next tick instead of spinning here.
            refillPending = written == 960
        }
    }

    private fun openDecoder(): MediaCodec {
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48000, 2)
            val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".toByteArray(Charsets.US_ASCII)).put(1).put(2).putShort(0).putInt(48000).putShort(0).put(0)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(head.array()))
            format.setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0).apply { flip() })
            format.setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000).apply { flip() })
            codec.configure(format, null, null, 0)
            codec.start()
            decoder = codec
            return codec
        } catch (error: Exception) {
            codec.release()
            throw error
        }
    }

    private fun applyMute(muted: Boolean) {
        if (appliedMute != muted) {
            val output = track
            if (output == null || output.setVolume(if (muted) 0f else 1f) == AudioTrack.SUCCESS) appliedMute = muted
        }
    }

    /** Borrowed native PCM is consumed or copied before this method returns. */
    fun feedPcm(pcm: ByteBuffer, muted: Boolean) {
        require(pcm.remaining() % 4 == 0)
        applyMute(muted)
        drainPcm()
        // Only during active playback. At 90 ms queued, try to move the
        // oldest samples to the device before accepting another PCM burst.
        // Keep the 100 ms cap and never wait for the mixer.
        if (started && pendingBytes + pcm.remaining() >= NVST_AUDIO_PENDING_LIMIT_BYTES * 9 / 10 &&
            reserve?.expandForPressure() == true) {
            resize(baseFrames + NvstAudioReserve.MAX_EXTRA)
            drainPcm()
        }
        consumePcm(pcm)
    }

    fun feed(bytes: ByteBuffer, ptsUs: Long, muted: Boolean) {
        val codec = decoder ?: openDecoder()
        applyMute(muted)
        drain()
        // This dedicated audio worker can wait briefly without holding up video or input.
        val index = codec.dequeueInputBuffer(5_000)
        if (index >= 0) {
            val size = bytes.remaining()
            codec.getInputBuffer(index)!!.apply { clear(); put(bytes) }
            codec.queueInputBuffer(index, 0, size, ptsUs, 0)
        } else {
            droppedOpusPackets++
            recordPressure("decoder-input-unavailable")
        }
        drain()
    }

    fun drain() {
        drainPcm()
        repeat(8) {
            val output = codec.dequeueOutputBuffer(info, 0)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || output == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) return@repeat
            if (output < 0) return
            try {
                codec.getOutputBuffer(output)?.let { pcm ->
                    pcm.position(info.offset)
                    pcm.limit(info.offset + info.size)
                    consumePcm(pcm)
                }
            } finally { codec.releaseOutputBuffer(output, false) }
        }
    }

    private fun consumePcm(pcm: ByteBuffer) {
        if (!pcm.hasRemaining()) return
        runCatching { recordingAudio(pcm.duplicate()) }
        if (pending.isEmpty() && (started || track != null)) writePcm(pcm)
        if (pcm.hasRemaining()) {
            // A stalled output cannot retain unbounded audio or block the video worker.
            val previousDroppedBytes = droppedPcmBytes
            while (pending.isNotEmpty() && pendingBytes + pcm.remaining() > NVST_AUDIO_PENDING_LIMIT_BYTES) {
                val dropped = pending.removeFirst()
                val droppedBytes = dropped.remaining()
                buffers.recycle(dropped)
                pendingBytes -= droppedBytes
                droppedPcmBytes += droppedBytes
            }
            if (pcm.remaining() <= NVST_AUDIO_PENDING_LIMIT_BYTES) {
                val retained = buffers.copy(pcm)
                pendingBytes += retained.remaining()
                peakPendingBytes = maxOf(peakPendingBytes, pendingBytes)
                pending.addLast(retained)
            } else {
                droppedPcmBytes += pcm.remaining()
            }
            if (droppedPcmBytes != previousDroppedBytes) {
                recordPressure("pcm-queue-overflow")
            }
        }
    }

    private fun drainPcm() {
        if (pending.isEmpty() || !prepareOutput()) return
        while (pending.isNotEmpty()) {
            val pcm = pending.first()
            val written = writePcm(pcm)
            if (written <= 0) return
            pendingBytes -= written
            if (pcm.hasRemaining()) return
            buffers.recycle(pending.removeFirst())
        }
    }

    private fun writeToDevice(pcm: ByteBuffer): Int {
        track?.let { return it.write(pcm, pcm.remaining(), AudioTrack.WRITE_NON_BLOCKING) }
        check(stream != 0L)
        val n = device.write(stream, pcm, pcm.position(), pcm.remaining(), appliedMute == true)
        if (n > 0) {
            blockedSinceMs = -1L
            pcm.position(pcm.position() + n)
            return n
        }
        if (n < 0) {
            recover("write-$n")
        } else {
            // Only consecutive failed writes count. A gap in packet supply
            // says nothing about whether the mixer is making progress.
            val now = SystemClock.elapsedRealtime()
            if (blockedSinceMs < 0L) blockedSinceMs = now
            if (now - blockedSinceMs >= 80) recover("blocked")
        }
        return 0
    }

    private fun writePcm(pcm: ByteBuffer): Int {
        val requested = pcm.remaining()
        val stats = timing
        val start = if (stats != null) System.nanoTime() else 0L
        val written = writeToDevice(pcm)
        check(written >= 0) { "NVST audio output write failed: $written" }
        stats?.write(requested, written, System.nanoTime() - start)
        return written
    }

    private fun recordPressure(event: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPressureLoggedAtMs < NVST_AUDIO_DIAGNOSTIC_INTERVAL_MS) return
        lastPressureLoggedAtMs = now
        NativeInputDiagnostics.retain("nvst.audio-pressure", diagnosticSummary(event))
    }

    private fun diagnosticSummary(event: String): String =
        "NVST audio event=$event droppedOpusPackets=$droppedOpusPackets " +
            "droppedPcmBytes=${pending.droppedBytes} pendingPcmBytes=${pending.size} " +
            "peakPendingPcmBytes=${pending.peakBytes} trackFrames=${track.bufferSizeInFrames} trackUnderruns=${track.underrunCount}"

    fun close() {
        try {
            NativeInputDiagnostics.addRetained(
                "nvst.audio-summary",
                "${diagnosticSummary("close")} trackUnderruns=${underruns()}",
            )
        } finally {
            try { decoder?.stop() } finally {
                try { decoder?.release() } finally { closeStream(); track?.release() }
            }
        }
    }
}
