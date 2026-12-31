package com.opencloudgaming.opennow

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import com.opencloudgaming.opennow.NvstVideoPipeline.Count
import android.util.LongSparseArray
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A receive-only opaque frame. WebRTC schedules its presentation and records decoder statistics;
 * pixels remain in the MediaCodec output buffer until the sink presents it. Dropped frames release
 * the buffer without displaying it. There is deliberately no lossy 8-bit I420 readback of HDR.
 */
internal class MediaCodecSurfaceBuffer(
    private val width: Int,
    private val height: Int,
    private val finish: (Boolean) -> Boolean,
) : VideoFrame.Buffer {
    private val references = AtomicInteger(1)
    private val finished = AtomicBoolean(false)
    override fun getWidth() = width
    override fun getHeight() = height
    override fun toI420(): VideoFrame.I420Buffer? = null
    override fun retain() { check(references.incrementAndGet() > 1) }
    override fun release() {
        if (references.decrementAndGet() == 0 && finished.compareAndSet(false, true)) finish(false)
    }
    fun present(): Boolean = finished.compareAndSet(false, true) && finish(true)
    override fun cropAndScale(cropX: Int, cropY: Int, cropWidth: Int, cropHeight: Int,
        scaleWidth: Int, scaleHeight: Int): VideoFrame.Buffer {
        // Receive sinks must render the complete decoded frame; view layout owns aspect fitting.
        require(cropX == 0 && cropY == 0 && cropWidth == width && cropHeight == height &&
            scaleWidth == width && scaleHeight == height)
        retain()
        return this
    }
}

// Between display (-4) and urgent display (-8). Reserve this for brief
// video handoffs, leaving packet processing and controller scheduling alone.
internal const val FIRE_TV_VIDEO_PRIORITY = Process.THREAD_PRIORITY_DISPLAY - 2

internal class DecoderSurfaceTarget(val surface: Surface) {
    @Volatile var refresh: DisplayRefresh? = null
}

internal data class SurfaceDecoderConfiguration(
    val name: String,
    val format: MediaFormat,
    val boosted: Boolean = false,
    val onStarted: (MediaCodec) -> Unit = {},
)

