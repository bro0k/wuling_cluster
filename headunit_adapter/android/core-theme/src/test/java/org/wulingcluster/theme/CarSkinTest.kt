package org.wulingcluster.theme

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wulingcluster.sdk.StandardVehicleState

class CarSkinTest {
    @get:Rule val temp = TemporaryFolder()
    private val car = ClusterComponent.CAR.create("car", 1280, 480)
    private val speed = ThemeWidget("speed", "车速", WidgetType.TEXT, 0, 0, 120, 60,
        topSafety = true, binding = "speed_kmh")
    private val state = StandardVehicleState(powertrainCode = 1)
    private val profile = TargetProfile("MULTI_XG10", 1280, 480, listOf(0), emptyMap())

    private fun skin(vararg slots: String) = CarSkin.of(slots.associateWith { "assets/$it.png" })
    private fun CarSkin.visible(s: StandardVehicleState) = buildList {
        forEachImage(s) { add(it.removePrefix("assets/").removeSuffix(".png")) }
    }
    private fun theme(skin: CarSkin, dir: File = temp.newFolder()) =
        ThemePackage(ThemeManifest(dir.name, "联动"), listOf(speed, car.copy(params = skin.params())), dir.path)

    @Test
    fun legacyIsDefaultAndEditingRetainsAssignmentsAcrossModeChanges() {
        assertFalse(car.carSkin!!.custom)
        assertFalse(CarSkin.parse("""{"other":1}""").custom)
        val edited = car.carSkin!!.withSource(true).withImage("body", "assets/a.webp")
            .withImage("tail_close", "assets/t.png").withImage("brake+tail", "assets/b.png")
        val builtin = CarSkin.parse(edited.withSource(false).params())
        assertTrue(builtin.visible(state).isEmpty())
        assertEquals(edited.images, builtin.withSource(true).images)
        assertEquals(5, JSONObject(edited.params("""{"other":5}""")).getInt("other"))
        assertFalse(edited.withImage("tail_close", null).images.containsKey("tail_close"))
        assertEquals(3, edited.images.size)
        val plain = skin("body")
        assertEquals(listOf("body"), plain.visible(state.copy(carBodyWord = 0xffff)))
        assertTrue(theme(plain).scene.problems(profile).isEmpty())
    }

    @Test
    fun eq100UsesGenericBodyAndClearsStaleSignals() {
        val s = state.copy(modelId = "EQ100", powertrain = "EV", powertrainCode = 0,
            vehicleFresh = true, carBodyWord = 0xffff)
        assertTrue(NavCarSignals.usesGenericCar(s.modelId))
        assertEquals(0xb7ef, s.validBodyWord())
        assertEquals(0, s.copy(carBodyWord = 0).validBodyWord())
        assertNull(s.copy(vehicleFresh = false).validBodyWord())
        assertTrue(InstrumentSignals.matches("model:EQ100", s))
        assertFalse(InstrumentSignals.matches("model:F410S", s))
    }

    @Test
    fun everyBodyBitDrivesItsOwnLayerAcrossSupportedModels() {
        val skin = CarSkin.parse(skin(*CarSkin.baseNames.keys.toTypedArray()).params())
        val doors = mapOf(1 to "front_left", 2 to "front_right", 4 to "rear_left", 8 to "rear_right", 32 to "tail")
        val lights = mapOf(64 to "low_beam", 128 to "high_beam", 256 to "turn_left", 512 to "turn_right",
            1024 to "position", 4096 to "rear_fog", 8192 to "brake", 32768 to "reverse")
        assertEquals(19, skin.images.size)
        for (model in listOf("F510C", "F510S", "F410S", "EQ100")) {
            val bits = (doors.keys + lights.keys).toList()
            for (combo in 0 until (1 shl bits.size)) {
                var word = 0
                for (i in bits.indices) if (combo and (1 shl i) != 0) word = word or bits[i]
                val expected = listOf("body") + doors.map { (bit, key) ->
                    key + if (word and bit != 0) "_open" else "_close"
                } + lights.filterKeys { word and it != 0 }.values
                assertEquals(expected, skin.visible(state.copy(modelId = model, carBodyWord = word)))
            }
        }
    }

