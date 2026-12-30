"""运行已知 EQ100 镜像的显示函数，核对控件参数及 SDK 弹窗表。"""
import argparse
import json
import re
import struct
from hashlib import sha256
from pathlib import Path

from unicorn import UC_HOOK_CODE
from unicorn.arm_const import UC_ARM_REG_R2 as R2, UC_ARM_REG_C1_C0_2, UC_ARM_REG_FPEXC
from verify_oem import BASE, STACK, MAIN, OLD, R0, R1, R3, SP, PC, LR, OEM, SHA256, check


class Trace(OEM):
    def __init__(self, image):
        super().__init__(image)
        cpu = self.cpu
        cpu.mem_map(BASE + 0x3c4000, 0x4000)
        cpu.reg_write(UC_ARM_REG_C1_C0_2, 0xf << 20)
        cpu.reg_write(UC_ARM_REG_FPEXC, 0x40000000)
        for offset in (0x14df8c, 0x158830, 0x14db00, 0x14eef8, 0x1531ac):
            cpu.hook_add(UC_HOOK_CODE, self.external, begin=BASE+offset, end=BASE+offset)

    def external(self, cpu, pc, size, user):
        def string(reg):
            raw = bytes(cpu.mem_read(cpu.reg_read(reg), 64))
            return raw.split(b'\0')[0].decode()

        addr = pc - BASE
        widget = self.widgets.get(cpu.reg_read(R0), '?')
        if addr == 0x14f9ac:
            self.widgets[len(self.widgets)+1] = string(R1)
            cpu.reg_write(R0, len(self.widgets))
        elif addr == 0x14fd0c:
            self.out[widget] = cpu.reg_read(R1)
        elif addr in (0x1964b0, 0x14df38):
            self.out[widget+'*'] = string(R1)
        elif addr == 0x50a20:
            if string(R2) == '%.1f':
                self.value, = struct.unpack('<d', cpu.mem_read(cpu.reg_read(SP), 8))
            else:
                self.value = cpu.reg_read(R3)
        elif addr == 0x14df8c:
            self.out[widget+'#'] = self.value
        else:
            cpu.reg_write(R0, 1)
        cpu.reg_write(PC, cpu.reg_read(LR))

    def run(self, offset, data, old=bytes(124)):
        cpu = self.cpu
        self.widgets, self.out, self.value = {}, {}, None
        cpu.mem_write(OLD, old)
        cpu.mem_write(MAIN, bytes(data))
        for reg, value in [(SP, STACK), (R0, OLD), (R1, MAIN), (LR, BASE)]:
            cpu.reg_write(reg, value)
        cpu.emu_start(BASE+offset, BASE, count=10000)
        check(cpu.reg_read(PC), BASE)
        return self.out


def verify(path):
    image = path.read_bytes()
    check(sha256(image).hexdigest(), SHA256)
    t = Trace(image)
    d = bytearray(124)
    struct.pack_into('<HH', d, 14, 34002, 3975)
    struct.pack_into('<IIHH', d, 20, 120045, 2345, 381, 980)
    d[35], d[54] = ord('e'), 10
    d[56:64] = bytes([16, 4, 173, 171, 182, 181, 0, 99])
    # 功率滤波器初始化为稳定输入，验证零点与负值舍入。
    t.cpu.mem_write(0x203c4694, struct.pack('<I', 3975*8))
    for offset, widget, expected in [
        (0x16c188, 'ODO_data#', 120045), (0x16c234, 'Trip_data#', 234.5),
        (0x16c2fc, 'MotorSpeed_data#', 1200), (0x16adb0, 'Power_data#', 2**32-13),
        (0x16b028, 'Voltage_data#', 381), (0x16b0b8, 'Current_data#', 2**32-20),
        (0x16a4dc, 'DriveModeBg*', 'DriveModeBg_ECOadd2'), (0x16a9e4, 'subpage3', 1),
    ]:
        check(t.run(offset, d)[widget], expected)
    tpms = t.run(0x16b260, d, b'\1'*124)
    check([tpms[k] for k in ('TirePressure_LFdata#', 'TirePressure_RFdata*', 'TireTemp_LFdata#')],
          [238, '-', 24])
    print('PASS  里程、动力、驾驶模式、分页及胎压轮询')
    t.cpu.mem_write(0x2207e034, struct.pack('<I', 4))
    for bit, widget in [(0, 'READY'), (28, 'TirePressure'), (35, 'AirBag'),
                        (41, 'LAMOff'), (42, 'ESCWork'), (43, 'ESCOff')]:
        struct.pack_into('<Q', d, 4, 1 << bit)
        check(t.run(0x168eb8, d)['ICON_'+widget], 1)
    d[44:47] = bytes([33, 65, 3])
    body = t.run(0x16c518, d)
    check((body['NomCar*'], body['NomCarBrake_L']), ('NomCarDoorTail', 1))
    for i, bit in enumerate([0, 3, 8, 11, 16, 19, 22, 25, 28, 32, 35, 38], 1):
        struct.pack_into('<Q', d, 88, 3 << bit)
        radar = t.run(0x16cdb0, d)
        for mode in 'DR':
            check(radar[f'radar_{mode}{i}*'], f'radar_{mode}R{i}')
    struct.pack_into('<II', d, 100, 2<<3 | 88<<5 | 3<<13 | 1<<21 | 6, 12 | 2<<9 | 1<<14)
    adas = t.run(0x16f2b8, d)
    for key, value in [('ACCSetSpeed#', 88), ('TimeGap*', 'ADAS_TimeGap3'),
                       ('RoadLimitSpeedData#', 55), ('TrafficLight*', 'ADAS_TrafficLightY'),
                       ('LaneL*', 'ADAS_LaneSolidLineLG'), ('Collision', 0)]:
        check(adas['ADAS_'+key], value)
    print('PASS  灯位、尾门、制动、12 路雷达 D/R 控件及 ADAS')
    sdk = Path(__file__).resolve().parents[2] / 'headunit_adapter/android/cluster-sdk'
    source = (sdk / 'src/main/java/org/wulingcluster/sdk/InstrumentPopups.kt').read_text()
    for name, table, count in [('fault', 0x22d36c, 52), ('adas', 0x22f490, 50)]:
        block = source.split(name+'Eq100 = arrayOf(')[1].split('\n    )')[0]
        strings = [json.loads(s) for s in re.findall(r'^ +(".*"), //', block, re.M)]
        check(len(strings), count+1)
        for i in range(1, count+1):
            ptr, = struct.unpack('<I', t.cpu.mem_read(BASE+table+20*i+16, 4))
            check(bytes(t.cpu.mem_read(ptr, 256)).split(b'\0')[0].decode(), strings[i])
    print('PASS  52 条行车提示与 50 条辅助驾驶提示逐条一致')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('image', type=Path)
    verify(parser.parse_args().image)