/** Shared opaque surface decoder for SDR and HDR. Input/output callbacks replace polling. */
internal class MediaCodecSurfaceVideoDecoder(
    private val fps: Int,
    private val surface: () -> DecoderSurfaceTarget?,
    private val hdr: Boolean,
    private val presentationMode: SurfacePresentationMode = SurfacePresentationMode.MediaCadence,
    private val fireTvNvst: Boolean = false,
    private val pipeline: NvstVideoPipeline? = null,
    private val configuration: (Int, Int, Int) -> SurfaceDecoderConfiguration?,
) : VideoDecoder {
    private data class FrameInfo(val timestampNs: Long, val rotation: Int, val queuedAtMs: Long, val size: Int,
        var stageStartNs: Long)
    private data class PendingFrame(val buffer: ByteBuffer, val info: FrameInfo)
    private val encodedBuffers = MediaBufferPool(
        compact = fireTvNvst && presentationMode.lowLatencyDecoder,
    )
    private val pendingFrames = java.util.ArrayDeque<PendingFrame>()
    private val inputSlots = java.util.ArrayDeque<Int>()
    private val lock = Any()
    private val buffering = SurfaceBufferingPolicy()
    private var boostParameters: ((MediaCodec) -> Unit)? = null
    var retryWithBoost = false
        private set
    private val queuePolicy = SurfaceDecoderQueuePolicy(fps, fireTvNvst)
    private val presentationClock = SurfacePresentationClock(fps, presentationMode, fireTvNvst)
    private var queuedBytes = 0L
    private var inputCount = 0
    private var outputCount = 0
    private var outputCallbackCount = 0
    private var presentedCount = 0
    private var codec: MediaCodec? = null
    private var outputSurface: DecoderSurfaceTarget? = null
    private var callback: VideoDecoder.Callback? = null
    private var width = 0
    private var height = 0
    private var outputWidth = 0
    private var outputHeight = 0
    private var rotation = 0
    private var generation = 0
    private var nextPtsUs = 0L
    // MediaCodec timestamps are primitive longs; avoid a boxed key and map
    // entry per frame. nextPtsUs increases, so the first key is the oldest input.
    private val frames = LongSparseArray<FrameInfo>()
    private var needsKeyFrame = true
    private var running = false
    private var callbackThread: HandlerThread? = null
    private var telemetry: Handler? = null
    private var renderTiming: SurfaceRenderTiming? = null
    @Volatile private var failureReason: String? = null

    // A callback from an abandoned window belongs to that target. Let decode()
    // bind the replacement on a keyframe without spending the direct retry.
    fun currentSurfaceFailure(): String? {
        if (!fireTvNvst || failureReason == null) return failureReason
        return synchronized(lock) {
            val bound = outputSurface
            if (bound != null && (surface() !== bound || !bound.surface.isValid)) {
                stopCodecLocked()
            }
            failureReason
        }
    }

    override fun initDecode(settings: VideoDecoder.Settings?, decodeCallback: VideoDecoder.Callback?): VideoCodecStatus {
        if (settings == null || decodeCallback == null) return VideoCodecStatus.ERR_PARAMETER
        synchronized(lock) {
            if (running) return VideoCodecStatus.ERROR
            width = settings.width
            height = settings.height
            callback = decodeCallback
            failureReason = null
            needsKeyFrame = true
            val priority = when {
                fireTvNvst && presentationMode.lowLatencyDecoder ->
                    FIRE_TV_VIDEO_PRIORITY
                fireTvNvst -> Process.THREAD_PRIORITY_DISPLAY
                else -> Process.THREAD_PRIORITY_DEFAULT
            }
            callbackThread = HandlerThread("OpenNOW-surface-codec", priority).also { it.start() }
            if (pipeline != null && presentationMode.adaptive) {
                // Keep batched render notifications and diagnostics off the codec looper.
                val worker = HandlerThread("OpenNOW-render-stats").also { it.start() }
                telemetry = Handler(worker.looper)
            }
            retryWithBoost = false
            running = true
        }
        return VideoCodecStatus.OK
    }

    override fun decode(frame: EncodedImage?, info: VideoDecoder.DecodeInfo?): VideoCodecStatus = synchronized(lock) {
        if (!running || frame == null) return@synchronized VideoCodecStatus.UNINITIALIZED
        val target = surface()?.takeIf { it.surface.isValid }
        if (target == null) {
            stopCodecLocked()
            return@synchronized VideoCodecStatus.NO_OUTPUT
        }
        val nextWidth = frame.encodedWidth.takeIf { it > 0 } ?: width
        val nextHeight = frame.encodedHeight.takeIf { it > 0 } ?: height
        if (failureReason != null || target !== outputSurface || nextWidth != width || nextHeight != height || frame.rotation != rotation) {
            stopCodecLocked()
        }
        if (needsKeyFrame && frame.frameType != EncodedImage.FrameType.VideoFrameKey) return@synchronized VideoCodecStatus.ERROR
        try {
            val boost = boostParameters
            if (boost != null) {
                when (buffering.input(frame.frameType == EncodedImage.FrameType.VideoFrameKey)) {
                    SurfaceBufferingPolicy.Action.REAPPLY -> {
                        pipeline?.count(Count.boostReapplies)
                        boost(checkNotNull(codec))
                    }
                    SurfaceBufferingPolicy.Action.REQUEST_IDR -> {
                        pipeline?.count(Count.bufferIdrs)
                        pipeline?.requestBufferingIdr = true
                    }
                    SurfaceBufferingPolicy.Action.RESTART -> {
                        pipeline?.count(Count.bufferRestarts)
                        stopCodecLocked()
                    }
                    SurfaceBufferingPolicy.Action.NONE -> Unit
                }
            }
            if (codec == null) {
                val selected = configuration(nextWidth, nextHeight, fps)
                    ?: return@synchronized failLocked("unsupported size/rate/profile")
                width = nextWidth
                height = nextHeight
                rotation = frame.rotation
                outputWidth = width
                outputHeight = height
                val decoder = MediaCodec.createByCodecName(selected.name)
                // Publish before configuring so failures and late callbacks can be released safely.
                codec = decoder
                outputSurface = target
                val codecGeneration = generation
                val handler = Handler(callbackThread!!.looper)
                decoder.setCallback(codecCallbacks(codecGeneration), handler)
                selected.format.setInteger(MediaFormat.KEY_ROTATION, rotation)
                decoder.configure(selected.format, target.surface, null, 0)
                decoder.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                decoder.start()
                pipeline?.let { trace ->
                    trace.count(Count.starts)
                    try {
                        val timing = telemetry?.let {
                            SurfaceRenderTiming(trace, fps, Build.MODEL, Build.VERSION.SDK_INT, selected.name)
                        }
                        decoder.setOnFrameRenderedListener({ _, ptsUs, timeNs ->
                            if (timing != null) timing.rendered(ptsUs, timeNs) else trace.rendered(timeNs)
                        }, telemetry ?: handler)
                        renderTiming = timing
                    } catch (_: RuntimeException) {
                        // Optional vendor telemetry must never trigger decoder fallback.
                        trace.count(Count.listenerError)
                    }
                }
                pipeline?.codecOutput = "outputBits=unknown"
                pipeline?.hevcInput = null
                selected.onStarted(decoder)
                if (selected.boosted) {
                    pipeline?.count(Count.boostStarts)
                    boostParameters = selected.onStarted
                }
                failureReason = null
                NativeInputDiagnostics.addRetained("surface-decoder",
                    "MediaCodec direct surface decoder=${selected.name} size=${width}x$height fps=$fps hdr=$hdr async=true presentation=$presentationMode")
            }
            val nowMs = SystemClock.elapsedRealtime()
            val pending = pendingFrames.peekFirst()
            if (pending != null && queuePolicy.staleStartupQueue(pending.info.queuedAtMs, nowMs)) {
                val count = pendingFrames.size
                pipeline?.count(Count.stale, count)
                while (pendingFrames.isNotEmpty()) {
                    val stale = pendingFrames.removeFirst()
                    queuedBytes -= stale.info.size
                    encodedBuffers.recycle(stale.buffer)
                }
                needsKeyFrame = true
                NativeInputDiagnostics.addRetained("nvst.surface-resync", "NVST direct startup discarded=$count")
                if (frame.frameType != EncodedImage.FrameType.VideoFrameKey) return@synchronized VideoCodecStatus.NO_OUTPUT
            }
            // Only metadata remains after queueInputBuffer. A very late callback
            // for a retired timestamp follows the existing unmatched release path.
            while (frames.size() > 0 &&
                queuePolicy.canRetireSubmitted(frames.keyAt(0), frames.valueAt(0).queuedAtMs, nowMs)) {
                queuedBytes -= frames.valueAt(0).size
                frames.removeAt(0)
                pipeline?.count(Count.retiredInputs)
            }
            val oldestMs = minOf((if (frames.size() > 0) frames.valueAt(0).queuedAtMs else nowMs),
                pendingFrames.peekFirst()?.info?.queuedAtMs ?: nowMs)
            queuePolicy.failure(frames.size() + pendingFrames.size, queuedBytes + frame.buffer.remaining(),
                nowMs - oldestMs, nowMs)?.let { reason ->
                if (!queuePolicy.takeDirectRecovery()) {
                    // The format was accepted. A full queue is not a tuning rejection.
                    retryWithBoost = boostParameters != null
                    return@synchronized failLocked(reason)
                }
                // Release all queued references and keep the same SurfaceView and NVST
                // session. NO_OUTPUT asks for a fresh IDR to configure a new codec.
                pipeline?.lastQueueRestart = reason.replace(' ', '_') +
                    "_pending=${pendingFrames.size}_submitted=${frames.size()}_oldestMs=${nowMs - oldestMs}"
                pipeline?.count(Count.queueRestarts)
                NativeInputDiagnostics.addRetained("nvst.surface-restart",
                    "NVST restarting direct codec: $reason pending=${pendingFrames.size} inCodec=${frames.size()}")
                stopCodecLocked()
                return@synchronized VideoCodecStatus.NO_OUTPUT
            }
            if (presentationMode == SurfacePresentationMode.FireTvAdaptive &&
                queuePolicy.atPlaybackLimit(frames.size(), pendingFrames.size, nowMs)) {
                // Let accepted references drain. Never drop an arbitrary HEVC
                // delta and continue the dependent chain. NVST requests an IDR
                // on NO_OUTPUT and the decoder stays attached to its surface.
                pipeline?.count(Count.queueLimitHits)
                needsKeyFrame = true
                return@synchronized VideoCodecStatus.NO_OUTPUT
            }
            if (pipeline != null && frame.frameType == EncodedImage.FrameType.VideoFrameKey &&
                codec?.name?.contains("hevc", ignoreCase = true) == true) {
                hevcPrecision(frame.buffer)?.let { pipeline.hevcInput = it }
            }
            val frameInfo = FrameInfo(frame.captureTimeNs, frame.rotation, nowMs, frame.buffer.remaining(),
                if (pipeline != null) System.nanoTime() else 0L)
            queuedBytes += frameInfo.size
            needsKeyFrame = false
            if (pendingFrames.isEmpty() && inputSlots.isNotEmpty()) {
                // Borrowed native data is safe only while this decode call is still executing.
                queueInputLocked(codec!!, inputSlots.removeFirst(), frame.buffer, frameInfo)
            } else {
                pendingFrames.addLast(PendingFrame(encodedBuffers.copy(frame.buffer), frameInfo))
                feedInputLocked(codec!!)
            }
            VideoCodecStatus.OK
        } catch (error: Exception) {
            failLocked("input/configure", error)
        }
    }

    private fun codecCallbacks(codecGeneration: Int) = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(decoder: MediaCodec, index: Int) {
            synchronized(lock) {
                if (!isCurrentCodec(decoder, codecGeneration) || failureReason != null) return
                inputSlots.addLast(index)
                try { feedInputLocked(decoder) }
                catch (error: Exception) { failLocked("input callback", error) }
            }
        }

        override fun onOutputBufferAvailable(decoder: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            val callbackNs = if (pipeline != null || boostParameters != null) System.nanoTime() else 0L
            val delivery = synchronized(lock) {
                if (!isCurrentCodec(decoder, codecGeneration)) return
                try {
                    outputCallbackCount++
                    val ptsUs = info.presentationTimeUs
                    val frame = frames[ptsUs]
                    frames.remove(info.presentationTimeUs)
                    if (frame != null) queuedBytes -= frame.size
                    if (frame == null || failureReason != null || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        pipeline?.count(if (frame == null) Count.unmatched else Count.discarded)
                        if (frame == null) NativeInputDiagnostics.addRetained("surface-unmatched-output",
                            "surface output unmatched ptsUs=${info.presentationTimeUs} flags=${info.flags} " +
                                "oldestPtsUs=${(if (frames.size() > 0) frames.keyAt(0) else null)} newestPtsUs=$nextPtsUs callbacks=$outputCallbackCount")
                        decoder.releaseOutputBuffer(index, false)
                        return
                    }
                    queuePolicy.outputProduced(SystemClock.elapsedRealtime(), ptsUs)
                    outputCount++
                    if (boostParameters != null) buffering.output(callbackNs - frame.stageStartNs, nextPtsUs > ptsUs)
                    pipeline?.output(frame.stageStartNs, callbackNs = callbackNs, laterInputQueued = nextPtsUs > ptsUs)
                    val buffer = MediaCodecSurfaceBuffer(outputWidth, outputHeight) { render ->
                        synchronized(lock) {
                            if (!isCurrentCodec(decoder, codecGeneration)) false
                            else try {
                                val present = render && failureReason == null && surface() === outputSurface && outputSurface?.surface?.isValid == true
                                // WebRTC has already paced sink delivery. Only direct NVST
                                // callbacks need an additional media clock for SurfaceView.
                                if (present) {
                                    val now = System.nanoTime()
                                    val refresh = outputSurface?.refresh
                                    val target = presentationClock.next(frame.timestampNs, now, refresh,
                                        renderTiming?.releaseAdvanceNs ?: 0L)
                                    renderTiming?.schedule(ptsUs, presentationClock.expectedVsyncNs, target, refresh?.periodNs ?: 0L, now)
                                    if (fireTvNvst && presentationMode.immediateRelease) {
                                        decoder.releaseOutputBuffer(index, true)
                                    } else {
                                        decoder.releaseOutputBuffer(index, target)
                                    }
                                    pipeline?.submitted(target, now, refresh?.periodNs ?: 0L, presentationClock.expectedVsyncNs)
                                    if (renderTiming != null && target - now > 1_500_000_000L / fps.coerceAtLeast(1)) {
                                        pipeline?.count(Count.extendedLead)
                                    }
                                    presentedCount++
                                    retainProgressLocked()
                                } else {
                                    decoder.releaseOutputBuffer(index, false)
                                    pipeline?.count(Count.discarded)
                                }
                                present
                            } catch (error: Exception) {
                                failLocked("output release", error)
                                false
                            }
                        }
                    }
                    Triple(VideoFrame(buffer, frame.rotation, frame.timestampNs),
                        (SystemClock.elapsedRealtime() - frame.queuedAtMs).toInt(), callback)
                } catch (error: Exception) {
                    failLocked("output callback", error)
                    return
                }
            }
            // Do not call WebRTC under the codec lock: rendering/dropped-frame release returns slots.
            try { delivery.third?.onDecodedFrame(delivery.first, delivery.second, null) }
            catch (error: Exception) {
                synchronized(lock) {
                    if (isCurrentCodec(decoder, codecGeneration)) failLocked("frame delivery", error)
                }
            }
            finally { delivery.first.release() }
        }

        override fun onOutputFormatChanged(decoder: MediaCodec, format: MediaFormat) {
            synchronized(lock) {
                if (!isCurrentCodec(decoder, codecGeneration)) return
                try {
                    outputWidth = croppedDimension(format, "crop-left", "crop-right", MediaFormat.KEY_WIDTH, width)
                    outputHeight = croppedDimension(format, "crop-top", "crop-bottom", MediaFormat.KEY_HEIGHT, height)
                    require(outputWidth > 0 && outputHeight > 0)
                    pipeline?.let { trace ->
                        // Opaque surfaces often omit precision. Never infer output depth from the input profile.
                        fun value(key: String) = runCatching { format.integerOrNull(key) }.getOrNull()
                        val color = value(MediaFormat.KEY_COLOR_FORMAT)
                        val depth = value("bit-depth") ?: value("bit-depth-luma") ?:
                            if (color == android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010) 10 else null
                        trace.codecOutput = "outputBits=${depth ?: "unknown"} outputColor=$color" +
                            " outputProfile=${value(MediaFormat.KEY_PROFILE)} outputTransfer=${value(MediaFormat.KEY_COLOR_TRANSFER)}" +
                            " outputStandard=${value(MediaFormat.KEY_COLOR_STANDARD)}"
                    }
                    NativeInputDiagnostics.addRetained("codec-output-format",
                        "MediaCodec direct output hdrRequested=$hdr format=$format")
                    if (hdr && !hdrOutputColorSupported(format.integerOrNull(MediaFormat.KEY_COLOR_STANDARD),
                            format.integerOrNull(MediaFormat.KEY_COLOR_TRANSFER))) {
                        failLocked("HDR output color conversion")
                        return
                    }
                    // Format changes can reset scaling mode. Surface layout owns aspect fitting.
                    decoder.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                } catch (error: Exception) { failLocked("format callback", error) }
            }
        }

        override fun onError(decoder: MediaCodec, error: MediaCodec.CodecException) {
            synchronized(lock) {
                if (isCurrentCodec(decoder, codecGeneration)) failLocked("codec callback", error)
            }
        }
    }

    private fun isCurrentCodec(decoder: MediaCodec, codecGeneration: Int): Boolean =
        running && codec === decoder && generation == codecGeneration

    private fun failLocked(operation: String, error: Exception): VideoCodecStatus {
        if (failureReason == null) NativeInputDiagnostics.addRetained("surface-decoder-exception",
            "MediaCodec direct surface $operation ${mediaCodecFailureDetail(error)}")
        return failLocked("$operation ${error.javaClass.simpleName}: ${error.message.orEmpty().take(512)}")
    }

    private fun failLocked(reason: String): VideoCodecStatus {
        if (failureReason != null) return VideoCodecStatus.ERROR
        failureReason = reason
        NativeInputDiagnostics.addRetained("surface-decoder-error",
            "MediaCodec direct surface failure=$reason hdr=$hdr input=$inputCount output=$outputCount " +
                "presented=$presentedCount callbacks=$outputCallbackCount pending=${pendingFrames.size} inCodec=${frames.size()}")
        return VideoCodecStatus.ERROR
    }

    private fun feedInputLocked(decoder: MediaCodec) {
        while (pendingFrames.isNotEmpty() && inputSlots.isNotEmpty()) {
            val index = inputSlots.removeFirst()
            val pending = pendingFrames.removeFirst()
            try {
                queueInputLocked(decoder, index, pending.buffer, pending.info)
            } finally { encodedBuffers.recycle(pending.buffer) }
        }
    }

    private fun queueInputLocked(decoder: MediaCodec, index: Int, source: ByteBuffer, info: FrameInfo) {
        val input = decoder.getInputBuffer(index) ?: error("Missing surface codec input buffer")
        input.clear()
        require(info.size <= input.remaining()) { "Encoded frame exceeds codec buffer bytes=${info.size} capacity=${input.remaining()}" }
        input.put(source.duplicate())
        nextPtsUs = maxOf(nextPtsUs + 1, info.timestampNs / 1000)
        frames.append(nextPtsUs, info)
        val inputNs = if (pipeline != null || boostParameters != null) System.nanoTime() else 0L
        decoder.queueInputBuffer(index, 0, info.size, nextPtsUs, 0)
        pipeline?.queued(inputNs - info.stageStartNs, System.nanoTime() - inputNs)
        info.stageStartNs = inputNs
        inputCount++
    }

    private fun MediaFormat.integerOrNull(key: String): Int? = if (containsKey(key)) getInteger(key) else null
    private fun croppedDimension(format: MediaFormat, start: String, end: String, size: String, fallback: Int): Int =
        if (format.containsKey(start) && format.containsKey(end)) format.getInteger(end) - format.getInteger(start) + 1
        else if (format.containsKey(size)) format.getInteger(size) else fallback

    private fun stopCodecLocked() {
        generation++
        val previous = codec
        codec = null
        outputSurface = null
        failureReason = null
        pipeline?.count(Count.flushed, frames.size() + pendingFrames.size)
        frames.clear()
        inputSlots.clear()
        pendingFrames.clear()
        encodedBuffers.clear()
        queuedBytes = 0
        queuePolicy.reset()
        buffering.reset()
        boostParameters = null
        presentationClock.reset()
        renderTiming = null
        inputCount = 0
        outputCount = 0
        outputCallbackCount = 0
        presentedCount = 0
        needsKeyFrame = true
        if (previous != null) {
            runCatching { previous.stop() }
            runCatching { previous.release() }
        }
    }

    override fun release(): VideoCodecStatus {
        val worker = synchronized(lock) {
            running = false
            stopCodecLocked()
            telemetry?.looper?.quitSafely()
            telemetry = null
            callback = null
            callbackThread.also { callbackThread = null }
        }
        worker?.quitSafely()
        if (worker != null && Thread.currentThread() !== worker) worker.join(1000)
        return if (worker?.isAlive == true && Thread.currentThread() !== worker) VideoCodecStatus.TIMEOUT else VideoCodecStatus.OK
    }

    override fun getImplementationName() = "OpenNOW-MediaCodec-${if (hdr) "HDR10" else "SDR"}-Surface"

    private fun retainProgressLocked() {
        if (presentedCount == 1 || presentedCount % fps.coerceAtLeast(1) == 0) {
            val message = "MediaCodec direct surface progress input=$inputCount output=$outputCount presented=$presentedCount " +
                    "pending=${pendingFrames.size} inCodec=${frames.size()} queuedBytes=$queuedBytes hdr=$hdr"
            val stats = telemetry
            if (stats == null) NativeInputDiagnostics.addRetained("surface-decoder-progress", message)
            else stats.post { NativeInputDiagnostics.addRetained("surface-decoder-progress", message) }
        }
    }
}
