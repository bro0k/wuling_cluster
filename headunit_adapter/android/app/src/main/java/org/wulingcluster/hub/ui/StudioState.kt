package org.wulingcluster.hub.ui

import androidx.compose.runtime.*
import java.util.UUID
import kotlin.math.*
import org.wulingcluster.sdk.StandardVehicleState
import org.wulingcluster.theme.*

internal val typeLabels =
    mapOf(
        WidgetType.GROUP to "空节点 / 分组",
        WidgetType.TEXT to "文字",
        WidgetType.IMAGE to "图片",
        WidgetType.BACKGROUND to "背景",
        WidgetType.PROGRESS_BAR to "进度条",
        WidgetType.ARC_GAUGE to "弧形表",
        WidgetType.LAMP to "指示灯",
        WidgetType.PAGE_CARD to "分页卡片",
        WidgetType.VIDEO_SLOT to "视频槽",
    )

internal fun component(type: WidgetType, width: Int, height: Int): ThemeWidget {
    val w =
        ThemeWidget(UUID.randomUUID().toString(), typeLabels.getValue(type), type, 0, 0, 200, 96)
    val draw =
        when (type) {
            WidgetType.TEXT -> w.copy(format = "新文字", fontSize = 36f, height = 60)
            WidgetType.BACKGROUND ->
                w.copy(
                    width = width,
                    height = height,
                    zIndex = -100,
                    colorDark = "#0E1926",
                    colorLight = "#EFF5FB",
                )
            WidgetType.LAMP ->
                w.copy(width = 48, height = 48, lampKey = "turn_left", topSafety = true)
            WidgetType.PROGRESS_BAR -> w.copy(binding = "soc", height = 18, width = 220)
            WidgetType.ARC_GAUGE ->
                w.copy(binding = "speed_kmh", max = 180f, width = 240, height = 240)
            WidgetType.PAGE_CARD -> w.copy(width = width / 2, height = height * 4 / 5)
            WidgetType.VIDEO_SLOT ->
                w.copy(width = width / 2, height = height * 4 / 5, slotName = "center")
            else -> w
        }
    return draw.copy(x = (width - draw.width) / 2, y = (height - draw.height) / 2)
}

internal class StudioState(initial: ThemePackage) {
    private data class Step(val pkg: ThemePackage, val ids: Set<String>)

    private val undo = mutableStateListOf<Step>()
    private val redo = mutableStateListOf<Step>()
    var doc by mutableStateOf(initial)
        private set

    var ids by
        mutableStateOf(
            setOfNotNull(
                initial.widgets.firstOrNull { !it.locked && it.component == ClusterComponent.NAV_LEFT_WING }?.id
                    ?: initial.widgets.firstOrNull {
                        !it.locked && it.binding == "speed_kmh" && it.type == WidgetType.TEXT
                    }?.id
                    ?: initial.widgets.firstOrNull { !it.locked && it.type != WidgetType.VIDEO_SLOT }?.id
            )
        )
    var multiple by mutableStateOf(false)
    var folds by mutableStateOf(emptySet<String>())
    var showSlot by mutableStateOf(false)
    var showAllSlotGuides by mutableStateOf(false)
    var lampView by mutableStateOf(LampView.DIM)
    var lampsOnly by mutableStateOf(false)
    var locateLamp by mutableStateOf<String?>(null)
    var popup by mutableStateOf("")
    // A new backdrop stays local until Done. Cancelling must not create or unlock a node.
    var wallpaperTarget by mutableStateOf<ThemeWidget?>(null)
    var message by mutableStateOf("")
    var candidates by mutableStateOf(emptyList<String>())
    var snap by mutableStateOf(true)
    var grid by mutableStateOf(false)
    var ratio by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var dirty by mutableStateOf(false)
    var drawer by mutableStateOf("")
    var demoGear by mutableStateOf("D")
    var electricPreference by mutableStateOf(false)
    val electric get() = vehicleModel == "EQ100" || electricPreference
    var vehicleModel by mutableStateOf(initial.manifest.modelId.takeIf { it in ComponentSamples.models } ?: "F510S")
    var navPreview by mutableStateOf(NavigationPreview.NAVIGATION)
    var previewMusic by mutableStateOf(true)
    var driving by mutableStateOf("N")
    var scenario by mutableIntStateOf(0)
    var assistPreview by mutableStateOf(AssistPreview())
    var bodyWord by mutableIntStateOf(0)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    var dark by mutableStateOf(true)
    var page by mutableIntStateOf(0)
    var sample by mutableIntStateOf(0)
    var speed by mutableIntStateOf(86)
    var lamps by mutableStateOf(emptyList<String>())
    val preview
        get() =
            ComponentSamples.vehicle(StandardVehicleState(
                themeDark = dark,
                curPage = page,
                speedKmh = speed,
                gear = demoGear,
                powertrain = if (electric) "EV" else "PHEV",
                powerPct = if (sample == 2) -32 else 24,
                powerKw = if (sample == 2) -15 else 18,
                soc = if (sample == 3) 9 else 73,
                fuelBars = if (electric) 0 else 43,
                fuelRangeKm = if (electric) 0 else 315,
                evRangeKm = if (electric) 318 else 86,
                hevOdoKm = if (electric) 0L else 12_600L,
                tripKm = 38.6,
                odoKm = 38276,
                clockText = "09:21",
                activeLamps = lamps,
            ), vehicleModel, driving, scenario, bodyWord, assistPreview)

