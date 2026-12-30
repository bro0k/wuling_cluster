package org.wulingcluster.renderer

import org.wulingcluster.protocol.VehicleSample
import org.wulingcluster.sdk.ClusterThemeCapabilities
import org.wulingcluster.theme.L31AuroraWingLogic
import org.wulingcluster.theme.NavRoadMessages
import org.wulingcluster.theme.ThemePackage

internal val ClusterThemeCapabilities.usesRoadMessages: Boolean
    get() = usesL31SafetyTopBar && usesNavProtocol

/** Draw scheduling uses the last evaluated sample. Wire admission uses the latest live sample. */
internal object CriticalFrames {
    fun admission(
        now: Long, ordinaryAt: Long, earliest: Long, old: VehicleSample?, new: VehicleSample?,
        caps: ClusterThemeCapabilities? = null,
        theme: ThemePackage? = null,
    ): Long {
        if (old == null || new == null || old.generation != new.generation) return now
        return if (current(old, new, caps, theme)) ordinaryAt else minOf(ordinaryAt, earliest)
    }

    fun current(
        captured: VehicleSample, latest: VehicleSample?, caps: ClusterThemeCapabilities? = null,
        theme: ThemePackage? = null,
    ): Boolean {
        if (latest == null || latest.generation != captured.generation || latest.criticalKey != captured.criticalKey)
            return false
        // 只在跨过零速且实际切换告警或驻车充电文字时丢弃旧帧。
        if ((captured.state.speedKmh == 0) == (latest.state.speedKmh == 0)) return true
        if (L31AuroraWingLogic.panelAlerts(captured.state) != L31AuroraWingLogic.panelAlerts(latest.state)) return false
        if (caps?.usesRoadMessages != true && theme?.usesRoadMessageWidgets != true) return true
        return NavRoadMessages.chargingFallbackId(captured.state) == NavRoadMessages.chargingFallbackId(latest.state)
    }
}
