package com.opencloudgaming.opennow

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class FireTvProfileInstrumentedTest {
    @Test fun prepareUhdLatencyTest() {
        val cap = InstrumentationRegistry.getArguments().getString("uhdLatencyMbps")?.toIntOrNull()
        assumeTrue(cap == 70 || cap == 90 || cap == 100)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(isTvComparisonBuild(context) && context.packageManager.hasSystemFeature("amazon.hardware.fire_tv"))
        val store = SettingsStore(context)
        val current = store.settings.value
        val stream = current.stream
        assertEquals(StreamPreset.Custom, current.streamPreset)
        assertEquals("3840x2160", stream.resolution)
        assertEquals(60, stream.fps)
        assertEquals(VideoCodec.H265, stream.codec)
        assertEquals(ColorQuality.EightBit420, stream.colorQuality)
        assertTrue(stream.experimentalNvst && shouldPreferDirectSdrSurface(stream))
        val target = stream.copy(maxBitrateMbps = requireNotNull(cap))
        val range = StreamNetworkAdaptation.nvstBitrateRange(target)
        assertEquals(cap * 1000, range.maximumKbps)
        assertEquals(cap * 1000, range.initialKbps)
        if (target != stream) assertTrue(kotlinx.coroutines.runBlocking { store.restore(current.copy(stream = target)) })
        assertTrue(SettingsStore(context).settings.value.stream == target)
        android.util.Log.i("OpenNOWProfile", "UHD60 NVST direct before=${stream.maxBitrateMbps} saved=${target.maxBitrateMbps} dynamic=${target.experimentalDynamicNetworkAdjustment}")
    }

    @Test fun enableQhd50Main10Sdr() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("enableQhd50Main10") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(fireTvMain10Device(context))
        val store = SettingsStore(context)
        val current = store.settings.value
        assertEquals(StreamPreset.Custom, current.streamPreset)
        val target = current.stream.copy(colorQuality = ColorQuality.TenBit420, hdrEnabled = false, hdrDisplay = null)
        assertEquals("2560x1440", target.resolution)
        assertEquals(50, target.maxBitrateMbps)
        assertTrue(target.fireTvMain10Sdr(true))
        assertTrue(shouldPreferDirectSdrSurface(target, fireTvMain10 = true))
        assertTrue(kotlinx.coroutines.runBlocking { store.restore(current.copy(stream = target)) })
        val saved = SettingsStore(context).settings.value.stream
        assertTrue(saved == target)
        assertEquals(ColorQuality.TenBit420, saved.adjustedForDevice(null, true).colorQuality)
        android.util.Log.i("OpenNOWProfile", "Saved ${saved.resolution} fps=${saved.fps} cap=${saved.maxBitrateMbps} color=${saved.colorQuality} hdr=${saved.hdrEnabled}")
    }

    @Test fun verifyQhd50Boost() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyQhd50") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val active = SettingsStore(context).settings.value
        val stream = active.stream
        assertEquals(StreamPreset.Custom, active.streamPreset)
        assertEquals("2560x1440", stream.resolution)
        assertEquals(60, stream.fps)
        assertEquals(50, stream.maxBitrateMbps)
        assertEquals(VideoCodec.H265, stream.codec)
        assertTrue(stream.experimentalNvst && shouldPreferDirectSdrSurface(stream))
        val (width, height) = streamResolutionPixels(stream)
        val config = checkNotNull(sdrSurfaceDecoderConfiguration(stream.codec,
            "OMX.MTK.VIDEO.DECODER.HEVC", width, height, stream.fps,
            tunePerformance = true, lowLatency = active.nativeLowLatencyDecoder,
            standardLowLatency = false, fireTvLowLatency = true, fireTvDecodeBoost = true,
            maxBitrateMbps = stream.maxBitrateMbps))
        assertTrue(config.boosted)
        assertEquals(1, config.format.getInteger(android.media.MediaFormat.KEY_LOW_LATENCY))
        assertEquals(120, config.format.getInteger(android.media.MediaFormat.KEY_OPERATING_RATE))
        assertEquals(0, config.format.getInteger(android.media.MediaFormat.KEY_PRIORITY))
        val texture = android.graphics.SurfaceTexture(false)
        val surface = android.view.Surface(texture)
        try {
            val codec = android.media.MediaCodec.createByCodecName(config.name)
            try {
                codec.configure(config.format, surface, null, 0)
                codec.start()
                config.onStarted(codec)
                codec.stop()
            } finally { codec.release() }
        } finally {
            surface.release()
            texture.release()
        }
    }

    @Test fun prepareQhd50Comparison() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("prepareQhd50") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(isTvComparisonBuild(context) && context.packageManager.hasSystemFeature("amazon.hardware.fire_tv"))
        val store = SettingsStore(context)
        val current = store.settings.value
        val stream = current.stream
        assertEquals(StreamPreset.Custom, current.streamPreset)
        assertTrue(stream.resolution in setOf("3840x2160", "2560x1440"))
        assertEquals(60, stream.fps)
        assertEquals(VideoCodec.H265, stream.codec)
        assertTrue(stream.experimentalNvst && shouldPreferDirectSdrSurface(stream))
        val target = stream.copy(resolution = "2560x1440", maxBitrateMbps = 50)
        if (stream != target) {
            assertTrue(kotlinx.coroutines.runBlocking { store.restore(current.copy(stream = target)) })
        }
        val saved = SettingsStore(context).settings.value
        assertEquals(StreamPreset.Custom, saved.streamPreset)
        assertTrue(saved.stream == target)
        android.util.Log.i("OpenNOWProfile", "Saved ${saved.stream.resolution} fps=${saved.stream.fps} Mbps=${saved.stream.maxBitrateMbps}")
    }

    @Test fun verifyUhd50Profile() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyUhd50") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val active = SettingsStore(context).settings.value
        assertEquals(StreamPreset.Custom, active.streamPreset)
        val stream = active.stream
        assertEquals("3840x2160", stream.resolution)
        assertEquals(60, stream.fps)
        assertEquals(50, stream.maxBitrateMbps)
        assertEquals(VideoCodec.H265, stream.codec)
        assertTrue(stream.experimentalNvst && shouldPreferDirectSdrSurface(stream))
    }

    @Test fun prepareUhdComparison() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("prepareUhdComparison") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(isTvComparisonBuild(context) && context.packageManager.hasSystemFeature("amazon.hardware.fire_tv"))
        val store = SettingsStore(context)
        val current = store.settings.value
        val stream = current.stream
        val target = current.withFireTv4kDefaults().stream
        android.util.Log.i("OpenNOWProfile", "before=${stream.resolution} fps=${stream.fps} " +
            "Mbps=${stream.maxBitrateMbps} codec=${stream.codec} output=${stream.videoOutput} nvst=${stream.experimentalNvst}")
        assertEquals(target.fps, stream.fps)
        assertEquals(target.maxBitrateMbps, stream.maxBitrateMbps)
        assertEquals(target.codec, stream.codec)
        assertTrue(stream.experimentalNvst && shouldPreferDirectSdrSurface(stream))
        if (stream.resolution != target.resolution) {
            assertEquals("2560x1440", stream.resolution)
            val next = current.copy(stream = stream.copy(resolution = target.resolution))
            assertTrue(kotlinx.coroutines.runBlocking { store.restore(next) })
        }
        assertEquals(target.resolution, SettingsStore(context).settings.value.stream.resolution)
    }

    // Opt in only immediately after deployment. Users can change any setting afterward.
    @Test fun installedProfile() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("verifyFireTvDefaults") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = ExternalPrefs.get(context, "opennow_native")
        assertEquals("true", prefs.getString("fire_tv_4k_defaults_v1", null))
        val saved = OpenNowJson.decodeFromString<AppSettings>(checkNotNull(prefs.getString("settings", null)))
        assertTrue(saved == saved.withFireTv4kDefaults())
        val active = SettingsStore(context).settings.value
        assertEquals(StreamPreset.Custom, active.streamPreset)
        assertTrue(active.stream == saved.stream)
        assertTrue(shouldPreferDirectSdrSurface(active.stream))
    }
}
