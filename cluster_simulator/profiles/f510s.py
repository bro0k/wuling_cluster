"""F510S（五菱星光 S）仪表车型 Profile 与 pkt10/pkt11 报文打包定义。"""

from __future__ import annotations

import datetime
import struct
from dataclasses import dataclass, field
from typing import Dict, List


@dataclass(frozen=True)
class LampDef:
    key: str
    label: str
    word: int  # 1 = pkt10[+0x08], 2 = pkt10[+0x0C]
    bit: int
    group: str
    severity: str  # "info" | "warn" | "crit" | "green"
    short: str


F510S_LAMPS: List[LampDef] = [
    # 灯光
    LampDef("side_marker", "示廓灯", 1, 1, "灯光", "green", "示廓"),
    LampDef("low_beam", "近光灯", 1, 2, "灯光", "green", "近光"),
    LampDef("high_beam", "远光灯", 1, 3, "灯光", "info", "远光"),
    LampDef("rear_fog", "后雾灯", 1, 4, "灯光", "warn", "后雾"),
    LampDef("front_fog", "前雾灯", 1, 5, "灯光", "green", "前雾"),
    LampDef("turn_left", "左转向灯", 1, 6, "灯光", "green", "◀"),
    LampDef("turn_right", "右转向灯", 1, 7, "灯光", "green", "▶"),
    # 门盖与安全
    LampDef("door_open", "车门未关", 1, 8, "门盖安全", "crit", "车门"),
    LampDef("hood_open", "前机盖未关", 1, 9, "门盖安全", "crit", "机盖"),
    LampDef("trunk_open", "尾门未关", 1, 10, "门盖安全", "crit", "尾门"),
    LampDef("seat_belt", "主驾安全带", 2, 4, "门盖安全", "crit", "主带"),
    LampDef("seat_belt2", "副驾安全带", 2, 5, "门盖安全", "crit", "副带"),
    LampDef("airbag", "安全气囊故障", 2, 3, "门盖安全", "crit", "气囊"),
    LampDef("antitheft", "防盗认证", 2, 6, "门盖安全", "warn", "防盗"),
    # 三电与充电
    LampDef("hv_ready", "READY 高压就绪", 2, 11, "三电高压", "green", "READY"),
    LampDef("charging_line", "充电枪已连", 1, 11, "三电高压", "info", "插枪"),
    LampDef("charging_status", "充电中", 1, 12, "三电高压", "green", "充电"),
    LampDef("soc_low", "低电量告警", 1, 13, "三电高压", "warn", "低电"),
    LampDef("batt_12v_fault", "12V 蓄电池故障", 1, 14, "三电高压", "crit", "12V"),
    LampDef("batt_heat", "电池加热", 1, 15, "三电高压", "info", "加热"),
    LampDef("power_recycle", "能量回收", 1, 16, "三电高压", "green", "回收"),
    LampDef("power_limit", "动力功率受限", 1, 24, "三电高压", "warn", "限功"),
    LampDef("insulated_fault", "整车绝缘故障", 1, 25, "三电高压", "crit", "绝缘"),
    LampDef("thermal_runaway", "电池热失控", 2, 0, "三电高压", "crit", "热失控"),
    LampDef("motor_overheat", "电机过热", 2, 1, "三电高压", "crit", "电机热"),
    LampDef("vehicle_fault", "整车系统故障", 2, 2, "三电高压", "crit", "整车"),
    # 底盘与制动
    LampDef("epb_work", "电子手刹驻车", 1, 20, "底盘制动", "crit", "P驻车"),
    LampDef("epb_fault", "电子手刹故障", 1, 21, "底盘制动", "warn", "EPB"),
    LampDef("avh_work", "自动驻车工作", 1, 22, "底盘制动", "green", "AVH"),
    LampDef("avh_fault", "自动驻车故障", 1, 23, "底盘制动", "warn", "AVH错"),
    LampDef("evp_fault", "电子真空泵故障", 1, 26, "底盘制动", "crit", "EVP"),
    LampDef("eps_fault", "转向助力故障", 1, 27, "底盘制动", "crit", "EPS"),
    LampDef("tire_pressure", "胎压异常总灯", 1, 28, "底盘制动", "warn", "胎压"),
    LampDef("abs_fault", "ABS 故障", 1, 29, "底盘制动", "warn", "ABS"),
    LampDef("brake_system", "制动系统故障", 1, 30, "底盘制动", "crit", "制动"),
    LampDef("lam_off", "车道辅助关闭", 2, 8, "底盘制动", "warn", "LKA关"),
    LampDef("esc_work", "ESC 介入", 2, 9, "底盘制动", "warn", "ESC"),
    LampDef("esc_off", "ESC 关闭", 2, 10, "底盘制动", "warn", "ESC关"),
    # 动力/PHEV
    LampDef("engine_fault", "发动机故障", 2, 12, "动力混动", "warn", "发故障"),
    LampDef("eng_oil_prs", "机油压力异常", 2, 13, "动力混动", "crit", "机油"),
    LampDef("water_overheat", "冷却液过热", 2, 14, "动力混动", "crit", "水温"),
    LampDef("gpf_warn", "颗粒捕捉器", 2, 15, "动力混动", "warn", "GPF"),
    LampDef("trans_mlf", "变速器故障", 2, 16, "动力混动", "crit", "变速"),
]

