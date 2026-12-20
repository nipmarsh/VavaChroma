#!/usr/bin/env python3
"""Boot animation with a sign of activity. VAVA's animation plays its intro once (part0), then shows one
still frame (part1, the "VAVA Evolve" logo) until Android is ready. On the first start after an install
that wait is minutes long and looked frozen. part1 becomes a 1 s loop: the same logo with three dots
pulsing under it. Plain Python (zlib), no image library.
usage: make-bootanim.py VAVA_ZIP OUT_ZIP
"""
import math
import struct
import sys
import zipfile
import zlib

FRAMES = 24          # desc.txt runs at 24 fps: a 1 s loop
DOT_R = 7            # dot radius, px
DOT_GAP = 34         # distance between dot centres, px
BELOW = 60           # gap between the logo's bottom ("EVOLVE") and the dots, px


def read_png(data):
    assert data[:8] == b'\x89PNG\r\n\x1a\n'
    pos, idat, w = 8, b'', 0
    while pos < len(data):
        n, kind = struct.unpack('>I4s', data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + n]
        if kind == b'IHDR':
            w, h, depth, color, _, _, inter = struct.unpack('>IIBBBBB', body)
            assert depth == 8 and color in (2, 6) and inter == 0, 'unexpected PNG format'
            bpp = 3 if color == 2 else 4
        elif kind == b'IDAT':
            idat += body
        pos += 12 + n
    raw = zlib.decompress(idat)
    stride = w * bpp
    rows, prev = [], bytearray(stride)
    for y in range(h):
        f = raw[y * (stride + 1)]
        line = bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
        for i in range(stride):
            a = line[i - bpp] if i >= bpp else 0
            b = prev[i]
            c = prev[i - bpp] if i >= bpp else 0
            if f == 1:
                line[i] = (line[i] + a) & 255
            elif f == 2:
                line[i] = (line[i] + b) & 255
            elif f == 3:
                line[i] = (line[i] + (a + b) // 2) & 255
            elif f == 4:
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[i] = (line[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        prev = line
        # drop alpha (the frames are opaque); the filters above work on the full line
        rows.append(line if bpp == 3 else bytearray(v for i, v in enumerate(line) if i % 4 != 3))
    return w, h, rows


def write_png(w, h, rows):
    raw = b''.join(b'\x00' + bytes(r) for r in rows)
    def chunk(kind, body):
        return struct.pack('>I', len(body)) + kind + body + struct.pack('>I', zlib.crc32(kind + body))
    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b''))


def main():
    src, out = sys.argv[1], sys.argv[2]
    z = zipfile.ZipFile(src)
    names = z.namelist()
    desc = z.read('desc.txt').decode()
    still = [n for n in names if n.startswith('part1/') and n.endswith('.png')]
    assert len(still) == 1, 'part1 is not a single still frame'
    w, h, rows = read_png(z.read(still[0]))
    bg = tuple(rows[2][0:3])
    # the dim teal "EVOLVE" is only ~60 levels above the background: look at every pixel, low threshold
    lit = [y for y in range(h) if any(abs(rows[y][x] - bg[x % 3]) > 25 for x in range(0, 3 * w))]
    top, bottom = lit[0], lit[-1]
    cy = min(bottom + BELOW, h - 2 * DOT_R - 10)
    cx = w // 2
    print('logo rows %d-%d, background %s, dots at y=%d' % (top, bottom, bg, cy))

    with zipfile.ZipFile(out, 'w', zipfile.ZIP_STORED) as o:   # bootanimation needs a stored zip
        o.writestr('desc.txt', desc.replace('p 0 0 part1', 'p 0 0 part1'))
        for n in names:
            if n == 'desc.txt' or n.startswith('part1/'):
                continue
            o.writestr(z.getinfo(n), z.read(n), zipfile.ZIP_STORED)
        o.writestr('part1/', b'')
        for f in range(FRAMES):
            frame = [bytearray(r) for r in rows[cy - DOT_R - 1:cy + DOT_R + 2]]
            for d in range(3):
                phase = 2 * math.pi * (f / FRAMES - d / 6.0)
                k = 0.25 + 0.75 * max(0.0, math.cos(phase)) ** 2     # brightness 25..100 %
                dx = cx + (d - 1) * DOT_GAP
                for yy in range(-DOT_R - 1, DOT_R + 2):
                    for xx in range(-DOT_R - 1, DOT_R + 2):
                        r = math.hypot(xx, yy)
                        cov = max(0.0, min(1.0, DOT_R + 0.5 - r))   # anti-aliased edge
                        if cov <= 0:
                            continue
                        row = frame[yy + DOT_R + 1]
                        for ch in range(3):
                            i = 3 * (dx + xx) + ch
                            row[i] = int(row[i] + (230 * k - row[i]) * cov)
            full = rows[:cy - DOT_R - 1] + frame + rows[cy + DOT_R + 2:]
            o.writestr('part1/VAVA_%05d.png' % (300 + f), write_png(w, h, full))
    print('written', out)


if __name__ == '__main__':
    main()
