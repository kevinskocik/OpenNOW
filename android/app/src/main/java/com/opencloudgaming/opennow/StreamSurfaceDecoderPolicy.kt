package com.opencloudgaming.opennow

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build

/** Reported direct 1080p and HEVC 720p offsets on Vivo Y56 running Android 15. Keep the user's output choice saved. */
internal fun needsVivoY56TextureOutput(
    settings: StreamSettings,
    manufacturer: String = Build.MANUFACTURER.orEmpty(),
    model: String = Build.MODEL.orEmpty(),
    device: String = Build.DEVICE.orEmpty(),
    sdk: Int = Build.VERSION.SDK_INT,
): Boolean = sdk == 35 && manufacturer.equals("vivo", ignoreCase = true) &&
    (model.equals("V2311", ignoreCase = true) || device.equals("V2225", ignoreCase = true)) &&
    (settings.codec == VideoCodec.H264 || settings.codec == VideoCodec.H265) &&
    when (streamResolutionPixels(settings)) {
        1920 to 1080 -> true
        1280 to 720 -> settings.codec == VideoCodec.H265
        else -> false
    }

/** Narrow opt-in for the verified Main 10 decoder and opaque NVST output. */
internal fun fireTvMain10Device(context: android.content.Context): Boolean =
    Build.MODEL == "AFTKRT" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isTvComparisonBuild(context)

internal fun StreamSettings.fireTvMain10Sdr(enabled: Boolean): Boolean {
    if (!enabled || !experimentalNvst || browserClientMode || hdrEnabled || codec != VideoCodec.H265 ||
        colorQuality != ColorQuality.TenBit420 || fps != 60) return false
    val (width, height) = streamResolutionPixels(this)
    return (width == 2560 && height == 1440) || (width == 3840 && height == 2160)
}

internal fun shouldPreferDirectSdrSurface(
    settings: StreamSettings,
    playStoreRelease: Boolean = BuildConfig.PLAY_STORE_RELEASE,
    needsTextureOutput: Boolean = needsVivoY56TextureOutput(settings),
    fireTvMain10: Boolean = false,
): Boolean {
    val output = if (settings.videoOutput == StreamVideoOutput.Default) {
        defaultStreamVideoOutput(playStoreRelease)
    } else settings.videoOutput
    return output == StreamVideoOutput.MediaCodecSurface && !needsTextureOutput && !settings.hdrEnabled &&
        (!settings.usesTenBitStreamProfile() || settings.fireTvMain10Sdr(fireTvMain10)) && !streamSharpnessShaderActive(
            streamSharpnessShaderStrength(settings.streamSharpeningEnabled, settings.streamSharpeningAmount),
        )
}

internal fun supportsFireTvBoostProfile(width: Int, height: Int, fps: Int, maxBitrateMbps: Int?): Boolean =
    fps == 60 && ((width == 3840 && height == 2160) ||
        (width == 2560 && height == 1440 && maxBitrateMbps == 50))

internal fun supportedSurfaceDecoder(base: String, preferred: String, supports: (String) -> Boolean): String? =
    when {
        supports(preferred) -> preferred
        preferred != base && supports(base) -> base
        else -> null
    }

internal fun sdrSurfaceDecoderConfiguration(
    codec: VideoCodec,
    approvedDecoderName: String,
    preferredName: String,
    width: Int,
    height: Int,
    fps: Int,
    tunePerformance: Boolean,
    lowLatency: Boolean,
    standardLowLatency: Boolean,
    fireTvLowLatency: Boolean = false,
    fireTvDecodeBoost: Boolean = false,
    maxBitrateMbps: Int? = null,
    main10Sdr: Boolean = false,
): SurfaceDecoderConfiguration? {
    if (width <= 0 || height <= 0 || fps <= 0) return null
    val mime = codec.mediaMimeType()
    val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull() ?: return null
    fun supports(name: String) = runCatching {
        val info = infos.firstOrNull { it.name == name } ?: return@runCatching false
        val caps = info.getCapabilitiesForType(mime)
        if (main10Sdr && (codec != VideoCodec.H265 || caps.profileLevels.none {
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
            })) return@runCatching false
        !info.isEncoder && CodecProbe.isOpenNowHardwareDecoderAllowed(info) &&
            caps.videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true
    }.getOrDefault(false)
    val name = supportedSurfaceDecoder(approvedDecoderName, preferredName, ::supports) ?: return null
    val useStandard = if (name == preferredName) {
        standardLowLatency
    } else {
        shouldEnableMediaTekStandardLowLatency(name, fps, supportsStandardLowLatencyDecoder(name, mime))
    }
    val mediaTekHints = fireTvLowLatency && !lowLatency && codec == VideoCodec.H265 &&
        name.equals("OMX.MTK.VIDEO.DECODER.HEVC", ignoreCase = true) && fps == 60
    val boost = mediaTekHints && fireTvDecodeBoost &&
        supportsFireTvBoostProfile(width, height, fps, maxBitrateMbps) &&
        Build.MODEL == "AFTKRT" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val format = MediaFormat.createVideoFormat(mime, width, height).apply {
        // Stream FPS is not capped to the display rate. 120/240/360 retain their exact hint.
        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        // Leave SDR colorimetry to the HEVC VUI. Do not inject HDR transfer or mastering metadata.
        if (main10Sdr) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
        if (tunePerformance) LowLatencyVideoDecoder.applyStreamFormat(this, name, fps, lowLatency, useStandard)
        if (mediaTekHints) LowLatencyVideoDecoder.applyMediaTekHints(this)
        if (boost) {
            // Resource hints only. Do not change stream cadence or frame-drop policy.
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_OPERATING_RATE, 2 * fps)
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
    }
    return SurfaceDecoderConfiguration(name, format, boosted = boost) { decoder ->
        if (mediaTekHints) {
            // Isolate the platform request from unsupported vendor extensions.
            if (boost) LowLatencyVideoDecoder.applyLowLatencyParameters({ decoder.setParameters(it) }, true, false)
            LowLatencyVideoDecoder.applyLowLatencyParameters({ decoder.setParameters(it) }, useStandard && !boost, true)
            NativeInputDiagnostics.addRetained("firetv-low-latency",
                "Requested HEVC MediaTek hints codec=$name platformLowLatency=$useStandard boost=$boost")
        } else LowLatencyVideoDecoder.applyStreamParameters({ decoder.setParameters(it) }, lowLatency, useStandard)
    }
}

internal fun hdrSurfaceDecoder(
    fps: Int,
    surface: () -> DecoderSurfaceTarget?,
    presentationMode: SurfacePresentationMode = SurfacePresentationMode.MediaCadence,
): MediaCodecSurfaceVideoDecoder =
    MediaCodecSurfaceVideoDecoder(fps, surface, hdr = true, presentationMode = presentationMode) { width, height, rate ->
        StreamHdr.decoderName(width, height, rate)?.let { name ->
            SurfaceDecoderConfiguration(name, StreamHdr.format(width, height, rate))
        }
    }
