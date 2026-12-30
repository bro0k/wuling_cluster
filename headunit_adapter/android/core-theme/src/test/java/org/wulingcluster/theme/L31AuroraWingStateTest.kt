package org.wulingcluster.theme

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wulingcluster.sdk.L31ColorTone
import org.wulingcluster.sdk.L31Constants
import org.wulingcluster.sdk.L31LyricLine
import org.wulingcluster.sdk.L31MusicRenderState
import org.wulingcluster.sdk.L31MusicSnapshot
import org.wulingcluster.sdk.L31PaletteId
import org.wulingcluster.sdk.L31SubPanelMode
import org.wulingcluster.sdk.L31VisualPrefs
import org.wulingcluster.sdk.StandardVehicleState

class L31AuroraWingStateTest {

    private fun musicPlaying(
        posMs: Long = 30_000L,
        durationMs: Long = 180_000L,
        capturedElapsedMs: Long = 1_000L,
        speed: Float = 1f,
    ): L31MusicRenderState = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            sourceEpoch = 1L,
            trackRevision = 1L,
            seq = 1L,
            title = "夜色高架",
            artist = "测试乐队",
            playbackState = L31MusicSnapshot.PLAYBACK_PLAYING,
            positionMs = posMs,
            durationMs = durationMs,
            playbackSpeed = speed,
            positionCapturedElapsedMs = capturedElapsedMs,
            hasTrack = true,
            bridgeAvailable = true,
        ),
    )

    private fun musicPaused(): L31MusicRenderState = L31MusicRenderState(
        snapshot = L31MusicSnapshot(
            title = "静夜巡航",
            artist = "测试乐队",
            playbackState = L31MusicSnapshot.PLAYBACK_PAUSED,
            positionMs = 45_000L,
            durationMs = 180_000L,
            hasTrack = true,
            bridgeAvailable = true,
        ),
    )

    @Test
    fun stagePriorityFollowsS6OverS5OverS3S4OverS2OverS1() {
        val base = StandardVehicleState()
        val media = musicPlaying()
        val crit = base.copy(activeLamps = listOf("vehicle_fault"))
        val tireWarn = base.copy(tireAlert = intArrayOf(1, 0, 0, 0), tireKpa = intArrayOf(185, 240, 240, 240))
        val autoPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.AUTO)
        val inspectPrefs = autoPrefs.copy(inspectAll45Lamps = true)

        // S6 最高优先级（仅对应 inspectAll45Lamps=true）
        assertEquals(L31StageMode.S6, L31AuroraWingLogic.resolveStageMode(crit, inspectPrefs, hasNavigation = true, music = media))
        assertEquals(L31StageMode.S6, L31AuroraWingLogic.resolveStageMode(tireWarn, inspectPrefs, hasNavigation = false, music = media))

        // S5 次高优先级（压过地图与音乐）
        assertEquals(L31StageMode.S5_NAV, L31AuroraWingLogic.resolveStageMode(crit, autoPrefs, hasNavigation = true, music = media))
        assertEquals(L31StageMode.S5_FULL, L31AuroraWingLogic.resolveStageMode(crit, autoPrefs, hasNavigation = false, music = media))
        assertEquals(L31StageMode.S5_NAV, L31AuroraWingLogic.resolveStageMode(tireWarn, autoPrefs, hasNavigation = true, music = media))
        assertEquals(L31StageMode.S5_FULL, L31AuroraWingLogic.resolveStageMode(tireWarn, autoPrefs, hasNavigation = false, music = null))

        // 仅有普通胎压灯也进入 S5，不修改任何原厂安全灯位
        val tireLampOnly = base.copy(activeLamps = listOf("tire_pressure"))
        assertEquals(L31StageMode.S5_FULL, L31AuroraWingLogic.resolveStageMode(tireLampOnly, autoPrefs, hasNavigation = false, music = media))
        assertFalse(tireLampOnly.unknownLampState)

        // S3 / S4（有地图）
        assertEquals(L31StageMode.S3, L31AuroraWingLogic.resolveStageMode(base, autoPrefs, hasNavigation = true, music = media))
        assertEquals(L31StageMode.S3, L31AuroraWingLogic.resolveStageMode(base, autoPrefs, hasNavigation = true, music = musicPaused()))
        assertEquals(L31StageMode.S4, L31AuroraWingLogic.resolveStageMode(base, autoPrefs, hasNavigation = true, music = null))
        assertEquals(L31StageMode.S4, L31AuroraWingLogic.resolveStageMode(base, L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP), hasNavigation = true, music = media))
        assertEquals(L31StageMode.S4, L31AuroraWingLogic.resolveStageMode(base, L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS), hasNavigation = true, music = media))

        // S2 / S1（无地图）
        assertEquals(L31StageMode.S2, L31AuroraWingLogic.resolveStageMode(base, autoPrefs, hasNavigation = false, music = media))
        assertEquals(L31StageMode.S1, L31AuroraWingLogic.resolveStageMode(base, autoPrefs, hasNavigation = false, music = null))
        assertEquals(L31StageMode.S1, L31AuroraWingLogic.resolveStageMode(base, L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP), hasNavigation = false, music = media))
        assertEquals(L31StageMode.S1, L31AuroraWingLogic.resolveStageMode(base, L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS), hasNavigation = false, music = media))
    }

    @Test
    fun s5ClearRestoresOriginalUserSubPanel() {
        val normal = StandardVehicleState()
        val fault = normal.copy(tireAlert = intArrayOf(0, 1, 0, 0), tireKpa = intArrayOf(240, 180, 240, 240))
        val media = musicPlaying()

        val cases = listOf(
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.AUTO), true, L31RightBayMode.MUSIC),
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.MUSIC), true, L31RightBayMode.MUSIC),
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP), true, L31RightBayMode.TRIP),
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS), true, L31RightBayMode.TPMS),
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP), false, L31RightBayMode.TRIP),
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS), false, L31RightBayMode.TPMS),
            Triple(L31VisualPrefs(subPanelMode = L31SubPanelMode.AUTO), false, L31RightBayMode.TPMS),
        )
        for ((prefs, hasMap, expectedBay) in cases) {
            val sBefore = L31AuroraWingLogic.resolveStageMode(normal, prefs, hasMap, media)
            assertEquals(expectedBay, L31AuroraWingLogic.resolveRightBayMode(sBefore, prefs, media))

            val sAlert = L31AuroraWingLogic.resolveStageMode(fault, prefs, hasMap, media)
            assertEquals(L31RightBayMode.ALERT_S5, L31AuroraWingLogic.resolveRightBayMode(sAlert, prefs, media))

            val sRestored = L31AuroraWingLogic.resolveStageMode(normal, prefs, hasMap, media)
            assertEquals(expectedBay, L31AuroraWingLogic.resolveRightBayMode(sRestored, prefs, media))
        }
    }

    @Test
    fun topBarStaysExpanded104DuringRow2BlinkOffPhase() {
        val prefs = L31VisualPrefs(inspectAll45Lamps = false)
        val idle = StandardVehicleState()
        assertEquals(L31TopBarMode.NORMAL_56, L31AuroraWingLogic.resolveTopBarMode(idle, prefs))
        assertEquals(56, L31AuroraWingLogic.resolveTopBarMode(idle, prefs).heightPx)

        // 仅 Row 1 活跃灯时维持 56px
        val row1Only = idle.copy(activeLamps = listOf("low_beam", "seat_belt"))
        assertEquals(L31TopBarMode.NORMAL_56, L31AuroraWingLogic.resolveTopBarMode(row1Only, prefs))

        // HDC=2 (500ms 闪烁) 在灭相 elapsedMs=500..999 仍保持 104px
        val hdcBlink = idle.copy(hdcState = 2)
        assertFalse(F510sSafetyOverlayRenderer.isBlinkVisible(500L, 500L))
        assertTrue(L31AuroraWingLogic.hasActiveRow2(hdcBlink))
        assertEquals(L31TopBarMode.EXPANDED_104, L31AuroraWingLogic.resolveTopBarMode(hdcBlink, prefs))
        assertEquals(104, L31AuroraWingLogic.resolveTopBarMode(hdcBlink, prefs).heightPx)

        // ADAS 前碰撞=2/3/4/6 灭相仍保持 104px
        for ((stateVal, half) in listOf(2 to 125L, 3 to 250L, 4 to 500L, 6 to 125L)) {
            val adas = idle.copy(adasCollisionState = stateVal)
            assertFalse(F510sSafetyOverlayRenderer.isBlinkVisible(half, half))
            assertTrue(L31AuroraWingLogic.hasActiveRow2(adas))
            assertEquals(L31TopBarMode.EXPANDED_104, L31AuroraWingLogic.resolveTopBarMode(adas, prefs))
        }

        // inspectAll45Lamps=true 时进入 102px 检修态
        assertEquals(L31TopBarMode.INSPECT_45, L31AuroraWingLogic.resolveTopBarMode(idle, prefs.copy(inspectAll45Lamps = true)))
        assertEquals(102, L31AuroraWingLogic.resolveTopBarMode(idle, prefs.copy(inspectAll45Lamps = true)).heightPx)
    }

    @Test
    fun missingCriticalIconOrInvalidStateReturnsOkFalse() {
        val idle = StandardVehicleState()
        // 无活跃灯且非检修态：无 provider 仍放行
        assertTrue(
            L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
                state = idle,
                topBarMode = L31TopBarMode.NORMAL_56,
                providerAvailable = false,
                missingIconFiles = emptyList(),
            ).ok,
        )

        // 活跃关键灯缺图 -> ok=false
        val brakeAlert = idle.copy(activeLamps = listOf("brake_system"), brakeRedActive = true)
        val missingRes = L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
            state = brakeAlert,
            topBarMode = L31TopBarMode.NORMAL_56,
            providerAvailable = true,
            missingIconFiles = listOf("ICON_BrakeSystem.png"),
        )
        assertFalse(missingRes.ok)
        assertTrue(missingRes.errorReason!!.startsWith("MISSING_ICON:"))
        assertEquals(1, missingRes.activeCount)

        // 活跃灯但 provider 缺失 -> ok=false
        val noProvider = L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
            state = brakeAlert,
            topBarMode = L31TopBarMode.NORMAL_56,
            providerAvailable = false,
            missingIconFiles = emptyList(),
        )
        assertFalse(noProvider.ok)
        assertEquals("ICON_PROVIDER_MISSING", noProvider.errorReason)

        // 检修态缺失任意灯图 -> ok=false
        val inspectMissing = L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
            state = idle,
            topBarMode = L31TopBarMode.INSPECT_45,
            providerAvailable = true,
            missingIconFiles = listOf("ICON_AirBag.png"),
        )
        assertFalse(inspectMissing.ok)

        // 非法挡位 / 未知灯态 / 渲染异常 -> ok=false
        assertEquals(
            "INVALID_GEAR",
            L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
                idle.copy(gear = "?", gearValid = false),
                L31TopBarMode.NORMAL_56,
                true,
                emptyList(),
            ).errorReason,
        )
        assertEquals(
            "UNKNOWN_LAMP_STATE",
            L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
                idle.copy(unknownLampState = true),
                L31TopBarMode.NORMAL_56,
                true,
                emptyList(),
            ).errorReason,
        )
        assertTrue(
            L31AuroraWingLogic.evaluateSafetyOverlayIntegrity(
                idle,
                L31TopBarMode.NORMAL_56,
                true,
                emptyList(),
                renderException = "boom",
            ).errorReason!!.startsWith("SAFETY_RENDER_EX:"),
        )
    }

    @Test
    fun lyricWindowAndFiberProgressCalculationsAreExact() {
        assertEquals(L31LyricWindow(), L31AuroraWingLogic.resolveLyricWindow(emptyList(), 5_000L))
        assertEquals(
            L31LyricWindow(),
            L31AuroraWingLogic.resolveLyricWindow(listOf(L31LyricLine(0L, "   ")), 1_000L),
        )

        // 乱序输入 + 空行过滤 + 首句前/首句/中间句/末句
        val lyrics = listOf(
            L31LyricLine(20_000L, "第三句"),
            L31LyricLine(5_000L, "第一句"),
            L31LyricLine(10_000L, "   "),
            L31LyricLine(12_000L, "第二句"),
        )
        assertEquals(L31LyricWindow("", "第一句", "第二句", 0), L31AuroraWingLogic.resolveLyricWindow(lyrics, 1_000L))
        assertEquals(L31LyricWindow("", "第一句", "第二句", 0), L31AuroraWingLogic.resolveLyricWindow(lyrics, 5_000L))
        assertEquals(L31LyricWindow("第一句", "第二句", "第三句", 1), L31AuroraWingLogic.resolveLyricWindow(lyrics, 15_000L))
        assertEquals(L31LyricWindow("第二句", "第三句", "", 2), L31AuroraWingLogic.resolveLyricWindow(lyrics, 99_000L))

        // 光纤进度外推与消退边界
        assertNull(L31AuroraWingLogic.computeProgressFraction(null, 1_000L))
        assertNull(L31AuroraWingLogic.computeProgressFraction(L31MusicSnapshot(hasTrack = true, durationMs = 0L), 1_000L))

        val playing = musicPlaying(posMs = 45_000L, durationMs = 180_000L, capturedElapsedMs = 1_000L, speed = 1f).snapshot
        val fracAt46 = L31AuroraWingLogic.computeProgressFraction(playing, 46_000L)
        assertNotNull(fracAt46)
        assertEquals(0.5f, fracAt46!!, 0.001f)
        val arcHalf = L31AuroraWingLogic.computeFiberArcState(fracAt46)
        assertFalse(arcHalf.isFull)
        assertFalse(arcHalf.isEmpty)
        assertEquals(0.5f, arcHalf.startFrac, 0.001f)
        assertEquals(1.0f, arcHalf.endFrac, 0.001f)

        // 倍速外推且钳位至 1.0，>=0.999 彻底清空无残影
        val fracDone = L31AuroraWingLogic.computeProgressFraction(playing, 500_000L)
        assertEquals(1.0f, fracDone!!, 0.0001f)
        assertTrue(L31AuroraWingLogic.computeFiberArcState(fracDone).isEmpty)

        // 0% 满圈
        assertTrue(L31AuroraWingLogic.computeFiberArcState(0.0f).isFull)
        assertFalse(L31AuroraWingLogic.computeFiberArcState(0.0f).isEmpty)

        // 暂停不随时间推进
        val paused = musicPaused().snapshot
        assertEquals(0.25f, L31AuroraWingLogic.computeProgressFraction(paused, 999_999L)!!, 0.001f)
    }

    @Test
    fun dayNightDebounceAndPaletteAndDateAvoidanceWork() {
        val debouncer = L31DayNightDebouncer(1500L)
        val auto = L31VisualPrefs(followVehicleDayNight = true)
        assertFalse(debouncer.update(auto, vehicleThemeDark = true, nowElapsedMs = 0L))
        // 过隧道闪亮 1499ms 不切
        assertFalse(debouncer.update(auto, vehicleThemeDark = false, nowElapsedMs = 100L))
        assertTrue(debouncer.hasPendingTransition())
        assertEquals(1600L, debouncer.nextTransitionDeadlineMs())
        assertFalse(debouncer.update(auto, vehicleThemeDark = false, nowElapsedMs = 1599L))
        // 满 1500ms 才原子切入白天
        assertTrue(debouncer.update(auto, vehicleThemeDark = false, nowElapsedMs = 1600L))
        assertFalse(debouncer.hasPendingTransition())

        // 中途回弹取消 pending
        assertTrue(debouncer.update(auto, vehicleThemeDark = true, nowElapsedMs = 2000L))
        assertTrue(debouncer.hasPendingTransition())
        assertTrue(debouncer.update(auto, vehicleThemeDark = false, nowElapsedMs = 2500L))
        assertFalse(debouncer.hasPendingTransition())

        // 手动模式立即生效
        val manualDay = L31VisualPrefs(followVehicleDayNight = false, manualDayMode = true)
        assertTrue(debouncer.update(manualDay, vehicleThemeDark = true, nowElapsedMs = 2600L))
        val manualNight = L31VisualPrefs(followVehicleDayNight = false, manualDayMode = false)
        assertFalse(debouncer.update(manualNight, vehicleThemeDark = false, nowElapsedMs = 2601L))

        // 4 套色板齐全且与昼夜/色调匹配
        assertEquals(L31PaletteId.NIGHT_GOLD, L31AuroraWingPalette.resolve(L31ColorTone.GOLD, isDay = false).id)
        assertEquals(L31PaletteId.NIGHT_BLUE, L31AuroraWingPalette.resolve(L31ColorTone.BLUE, isDay = false).id)
        assertEquals(L31PaletteId.DAY_GOLD, L31AuroraWingPalette.resolve(L31ColorTone.GOLD, isDay = true).id)
        assertEquals(L31PaletteId.DAY_BLUE, L31AuroraWingPalette.resolve(L31ColorTone.BLUE, isDay = true).id)

        // 日期避让：空灯 Lv1；检修态 Lv4；全占右安全灯 Lv4
        val dp1 = L31AuroraWingLogic.resolveDatePlacement(
            StandardVehicleState(),
            L31TopBarMode.NORMAL_56,
            "2026.12.24　周四",
            "12.24　周四",
            "12.24",
        )
        assertEquals(1, dp1.level)
        assertEquals(1254f, dp1.x, 0.1f)

        val dpInspect = L31AuroraWingLogic.resolveDatePlacement(
            StandardVehicleState(),
            L31TopBarMode.INSPECT_45,
            "2026.12.24　周四",
            "12.24　周四",
            "12.24",
        )
        assertEquals(4, dpInspect.level)
        assertEquals("", dpInspect.text)

        val allRightKeys = F510sSafetyOverlayRenderer.F510S_SAFETY_SLOTS
            .filter { it.row == 1 && it.group == 2 }
            .map { it.key }
        val dpFull = L31AuroraWingLogic.resolveDatePlacement(
            StandardVehicleState(activeLamps = allRightKeys),
            L31TopBarMode.NORMAL_56,
            "2026.12.24　周四",
            "12.24　周四",
            "12.24",
        )
        assertEquals(4, dpFull.level)

        // 几何锁不变量：下半区全部锚点 >= 104 且预设首位为 L3.1
        assertTrue(L31AuroraWingLogic.MAP_STAGE_Y >= 104f)
        assertTrue(L31Constants.MAP_VIEWPORT_Y >= 104)
        assertTrue(L31AuroraWingLogic.ENERGY_Y >= 104f)
        assertTrue(L31AuroraWingLogic.SUB_BAY_Y >= 104f)
        assertTrue(L31AuroraWingLogic.BODY_LOCKED_TOP_Y == 104)
        assertEquals(L31Constants.THEME_ID, BuiltInPresets.all().first().manifest.id)
    }

    @Test
    fun m5TokensMatchFourPalettesAndDriveModes() {
        fun assertOpaque(color: Int) {
            assertEquals(0xFF, (color ushr 24) and 0xFF)
        }

        val allPalettes = listOf(
            L31AuroraWingPalette.NIGHT_GOLD,
            L31AuroraWingPalette.DAY_GOLD,
            L31AuroraWingPalette.NIGHT_BLUE,
            L31AuroraWingPalette.DAY_BLUE,
        )
        for (palette in allPalettes) {
            val tokens = palette.m5
            assertSame(M5Tokens.forId(palette.id), tokens)
            assertEquals(palette.isDay, tokens.day)
            // 壳体四套色板关键 token 均保持静态全不透明 ARGB
            for (c in intArrayOf(
                tokens.top, tokens.body, tokens.peak, tokens.base,
                tokens.ink, tokens.sub, tokens.mute, tokens.div, tokens.hair,
                tokens.track, tokens.tick, tokens.ice, tokens.needle, tokens.tip,
                tokens.drive, tokens.hot, tokens.slot,
                tokens.electric, tokens.eTip, tokens.fuel, tokens.fTip, tokens.empty,
                tokens.progress, tokens.bars, tokens.lyric, tokens.turn,
                tokens.E, tokens.N, tokens.S, tokens.red, tokens.green, tokens.amber,
            )) {
                assertOpaque(c)
            }
            // E / N / S 驾驶模式映射（含大小写与默认兜底）
            assertEquals(tokens.E, tokens.mode("E"))
            assertEquals(tokens.E, tokens.mode("e"))
            assertEquals(tokens.S, tokens.mode("S"))
            assertEquals(tokens.S, tokens.mode("s"))
            assertEquals(tokens.N, tokens.mode("N"))
            assertEquals(tokens.N, tokens.mode("UNKNOWN"))
            // 昼夜语义告警色分离
            if (tokens.day) {
                assertEquals(0xFFAD1936.toInt(), tokens.red)
                assertEquals(0xFF006344.toInt(), tokens.green)
                assertEquals(0xFF804C00.toInt(), tokens.amber)
            } else {
                assertEquals(0xFFFF626B.toInt(), tokens.red)
                assertEquals(0xFF59E2A1.toInt(), tokens.green)
                assertEquals(0xFFFFC45A.toInt(), tokens.amber)
            }
        }

        // 四套终版锚点色精确核验（金/蓝与夜/昼互不串色）
        val ng = M5Tokens.forId(L31PaletteId.NIGHT_GOLD)
        val dg = M5Tokens.forId(L31PaletteId.DAY_GOLD)
        val nb = M5Tokens.forId(L31PaletteId.NIGHT_BLUE)
        val db = M5Tokens.forId(L31PaletteId.DAY_BLUE)
        assertEquals(0xFF060B10.toInt(), ng.top)
        assertEquals(0xFF8CDFF2.toInt(), ng.ice)
        assertEquals(0xFFB5F4FF.toInt(), ng.needle)
        assertEquals(0xFFE7C98E.toInt(), ng.drive)
        assertEquals(0xFF70DDB3.toInt(), ng.electric)
        assertEquals(0xFFE7C585.toInt(), ng.fuel)

        assertEquals(0xFFF7FAFC.toInt(), dg.top)
        assertEquals(0xFF006780.toInt(), dg.ice)
        assertEquals(0xFF825816.toInt(), dg.drive)
        assertEquals(0xFF006954.toInt(), dg.electric)

        assertEquals(0xFF050D17.toInt(), nb.top)
        assertEquals(0xFF8ADFFF.toInt(), nb.ice)
        assertEquals(0xFF68D9BA.toInt(), nb.electric)
        assertEquals(0xFF86CEFA.toInt(), nb.N)

        assertEquals(0xFFF3F9FD.toInt(), db.top)
        assertEquals(0xFF005D85.toInt(), db.ice)
        assertEquals(0xFF006757.toInt(), db.electric)
        assertEquals(0xFF165F8C.toInt(), db.N)

        assertNotEquals(ng.top, nb.top)
        assertNotEquals(dg.top, db.top)
        assertNotEquals(ng.ink, dg.ink)
        assertNotEquals(nb.ink, db.ink)

        assertEquals("经济", L31AuroraWingLogic.formatDriveMode("E"))
        assertEquals("经济+", L31AuroraWingLogic.formatDriveMode("e"))
        assertEquals("运动", L31AuroraWingLogic.formatDriveMode("S"))
        assertEquals("标准", L31AuroraWingLogic.formatDriveMode("N"))
        assertEquals("标准", L31AuroraWingLogic.formatDriveMode(""))
    }

    @Test
    fun leftGaugeTicksNeedleAndBidirectionalPowerRailContract() {
        // M5 左精密刻度与光针几何契约
        assertEquals(196f, L31AuroraWingLogic.WING_CX, 0.001f)
        assertEquals(278f, L31AuroraWingLogic.WING_CY, 0.001f)
        assertEquals(151f, L31AuroraWingLogic.WING_RADIUS, 0.001f)
        assertEquals(128f, L31AuroraWingLogic.SPEED_ARC_START_DEG, 0.001f)
        assertEquals(168f, L31AuroraWingLogic.SPEED_ARC_SWEEP_DEG, 0.001f)
        assertEquals(2.5f, L31AuroraWingLogic.SPEED_ARC_WIDTH, 0.001f)
        assertArrayEquals(intArrayOf(0, 40, 80, 120, 160, 180), L31AuroraWingRenderer.SPEED_MARK_VALUES)

        // 光针角度映射与越界钳位
        assertEquals(128f, L31AuroraWingLogic.speedAngle(0), 0.001f)
        assertEquals(212f, L31AuroraWingLogic.speedAngle(90), 0.001f)
        assertEquals(296f, L31AuroraWingLogic.speedAngle(180), 0.001f)
        assertEquals(128f, L31AuroraWingLogic.speedAngle(-25), 0.001f)
        assertEquals(296f, L31AuroraWingLogic.speedAngle(240), 0.001f)
        var prevAngle = -1f
        for (mark in L31AuroraWingRenderer.SPEED_MARK_VALUES) {
            val angle = L31AuroraWingLogic.speedAngle(mark)
            assertTrue(angle > prevAngle)
            prevAngle = angle
        }

        // 中心零点双向功率轨：真实减号（U+2212）、极值无溢出与方向冲突拦截
        assertEquals("0", L31AuroraWingLogic.formatPowerKw(0))
        assertEquals("48", L31AuroraWingLogic.formatPowerKw(48))
        val negLabel = L31AuroraWingLogic.formatPowerKw(-18)
        assertEquals("\u221218", negLabel)
        assertNotEquals("-18", negLabel)
        assertEquals("\u22122147483648", L31AuroraWingLogic.formatPowerKw(Int.MIN_VALUE))

        assertTrue(L31AuroraWingLogic.isPowerDirectionMismatch(kw = 20, pct = -15))
        assertTrue(L31AuroraWingLogic.isPowerDirectionMismatch(kw = -12, pct = 30))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = 35, pct = 45))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = -18, pct = -25))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = 0, pct = 40))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = 0, pct = -40))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = 25, pct = 0))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = -25, pct = 0))
        assertFalse(L31AuroraWingLogic.isPowerDirectionMismatch(kw = 0, pct = 0))
    }

    @Test
    fun rightEnergyDualRailSpectrumAndTwoLineBayLyricsContract() {
        // 右上双发光电油轨布局与副舱严格隔离
        assertEquals(936f, L31AuroraWingLogic.ENERGY_X, 0.001f)
        assertEquals(108f, L31AuroraWingLogic.ENERGY_Y, 0.001f)
        assertEquals(304f, L31AuroraWingLogic.ENERGY_W, 0.001f)
        assertEquals(104f, L31AuroraWingLogic.ENERGY_H, 0.001f)
        assertTrue(L31AuroraWingLogic.ENERGY_Y + L31AuroraWingLogic.ENERGY_H < L31AuroraWingLogic.SUB_BAY_Y)
        assertArrayEquals(floatArrayOf(0.25f, 0.50f, 0.75f), L31AuroraWingRenderer.ENERGY_TICKS, 0.0001f)

        for (id in L31PaletteId.values()) {
            val t = M5Tokens.forId(id)
            assertNotEquals(t.electric, t.fuel)
            assertNotEquals(t.electric, t.empty)
            assertNotEquals(t.fuel, t.empty)
            assertNotEquals(t.amber, t.electric)
        }

        // 13 根频谱 + 右翼 66px 封面 + 双行歌词基线（不溢出副舱 230..450）
        assertEquals(13, L31AuroraWingLogic.SPECTRUM_BARS)
        assertEquals(240L, L31AuroraWingLogic.SPECTRUM_PERIOD_MS)
        assertEquals(938f, L31AuroraWingLogic.BAY_COVER_X, 0.001f)
        assertEquals(258f, L31AuroraWingLogic.BAY_COVER_Y, 0.001f)
        assertEquals(66f, L31AuroraWingLogic.BAY_COVER_SIZE, 0.001f)
        assertEquals(9f, L31AuroraWingLogic.BAY_COVER_RADIUS, 0.001f)
        assertTrue(L31AuroraWingLogic.BAY_COVER_X >= L31AuroraWingLogic.SUB_BAY_X)
        assertTrue(L31AuroraWingLogic.BAY_COVER_Y >= L31AuroraWingLogic.SUB_BAY_Y)

        assertArrayEquals(floatArrayOf(383f, 426f), L31AuroraWingLogic.BAY_LYRIC_BASELINES_Y, 0.001f)
        assertEquals(2, L31AuroraWingLogic.BAY_LYRIC_BASELINES_Y.size)
        assertTrue(L31AuroraWingLogic.BAY_LYRIC_BASELINES_Y[0] > L31AuroraWingLogic.BAY_COVER_Y + L31AuroraWingLogic.BAY_COVER_SIZE)
        assertTrue(L31AuroraWingLogic.BAY_LYRIC_BASELINES_Y[1] < L31AuroraWingLogic.SUB_BAY_Y + L31AuroraWingLogic.SUB_BAY_H)

        // S2 中央三行歌词与底部里程带互不侵入
        assertArrayEquals(floatArrayOf(313f, 348f, 381f), L31AuroraWingLogic.S2_LYRIC_BASELINES_Y, 0.001f)
        assertTrue(L31AuroraWingLogic.S2_LYRIC_BASELINES_Y.last() < L31AuroraWingLogic.CENTER_CONTENT_BOTTOM)
        assertTrue(L31AuroraWingLogic.CENTER_CONTENT_BOTTOM < L31AuroraWingLogic.ODO_CLIP_TOP)
        assertTrue(L31AuroraWingLogic.ODO_CLIP_TOP < L31AuroraWingLogic.ODO_BASELINE_Y)

        // 时间格式化与封面防眩 4 档分级边界
        assertEquals("--:--", L31AuroraWingLogic.formatMmSs(null))
        assertEquals("--:--", L31AuroraWingLogic.formatMmSs(-1L))
        assertEquals("00:00", L31AuroraWingLogic.formatMmSs(0L))
        assertEquals("01:05", L31AuroraWingLogic.formatMmSs(65_000L))
        assertEquals("61:01", L31AuroraWingLogic.formatMmSs(3_661_000L))

        assertEquals(L31CoverTier.EXTREME_WHITE, L31AuroraWingLogic.classifyCoverTier(190f, 0.0f))
        assertEquals(L31CoverTier.EXTREME_WHITE, L31AuroraWingLogic.classifyCoverTier(80f, 0.55f))
        assertEquals(L31CoverTier.BRIGHT, L31AuroraWingLogic.classifyCoverTier(130f, 0.0f))
        assertEquals(L31CoverTier.BRIGHT, L31AuroraWingLogic.classifyCoverTier(50f, 0.25f))
        assertEquals(L31CoverTier.NORMAL, L31AuroraWingLogic.classifyCoverTier(65f, 0.0f))
        assertEquals(L31CoverTier.NORMAL, L31AuroraWingLogic.classifyCoverTier(20f, 0.08f))
        assertEquals(L31CoverTier.DARK, L31AuroraWingLogic.classifyCoverTier(64.9f, 0.07f))
    }

    @Test
    fun rightBayTripTpmsAndAlertS5LogicCoversBoundaries() {
        val base = StandardVehicleState()
        val media = musicPlaying()

        // 致命故障：8 盏关键故障灯与红色制动告警均触发 criticalFault + ALERT_S5 抢占
        val criticalKeys = listOf(
            "thermal_runaway",
            "vehicle_fault",
            "insulated_fault",
            "eng_oil_prs",
            "water_overheat",
            "motor_overheat",
            "batt_12v_fault",
            "airbag",
        )
        for (key in criticalKeys) {
            val alert = L31AuroraWingLogic.evaluateAlertState(base.copy(activeLamps = listOf(key)))
            assertTrue("expected criticalFault for $key", alert.criticalFault)
            assertTrue("expected preemption for $key", alert.isPreempted)
        }
        assertTrue(L31AuroraWingLogic.evaluateAlertState(base.copy(brakeRedActive = true)).criticalFault)

        // F510S 原车单轮状态均为 0，199 和 296 kPa 也不单凭数值报警。
        val boundaryTires = base.copy(
            tireKpa = intArrayOf(0, 199, 200, 296),
            tireAlert = intArrayOf(0, 0, 0, 0),
        )
        assertFalse(L31AuroraWingLogic.isTireAbnormal(boundaryTires, 0))
        assertFalse(L31AuroraWingLogic.isTireAbnormal(boundaryTires, 1))
        assertFalse(L31AuroraWingLogic.isTireAbnormal(boundaryTires, 2))
        assertFalse(L31AuroraWingLogic.isTireAbnormal(boundaryTires, 3))

        val exactUpperOk = base.copy(tireKpa = intArrayOf(295, 240, 240, 240), tireAlert = intArrayOf(0, 1, 0, 0))
        assertFalse(L31AuroraWingLogic.isTireAbnormal(exactUpperOk, 0))
        assertTrue(L31AuroraWingLogic.isTireAbnormal(exactUpperOk, 1))
        val tireAlertEval = L31AuroraWingLogic.evaluateAlertState(exactUpperOk)
        assertFalse(tireAlertEval.criticalFault)
        assertTrue(tireAlertEval.hasAnyTireAlert)
        assertTrue(tireAlertEval.isPreempted)
        assertTrue(L31AuroraWingLogic.hasAlert(exactUpperOk))

        // 右翼副舱 TRIP / TPMS / MUSIC / ALERT_S5 全舞台映射
        val autoPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.AUTO)
        val musicPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.MUSIC)
        val tripPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.TRIP)
        val tpmsPrefs = L31VisualPrefs(subPanelMode = L31SubPanelMode.TPMS)

        // S1 中央车模已含四轮胎压，因此除显式选 TPMS 外右翼展示 TRIP
        assertEquals(L31RightBayMode.TRIP, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S1, autoPrefs, null))
        assertEquals(L31RightBayMode.TRIP, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S1, musicPrefs, null))
        assertEquals(L31RightBayMode.TRIP, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S1, tripPrefs, media))
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S1, tpmsPrefs, media))

        // S2 中央已是音乐，右翼固定 TPMS；S3 中央地图，右翼固定 MUSIC
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S2, autoPrefs, media))
        assertEquals(L31RightBayMode.MUSIC, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S3, autoPrefs, media))

        // S4 地图且无音乐副舱：显式 TRIP 看行程，其余看胎压
        assertEquals(L31RightBayMode.TRIP, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S4, tripPrefs, null))
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S4, tpmsPrefs, null))
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S4, autoPrefs, null))
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S4, musicPrefs, null))

        // S5 无论带图与否一律抢占 ALERT_S5
        assertEquals(L31RightBayMode.ALERT_S5, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S5_NAV, tripPrefs, media))
        assertEquals(L31RightBayMode.ALERT_S5, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S5_FULL, tpmsPrefs, media))

        // S6 检修态遵循用户副舱与媒体有效态
        assertEquals(L31RightBayMode.MUSIC, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S6, autoPrefs, media))
        assertEquals(L31RightBayMode.TRIP, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S6, autoPrefs, null))
        assertEquals(L31RightBayMode.TPMS, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S6, tpmsPrefs, media))
        assertEquals(L31RightBayMode.TRIP, L31AuroraWingLogic.resolveRightBayMode(L31StageMode.S6, tripPrefs, media))
    }
}
