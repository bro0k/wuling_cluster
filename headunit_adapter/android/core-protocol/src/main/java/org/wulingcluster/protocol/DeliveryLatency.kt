package org.wulingcluster.protocol

import org.wulingcluster.sdk.DriverAssistState
import org.wulingcluster.sdk.StandardVehicleState

/** Discrete changes only. Do not invalidate pending output on a heartbeat or speed update. */
data class CriticalKey internal constructor(
    val lampWord1: Long,
    val lampWord2: Long,
    val carBodyWord: Int,
    val brakeRed: Boolean,
    val brakeYellow: Boolean,
    val unknownLamp: Boolean,
    val autoHighBeam: Int,
    val hdc: Int,
    val collision: Int,
    val fault: Int,
    val adas: Int,
    val assist: DriverAssistState?,
    val gear: String,
    val gearValid: Boolean,
    private val modelId: String,
    private val powertrainCode: Int?,
    private val vehicleFresh: Boolean?,
    private val tirePageUnavailable: Boolean,
    private val abnormalWheels: Int,
    private val tireAlerts: List<Int>,
    private val lamps: List<String>,
)

fun StandardVehicleState.criticalKey() = CriticalKey(
    lampWord1, lampWord2, carBodyWord, brakeRedActive, brakeYellowActive, unknownLampState,
    autoHighBeamMode, hdcState, adasCollisionState, faultPopupId, adasPopupId, driverAssist,
    gear, gearValid, modelId, powertrainCode, vehicleFresh, tirePageUnavailable,
    (0..3).fold(0) { mask, wheel -> if (isTireAbnormal(wheel)) mask or (1 shl wheel) else mask },
    tireAlert.toList(), activeLamps.toList(),
)

/** Last 128 observations for percentiles. Counts and input gaps reset on session change,
 * except failed socket writes, which remain visible across the resulting reconnect. */
data class DeliveryLatency(
    val criticalP95Ms: Long = 0,
    val criticalP99Ms: Long = 0,
    val criticalSamples: Long = 0,
    val criticalMissed: Long = 0,
    val turnP95Ms: Long = 0,
    val turnP99Ms: Long = 0,
    val turnSamples: Long = 0,
    val turnMissed: Long = 0,
    val ackP95Ms: Long = 0,
    val ackSamples: Long = 0,
    val sendFailures: Long = 0,
    val inputGapPeakMs: Long = 0,
)

/** All access under the adapter monitor. No socket I/O, frame bytes or history of vehicle values. */
internal class DeliveryMonitor {
    private class Window {
        private val values = LongArray(128)
        var count = 0L

        fun record(ms: Long) {
            values[(count++ % values.size).toInt()] = ms.coerceAtLeast(0L)
        }

        fun sorted() = values.copyOf(minOf(count, values.size.toLong()).toInt()).also { it.sort() }
    }

    internal class Edge(val tick: Long, val since: Long) {
        var writing = false
    }

    private class Channel<T> {
        private var value: T? = null
        private var pending: Edge? = null
        var missed = 0L
        val delays = Window()

        fun observe(next: T, tick: Long, now: Long) {
            if (next == value) return
            if (pending?.writing == false) missed++
            if (value != null) pending = Edge(tick, now)
            value = next
        }

        fun claim(sent: T, tick: Long): Edge? {
            val edge = pending ?: return null
            // Reject an old A in A -> B -> A even if both samples arrived in the same millisecond.
            if (edge.writing || sent != value || ((tick - edge.tick) and 0xffffffffL) > 0x7fffffffL)
                return null
            edge.writing = true
            return edge
        }

        fun complete(edge: Edge?, ok: Boolean, now: Long) {
            if (edge == null) return
            if (ok) {
                delays.record(now - edge.since)
                if (pending === edge) pending = null
            } else if (pending === edge) {
                edge.writing = false // Let the retry preserve the original edge time.
            } else missed++
        }
    }

