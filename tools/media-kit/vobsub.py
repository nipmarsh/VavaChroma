#!/usr/bin/env python3
"""Write a tiny VobSub pair (OUT.idx + OUT.sub) with a few bitmap subtitles, because ffmpeg cannot
turn text subtitles into DVD bitmaps. Usage: vobsub.py OUT_BASENAME  (cues are fixed test lines)."""
import struct, sys

W, H = 320, 40
# 4-colour palette indexes: 0 transparent, 1 white, 2 black outline, 3 grey
PAL = ["000000", "ffffff", "101010", "808080"]

# 5x7 pixel font for the few characters we need, scaled x4
FONT = {
 'S': ["01110","10001","10000","01110","00001","10001","01110"],
 'U': ["10001","10001","10001","10001","10001","10001","01110"],
 'B': ["11110","10001","10001","11110","10001","10001","11110"],
 'T': ["11111","00100","00100","00100","00100","00100","00100"],
 'I': ["01110","00100","00100","00100","00100","00100","01110"],
 'L': ["10000","10000","10000","10000","10000","10000","11111"],
 'E': ["11111","10000","10000","11110","10000","10000","11111"],
 'V': ["10001","10001","10001","10001","10001","01010","00100"],
 'O': ["01110","10001","10001","10001","10001","10001","01110"],
 'N': ["10001","11001","10101","10011","10001","10001","10001"],
 ' ': ["00000"]*7,
 '1': ["00100","01100","00100","00100","00100","00100","01110"],
 '2': ["01110","10001","00001","00110","01000","10000","11111"],
 '3': ["11110","00001","00001","01110","00001","00001","11110"],
}

def bitmap(text):
    sc = 4
    img = [[0]*W for _ in range(H)]
    x0 = 8
    for ch in text:
        g = FONT[ch]
        for r, row in enumerate(g):
            for c, v in enumerate(row):
                if v == "1":
                    for dy in range(sc):
                        for dx in range(sc):
                            y = 6 + r*sc + dy; x = x0 + c*sc + dx
                            if y < H and x < W: img[y][x] = 1
        x0 += 6*sc
    return img

def rle_line(line):
    out = []
    i = 0
    while i < len(line):
        j = i
        while j < len(line) and line[j] == line[i]: j += 1
        col = line[i]
        if j == len(line):
            out += [0, 0, 0, col]
        else:
            n = j - i
            while n > 0:
                m = min(n, 255)
                v = (m << 2) | col
                if m < 4: out += [v]
                elif m < 16: out += [v >> 4, v & 15]
                elif m < 64: out += [0, v >> 4, v & 15]
                else: out += [(v >> 12) & 15, (v >> 8) & 15, (v >> 4) & 15, v & 15]
                n -= m
        i = j
    if len(out) % 2: out.append(0)
    return out

def rle_field(img, first):
    nib = []
    for y in range(first, H, 2):
        nib += rle_line(img[y])
    return bytes((nib[k] << 4) | nib[k+1] for k in range(0, len(nib), 2))

def spu(text, dur_ticks):
    img = bitmap(text)
    f0, f1 = rle_field(img, 0), rle_field(img, 1)
    data = f0 + f1
    ctrl_off = 4 + len(data)
    x1, y1 = 200, 400; x2, y2 = x1 + W - 1, y1 + H - 1
    ctrl = bytearray()
    ctrl += struct.pack(">HH", 0, 0)  # delay, next(set later)
    ctrl += bytes([0x01])             # start display
    ctrl += bytes([0x03, 0x32, 0x10]) # palette indexes: 0->0, 1->1, 2->2(hi nibble order)
    ctrl += bytes([0x04, 0xff, 0xf0]) # alpha
    ctrl += bytes([0x05, x1 >> 4, ((x1 & 15) << 4) | (x2 >> 8), x2 & 255, y1 >> 4, ((y1 & 15) << 4) | (y2 >> 8), y2 & 255])
    ctrl += bytes([0x06]) + struct.pack(">HH", 4, 4 + len(f0))
    ctrl += bytes([0xff])
    second = ctrl_off + len(ctrl)
    ctrl2 = struct.pack(">HH", dur_ticks, second) + bytes([0x02, 0xff])
    ctrl[2:4] = struct.pack(">H", second)
    total = 4 + len(data) + len(ctrl) + len(ctrl2)
    return struct.pack(">HH", total, ctrl_off) + data + bytes(ctrl) + bytes(ctrl2)

def pes(payload, pts):
    ts = int(pts * 90000)
    def pt(m, v): return bytes([(m << 4) | (((v >> 30) & 7) << 1) | 1, (v >> 22) & 255, (((v >> 15) & 127) << 1) | 1, (v >> 7) & 255, ((v & 127) << 1) | 1])
    out = b""
    first = True
    while payload or first:
        room = 2024 - (6 if False else 0)
        chunk = payload[:2000]; payload = payload[2000:]
        hdr = pt(2, ts) if first else b""
        flags = 0x80 if True else 0
        body = bytes([0x81, 0x80 if first else 0x00, len(hdr)]) + hdr + bytes([0x20]) + chunk
        pack = b"\x00\x00\x01\xba" + bytes([0x44, 0x00, 0x04, 0x00, 0x04, 0x01, 0x01, 0x89, 0xc3, 0xf8])
        out += pack + b"\x00\x00\x01\xbd" + struct.pack(">H", len(body)) + body
        first = False
    return out

base = sys.argv[1]
cues = [(1.0, 5.0, "SUBTITLE 1"), (10.0, 14.0, "VOBSUB 2"), (20.0, 24.0, "SUBTITLE 3")]
with open(base + ".sub", "wb") as f:
    offs = []
    for s, e, t in cues:
        offs.append(f.tell())
        f.write(pes(spu(t, int((e - s) * 90000 / 1024)), s))
with open(base + ".idx", "w") as f:
    f.write("# VobSub index file, v7 (do not modify this line!)\nsize: 720x480\norg: 0, 0\nscale: 100%, 100%\nalpha: 100%\n"
            "smooth: OFF\nfadein/out: 0, 0\nalign: OFF at LEFT TOP\ntime offset: 0\nforced subs: OFF\npalette: "
            + ", ".join(PAL) + ", " + ", ".join(["000000"] * 12) + "\ncustom colors: OFF, tridx: 0000, colors: 000000, 000000, 000000, 000000\n\nlangidx: 0\n\nid: en, index: 0\n")
    for (s, e, t), o in zip(cues, offs):
        h = int(s // 3600); m = int(s // 60) % 60; sec = int(s) % 60
        f.write("timestamp: %02d:%02d:%02d:000, filepos: %09x\n" % (h, m, sec, o))
