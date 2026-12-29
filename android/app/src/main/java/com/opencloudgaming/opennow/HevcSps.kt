package com.opencloudgaming.opennow

import java.nio.ByteBuffer

/** HEVC sequence parameter set fields, independent of container and decoder profile hints. */
internal data class HevcPrecision(val luma: Int, val chroma: Int, val chromaFormatIdc: Int)

/** Only inspect the start of Annex B keyframes. Never retain or advance borrowed input. */
internal fun hevcPrecision(input: ByteBuffer): HevcPrecision? {
    val start = input.position()
    val end = start + minOf(input.remaining(), 65536)
    var zeros = 0
    var sps = -1
    for (i in start until end) {
        val b = input.get(i).toInt() and 255
        if (b == 1 && zeros >= 2) {
            if (sps >= 0) return parseHevcSps(input, sps, i - zeros)
            if (i + 2 >= end) return null
            if ((input.get(i + 1).toInt() and 0xfe) == 66 &&
                (input.get(i + 2).toInt() and 7) != 0) sps = i + 3
        }
        zeros = if (b == 0) zeros + 1 else 0
        if (sps >= 0 && i - sps >= 256) return parseHevcSps(input, sps, i)
    }
    return if (sps >= 0) parseHevcSps(input, sps, end) else null
}

private fun parseHevcSps(input: ByteBuffer, start: Int, end: Int): HevcPrecision? {
    // Remove emulation prevention bytes before reading profile_tier_level.
    val rbsp = ByteArray(end - start)
    var size = 0
    var zeros = 0
    for (i in start until end) {
        val value = input.get(i)
        if (zeros == 2 && value.toInt() == 3) {
            zeros = 0
            continue
        }
        rbsp[size++] = value
        zeros = if (value.toInt() == 0) zeros + 1 else 0
    }
    var bit = 0
    fun read(count: Int): Int {
        require(bit + count <= size * 8)
        var n = 0
        repeat(count) {
            n = n * 2 + ((rbsp[bit / 8].toInt() ushr (7 - bit % 8)) and 1)
            bit++
        }
        return n
    }
    fun ue(): Int {
        var prefix = 0
        while (read(1) == 0) require(++prefix <= 16)
        return (1 shl prefix) - 1 + read(prefix)
    }
    return try {
        bit = 4
        val layers = read(3)
        require(layers <= 6)
        bit += 1 + 96 // nesting flag, general profile and level
        if (layers > 0) {
            var skip = 0
            repeat(layers) { skip += 88 * read(1) + 8 * read(1) }
            bit += (8 - layers) * 2 + skip
        }
        require(ue() <= 15)
        val format = ue()
        require(format <= 3)
        if (format == 3) read(1)
        require(ue() > 0 && ue() > 0)
        if (read(1) != 0) repeat(4) { ue() }
        val y = ue()
        val c = ue()
        require(y <= 8 && c <= 8)
        HevcPrecision(y + 8, c + 8, format)
    } catch (_: IllegalArgumentException) {
        null
    }
}