    val current
        get() = doc.scene.nodes[ids.lastOrNull()]

    val canUndo
        get() = undo.isNotEmpty()

    val canRedo
        get() = redo.isNotEmpty()

    val scene
        get() = doc.scene

    private var start: Step? = null

    fun select(id: String) {
        ids = if (!multiple) setOf(id) else if (id in ids) ids - id else ids + id
        folds -= scene.ancestors(id).map { it.id }.toSet()
    }

    fun change(next: ThemePackage, selection: Set<String> = ids) {
        if (next == doc || saving) return
        runCatching { next.scene }
            .onFailure {
                message = it.message.orEmpty()
                return
            }
        if (start == null) {
            if (undo.size >= 60) undo.removeAt(0)
            undo += Step(doc, ids)
            redo.clear()
        }
        doc = next
        ids = selection.intersect(scene.nodes.keys)
        dirty = true
    }

    fun edit(id: String = current?.id ?: "", block: (ThemeWidget) -> ThemeWidget) {
        change(doc.copy(widgets = doc.widgets.map { if (it.id == id) block(it) else it }))
    }

    fun applyWallpaper(node: ThemeWidget, wallpaper: Wallpaper?): Boolean {
        if (saving || !node.supportsWallpaper) return false
        val existing = scene.nodes[node.id]
        if (existing != null && scene.ancestors(node.id).any { it.locked }) return false
        val updated = node.copy(wallpaper = wallpaper, locked = existing == null)
        val nodes = if (existing == null) doc.widgets + updated
            else doc.widgets.map { if (it.id == node.id) updated else it }
        change(doc.copy(widgets = nodes), setOf(node.id))
        if (scene.nodes[node.id] != updated) return false
        multiple = false
        select(node.id)
        return true
    }

    fun setCarSkin(id: String, skin: CarSkin) {
        edit(id) { if (it.component == ClusterComponent.CAR) it.copy(params = skin.params(it.params)) else it }
    }

    fun command(action: () -> ThemePackage) {
        runCatching { change(action()) }.onFailure { message = it.message ?: "操作失败" }
    }

    fun history(back: Boolean) {
        val stack = if (back) undo else redo
        if (stack.isEmpty() || start != null || saving) return
        val next = stack.removeAt(stack.lastIndex)
        (if (back) redo else undo).add(Step(doc, ids))
        doc = next.pkg
        ids = next.ids
        dirty = true
    }

    fun create(
        type: WidgetType, parent: String = "", replace: Boolean = false,
        kind: ClusterComponent? = null,
    ) {
        val m = doc.manifest
        val base = kind?.create(UUID.randomUUID().toString(), m.width, m.height)
            ?: component(type, m.width, m.height)
        val n = current
        if (replace && n != null) {
            edit {
                base.copy(
                    id = n.id,
                    parentId = n.parentId,
                    x = n.x,
                    y = n.y,
                    width = n.width,
                    height = n.height,
                    anchor = n.anchor,
                    zIndex = n.zIndex,
                    locked = n.locked,
                    visible = n.visible,
                    label = if (n.label == n.component?.label || n.label == typeLabels[n.type]) base.label else n.label,
                    topSafety = n.topSafety || base.topSafety,
                    pageFilter = n.pageFilter,
                    condition = n.condition,
                    opacity = n.opacity,
                )
            }
        } else {
            val item = if (parent.isEmpty()) base else base.copy(parentId = parent, x = 0, y = 0)
            change(doc.copy(widgets = doc.widgets + item), setOf(item.id))
            folds -= parent
        }
    }

