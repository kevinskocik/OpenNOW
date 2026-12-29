package com.opencloudgaming.opennow

import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder

/** Fire TV NVST can retry direct output once. A switch to textures is final for this decoder. */
internal class SurfaceOrTextureVideoDecoder(
    private val surfaceDecoder: VideoDecoder,
    private val textureDecoder: VideoDecoder,
    private val useSurface: () -> Boolean,
    private val surfaceFailure: () -> String?,
    private val requestTexture: (String) -> Unit,
    private val prepareDirectRetry: ((String) -> Unit)? = null,
) : VideoDecoder {
    private var retried = false
    private var settings: VideoDecoder.Settings? = null
    private var callback: VideoDecoder.Callback? = null
    private var active: VideoDecoder? = null
    private var usingTexture = false

    internal val canBorrowEncodedInput: Boolean
        get() = surfaceDecoder.supportsBorrowedNvstInput() && textureDecoder.supportsBorrowedNvstInput()

    override fun initDecode(settings: VideoDecoder.Settings?, decodeCallback: VideoDecoder.Callback?): VideoCodecStatus {
        if (settings == null || decodeCallback == null) return VideoCodecStatus.ERR_PARAMETER
        if (active != null) return VideoCodecStatus.ERROR
        this.settings = settings
        callback = decodeCallback
        usingTexture = !useSurface()
        active = if (usingTexture) textureDecoder else surfaceDecoder
        val result = active!!.initDecode(settings, decodeCallback)
        if (!usingTexture && result != VideoCodecStatus.OK) return switchToTexture("surface initialization failed")
        if (result != VideoCodecStatus.OK) {
            active?.release()
            active = null
        }
        return result
    }

    override fun decode(frame: EncodedImage?, info: VideoDecoder.DecodeInfo?): VideoCodecStatus {
        if (active == null) return VideoCodecStatus.UNINITIALIZED
        val initialFailure = surfaceFailure()
        if (!usingTexture && (!useSurface() || initialFailure != null)) {
            if (initialFailure != null && useSurface() && canRetry()) return retryDirect(initialFailure)
            val initialized = switchToTexture(initialFailure ?: "texture frames requested")
            if (initialized != VideoCodecStatus.OK) return initialized
        }
        val result = active!!.decode(frame, info)
        val decodeFailure = surfaceFailure()
        if (!usingTexture && decodeFailure != null) {
            if (useSurface() && canRetry()) return retryDirect(decodeFailure)
            val initialized = switchToTexture(decodeFailure)
            return if (initialized == VideoCodecStatus.OK) textureDecoder.decode(frame, info) else initialized
        }
        return result
    }

    private fun canRetry() = prepareDirectRetry != null && !retried

    private fun retryDirect(reason: String): VideoCodecStatus {
        retried = true
        active = null
        val released = surfaceDecoder.release()
        if (released != VideoCodecStatus.OK) return released
        prepareDirectRetry!!.invoke(reason)
        active = surfaceDecoder
        val result = surfaceDecoder.initDecode(settings, callback)
        // Never replay borrowed input or send a delta into a fresh codec. NO_OUTPUT
        // makes NVST retire the packet and request a keyframe without reconnecting.
        if (result == VideoCodecStatus.OK) return VideoCodecStatus.NO_OUTPUT
        val fallback = switchToTexture("surface retry initialization failed")
        return if (fallback == VideoCodecStatus.OK) VideoCodecStatus.NO_OUTPUT else fallback
    }

    private fun switchToTexture(reason: String): VideoCodecStatus {
        // Hiding the direct SurfaceView abandons its native window. MediaCodec
        // must finish disconnecting from it first, even if configure failed.
        val previous = active
        active = null
        val released = previous?.release()
        if (released != null && released != VideoCodecStatus.OK) return released
        usingTexture = true
        requestTexture(reason)
        active = textureDecoder
        // The ordinary hardware texture decoder requests a keyframe after init. Its recovery
        // stays inside the current WebRTC/NVST session rather than reconnecting signaling.
        val result = textureDecoder.initDecode(settings, callback)
        if (result != VideoCodecStatus.OK) {
            textureDecoder.release()
            active = null
        }
        return result
    }

    override fun release(): VideoCodecStatus {
        val previous = active
        active = null
        settings = null
        callback = null
        return previous?.release() ?: VideoCodecStatus.OK
    }

    override fun getImplementationName(): String =
        active?.implementationName ?: "${surfaceDecoder.implementationName}+texture-fallback"
}
