package com.opencloudgaming.opennow

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SurfaceEncodedBufferPoolTest {
    @Test fun compactPoolReusesNearbySizesWithoutRetainingKeyframes() {
        val pool = MediaBufferPool(compact = true)
        val first = pool.copy(ByteBuffer.allocate(72000))
        pool.recycle(first)
        val next = pool.copy(ByteBuffer.allocate(73000))
        assertSame(first, next)
        assertEquals(73000, next.remaining())
        val large = pool.copy(ByteBuffer.allocate(600000))
        assertEquals(600000, large.remaining())
        pool.recycle(large)
        assertNotSame(large, pool.copy(ByteBuffer.allocate(1)))
    }

    @Test fun compactPoolKeepsOnlyTwoLargestReusableBuffers() {
        val pool = MediaBufferPool(compact = true)
        val buffers = listOf(1, 2, 3).map { ByteBuffer.allocate(it * 16384) }
        buffers.forEach { it.limit(0) }
        listOf(1, 0, 2).forEach { pool.recycle(buffers[it]) }
        val copies = List(3) { pool.copy(ByteBuffer.allocate(1)) }
        assertSame(buffers[1], copies[0])
        assertSame(buffers[2], copies[1])
        assertTrue(buffers.none { it === copies[2] })
    }

    @Test fun deferredInputOwnsItsBytesAfterBorrowedNativeStorageChanges() {
        val bytes = byteArrayOf(0, 0, 0, 1, 0x67, 2, 3)
        val original = ByteBuffer.wrap(bytes)
        val copied = MediaBufferPool().copy(original)
        bytes.fill(0)
        assertEquals(0x67, copied.get(4).toInt())
        assertEquals(0, original.position())
    }

    @Test fun copiesOnlyRemainingRangeWithoutChangingSourcePosition() {
        val original = ByteBuffer.wrap(byteArrayOf(9, 1, 2, 3, 9)).apply { position(1); limit(4) }
        val copied = MediaBufferPool().copy(original)
        assertEquals(3, copied.remaining())
        assertEquals(1, copied.get().toInt())
        assertEquals(1, original.position())
        assertEquals(4, original.limit())
    }

    @Test fun reusedBufferHasNoStaleBytesInItsVisibleRange() {
        val pool = MediaBufferPool()
        val first = pool.copy(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)))
        pool.recycle(first)
        val second = pool.copy(ByteBuffer.wrap(byteArrayOf(5, 6)))
        assertSame(first, second)
        assertEquals(2, second.remaining())
        assertEquals(5, second.get().toInt())
        assertEquals(6, second.get().toInt())
    }

    @Test fun oversizedBuffersAreNotRetainedByThePool() {
        val pool = MediaBufferPool()
        val large = ByteBuffer.allocate(4 * 1024 * 1024 + 1)
        pool.recycle(large)
        assertNotSame(large, pool.copy(ByteBuffer.wrap(byteArrayOf(1))))
    }
}
