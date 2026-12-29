package com.opencloudgaming.opennow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class InputSendQueueTest {
    private val queue = InputSendQueue()
    private val tasks = mutableListOf<InputSendQueue.Packet>()
    private val moving = StickSampleKey(0, 1, 0, 0, 0, neutralStickMask(1, 0, 0, 0), false)

    private fun submit(value: Int, key: StickSampleKey? = moving, channel: Any? = null) =
        queue.submit(byteArrayOf(value.toByte()), value.toLong(), key, channel) { tasks.add(it) }

    @Test fun peaksTrackIndividualStagesAndExpirePerReport() {
        val trace = ControllerInputTiming()
        submit(20)
        val packet = tasks.single()
        trace.record(ControllerEventTime(1, 19), packet, 21, true)
        trace.record(ControllerEventTime(16, 17), packet, 32, true)
        val first = checkNotNull(trace.takeReport())
        assertEquals("dispatchMaxMs=18 routingMaxMs=3 workerMaxMs=12 over16Ms=1", first.substringAfter("rejected=0 "))
        trace.record(ControllerEventTime(20, 20), packet, 20, true)
        val next = checkNotNull(trace.takeReport())
        assertEquals("dispatchMaxMs=0 routingMaxMs=0 workerMaxMs=0 over16Ms=0", next.substringAfter("rejected=0 "))
    }

    @Test fun eventTimeFollowsReplacementAndReportResets() {
        val trace = ControllerInputTiming()
        queue.submit(byteArrayOf(1), 11, moving, timing = ControllerEventTime(5, 7)) { tasks.add(it) }
        queue.submit(byteArrayOf(2), 15, moving, timing = ControllerEventTime(10, 13)) { tasks.add(it) }
        val packet = tasks.single()
        queue.claim(packet)
        trace.record(checkNotNull(packet.timing), packet, 16, true)
        assertEquals("events=1 dispatchUs=3000 routingUs=2000 workerUs=1000 eventToJniMaxMs=6 replaced=1 rejected=0 " +
            "dispatchMaxMs=3 routingMaxMs=2 workerMaxMs=1 over16Ms=0",
            trace.takeReport())
        assertEquals(null, trace.takeReport())
    }

    @Test
    fun blockedWorkerKeepsOneLatestSampleAndNeverMutatesClaimedInput() {
        repeat(100) { submit(it) }
        val packet = tasks.single()
        queue.claim(packet)
        submit(100)
        assertEquals(99L, packet.queuedAtMs)
        assertEquals(99, packet.replacements)
        assertEquals(listOf(99, 100), tasks.map { it.bytes.single().toInt() })
    }

    @Test
    fun releaseTriggerHatAndOrderedInputsSeparateMotionBursts() {
        val barriers = listOf(
            moving.copy(neutralSticks = neutralStickMask(0, 0, 0, 0)),
            moving.copy(leftTrigger = 1), moving.copy(rightTrigger = 1),
            moving.copy(buttons = 1), moving.copy(controllerId = 1),
            moving.copy(bitmap = 3), moving.copy(partial = true), null,
        )
        submit(0)
        barriers.forEachIndexed { index, key ->
            submit(index * 2 + 1, key)
            submit(index * 2 + 2)
        }
        assertEquals((0..barriers.size * 2).toList(), tasks.map { it.bytes.single().toInt() })
    }

    @Test
    fun rejectionResetAndChannelChangesDoNotReuseOldTasks() {
        assertFalse(queue.submit(byteArrayOf(), 0, moving) { false })
        submit(1)
        queue.reset()
        submit(2)
        val channel = Any()
        submit(3, channel = channel)
        assertFalse(queue.claim(tasks.first()))
        submit(4, channel = channel)
        assertEquals(listOf(1, 2, 4), tasks.map { it.bytes.single().toInt() })
    }
}
