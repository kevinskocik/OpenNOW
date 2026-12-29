package com.opencloudgaming.opennow

import androidx.annotation.Keep
import java.nio.ByteBuffer

internal interface NvstAudioDevice {
    fun tryOpen(capacity: Int): Long
    fun resize(handle: Long, frames: Int): Int
    fun start(handle: Long): Int
    fun write(handle: Long, pcm: ByteBuffer, offset: Int, bytes: Int, muted: Boolean): Int
    fun bridgeGap(handle: Long): Int
    fun xruns(handle: Long): Int
    fun close(handle: Long)
}

/** Synchronous JNI calls only. A retired stream transfers exclusively to its closing thread. */
@Keep
internal object FireTvAudio : NvstAudioDevice {
    private val loaded = runCatching { System.loadLibrary("opennow_native") }.isSuccess
    override fun tryOpen(capacity: Int): Long =
        if (loaded) runCatching { open(capacity) }.getOrDefault(0L) else 0L

    private external fun open(capacity: Int): Long
    external override fun resize(handle: Long, frames: Int): Int
    external override fun start(handle: Long): Int
    external override fun write(handle: Long, pcm: ByteBuffer, offset: Int, bytes: Int, muted: Boolean): Int
    external override fun bridgeGap(handle: Long): Int
    external override fun xruns(handle: Long): Int
    external override fun close(handle: Long)
}