LAMP_BY_KEY: Dict[str, LampDef] = {lamp.key: lamp for lamp in F510S_LAMPS}

# pkt10[0x10..0x11] 与 Android NavCarSignals 一致。最后一列仅用于模拟联动。
# 单独控制车模时不改变仪表告警位，也不由挡位或制动故障推算车灯。
BODY_PARTS = {
    "front_left": ("左前门", 0, "door_open"),
    "front_right": ("右前门", 1, None),
    "rear_left": ("左后门", 2, None),
    "rear_right": ("右后门", 3, None),
    "tail": ("尾门", 5, "trunk_open"),
    "low_beam": ("近光灯", 6, "low_beam"),
    "high_beam": ("远光灯", 7, "high_beam"),
    "turn_left": ("左转向", 8, "turn_left"),
    "turn_right": ("右转向", 9, "turn_right"),
    "position": ("示宽灯", 10, "side_marker"),
    "rear_fog": ("后雾灯", 12, "rear_fog"),
    "brake": ("刹车灯", 13, None),
    "reverse": ("倒车灯", 15, None),
}

F510S_PAGE_CYCLE = [0, 1, 2, 4, 5]
F510S_PAGE_TITLES = {
    0: "行车总览",
    1: "能耗信息",
    2: "胎压监测",
    4: "驾驶辅助",
    5: "车辆信息",
}


