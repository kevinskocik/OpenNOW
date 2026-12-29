package com.opencloudgaming.opennow

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class HevcSpsTest {
    // Main 10 gray QHD fixture, with emulation prevention bytes.
    private val sps = "000001420101022000000300b00000030000030096a001402005a136205ee45914bff2e7f13fa2"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun readsBorrowedSpsWithoutChangingPosition() {
        val buffer = ByteBuffer.allocateDirect(128).apply { putInt(0); put(sps); flip(); position(4) }
        assertEquals(HevcPrecision(10, 10, 1), hevcPrecision(buffer))
        assertEquals(4, buffer.position())
    }

    @Test fun missingOrTruncatedHeadersAreUnknown() {
        for (size in 0..20) assertNull(hevcPrecision(ByteBuffer.wrap(sps, 0, size)))
        assertNull(hevcPrecision(ByteBuffer.wrap(byteArrayOf(0,0,1,66,1,0,0,1,68,1))))
        assertNull(hevcPrecision(ByteBuffer.wrap(ByteArray(4096))))
    }
}
