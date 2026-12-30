package org.wulingcluster.sdk

import android.os.Parcel
import android.os.Parcelable
import org.json.JSONArray
import org.json.JSONObject

object ClusterHubConstants {
    const val HUB_PACKAGE = "org.wulingcluster.hub"
    const val ACTION_DATA_SERVICE = "org.wulingcluster.action.DATA_SERVICE"
    const val ACTION_VIDEO_SERVICE = "org.wulingcluster.action.VIDEO_SERVICE"

    // 低频事件标准广播（第三方无需绑定服务即可监听）
    const val BROADCAST_PAGE_KEY = "org.wulingcluster.broadcast.PAGE_KEY"
    const val BROADCAST_THEME_CHANGED = "org.wulingcluster.broadcast.THEME_CHANGED"
    const val BROADCAST_FAULT_ALERT = "org.wulingcluster.broadcast.FAULT_ALERT"

    const val EXTRA_PREV_PAGE = "prev_page"
    const val EXTRA_NEW_PAGE = "new_page"
    const val EXTRA_DIRECTION = "direction"
    const val EXTRA_THEME_DARK = "theme_dark"
    const val EXTRA_LAMP_W1 = "lamp_w1"
    const val EXTRA_LAMP_W2 = "lamp_w2"
}

object ClusterTopics {
    const val DRIVING = 1 shl 0         // 车速/功率/挡位/SOC/续航/里程
    const val LAMPS = 1 shl 1           // 30+ 故障与指示灯、弹窗
    const val TPMS = 1 shl 2            // 四轮胎压与轮询胎温
    const val CLUSTER_EVENTS = 1 shl 3  // 分页键/主题/显示模式变化
    const val ALL = DRIVING or LAMPS or TPMS or CLUSTER_EVENTS
}

/** 外部视频合成层描述（跨进程 AIDL 传递） */
data class LayerSpec(
    val layerId: String,
    val clientPackage: String = "",
    val title: String = "",
    val x: Int = 320,
    val y: Int = 48,
    val width: Int = 640,
    val height: Int = 384,
    val zIndex: Int = 20,
    val alpha: Float = 1.0f,
    val cornerRadius: Float = 16f,
    val slotName: String = "", // 若非空且主题存在同名槽位，可自动贴合槽位坐标
    val visible: Boolean = true,
) : Parcelable {

    constructor(parcel: Parcel) : this(
        layerId = parcel.readString().orEmpty(),
        clientPackage = parcel.readString().orEmpty(),
        title = parcel.readString().orEmpty(),
        x = parcel.readInt(),
        y = parcel.readInt(),
        width = parcel.readInt(),
        height = parcel.readInt(),
        zIndex = parcel.readInt(),
        alpha = parcel.readFloat(),
        cornerRadius = parcel.readFloat(),
        slotName = parcel.readString().orEmpty(),
        visible = parcel.readByte() != 0.toByte(),
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(layerId)
        parcel.writeString(clientPackage)
        parcel.writeString(title)
        parcel.writeInt(x)
        parcel.writeInt(y)
        parcel.writeInt(width)
        parcel.writeInt(height)
        parcel.writeInt(zIndex)
        parcel.writeFloat(alpha)
        parcel.writeFloat(cornerRadius)
        parcel.writeString(slotName)
        parcel.writeByte(if (visible) 1 else 0)
    }

    override fun describeContents(): Int = 0

    fun toJson(): JSONObject = JSONObject().apply {
        put("layerId", layerId)
        put("clientPackage", clientPackage)
        put("title", title)
        put("x", x)
        put("y", y)
        put("width", width)
        put("height", height)
        put("zIndex", zIndex)
        put("alpha", alpha.toDouble())
        put("cornerRadius", cornerRadius.toDouble())
        put("slotName", slotName)
        put("visible", visible)
    }

    companion object CREATOR : Parcelable.Creator<LayerSpec> {
        override fun createFromParcel(parcel: Parcel): LayerSpec = LayerSpec(parcel)
        override fun newArray(size: Int): Array<LayerSpec?> = arrayOfNulls(size)
    }
}

