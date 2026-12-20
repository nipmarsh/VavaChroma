# Keep only the top KEEP rows of an 8-bit RGB/RGBA PNG (no image library needed).
# Usage: python3 tools/png-crop-top.py IN.png OUT.png KEEP
import sys, zlib, struct
src, dst, keep = sys.argv[1], sys.argv[2], int(sys.argv[3])
d = open(src, 'rb').read(); pos = 8; chunks = []
while pos < len(d):
    n, = struct.unpack('>I', d[pos:pos+4]); t = d[pos+4:pos+8]; chunks.append((t, d[pos+8:pos+8+n])); pos += 12 + n
ih = [c for t, c in chunks if t == b'IHDR'][0]
w, h, bd, ct = struct.unpack('>IIBB', ih[:10]); assert bd == 8 and ih[12] == 0
bpp = {2: 3, 6: 4}[ct]
raw = zlib.decompress(b''.join(c for t, c in chunks if t == b'IDAT'))
raw = raw[:keep * (1 + w * bpp)]   # filters only look at earlier rows: the top rows stay valid
def ck(t, c): return struct.pack('>I', len(c)) + t + c + struct.pack('>I', zlib.crc32(t + c) & 0xffffffff)
out = d[:8] + ck(b'IHDR', struct.pack('>II', w, keep) + ih[8:]) + ck(b'IDAT', zlib.compress(raw, 9)) + ck(b'IEND', b'')
open(dst, 'wb').write(out)