    @Test
    fun templateSlotsSelectExactlyTheOemPartsForEveryCombination() {
        for ((model, layout) in listOf("F510C" to NavCarLayout.f510c, "F510S" to NavCarLayout.f510s)) {
            val groups = carTemplateLayers(model)
            val template = skin(*groups.keys.toTypedArray())
            val bits = InstrumentSignals.body.map { it.mask }
            for (combo in 0 until (1 shl bits.size)) {
                var word = 0
                for (i in bits.indices) if (combo and (1 shl i) != 0) word = word or bits[i]
                val chosen = template.visible(state.copy(modelId = model, carBodyWord = word))
                val parts = chosen.flatMap { groups.getValue(it) }
                val expected = layout.filter { it.visible(word) }
                assertEquals(expected.size, parts.size)
                assertEquals(expected.toSet(), parts.toSet())
            }
        }
    }

    @Test
    fun combinationsReplaceOnlyTheirOwnLayerAndRequireLampPhase() {
        val s = skin("body", "body+tail", "front_left_open", "turn_left", "brake",
            "brake+tail", "turn_left+front_left", "turn_left+front_left+tail")
        fun layers(word: Int) = s.visible(state.copy(carBodyWord = word))
        assertEquals(listOf("body", "turn_left", "brake"), layers(0x2100))
        assertEquals(listOf("body+tail", "turn_left", "brake+tail"), layers(0x2120))
        assertEquals(listOf("body", "front_left_open", "turn_left+front_left"), layers(0x101))
        assertEquals(listOf("body+tail", "front_left_open", "turn_left+front_left+tail", "brake+tail"), layers(0x2125))
        assertEquals(listOf("body+tail", "front_left_open"), layers(0x21))
        assertEquals("turn_left+front_left+tail", CarSkin.canonicalKey("turn_left+tail+front_left"))
    }

    @Test
    fun invalidDataHidesDoorAndLightLayersAndRestoringZeroTriggersRepaint() {
        val s = skin("body", "tail_close", "tail_open", "reverse", "brake")
        val lost = state.copy(powertrainCode = null)
        assertEquals(listOf("body"), s.visible(lost))
        assertEquals(listOf("body"), s.visible(state.copy(modelId = "unknown", carBodyWord = 0xffff)))
        val live = LiveScene(theme(s))
        assertTrue(live.update(state, 0))
        assertFalse(live.update(state.copy(gear = "R", activeLamps = listOf("trunk_open", "brake_system")), 1))
        assertFalse(live.update(state.copy(carBodyWord = 0x0100), 2))
        assertTrue(live.update(lost, 3))
        assertTrue(live.update(state, 4))
        assertFalse(live.repaintAll)
        val dirty = mutableListOf<String>()
        live.dirtyWidgets { w, _, _ -> dirty.add(w.id) }
        assertEquals(listOf("car"), dirty)
        assertTrue(live.update(state.copy(carBodyWord = 0x8000), 5))
        assertTrue(live.update(lost, 6))
    }