    internal class Write(
        val session: Int,
        val generation: Long,
        val seq: Int,
        val critical: Edge?,
        val turn: Edge?,
        val issuedAt: Long,
    ) {
        val requestAck get() = critical != null || turn != null
    }

    private var session = 0
    private var generation = 0L
    private var critical = Channel<CriticalKey>()
    private var turns = Channel<Long>()
    private var ack = Window()
    private val awaiting = LinkedHashMap<Int, Write>()
    private var criticalConfirmed = Window()
    private var turnConfirmed = Window()
    private var lastAckMs = 0L
    private var ackAt = 0L
    private var confirmed = 0L

    fun confirmation() = ConfirmationStats(
        criticalConfirmed.sorted().percentile(95), criticalConfirmed.sorted().percentile(99),
        turnConfirmed.sorted().percentile(95), turnConfirmed.sorted().percentile(99),
        criticalConfirmed.count, turnConfirmed.count, lastAckMs, ackAt, confirmed,
    )
    private var failures = 0L
    private var previousInput: Long? = null
    private var gapPeak = 0L

    fun start(session: Int, sample: VehicleSample) {
        this.session = session
        generation = sample.generation
        critical = Channel()
        turns = Channel()
        ack = Window()
        criticalConfirmed = Window()
        turnConfirmed = Window()
        lastAckMs = 0L
        ackAt = 0L
        awaiting.clear()
        previousInput = null
        gapPeak = 0
        observe(sample, sample.receivedAtMs)
    }

    fun observe(sample: VehicleSample, receivedMs: Long) {
        if (generation != sample.generation) {
            start(session, sample)
            return
        }
        previousInput?.let { gapPeak = maxOf(gapPeak, receivedMs - it) }
        previousInput = receivedMs
        val tick = sample.state.uptimeMs
        critical.observe(sample.criticalKey, tick, receivedMs)
        turns.observe(sample.state.lampWord1 and TURN_BITS, tick, receivedMs)
    }

    fun begin(seq: Int, sample: VehicleSample, wantAck: Boolean, now: Long): Write {
        val tick = sample.state.uptimeMs
        val valid = generation == sample.generation
        val write = Write(
            session, sample.generation, seq,
            if (valid) critical.claim(sample.criticalKey, tick) else null,
            if (valid) turns.claim(sample.state.lampWord1 and TURN_BITS, tick) else null,
            now,
        )
        if (valid && (wantAck || write.requestAck)) {
            if (awaiting.size >= 64) awaiting.remove(awaiting.keys.first())
            awaiting[seq] = write
        }
        return write
    }

    fun complete(write: Write, ok: Boolean, now: Long) {
        if (!ok) failures++
        if (session != write.session || generation != write.generation) return
        if (!ok) awaiting.remove(write.seq)
        critical.complete(write.critical, ok, now)
        turns.complete(write.turn, ok, now)
    }

    fun acknowledge(session: Int, seq: Int, ok: Boolean, now: Long) {
        if (this.session != session) return
        val sent = awaiting.remove(seq) ?: return
        if (!ok) return
        confirmed++
        ackAt = now
        lastAckMs = (now - sent.issuedAt).coerceAtLeast(0L)
        ack.record(lastAckMs)
        sent.critical?.let { criticalConfirmed.record((now - it.since).coerceAtLeast(0L)) }
        sent.turn?.let { turnConfirmed.record((now - it.since).coerceAtLeast(0L)) }
    }

    private fun LongArray.percentile(p: Int) = if (isEmpty()) 0L else this[(size * p - 1) / 100]

    fun snapshot(): DeliveryLatency {
        val c = critical.delays.sorted()
        val t = turns.delays.sorted()
        return DeliveryLatency(
            c.percentile(95), c.percentile(99), critical.delays.count, critical.missed,
            t.percentile(95), t.percentile(99), turns.delays.count, turns.missed,
            ack.sorted().percentile(95), ack.count, failures, gapPeak,
        )
    }

    private companion object {
        const val TURN_BITS = 0xc0L // XG10 lampWord1 bits 6 and 7
    }
}