    fun speedGroup() {
        val m = doc.manifest
        val g =
            component(WidgetType.GROUP, m.width, m.height)
                .copy(label = "车速组", height = 150, y = (m.height - 150) / 2)
        val n =
            component(WidgetType.TEXT, m.width, m.height)
                .copy(
                    label = "车速数字",
                    parentId = g.id,
                    binding = "speed_kmh",
                    format = "%s",
                    x = 0,
                    y = 0,
                    height = 108,
                    fontSize = 90f,
                    topSafety = true,
                    bold = true,
                )
        val unit =
            n.copy(
                id = UUID.randomUUID().toString(),
                label = "速度单位",
                binding = "",
                format = "km/h",
                y = 108,
                height = 40,
                fontSize = 22f,
            )
        change(doc.copy(widgets = doc.widgets + listOf(g, n, unit)), setOf(g.id))
    }

    fun group() {
        val id = UUID.randomUUID().toString()
        runCatching {
                change(doc.group(ids, id), setOf(id))
                multiple = false
            }
            .onFailure { message = it.message.orEmpty() }
    }

    fun moveOrder(delta: Int) {
        val n = current ?: return
        val siblings =
            scene.ordered.filter { it.parentId == n.parentId && it.topSafety == n.topSafety }
        val other = siblings.getOrNull(siblings.indexOfFirst { it.id == n.id } + delta) ?: return
        val list = doc.widgets.toMutableList()
        val a = list.indexOfFirst { it.id == n.id }
        val b = list.indexOfFirst { it.id == other.id }
        list[a] = list[b].copy(zIndex = n.zIndex)
        list[b] = n.copy(zIndex = other.zIndex)
        change(doc.copy(widgets = list))
    }

    fun beginDrag() {
        start = Step(doc, ids)
    }

    fun finishDrag(cancel: Boolean = false) {
        val first = start ?: return
        start = null
        val result = doc
        doc = first.pkg
        if (!cancel) change(result)
    }

    fun drag(dx: Int, dy: Int, corner: Int) {
        val source = start?.pkg ?: return
        val roots = source.scene.roots(ids)
        if (roots.isEmpty()) return
        val m = source.manifest
        val first = roots.first()
        fun corr(position: Int, size: Int, extent: Int, horizontal: Boolean): Int {
            if (!snap) return 0
            val guides = mutableListOf(0, extent / 2, extent)
            for (n in source.scene.ordered) {
                if (n.id in ids || n.parentId != first.parentId || !n.visible) continue
                val p = if (horizontal) n.x else n.y
                val s = if (horizontal) n.width else n.height
                guides.addAll(listOf(p, p + s / 2, p + s))
            }
            return guides
                .flatMap { listOf(it - position, it - position - size / 2, it - position - size) }
                .minByOrNull { abs(it) }
                ?.takeIf { abs(it) <= 4 } ?: 0
        }
        val sx = dx + corr(first.x + dx, first.width, m.width, true)
        val sy = dy + corr(first.y + dy, first.height, m.height, false)
        val changed =
            roots.associate { w ->
                val n = source.scene.nodes.getValue(w.id)
                val item =
                    if (corner < 0 || roots.size > 1) {
                        source.scene.place(
                            n,
                            (w.x + sx).coerceIn(0, max(0, m.width - w.width)),
                            (w.y + sy).coerceIn(0, max(0, m.height - w.height)),
                        )
                    } else {
                        val left = corner % 2 == 0
                        val top = corner < 2
                        val width = (w.width + if (left) -dx else dx).coerceIn(1, m.width)
                        val height =
                            if (ratio)
                                (width.toFloat() * w.height / w.width)
                                    .roundToInt()
                                    .coerceIn(1, m.height)
                            else (w.height + if (top) -dy else dy).coerceIn(1, m.height)
                        source.scene.place(
                            n.copy(width = width, height = height),
                            w.x + if (left) w.width - width else 0,
                            w.y + if (top) w.height - height else 0,
                        )
                    }
                n.id to item
            }
        change(source.copy(widgets = source.widgets.map { changed[it.id] ?: it }))
    }
}
