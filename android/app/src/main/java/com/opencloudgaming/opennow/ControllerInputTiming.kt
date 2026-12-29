package com.opencloudgaming.opennow

/** Both timestamps use Android uptime. Never retain the event or its payload. */
internal data class ControllerEventTime(val eventMs: Long, val receivedMs: Long)

/** Interval totals for the Android half of physical controller delivery. */
internal class ControllerInputTiming {
    private var samples = 0
    private var dispatchMs = 0L
    private var routingMs = 0L
    private var workerMs = 0L
    private var peakMs = 0L
    private var dispatchMax = 0L
    private var routingMax = 0L
    private var workerMax = 0L
    private var overRefresh = 0
    private var replaced = 0
    private var rejected = 0

    @Synchronized fun record(time: ControllerEventTime, packet: InputSendQueue.Packet, now: Long, sent: Boolean) {
        if (!sent) rejected++
        samples++
        val dispatch = (time.receivedMs - time.eventMs).coerceAtLeast(0)
        val routing = (packet.queuedAtMs - time.receivedMs).coerceAtLeast(0)
        val worker = (now - packet.queuedAtMs).coerceAtLeast(0)
        dispatchMs += dispatch
        routingMs += routing
        workerMs += worker
        dispatchMax = maxOf(dispatchMax, dispatch)
        routingMax = maxOf(routingMax, routing)
        workerMax = maxOf(workerMax, worker)
        if (now - time.eventMs >= 17) overRefresh++
        peakMs = maxOf(peakMs, now - time.eventMs)
        replaced += packet.replacements
    }

    @Synchronized fun takeReport(): String? {
        if (samples == 0) return null
        val result = "events=$samples dispatchUs=${dispatchMs * 1000 / samples} " +
            "routingUs=${routingMs * 1000 / samples} workerUs=${workerMs * 1000 / samples} " +
            "eventToJniMaxMs=$peakMs replaced=$replaced rejected=$rejected " +
            "dispatchMaxMs=$dispatchMax routingMaxMs=$routingMax workerMaxMs=$workerMax over16Ms=$overRefresh"
        samples = 0
        dispatchMs = 0
        routingMs = 0
        workerMs = 0
        peakMs = 0
        dispatchMax = 0
        routingMax = 0
        workerMax = 0
        overRefresh = 0
        replaced = 0
        rejected = 0
        return result
    }
}
