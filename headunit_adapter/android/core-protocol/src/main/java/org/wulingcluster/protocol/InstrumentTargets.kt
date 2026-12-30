package org.wulingcluster.protocol

/**
 * 多仪表固件车型档案（一个车机 App 适配多个仪表固件）。
 *
 * 所有已支持固件都走 XG10 v1 双端口统一通道（10010 控制+视频 / 10011 车身遥测），
 * 1280×480 和 45 项灯位表沿用同一协议定义。原车实际轮转的分页可能少于主题支持的页码。差异包括车型标识、
 * 软件号特征与能力位提示，便于自动识别和人工指定。新增车型只需在这里登记一条。
 */
enum class InstrumentTarget(
    val id: String,
    val displayName: String,
    val swTokens: List<String>,
    val capsHint: String,
    val notes: String,
) {
    F510S(
        id = "F510S",
        displayName = "五菱星光 S (F510S)",
        swTokens = listOf("F510S", "510S"),
        capsHint = "0xFF（参考机；含 10011/水印/抓拍）",
        notes = "GitHub 参考 F510S 固件（XG10 v1 双端口）",
    ),
    F510C(
        id = "F510C",
        displayName = "五菱星光 F510C",
        swTokens = listOf("F510C", "510C"),
        capsHint = "0xFF（V226 别人实车验证版）；旧候选 0x67/0x43 仅基础视频",
        notes = "星光 F510C：别人 V226(ic_V2.26) 实车验证基线，支持 10010+10011",
    ),
    F410S(
        id = "F410S",
        displayName = "宝骏云海 F410S",
        swTokens = listOf("F410S", "410S"),
        capsHint = "0xFF（实车底包 410S00600HA0140002）",
        notes = "宝骏云海 F410S（HV10410S）：10010+10011 双端口，实车确认 5 页循环",
    ),
    EQ100(
        id = "EQ100",
        displayName = "宝骏云朵 EQ100（实验）",
        swTokens = listOf("Q10000600HA0140006"),
        capsHint = "10011 遥测台架，实车待核对",
        notes = "仅识别 Q10000600HA0140006，单端口 SR 固件不提供车况",
    ),
    ICV224_XG10(
        id = "ICV224_XG10",
        displayName = "五菱 ic_V2.24 XG10 候选",
        swTokens = listOf("V2.24", "ICV224", "V224"),
        capsHint = "0x43/0xFF（按实际固件能力位）",
        notes = "2023款150km进阶版 ic_V2.24 的 XG10 候选固件（旧 WLK-FMAP/qitune 固件不在此列）",
    ),
}

object TargetRegistry {
    const val AUTO = "auto"

    val entries: List<InstrumentTarget> = InstrumentTarget.entries

    fun byId(id: String?): InstrumentTarget? =
        entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

    /** 主槽位标签。HV 与 READY 共用位置，HDC 只在已验证的车型上解释。 */
    fun lampLabels(): Map<String, String> =
        Xg10Protocol.F510S_LAMP_TABLE.associate { it.key to it.label }

    internal val pageCycle = listOf(0, 1, 2, 4, 5)
    internal val f510cEvPages = listOf(0, 1, 2)

    fun pages(target: InstrumentTarget?): List<Int> =
        (if (target == InstrumentTarget.EQ100) f510cEvPages else pageCycle).toList()

    /** 只认当前循环内的相邻页。F510C 纯电实车在 2 和 0 之间直接回绕。 */
    fun pageDirection(previous: Int, current: Int, threePages: Boolean = false): Int? =
        pageDirection(previous, current, if (threePages) f510cEvPages else pageCycle)

    internal fun pageDirection(previous: Int, current: Int, cycle: List<Int>): Int? {
        if (previous == current) return null
        val from = cycle.indexOf(previous)
        val to = cycle.indexOf(current)
        if (from < 0 || to < 0) return null
        return when {
            (from + 1) % cycle.size == to -> 1
            (to + 1) % cycle.size == from -> -1
            else -> null
        }
    }

    data class Resolution(
        val target: InstrumentTarget?,
        val displayName: String,
        val detectedBy: String,
        val conflict: Boolean = false,
    )

    /** 云朵严格匹配完整软件号，其他车型沿用特征串。 */
    fun detectBySw(swVersion: String): InstrumentTarget? {
        val sw = swVersion.trim().uppercase()
        if (sw.isEmpty()) return null
        return entries.firstOrNull { t ->
            if (t == InstrumentTarget.EQ100) sw in t.swTokens
            else t.swTokens.any { sw.contains(it.uppercase()) }
        }
    }

    /**
     * 自动/手动解析。手动选择时：软件号无信息则采用所选档案；软件号明确指向另一档案时
     * 以仪表实际软件号为准并标记 conflict（避免把 F510S 硬标成 F510C）。
     */
    fun resolve(swVersion: String, selectedId: String): Resolution {
        val observed = detectBySw(swVersion)
        val forced = byId(selectedId)?.takeUnless { it == InstrumentTarget.EQ100 && observed == null }
        if (forced != null) {
            if (observed != null && observed != forced) {
                return Resolution(
                    target = observed,
                    displayName = "${observed.displayName}（软件号与所选 ${forced.id} 不符）",
                    detectedBy = "pkt11软件号优先（手动选了 ${forced.id}）",
                    conflict = true,
                )
            }
            return Resolution(
                target = forced,
                displayName = forced.displayName,
                detectedBy = if (observed == forced) "pkt11软件号+手动档案 ${forced.id}" else "用户手动档案 ${forced.id}",
            )
        }
        if (observed != null) {
            return Resolution(observed, observed.displayName, "pkt11软件号自动识别")
        }
        val suffix = if (swVersion.isBlank()) "" else "（${swVersion.take(18)}）"
        return Resolution(
            target = null,
            displayName = "未知 XG10 仪表$suffix",
            detectedBy = "pkt11软件号未识别（自动模式）",
        )
    }
}
