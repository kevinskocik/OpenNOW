package com.opencloudgaming.opennow

import java.nio.ByteBuffer
import java.util.ArrayDeque

/** Bounded worker-local storage for media that outlives a borrowed JNI buffer. */
internal class MediaBufferPool(
    private val compact: Boolean = false,
    private val direct: Boolean = false,
    private val maxBytes: Int = if (compact) 512 * 1024 else 4 * 1024 * 1024,
) {
    private val maxBuffers = if (compact) 2 else 8
    private val available = ArrayDeque<ByteBuffer>()
    private var availableBytes = 0

    fun copy(source: ByteBuffer): ByteBuffer {
        val iterator = available.iterator()
        var buffer: ByteBuffer? = null
        while (iterator.hasNext()) {
            val candidate = iterator.next()
            if (candidate.capacity() >= source.remaining()) {
                iterator.remove()
                availableBytes -= candidate.capacity()
                buffer = candidate
                break
            }
        }
        // Bucket ordinary deferred frames so small size changes can reuse storage.
        val size = source.remaining()
        val capacity = if (compact && size <= maxBytes / 2) (size + 16383) and -16384 else size
        return (buffer ?: if (direct) ByteBuffer.allocateDirect(capacity) else ByteBuffer.allocate(capacity)).apply {
            clear()
            put(source.duplicate())
            flip()
        }
    }

    fun recycle(buffer: ByteBuffer) {
        if (compact) {
            if (buffer.capacity() > maxBytes / 2) return
            if (available.size >= maxBuffers) {
                val smallest = available.first
                if (smallest.capacity() >= buffer.capacity()) return
                available.removeFirst()
                availableBytes -= smallest.capacity()
            }
        }
        if (available.size < maxBuffers && availableBytes + buffer.capacity() <= maxBytes) {
            // The compact pool has at most one entry before insertion.
            // Keep the smaller buffer first for best-fit reuse and eviction.
            if (compact && available.isNotEmpty() && buffer.capacity() < available.first.capacity()) {
                available.addFirst(buffer)
            } else {
                available.addLast(buffer)
            }
            availableBytes += buffer.capacity()
        }
    }

    fun clear() { available.clear(); availableBytes = 0 }
}