/** F510S / F510C / EQ100 原厂胎压页按单轮状态显示，其他车型未确认此约定。 */
object F510Tpms {
    fun supports(modelId: String) = modelId == "F510S" || modelId == "F510C" || modelId == "EQ100"
    fun isAlert(code: Int) = code == 1 || code == 4
    fun hasReading(code: Int) = code == 0 || isAlert(code)
}

/** 车型无关的归一化标准车况模型（由各车型 Adapter 解码输出） */
data class StandardVehicleState(
    val modelId: String = "F510S",
    val screenWidth: Int = 1280,
    val screenHeight: Int = 480,
    val uptimeMs: Long = 0L,
    val powertrain: String = "PHEV", // EV / PHEV
    val themeDark: Boolean = true,
    val gear: String = "P",
    val driveMode: String = "N",
    val speedKmh: Int = 0,
    val powerKw: Int = 0,
    val powerPct: Int = 0,
    val soc: Int = 80,
    val evRangeKm: Int = 100,
    val fuelRangeKm: Int = 600,
    val fuelBars: Int = 68, // 兼容旧字段名，pkt10[0x3A] 原始油量值，默认值供预览使用
    val odoKm: Long = 0L,
    val tripKm: Double = 0.0,
    val hevOdoKm: Long = 0L,
    val curPage: Int = 0,
    val allowDisp: Boolean = false,
    val dispMode: Int = 0, // 0=OEM, 1=SPLASH, 2=FULL, 3=PIP, 4=HUD
    val animDone: Boolean = false,
    val faultPopupId: Int = 0,
    val adasPopupId: Int = 0,
    val tireKpa: IntArray = intArrayOf(240, 240, 240, 240),
    val tireTempC: IntArray = intArrayOf(25, 25, 25, 25),
    val tireAlert: IntArray = intArrayOf(0, 0, 0, 0),
    val lampWord1: Long = 0L,
    val lampWord2: Long = 0L,
    val activeLamps: List<String> = emptyList(),
    val swVersion: String = "",
    val clockText: String = "00:00",
    val autoHighBeamMode: Int = 0,       // (pkt10[+0x68] ushr 6) and 0x03; 2=蓝自动远近光 ADAS_AutoHighLowBeamB
    val hdcState: Int = 0,               // F510S ((lampWord2 ushr 22) and 0x03L).toInt(); 0灭/1绿/2绿1Hz/3红
    val adasCollisionState: Int = 0,     // pkt10[+0x60] and 0x07; 0灭/1黄/2黄4Hz/3黄2Hz/4黄1Hz/5灰OFF/6红4Hz/7未知
    val brakeRedActive: Boolean = false, // (lampWord1 and ((1L shl 17) or (1L shl 18) or (1L shl 19) or (1L shl 31))) != 0L
    val brakeYellowActive: Boolean = false, // !brakeRedActive && ((lampWord1 and (1L shl 30)) != 0L)
    val gearValid: Boolean = true,       // 仅当 pkt10[+0x3C] 为 'P'/'R'/'N'/'D' 时为 true，非法字节 gear="?" 且 gearValid=false
    val unknownLampState: Boolean = false, // adasCollisionState == 7 等未定义灯态时置 true
    val carBodyWord: Int = 0, // 原厂车模门灯状态，pkt10[0x10..0x11] 小端无符号值，与告警灯字独立
    val driverAssist: DriverAssistState? = null, // 无有效帧、旧版数据或不支持的车型时为空
    val powertrainCode: Int? = null, // pkt10[1]，仅 1 有混动模式图标
    val soundWord: Long? = null, // pkt10[0x50..0x53] 的声音请求，不代表实际发声或障碍距离
    val vehicleFresh: Boolean? = null, // null 表示旧快照或模拟数据，false 表示已失联
    val frameSequence: Long? = null, // 帧头累计变化计数，按 u32 回绕
    val frameFlags: Int? = null, // 帧头标志
    val powerRaw: Int? = null, // pkt10[0x20] 原始功率字，保留最高位
    val avgFuelRaw: Int? = null, // pkt10[0x2C]，未确认单位与无效码
    val avgElectricRaw: Int? = null, // pkt10[0x2E]，未确认单位与无效码
    val pageStatusWord: Long? = null, // pkt10[0x40..0x43]，仅诊断，不替代帧头页号
    val soundWordHigh: Long? = null, // pkt10[0x54..0x57]，未验证各位含义
    val instrumentMonth: Int? = null, // pkt11[0x06]，未提供年份
    val instrumentDay: Int? = null, // pkt11[0x07]
    val instrumentSecond: Int? = null, // pkt11[0x0A]
    val mcuVersionMinor: Int? = null, // pkt11[0x0C]
    val mcuVersionMajor: Int? = null, // pkt11[0x0D]
    val tirePageUnavailable: Boolean = false, // F510S/C pkt10[0x4E] bit 2，整页不显示数值
) {
    // EQ100 仅有瞬时 kW，协议百分比槽位未标定。旧的非空属性保留中性值。
    val measuredPowerPct: Int? get() = powerPct.takeUnless { modelId == "EQ100" }
    val rollingSwitch: Boolean? get() = pageStatusWord?.let { it and 0x20L != 0L }
    val pageStatusNumber: Int? get() = pageStatusWord?.let { ((it ushr 1) and 0x0FL).toInt() }

    fun hasLamp(key: String): Boolean = activeLamps.contains(key)

    val usesOemTireAlerts: Boolean get() = F510Tpms.supports(modelId)

    private fun tireReadingAvailable(index: Int): Boolean =
        vehicleFresh != false && !tirePageUnavailable && index in 0..3 &&
            (!usesOemTireAlerts || F510Tpms.hasReading(tireAlert.getOrElse(index) { -1 }))

    fun tirePressureKpa(index: Int): Int? =
        if (tireReadingAvailable(index)) tireKpa.getOrNull(index)?.takeIf { it > 0 } else null

    fun tireTemperatureC(index: Int): Int? =
        if (tireReadingAvailable(index)) tireTempC.getOrNull(index)?.takeIf { it in -40..126 } else null

    fun isTireCodeAlert(index: Int): Boolean {
        if (vehicleFresh == false || tirePageUnavailable || index !in 0..3) return false
        val code = tireAlert.getOrNull(index) ?: return false
        return if (usesOemTireAlerts) F510Tpms.isAlert(code) else code > 0
    }

    /** 保留每个原车告警码的独立位，切换 1/4 时可识别新告警。数值阈值仅保留给旧规则车型。 */
    fun tireWarningFlags(index: Int): Int {
        if (vehicleFresh == false || tirePageUnavailable || index !in 0..3) return 0
        val codeFlag = if (isTireCodeAlert(index)) 1 shl (1 + tireAlert[index].coerceAtMost(7)) else 0
        if (usesOemTireAlerts) return codeFlag
        val kpa = tireKpa.getOrElse(index) { 0 }
        return codeFlag or when {
            kpa in 1..199 -> 1
            kpa > 295 -> 2
            else -> 0
        }
    }

    fun isTireAbnormal(index: Int): Boolean = tireWarningFlags(index) != 0

    val hybridMode: Int
        get() = if (powertrainCode == 1 && DriverAssistState.supports(modelId))
            ((lampWord2 ushr 17) and 7).toInt().takeIf { it in 1..3 } ?: 0 else 0
    val fuelIndicator: Int
        get() = if (modelId != "EQ100" && DriverAssistState.supports(modelId))
            ((lampWord2 ushr 20) and 3).toInt().takeIf { it in 1..2 } ?: 0 else 0
    val rearSoundRequested: Boolean?
        get() {
            val mask = when (modelId) {
                "F510C" -> 0x03FF_C003L
                "F510S" -> 0xF000_FFC1L
                else -> return null
            }
            return soundWord?.let { (it and mask) != 0L }
        }
    val faultPopupText: String? get() = InstrumentPopups.fault(modelId, faultPopupId)
    val adasPopupText: String? get() = InstrumentPopups.adas(modelId, adasPopupId)

    fun toJson(): JSONObject = JSONObject().apply {
        put("modelId", modelId)
        put("screenWidth", screenWidth)
        put("screenHeight", screenHeight)
        put("uptimeMs", uptimeMs)
        put("powertrain", powertrain)
        put("themeDark", themeDark)
        put("gear", gear)
        put("driveMode", driveMode)
        put("speedKmh", speedKmh)
        put("powerKw", powerKw)
        put("powerPct", powerPct)
        put("measuredPowerPct", measuredPowerPct ?: JSONObject.NULL)
        put("soc", soc)
        put("evRangeKm", evRangeKm)
        put("fuelRangeKm", fuelRangeKm)
        put("fuelBars", fuelBars)
        put("odoKm", odoKm)
        put("tripKm", tripKm)
        put("hevOdoKm", hevOdoKm)
        put("curPage", curPage)
        put("allowDisp", allowDisp)
        put("dispMode", dispMode)
        put("animDone", animDone)
        put("faultPopupId", faultPopupId)
        put("adasPopupId", adasPopupId)
        put("tireKpa", JSONArray(tireKpa.toList()))
        put("tireTempC", JSONArray(tireTempC.toList()))
        put("tireAlert", JSONArray(tireAlert.toList()))
        put("tirePageUnavailable", tirePageUnavailable)
        put("lampWord1", lampWord1)
        put("lampWord2", lampWord2)
        put("activeLamps", JSONArray(activeLamps))
        put("swVersion", swVersion)
        put("clockText", clockText)
        put("autoHighBeamMode", autoHighBeamMode)
        put("hdcState", hdcState)
        put("adasCollisionState", adasCollisionState)
        put("brakeRedActive", brakeRedActive)
        put("brakeYellowActive", brakeYellowActive)
        put("gearValid", gearValid)
        put("unknownLampState", unknownLampState)
        put("carBodyWord", carBodyWord)
        put("driverAssist", driverAssist?.toJson() ?: JSONObject.NULL)
        put("powertrainCode", powertrainCode ?: JSONObject.NULL)
        put("hybridMode", hybridMode)
        put("fuelIndicator", fuelIndicator)
        put("soundWord", soundWord ?: JSONObject.NULL)
        put("vehicleFresh", vehicleFresh ?: JSONObject.NULL)
        put("frameSequence", frameSequence ?: JSONObject.NULL)
        put("frameFlags", frameFlags ?: JSONObject.NULL)
        put("powerRaw", powerRaw ?: JSONObject.NULL)
        put("avgFuelRaw", avgFuelRaw ?: JSONObject.NULL)
        put("avgElectricRaw", avgElectricRaw ?: JSONObject.NULL)
        put("pageStatusWord", pageStatusWord ?: JSONObject.NULL)
        put("soundWordHigh", soundWordHigh ?: JSONObject.NULL)
        put("instrumentMonth", instrumentMonth ?: JSONObject.NULL)
        put("instrumentDay", instrumentDay ?: JSONObject.NULL)
        put("instrumentSecond", instrumentSecond ?: JSONObject.NULL)
        put("mcuVersionMinor", mcuVersionMinor ?: JSONObject.NULL)
        put("mcuVersionMajor", mcuVersionMajor ?: JSONObject.NULL)
        put("rollingSwitch", rollingSwitch ?: JSONObject.NULL)
        put("pageStatusNumber", pageStatusNumber ?: JSONObject.NULL)
        put("rearSoundRequested", rearSoundRequested ?: JSONObject.NULL)
        put("faultPopupText", faultPopupText ?: JSONObject.NULL)
        put("adasPopupText", adasPopupText ?: JSONObject.NULL)
    }

    companion object {
        /** 胎温原码 0..255 只能换算出 -40..126°C。未收到当前轮位前不得展示缓存默认值。 */
        const val NO_TIRE_TEMPERATURE = -127

        fun fromJson(raw: String): StandardVehicleState {
            val o = JSONObject(raw)
            fun intArr(name: String, def: Int): IntArray {
                val a = o.optJSONArray(name) ?: return intArrayOf(def, def, def, def)
                return IntArray(4) { i -> a.optInt(i, def) }
            }
            // 缺省与有效零值不同。避免将小数、字符串或越界数字截断为原车码。
            fun unsigned(key: String, max: Long): Long? {
                val value = o.opt(key)
                if (value !is Int && value !is Long) return null
                return (value as Number).toLong().takeIf { it in 0L..max }
            }
            val lamps = mutableListOf<String>()
            val la = o.optJSONArray("activeLamps")
            if (la != null) {
                for (i in 0 until la.length()) lamps.add(la.optString(i))
            }
            return StandardVehicleState(
                modelId = o.optString("modelId", "F510S"),
                screenWidth = o.optInt("screenWidth", 1280),
                screenHeight = o.optInt("screenHeight", 480),
                uptimeMs = o.optLong("uptimeMs", 0L),
                powertrain = o.optString("powertrain", "PHEV"),
                themeDark = o.optBoolean("themeDark", true),
                gear = o.optString("gear", "P"),
                driveMode = o.optString("driveMode", "N"),
                speedKmh = o.optInt("speedKmh", 0),
                powerKw = o.optInt("powerKw", 0),
                powerPct = o.optInt("powerPct", 0),
                soc = o.optInt("soc", 80),
                evRangeKm = o.optInt("evRangeKm", 100),
                fuelRangeKm = o.optInt("fuelRangeKm", 600),
                fuelBars = o.optInt("fuelBars", -1),
                odoKm = o.optLong("odoKm", 0L),
                tripKm = o.optDouble("tripKm", 0.0),
                hevOdoKm = o.optLong("hevOdoKm", 0L),
                curPage = o.optInt("curPage", 0),
                allowDisp = o.optBoolean("allowDisp", false),
                dispMode = o.optInt("dispMode", 0),
                animDone = o.optBoolean("animDone", false),
                faultPopupId = o.optInt("faultPopupId", 0),
                adasPopupId = o.optInt("adasPopupId", 0),
                tireKpa = intArr("tireKpa", 0),
                tireTempC = intArr("tireTempC", NO_TIRE_TEMPERATURE),
                tireAlert = intArr("tireAlert", 0),
                tirePageUnavailable = o.opt("tirePageUnavailable") == true,
                lampWord1 = o.optLong("lampWord1", 0L),
                lampWord2 = o.optLong("lampWord2", 0L),
                activeLamps = lamps,
                swVersion = o.optString("swVersion", ""),
                clockText = o.optString("clockText", "00:00"),
                autoHighBeamMode = o.optInt("autoHighBeamMode", 0),
                hdcState = o.optInt("hdcState", 0),
                adasCollisionState = o.optInt("adasCollisionState", 0),
                brakeRedActive = o.optBoolean("brakeRedActive", false),
                brakeYellowActive = o.optBoolean("brakeYellowActive", false),
                gearValid = o.optBoolean("gearValid", true),
                unknownLampState = o.optBoolean("unknownLampState", false),
                carBodyWord = o.optInt("carBodyWord", 0).takeIf { it in 0..0xFFFF } ?: 0,
                powertrainCode = o.optInt("powertrainCode", -1).takeIf { it in 0..255 },
                soundWord = o.optLong("soundWord", -1L).takeIf { it in 0..0xFFFF_FFFFL },
                vehicleFresh = o.opt("vehicleFresh") as? Boolean,
                frameSequence = unsigned("frameSequence", 0xFFFF_FFFFL),
                frameFlags = unsigned("frameFlags", 255L)?.toInt(),
                powerRaw = unsigned("powerRaw", 65535L)?.toInt(),
                avgFuelRaw = unsigned("avgFuelRaw", 65535L)?.toInt(),
                avgElectricRaw = unsigned("avgElectricRaw", 65535L)?.toInt(),
                pageStatusWord = unsigned("pageStatusWord", 0xFFFF_FFFFL),
                soundWordHigh = unsigned("soundWordHigh", 0xFFFF_FFFFL),
                instrumentMonth = unsigned("instrumentMonth", 255L)?.toInt()?.takeIf { it in 1..12 },
                instrumentDay = unsigned("instrumentDay", 255L)?.toInt()?.takeIf { it in 1..31 },
                instrumentSecond = unsigned("instrumentSecond", 255L)?.toInt()?.takeIf { it in 0..59 },
                mcuVersionMinor = unsigned("mcuVersionMinor", 255L)?.toInt(),
                mcuVersionMajor = unsigned("mcuVersionMajor", 255L)?.toInt(),
                driverAssist = if (DriverAssistState.supports(o.optString("modelId", "")))
                    DriverAssistState.fromJson(o.optJSONObject("driverAssist")) else null,
            )
        }
    }
}