    private fun zip(vararg paths: String): InputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for (p in paths) {
                z.putNextEntry(ZipEntry(p))
                z.write(p.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray().inputStream()
    }

    @Test
    fun zipAndThemeRoundTripIncludeNestedAssetsAndVerifyHashes() {
        val dir = temp.newFolder("custom_skin")
        val s = importCarSkin(dir, zip("set/body.png", "set/tail_open.webp", "set/brake+tail.PNG")) { 300 to 400 }
        val doc = theme(s, dir)
        val archive = ThemeArchive(temp.newFolder())
        val stream = ByteArrayOutputStream()
        archive.exportZip(doc, stream)
        val restored = archive.importZip(stream.toByteArray().inputStream())
        val copy = restored.forDisplay(profile.copy(width = 640, height = 240))
        assertEquals(s.images, copy.scene.nodes.getValue("car").carSkin!!.images)
        assertEquals(100, copy.scene.world.getValue("car").width)
        assertEquals(s.paths.toSet(), copy.assets().toSet())
        for (path in copy.assets()) {
            assertArrayEquals(dir.child(path).readBytes(), File(copy.rootDirPath).child(path).readBytes())
        }
        val original = stream.toByteArray()
        java.util.zip.ZipInputStream(original.inputStream()).use { input ->
            val corrupt = ByteArrayOutputStream()
            ZipOutputStream(corrupt).use { output ->
                while (true) {
                    val name = input.nextEntry?.name ?: break
                    output.putNextEntry(ZipEntry(name))
                    if (name == s.images["brake+tail"]) output.write(1)
                    input.copyTo(output)
                    output.closeEntry()
                }
            }
            assertThrows(IllegalArgumentException::class.java) { archive.importZip(corrupt.toByteArray().inputStream()) }
        }
        val wrongSize = ThemeArchive(temp.newFolder(), carImageSize = { if (it.name == "body.png") 1 to 2 else 3 to 4 })
        assertThrows(IllegalArgumentException::class.java) { wrongSize.importZip(original.inputStream()) }
    }

    @Test
    fun rejectsBrokenSetsWithoutReplacingOrLeavingPartialFiles() {
        val dir = temp.newFolder()
        val previous = importCarSkin(dir, zip("body.png")) { 100 to 80 }
        val files = dir.walk().toSet()
        for (bad in listOf(
            zip("brake.png"), zip("body.png", "../tail_open.png"), zip("body.png", "extra.png"),
            zip("body.png", "a/body.webp"), zip("body.png", "brake+tail+tail.png"),
            zip("body.png", "turn_left+front_left+tail.png", "turn_left+tail+front_left.webp"),
            zip("body.png", "tail_open.png"),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                importCarSkin(dir, bad) { if (it.name == "tail_open.png") 99 to 80 else 100 to 80 }
            }
            assertEquals(files, dir.walk().toSet())
        }
        assertEquals("body.png", dir.child(previous.paths.single()).readText())
    }

    @Test
    fun incompleteDraftCanBeSavedButCannotBeAppliedOrExported() {
        val root = temp.newFolder()
        val archive = ThemeArchive(root)
        val draft = theme(skin(), File(root, "custom_car"))
        archive.save(draft)
        val restored = archive.load(File(draft.rootDirPath))
        assertTrue(restored.scene.problems(profile).any { "车身底图" in it })
        assertThrows(IllegalArgumentException::class.java) { archive.exportZip(restored, ByteArrayOutputStream()) }
        for (bad in listOf("assets/../test.png", "fonts/car.png", "/body.png", "assets/c.bin")) {
            assertThrows(IllegalArgumentException::class.java) { CarSkin.of(mapOf("body" to bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CarSkin.parse("""{"source":"custom","lights":{"ghost":"assets/ghost.png"}}""")
        }
    }

    @Test
    fun reportCountsOnlyVisibleUniqueBitmaps() {
        val s = skin("body", "front_left_close", "front_left_open", "brake", "brake+tail")
        val pkg = theme(s)
        val images = s.paths.associateWith { ImageInfo(100, 80, false) }
        val plan = ThemeCompiler.compile(pkg, images)
        fun bytes(sample: StandardVehicleState) = plan.report(pkg, sample, images).imageBytes
        assertEquals(32000L, bytes(StandardVehicleState()))
        assertEquals(64000L, bytes(state))
        assertEquals(96000L, bytes(state.copy(carBodyWord = 0x2021)))
    }
}
