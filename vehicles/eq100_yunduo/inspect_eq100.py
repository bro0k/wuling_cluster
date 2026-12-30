"""只读核对宝骏云朵 EQ100 已知样本。匹配不代表允许刷写。"""
import argparse
import hashlib
import struct
from pathlib import Path

SHA256 = "e799d36d3573a05572fc411b1c8674d181ddfad5c7e4d14d9cc5250e3bd5a884"


def crc_mpeg2(data):
    table = []
    for i in range(256):
        c = i << 24
        for _ in range(8):
            c = ((c << 1) ^ (0x04C11DB7 if c & 0x80000000 else 0)) & 0xffffffff
        table.append(c)
    c = 0xffffffff
    for b in data:
        c = ((c << 8) & 0xffffffff) ^ table[(c >> 24) ^ b]
    return c


def check(ok, message):
    if not ok:
        raise SystemExit("拒绝匹配：" + message)


def inspect(path):
    check(path.stat().st_size == 18344320, "文件长度不符")
    d = bytearray(path.read_bytes())
    digest = hashlib.sha256(d).hexdigest()
    print("SHA-256", digest)
    magic, count, size, crc, tag = struct.unpack_from("<4sIII8s", d)
    check((magic, count, size) == (b"UPDF", 3, len(d)), "UPDF 头异常")
    d[12:16] = bytes(4)
    check(crc_mpeg2(d) == crc, "整包 CRC 不符")
    print(f"CRC-32/MPEG-2 {crc:08X}，硬件标签 {tag.hex()}")
    end = 60
    for j in range(count):
        name, pos, length = struct.unpack_from("<4sII", d, 24 + 12*j)
        check(end <= pos < pos+length <= size and d[pos:pos+4] == name, "分区异常")
        if j == 1:
            print("主程序后连续填充区全为 FF", d[end:pos] == b"\xff"*(pos-end))
        end = pos+length
        print(name.hex(), f"[{pos:#x}, {end:#x})")
    check(digest == SHA256, "与已知样本不同，需单独评估")
    print("匹配 EQ100 样本 Q10000600HA0140006，仅供离线分析")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("image", type=Path)
    inspect(parser.parse_args().image)
