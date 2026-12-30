package org.wulingcluster.protocol

import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.wulingcluster.sdk.StandardVehicleState

class DisplaySafetyTest {
    private val listener = object : VehicleAdapterListener {
        override fun onLinkChanged(snapshot: ClusterLinkSnapshot) {}
        override fun onVehicleState(state: StandardVehicleState) {}
        override fun onPageKeyEvent(prevPage: Int, newPage: Int, direction: Int) {}
        override fun onProtocolLog(level: String, message: String) {}
    }

    @Test fun eq100DecodesArmBenchFrame() {
        // 与 vehicles/eq100_yunduo/test_unicorn_eq100.py 共用整帧，输入为合成 UART。
        val hex = requireNotNull(javaClass.getResource("/eq100-body.hex")).readText().trim()
        val raw = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(204, raw.size)
        val ports = ServerSocket(0).use { a -> ServerSocket(0).use { b -> a.localPort to b.localPort } }
        val adapter = F510sAdapter(ports.first, ports.second, listener)
        adapter.start()
        try {
            connect(ports.second).use { car ->
                car.getOutputStream().write(raw)
                waitFor { adapter.currentSample() != null }
                val s = requireNotNull(adapter.currentSample()).state
                assertEquals("EQ100", s.modelId)
                assertEquals(71, s.speedKmh)
                assertEquals("D", s.gear)
                assertEquals(78, s.soc)
                assertEquals(326, s.evRangeKm)
                assertEquals(0x2161, s.carBodyWord)
                assertFalse(s.allowDisp)
                assertFalse(adapter.currentLink().port10010Connected)
                assertFalse(adapter.currentLink().sessionReady)
            }
            waitFor { !adapter.currentLink().vehicleFresh }
            assertNull(adapter.currentSample())
        } finally {
            adapter.stop()
        }
    }

    @Test fun eq100PopupNumbersAreModelSpecific() {
        fun popup(id: Int) = StandardVehicleState(modelId = "EQ100", faultPopupId = id, adasPopupId = id)
        assertEquals("请检查轮胎压力", popup(3).faultPopupText)
        assertEquals("当前位置短暂停留可切换至N挡", popup(52).faultPopupText)
        assertEquals("小心后车", popup(4).adasPopupText)
        assertEquals("环视摄像头被遮挡\n当前功能无法激活", popup(50).adasPopupText)
        assertNull(popup(51).adasPopupText)
        assertNull(popup(53).faultPopupText)
        assertNull(popup(0).faultPopupText)
    }