@dataclass
class F510SVehicleModel:
    """F510S 车身实时数据模型，负责维护状态并严格按 XG10 协议编码为 pkt10(112B)/pkt11(56B)。"""

    model_id: str = "f510s"
    model_name: str = "五菱星光 S (F510S)"
    screen_w: int = 1280
    screen_h: int = 480
    page_cycle: List[int] = field(default_factory=lambda: list(F510S_PAGE_CYCLE))

    powertrain: int = 1  # 0=EV, 1=PHEV
    theme_dark: int = 1  # 1=黑底夜间, 0=白底白天
    gear: str = "P"  # P/R/N/D
    drive_mode: str = "N"  # E/N/S
    speed_kmh: int = 0
    power_kw: int = 0  # 整车功率（整数 kW）；线上原始值为 0.1 kW/LSB、偏置 1020
    power_pct: int = 0  # -100..+100
    soc: int = 82  # 0..100
    ev_range_km: int = 105
    fuel_range_km: int = 680
    fuel_bars: int = 68  # 兼容字段名，pkt10[0x3A] 为原始油量信号，模拟范围 0..100
    odo_km: int = 12860
    trip_km: float = 135.4
    hev_odo_km: int = 4210
    avg_fuel_raw: int = 42
    avg_elec_raw: int = 136
    cur_page: int = 0
    rolling_switch: int = 0
    fault_popup_id: int = 0
    adas_popup_id: int = 0
    tire_kpa: List[int] = field(default_factory=lambda: [242, 241, 238, 240])  # LF, RF, LR, RR
    tire_temp_c: List[int] = field(default_factory=lambda: [28, 29, 27, 27])  # LF, RF, LR, RR
    tire_alert: List[int] = field(default_factory=lambda: [0, 0, 0, 0])  # 0..7 per wheel
    tire_mux_idx: int = 0  # 0..3 rotating every 0.5s
    sw_version: str = "F510S-SIM-V1"
    mcu_ver_minor: int = 1
    mcu_ver_major: int = 0
    lamps: Dict[str, bool] = field(
        default_factory=lambda: {
            "hv_ready": True,
            "epb_work": True,
        }
    )

    car_body: Dict[str, bool] | None = None

    @staticmethod
    def body_catalog() -> List[dict]:
        return [{"key": key, "label": title, "bit": bit} for key, (title, bit, _) in BODY_PARTS.items()]

    def body_states(self) -> Dict[str, bool]:
        if self.car_body is not None:
            return self.car_body.copy()
        return {key: bool(lamp and self.lamps.get(lamp)) for key, (_, _, lamp) in BODY_PARTS.items()}

    def update_body(self, values: dict | None) -> None:
        if values is None:
            self.car_body = None
            return
        if not isinstance(values, dict) or any(
            key not in BODY_PARTS or not isinstance(on, bool) for key, on in values.items()
        ):
            raise ValueError("car_body 需要有效的车模部件名和布尔开关")
        self.car_body = {**self.body_states(), **values}

    def body_word(self) -> int:
        return sum(1 << BODY_PARTS[key][1] for key, on in self.body_states().items() if on)

    def get_lamp_words(self) -> tuple[int, int]:
        w1 = 0
        w2 = 0
        for key, on in self.lamps.items():
            if not on:
                continue
            ldef = LAMP_BY_KEY.get(key)
            if ldef is None:
                continue
            if ldef.word == 1:
                w1 |= 1 << ldef.bit
            else:
                w2 |= 1 << ldef.bit
        return w1, w2

    def build_pkt10(self) -> bytes:
        buf = bytearray(112)
        buf[0x01] = 1 if self.powertrain else 0

        w1, w2 = self.get_lamp_words()
        struct.pack_into("<I", buf, 0x08, w1)
        struct.pack_into("<I", buf, 0x0C, w2)

        struct.pack_into("<H", buf, 0x10, self.body_word())

        struct.pack_into("<I", buf, 0x14, max(0, int(self.odo_km)) & 0xFFFFFFFF)
        struct.pack_into("<I", buf, 0x18, max(0, int(round(self.trip_km * 10))) & 0xFFFFFFFF)
        struct.pack_into("<H", buf, 0x1C, max(0, min(300, int(self.speed_kmh))))

        # 线上值是带 1020 偏置的十分之一 kW，不能把整数 kW 直接加偏置。
        pwr_raw = max(0, min(0x7FFF, int(round(self.power_kw * 10)) + 1020))
        struct.pack_into("<H", buf, 0x20, pwr_raw)

        struct.pack_into("<H", buf, 0x26, max(0, min(9999, int(self.ev_range_km))))
        buf[0x2A] = max(0, min(100, int(self.soc)))
        struct.pack_into("<H", buf, 0x2C, max(0, min(0xFFFF, int(self.avg_fuel_raw))))
        struct.pack_into("<H", buf, 0x2E, max(0, min(0xFFFF, int(self.avg_elec_raw))))
        struct.pack_into("<H", buf, 0x38, max(0, min(9999, int(self.fuel_range_km))))
        buf[0x3A] = max(0, min(100, int(self.fuel_bars)))

        dm = (self.drive_mode or "N")[0].upper()
        gr = (self.gear or "P")[0].upper()
        buf[0x3B] = ord(dm) & 0xFF
        buf[0x3C] = ord(gr) & 0xFF
        buf[0x3E] = max(0, min(200, int(self.power_pct) + 100))

        page_word = ((self.cur_page & 0x0F) << 1) | ((1 if self.rolling_switch else 0) << 5)
        struct.pack_into("<I", buf, 0x40, page_word)

        buf[0x44] = max(0, min(255, int(self.fault_popup_id)))
        buf[0x46] = max(0, min(255, int(self.adas_popup_id)))

        # +0x48 四轮独立胎压告警位: LF[2:0], RF[5:3], LR[10:8], RR[13:11]
        a0, a1, a2, a3 = [max(0, min(7, int(v))) for v in self.tire_alert[:4]]
        tpms_alert = (a0 & 0x7) | ((a1 & 0x7) << 3) | ((a2 & 0x7) << 8) | ((a3 & 0x7) << 11)
        struct.pack_into("<H", buf, 0x48, tpms_alert)

        for i in range(4):
            kpa = max(0, min(350, int(self.tire_kpa[i])))
            raw_p = (kpa * 100 + 69) // 138  # F510S/C 每格 1.38 kPa，取最近原码
            buf[0x4A + i] = raw_p

        idx = self.tire_mux_idx & 0x03
        buf[0x4E] = idx
        temp_c = max(-40, min(125, int(self.tire_temp_c[idx])))
        raw_t = max(0, min(255, int(round((temp_c + 40.0) * 100.0 / 65.0))))
        buf[0x4F] = raw_t

        buf[0x68] = 1 if self.theme_dark else 0
        return bytes(buf)

    def build_pkt11(self, now: datetime.datetime | None = None) -> bytes:
        buf = bytearray(56)
        dt = now or datetime.datetime.now()
        buf[0x06] = dt.month & 0xFF
        buf[0x07] = dt.day & 0xFF
        buf[0x08] = dt.hour & 0xFF
        buf[0x09] = dt.minute & 0xFF
        buf[0x0A] = dt.second & 0xFF
        buf[0x0C] = self.mcu_ver_minor & 0xFF
        buf[0x0D] = self.mcu_ver_major & 0xFF

        ver_bytes = self.sw_version.encode("ascii", errors="ignore")[:18]
        buf[0x18 : 0x18 + len(ver_bytes)] = ver_bytes
        struct.pack_into("<I", buf, 0x2C, max(0, int(self.hev_odo_km)) & 0xFFFFFFFF)
        return bytes(buf)

    def to_dict(self) -> dict:
        w1, w2 = self.get_lamp_words()
        return {
            "model_id": self.model_id,
            "model_name": self.model_name,
            "screen_w": self.screen_w,
            "screen_h": self.screen_h,
            "page_cycle": self.page_cycle,
            "page_titles": F510S_PAGE_TITLES,
            "powertrain": self.powertrain,
            "theme_dark": self.theme_dark,
            "gear": self.gear,
            "drive_mode": self.drive_mode,
            "speed_kmh": self.speed_kmh,
            "power_kw": self.power_kw,
            "power_pct": self.power_pct,
            "soc": self.soc,
            "ev_range_km": self.ev_range_km,
            "fuel_range_km": self.fuel_range_km,
            "fuel_bars": self.fuel_bars,
            "odo_km": self.odo_km,
            "trip_km": round(self.trip_km, 1),
            "hev_odo_km": self.hev_odo_km,
            "cur_page": self.cur_page,
            "fault_popup_id": self.fault_popup_id,
            "adas_popup_id": self.adas_popup_id,
            "tire_kpa": list(self.tire_kpa),
            "tire_temp_c": list(self.tire_temp_c),
            "tire_alert": list(self.tire_alert),
            "tire_mux_idx": self.tire_mux_idx,
            "lamps": {lamp.key: bool(self.lamps.get(lamp.key, False)) for lamp in F510S_LAMPS},
            "lamp_word1": f"0x{w1:08X}",
            "lamp_word2": f"0x{w2:08X}",
            "car_body": self.body_states(),
            "car_body_word": f"0x{self.body_word():04X}",
            "car_body_manual": self.car_body is not None,
        }

    @staticmethod
    def lamp_catalog() -> List[dict]:
        return [
            {
                "key": lamp.key,
                "label": lamp.label,
                "word": lamp.word,
                "bit": lamp.bit,
                "group": lamp.group,
                "severity": lamp.severity,
                "short": lamp.short,
            }
            for lamp in F510S_LAMPS
        ]


def create_profile(model_id: str) -> F510SVehicleModel:
    key = (model_id or "f510s").strip().lower()
    if key in ("f510s", "starlight_s", "xingguang_s"):
        return F510SVehicleModel()
    raise ValueError(f"Unsupported vehicle profile: {model_id} (available: f510s)")
