package com.opencloudgaming.opennow

/** Only consecutive stick samples with identical control state may share a worker task. */
internal data class StickSampleKey(
    val controllerId: Int,
    val bitmap: Int,
    val buttons: Int,
    val leftTrigger: Int,
    val rightTrigger: Int,
    val neutralSticks: Int,
    val partial: Boolean,
)

internal fun neutralStickMask(lx: Int, ly: Int, rx: Int, ry: Int): Int =
    (if (lx == 0 && ly == 0) 1 else 0) or (if (rx == 0 && ry == 0) 2 else 0)

/**
 * Replace only the unclaimed tail of an ordered sender. Any other input seals the tail,
 * so a newer position cannot jump ahead of a click, release, or another player's input.
 * The worker claims the packet before entering JNI and never holds this lock during I/O.
 */
internal class InputSendQueue {
    class Packet(
        val key: StickSampleKey?,
        val channel: Any?,
        var bytes: ByteArray,
        var queuedAtMs: Long,
        val generation: Long,
        var timing: ControllerEventTime?,
    ) {
        var replacements = 0
    }

    private var generation = 0L
    private var tail: Packet? = null

    @Synchronized
    fun submit(
        bytes: ByteArray,
        queuedAtMs: Long,
        key: StickSampleKey?,
        channel: Any? = null,
        timing: ControllerEventTime? = null,
        enqueue: (Packet) -> Boolean,
    ): Boolean {
        val pending = tail
        if (key != null && pending != null && pending.key == key && pending.channel === channel) {
            pending.bytes = bytes
            pending.queuedAtMs = queuedAtMs
            pending.timing = timing
            pending.replacements++
            return true
        }
        val packet = Packet(key, channel, bytes, queuedAtMs, generation, timing)
        tail = if (key != null) packet else null
        val accepted = enqueue(packet)
        if (!accepted) tail = null
        return accepted
    }

    @Synchronized
    fun claim(packet: Packet): Boolean {
        if (tail === packet) tail = null
        return packet.generation == generation
    }

    @Synchronized
    fun reset() {
        generation++
        tail = null
    }
}
