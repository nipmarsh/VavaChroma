#!/bin/sh
# Plain-colour PNG icon (96×96) and TV banner (320×180), generated (no image tool needed): <out-res-dir>
set -eu
OUT=$1
mkdir -p "$OUT/drawable"
python3 -I - "$OUT/drawable" <<'EOF'
import struct, sys, zlib
def png(path, w, h, rgb):
    raw = b''.join(b'\x00' + bytes(rgb) * w for _ in range(h))
    chunk = lambda t, d: struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d) & 0xffffffff)
    data = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)) \
        + chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b'')
    open(path, 'wb').write(data)
png(sys.argv[1] + '/icon.png', 96, 96, (40, 200, 170))
png(sys.argv[1] + '/banner.png', 320, 180, (40, 200, 170))
EOF