    @Test fun eq100RequiresFreshValidatedEvDataAndRecoversAfterLoss() {
        val ports = ServerSocket(0).use { a -> ServerSocket(0).use { b -> a.localPort to b.localPort } }
        val adapter = F510sAdapter(ports.first, ports.second, listener)
        fun body(tick: Int, soc: Int = 73) = ByteBuffer.allocate(184).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, tick).putShort(12, 112).putShort(14, 56)
            putShort(16 + 0x1c, 42).put(16 + 0x2a, soc.toByte()).put(16 + 0x3c, 'D'.code.toByte())
            putShort(16 + 0x26, 326)
            putShort(16 + 0x20, 895)
            putInt(16 + 0x60, 6 or (2 shl 5) or (88 shl 8) or (3 shl 16))
            putInt(16 + 0x64, (2 shl 14) or (5 shl 16))
            put(16 + 0x4a, 173.toByte()).put(16 + 0x4f, 99)
            put(16 + 0x48, 16)
            putInt(16 + 0x0c, (1 shl 11) or (1 shl 10))
            position(128 + 0x18)
            put("Q10000600HA0140006".toByteArray())
        }.array()
        adapter.start()
        try {
            connect(ports.first).use { video ->
                val hello = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
                hello.putShort(0, 1280).putShort(2, 480).putInt(4, 0x11).put(52, 1)
                video.write(Xg10Protocol.MSG_HELLO_TELEMETRY, 1, hello.array())
                waitFor { adapter.currentLink().animDone }
                assertNull(adapter.currentSample())
                assertNull(adapter.decodeVehicleState184(body(1, 255)))
                assertNull(adapter.decodeVehicleState184(body(2).apply { this[17] = 1 }))
                assertNull(adapter.decodeVehicleState184(body(3).apply { this[170] = 88 }))
                for (offset in listOf(0x1c, 0x26)) {
                    val invalid = body(4).apply { this[16 + offset] = -1; this[17 + offset] = -1 }
                    assertNull(adapter.decodeVehicleState184(invalid))
                }
                assertFalse(adapter.currentLink().vehicleFresh)
                connect(ports.second).use { car ->
                    car.write(Xg10Protocol.MSG_VEHICLE_STATE, 1, body(10))
                    waitFor { adapter.currentSample() != null }
                    val state = adapter.currentSample()!!.state
                    assertEquals("EQ100", state.modelId)
                    assertEquals(42, state.speedKmh)
                    assertEquals(73, state.soc)
                    assertEquals(326, state.evRangeKm)
                    assertFalse("adas_collision" in state.activeLamps)
                    assertNull(state.soundWord)
                    assertNull(state.soundWordHigh)
                    assertNull(state.avgElectricRaw)
                    assertNull(state.instrumentSecond)
                    assertNull(state.mcuVersionMinor)
                    assertEquals("", state.clockText)
                    assertNull(state.measuredPowerPct)
                    assertEquals(-13, state.powerKw)
                    assertEquals(238, state.tireKpa[0])
                    assertEquals(24, state.tireTempC[0])
                    assertNull(state.tirePressureKpa(1))
                    assertEquals(88, state.driverAssist?.setSpeedKmh)
                    assertEquals(3, state.driverAssist?.followingGap)
                    assertEquals(2, state.driverAssist?.trafficLight)
                    assertEquals(5, state.driverAssist?.targetType)
                    assertTrue("hv" in state.activeLamps && "esc_off" in state.activeLamps)
                    assertEquals("D", state.gear)
                    // 遥测阶段无视频或门控能力，不得向仪表发送自动开门请求。
                    val input = DataInputStream(video.getInputStream())
                    video.soTimeout = 250
                    assertThrows(java.net.SocketTimeoutException::class.java) { input.readByte() }
                    video.soTimeout = 2500
                    hello.putInt(4, 0x57)
                    video.write(Xg10Protocol.MSG_HELLO_TELEMETRY, 2, hello.array())
                    val gate = Xg10Protocol.readFrame(input)
                    assertEquals(Xg10Protocol.MSG_SET_GATE, gate.msgType)
                    video.ack(gate)
                    assertNull(adapter.decodeVehicleState184(body(10)))
                    assertNull(adapter.decodeVehicleState184(body(11, 255)))
                    waitFor { !adapter.currentLink().vehicleFresh }
                    assertNull(adapter.currentSample())
                    car.write(Xg10Protocol.MSG_VEHICLE_STATE, 2, body(12, 74))
                    waitFor { adapter.currentSample()?.state?.soc == 74 }
                }
                waitFor { !adapter.currentLink().vehicleFresh }
                assertNull(adapter.currentSample())
            }
        } finally {
            adapter.stop()
        }
    }

    @Test
    fun lampTable45AndDecodeAllExtendedBits() {
        val table = Xg10Protocol.F510S_LAMP_TABLE
        assertEquals(45, table.size)
        assertEquals(45, table.map { it.key }.toSet().size)

        val seatBelt = table.first { it.key == "seat_belt" }
        assertEquals(2, seatBelt.word)
        assertEquals(4, seatBelt.bit)
        val epbWork = table.first { it.key == "epb_work" }
        assertEquals(1, epbWork.word)
        assertEquals(20, epbWork.bit)
        val highBeam = table.first { it.key == "high_beam" }
        assertEquals(1, highBeam.word)
        assertEquals(3, highBeam.bit)
        assertNotNull(table.firstOrNull { it.key == "hdc" })
        assertNotNull(table.firstOrNull { it.key == "adas_collision" })

        // 制动红位 18/19/31 与黄位 30 均可点亮 brake_system
        for (bit in listOf(18, 19, 30, 31)) {
            val decoded = Xg10Protocol.decodeActiveLamps(word1 = 1L shl bit, word2 = 0L)
            assertTrue("bit $bit should light brake_system", "brake_system" in decoded)
        }

        // 远光灯 + 电子驻车 + 主驾安全带 + HDC 绿1Hz + 前碰撞预警黄/红
        val w1 = (1L shl 3) or (1L shl 20)
        val w2 = (1L shl 4) or (2L shl 22)
        val lampsOn =
            Xg10Protocol.decodeActiveLamps(
                word1 = w1,
                word2 = w2,
                adasCollisionState = 6,
            )
        assertEquals(setOf("high_beam", "epb_work", "seat_belt", "hdc", "adas_collision"), lampsOn.toSet())

        // adasCollisionState == 0 或 7 不点亮 adas_collision；hdcState == 0 不点亮 hdc
        val lampsOff =
            Xg10Protocol.decodeActiveLamps(
                word1 = 0L,
                word2 = 0L,
                adasCollisionState = 7,
                hdcState = 0,
            )
        assertTrue(lampsOff.isEmpty())
    }

    @Test
    fun standardVehicleStateJsonBackwardCompat() {
        val oldJson = """{"modelId":"F510S","speedKmh":60,"gear":"D","activeLamps":["epb_work"]}"""
        val parsedOld = StandardVehicleState.fromJson(oldJson)
        assertEquals(0, parsedOld.autoHighBeamMode)
        assertEquals(0, parsedOld.hdcState)
        assertEquals(0, parsedOld.adasCollisionState)
        assertFalse(parsedOld.brakeRedActive)
        assertFalse(parsedOld.brakeYellowActive)
        assertTrue(parsedOld.gearValid)
        assertFalse(parsedOld.unknownLampState)

        val rich =
            parsedOld.copy(
                autoHighBeamMode = 2,
                hdcState = 3,
                adasCollisionState = 6,
                brakeRedActive = true,
                brakeYellowActive = false,
                gearValid = false,
                gear = "?",
                unknownLampState = true,
            )
        val roundTrip = StandardVehicleState.fromJson(rich.toJson().toString())
        assertEquals(2, roundTrip.autoHighBeamMode)
        assertEquals(3, roundTrip.hdcState)
        assertEquals(6, roundTrip.adasCollisionState)
        assertTrue(roundTrip.brakeRedActive)
        assertFalse(roundTrip.brakeYellowActive)
        assertFalse(roundTrip.gearValid)
        assertEquals("?", roundTrip.gear)
        assertTrue(roundTrip.unknownLampState)
    }

    @Test
    fun heartbeatExpiryAndNewGeneration() {
        val clock = VehicleFreshness()
        val state = StandardVehicleState(uptimeMs = 900, speedKmh = 79)
        assertNull(clock.current(0))
        clock.publish(state, 0)
        val first = clock.current(1)!!
        clock.publish(state, 1500)
        clock.publish(state.copy(uptimeMs = 895), 1600)
        assertNotNull(clock.current(1799))
        assertNull(clock.current(1800))
        clock.publish(state.copy(uptimeMs = 2700, speedKmh = 0), 1801)
        assertEquals(0, clock.current(1801)!!.state.speedKmh)
        assertFalse(clock.accepts(first, 1801))
        val second = clock.current(1801)!!
        clock.reset()
        clock.publish(state, 1810)
        assertFalse(clock.accepts(second, 1811))
    }

    @Test
    fun wrapAndIdleHeartbeat() {
        val clock = VehicleFreshness()
        clock.publish(StandardVehicleState(uptimeMs = 0xfffffffeL), 0)
        clock.publish(StandardVehicleState(uptimeMs = 999), 1000)
        assertNotNull(clock.current(2000))
        clock.reset(keepTick = true)
        assertFalse(clock.advances(999))
        assertTrue(clock.advances(1000))
    }

    private fun connect(port: Int): Socket {
        repeat(100) {
            try {
                return Socket("127.0.0.1", port).apply { soTimeout = 2500 }
            } catch (_: java.net.ConnectException) {
                Thread.sleep(10)
            }
        }
        error("accept timeout")
    }

    private fun waitFor(test: () -> Boolean) {
        repeat(200) {
            if (test()) return
            Thread.sleep(10)
        }
        fail("expected transition did not occur")
    }

    private fun Socket.write(type: Int, seq: Int, bytes: ByteArray) {
        getOutputStream().write(Xg10Protocol.packFrame(type, seq, bytes))
    }

    private fun Socket.ack(request: Xg10Protocol.Frame) {
        val bytes = ByteArray(16)
        bytes[0] = request.msgType.toByte()
        write(Xg10Protocol.MSG_ACK, request.seq, bytes)
    }

    private fun Socket.vehicle(tick: Int, populate: (ByteBuffer) -> Unit = {}) {
        val bb = ByteBuffer.allocate(184).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, tick)
        bb.put(8, 1)
        bb.putShort(12, 112)
        bb.putShort(14, 56)
        populate(bb)
        write(Xg10Protocol.MSG_VEHICLE_STATE, tick, bb.array())
    }

    @Test
    fun sameSocketReconfigureDropLateAckAndFallback() {
        val time = AtomicLong(1100)
        val ports =
            ServerSocket(0).use { a -> ServerSocket(0).use { b -> a.localPort to b.localPort } }
        val adapter =
            F510sAdapter(
                ports.first,
                ports.second,
                object : VehicleAdapterListener {
                    override fun onLinkChanged(snapshot: ClusterLinkSnapshot) {}

                    override fun onVehicleState(state: StandardVehicleState) {}

                    override fun onPageKeyEvent(prevPage: Int, newPage: Int, direction: Int) {}

                    override fun onProtocolLog(level: String, message: String) {}
                },
                time::get,
            )
        val full = VideoWindow(ClusterOutputMode.FULL_THEME, 0, 0, 1280, 480)
        val pip = VideoWindow(ClusterOutputMode.OEM_PIP, 320, 48, 640, 384)
        adapter.start()
        try {
            connect(ports.first).use { video ->
                val input = DataInputStream(video.getInputStream())
                fun receive(type: Int) =
                    Xg10Protocol.readFrame(input).also { assertEquals(type, it.msgType) }
                val hello = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
                hello.putShort(0, 1280).putShort(2, 480).put(52, 1).put(53, 0x80.toByte())
                video.write(Xg10Protocol.MSG_HELLO_TELEMETRY, 1, hello.array())
                waitFor { adapter.currentLink().animDone }
                assertNull(adapter.currentSample())
                connect(ports.second).use { telemetry ->
                    telemetry.vehicle(100)
                    waitFor { adapter.currentSample() != null }
                    val sample = adapter.currentSample()!!
                    assertNull(adapter.prepareSession(full, sample))
                    val one = receive(Xg10Protocol.MSG_START_SESSION)
                    video.ack(one)
                    waitFor { adapter.currentLink().sessionReady }
                    assertEquals(one.seq, adapter.prepareSession(full, sample))

                    // A change in gear, page, popup or lamp status is display data.
                    // None of these should interrupt or replace an acknowledged session.
                    fun update(tick: Int, populate: (ByteBuffer) -> Unit): StandardVehicleState {
                        telemetry.vehicle(tick, populate)
                        waitFor { adapter.currentSample()?.state?.uptimeMs == tick.toLong() }
                        val latest = checkNotNull(adapter.currentSample())
                        assertTrue(adapter.currentLink().sessionReady)
                        assertEquals(one.seq, adapter.prepareSession(full, latest))
                        assertTrue(adapter.sendVideoFrame(one.seq, latest, ByteArray(128)))
                        video.ack(receive(Xg10Protocol.MSG_VIDEO_MJPEG))
                        return latest.state
                    }
                    assertEquals("R", update(110) { it.put(16 + 0x3C, 'R'.code.toByte()) }.gear)
                    val prompt = update(120) {
                        it.put(16 + 0x3C, 'P'.code.toByte())
                        it.put(9, 2)
                        it.put(16 + 0x44, 7)
                        it.put(16 + 0x46, 3)
                    }
                    assertEquals(2, prompt.curPage)
                    assertEquals(7, prompt.faultPopupId)
                    assertEquals(3, prompt.adasPopupId)
                    val charging = update(130) {
                        it.putInt(16 + 8, (1 shl 11) or (1 shl 12))
                    }
                    assertFalse(charging.gearValid)
                    assertTrue(charging.hasLamp("charging_status"))
                    assertTrue(charging.hasLamp("charging_line"))
                    val collision = update(140) { it.put(16 + 0x60, 6) }
                    assertTrue(collision.hasLamp("adas_collision"))
                    val unknown = update(150) { it.put(16 + 0x60, 7) }
                    assertFalse(unknown.hasLamp("adas_collision"))
                    assertTrue(unknown.unknownLampState)

                    assertNull(adapter.prepareSession(pip, sample))
                    val stop = receive(Xg10Protocol.MSG_STOP_SESSION)
                    video.ack(one)
                    assertNull(adapter.prepareSession(pip, sample))
                    video.ack(stop)
                    waitFor {
                        adapter.prepareSession(pip, sample)
                        input.available() > 0
                    }
                    val two = receive(Xg10Protocol.MSG_START_SESSION)
                    video.ack(two)
                    waitFor { adapter.currentLink().sessionReady }
                    assertFalse(adapter.sendVideoFrame(one.seq, sample, ByteArray(256)))
                    assertFalse(adapter.keepAlive(one.seq, sample))
                    assertFalse(adapter.keepAlive(two.seq, sample))
                    val jpeg = ByteArray(256) { it.toByte() }
                    assertFalse(adapter.sendVideoFrame(two.seq, sample, jpeg, length = 300))
                    assertTrue(adapter.sendVideoFrame(two.seq, sample, jpeg, length = 217))
                    val first = receive(Xg10Protocol.MSG_VIDEO_MJPEG)
                    assertArrayEquals(jpeg.copyOf(217), first.payload)
                    assertEquals(Xg10Protocol.FLAG_WANT_ACK, first.flags)
                    assertFalse(adapter.keepAlive(two.seq, sample))
                    video.ack(first)
                    waitFor { adapter.keepAlive(two.seq, sample) }
                    val ping = receive(Xg10Protocol.MSG_PING)
                    assertEquals(0, ping.payload.size)
                    video.ack(ping)
                    time.addAndGet(1800)
                    assertFalse(adapter.keepAlive(two.seq, sample))
                    assertFalse(adapter.sendVideoFrame(two.seq, sample, ByteArray(256)))
                    video.ack(receive(Xg10Protocol.MSG_STOP_SESSION))
                    telemetry.vehicle(100)
                    assertNull(adapter.currentSample())
                    telemetry.vehicle(2100)
                    waitFor { adapter.currentSample() != null }
                    assertNull(adapter.prepareSession(full, sample))
                    waitFor {
                        adapter.prepareSession(full, adapter.currentSample()!!)
                        input.available() > 0
                    }
                    val three = receive(Xg10Protocol.MSG_START_SESSION)
                    video.ack(three)
                    waitFor { adapter.currentLink().sessionReady }
                }
                receive(Xg10Protocol.MSG_STOP_SESSION)
                assertNull(adapter.currentSample())
            }
        } finally {
            adapter.stop()
        }
    }

    @Test
    fun blockedReceiverCannotHoldTelemetryMonitorOrKeepOldConnection() {
        val ports =
            ServerSocket(0).use { a -> ServerSocket(0).use { b -> a.localPort to b.localPort } }
        val adapter =
            F510sAdapter(
                ports.first,
                ports.second,
                object : VehicleAdapterListener {
                    override fun onLinkChanged(snapshot: ClusterLinkSnapshot) {}

                    override fun onVehicleState(state: StandardVehicleState) {}

                    override fun onPageKeyEvent(prevPage: Int, newPage: Int, direction: Int) {}

                    override fun onProtocolLog(level: String, message: String) {}
                },
            )
        adapter.start()
        try {
            connect(ports.first).use { video ->
                video.receiveBufferSize = 4096
                val input = DataInputStream(video.getInputStream())
                val hello = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
                hello.putShort(0, 1280).putShort(2, 480).put(52, 1).put(53, 0x80.toByte())
                video.write(Xg10Protocol.MSG_HELLO_TELEMETRY, 1, hello.array())
                waitFor { adapter.currentLink().animDone }
                connect(ports.second).use { telemetry ->
                    telemetry.vehicle(100)
                    waitFor { adapter.currentSample() != null }
                    val sample = adapter.currentSample()!!
                    adapter.prepareSession(
                        VideoWindow(ClusterOutputMode.FULL_THEME, 0, 0, 1280, 480),
                        sample,
                    )
                    val request = Xg10Protocol.readFrame(input)
                    video.ack(request)
                    waitFor { adapter.currentLink().sessionReady }
                    val bytes = ByteArray(Xg10Protocol.MAX_JPEG_BYTES)
                    val sender =
                        thread(isDaemon = true) {
                            while (adapter.sendVideoFrame(request.seq, sample, bytes)) {
                                /* fill TCP buffers */
                            }
                        }
                    Thread.sleep(150)
                    telemetry.vehicle(200)
                    waitFor { adapter.currentSample()?.state?.uptimeMs == 200L }
                    assertTrue(
                        "10011 must advance before a blocked 10010 writer times out",
                        sender.isAlive,
                    )
                    sender.join(2200)
                    assertFalse("write timeout must release the sender", sender.isAlive)
                    waitFor { !adapter.currentLink().port10010Connected }
                    assertFalse(adapter.keepAlive(request.seq, sample))
                }
            }
        } finally {
            adapter.stop()
        }
    }
}
