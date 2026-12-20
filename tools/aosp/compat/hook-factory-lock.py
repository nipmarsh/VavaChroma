#!/usr/bin/env python3
"""Lock VAVA's factory screen and its three other open activities of ProjectorSettings (see ACTIVITIES).

The factory screen is .MainActivity (laser currents, PWM, fans, HDCP key, adb switches).

On Android 9 it was a plain LAUNCHER activity, so it is exported and any app (or `am start`) could open it.
Nothing of VAVA's opens it by name (GFSettings, PowerMenu and SmcService only start ProjectorSettings'
services; HotKeyDispatcher and LiveTV never name the package), so it only needs to stay reachable for
system and platform-signed callers.

This adds android:permission="android.permission.HARDWARE_TEST" to that <activity> in the binary
AndroidManifest.xml. HARDWARE_TEST is a framework permission with protectionLevel "signature": only apps
signed with the platform key can hold it, and the system uid (GFSettings, PowerMenu, ProjectorSettings
itself: android.uid.system) passes every permission check anyway. Shell (adb) does not hold it.

usage: hook-factory-lock.py AndroidManifest.xml [.Activity ...]     (binary, edited in place; default: ACTIVITIES)
prints how many activities were locked now (0 when all were already locked); exits 1 when one is missing.
"""
import struct
import sys

ANDROID_NS = 'http://schemas.android.com/apk/res/android'
ATTR_NAME = 0x01010003
ATTR_PERMISSION = 0x01010006
PERMISSION = 'android.permission.HARDWARE_TEST'
# Activities that get the permission. Every caller of these was checked (static grep of the VAVA smali and the
# prebuilt APK/JAR dex, scripts, our frameworks-base patch): only same-package code and uid-system, platform-signed
# callers remain.
#   .MainActivity               nobody opens it by name (GFSettings, PowerMenu, SmcService start only services).
#   .ShutDownActivity           action SHUTDOWN: SmcService MonitorService.sendFanErrorMessage (fan error).
#   .TempWarningActivity        action TEMP_WARNING: SmcService MonitorService.sendWarningOrPowerOffMessage (level 5).
#   .IrDetectBroadcastActivity  action IR_DETECTED: PoweronService (same package) and system_server (frameworks-base
#                               patch, chromaCheckIr: startActivityAsUser).
# SmcService (com.smc.common) is android.uid.system and re-signed with the platform key (Android.bp), as is
# ProjectorSettings itself, so all of them pass the permission check.
ACTIVITIES = ['.MainActivity', '.ShutDownActivity', '.TempWarningActivity', '.IrDetectBroadcastActivity']
PACKAGE = 'com.smc.android.projectorsettings'

RES_STRING_POOL = 0x0001
RES_XML = 0x0003
RES_XML_RESOURCE_MAP = 0x0180
RES_XML_START_NS, RES_XML_END_NS, RES_XML_START_ELEMENT, RES_XML_END_ELEMENT, RES_XML_CDATA = range(0x0100, 0x0105)
TYPE_STRING = 0x03
UTF8 = 0x100
NONE = 0xFFFFFFFF


def _u8len(b, o):
    n = b[o]
    if n & 0x80:
        return ((n & 0x7F) << 8) | b[o + 1], o + 2
    return n, o + 1


def _u16len(b, o):
    n = struct.unpack_from('<H', b, o)[0]
    if n & 0x8000:
        return ((n & 0x7FFF) << 16) | struct.unpack_from('<H', b, o + 2)[0], o + 4
    return n, o + 2


def read_pool(b, o):
    typ, hsz, size, count, styles, flags, sstart, _ = struct.unpack_from('<HHIIIIII', b, o)
    assert typ == RES_STRING_POOL, 'no string pool'
    if styles:
        raise SystemExit('string pool with styles: not handled')
    offs = struct.unpack_from('<%dI' % count, b, o + hsz)
    strs = []
    for so in offs:
        p = o + sstart + so
        if flags & UTF8:
            _, p = _u8len(b, p)
            n, p = _u8len(b, p)
            strs.append(b[p:p + n].decode('utf-8'))
        else:
            n, p = _u16len(b, p)
            strs.append(b[p:p + 2 * n].decode('utf-16-le'))
    return strs, flags, size


def write_pool(strs, flags):
    data = bytearray()
    offs = []
    for s in strs:
        offs.append(len(data))
        if flags & UTF8:
            e = s.encode('utf-8')
            for n in (len(s), len(e)):
                data += bytes([n]) if n < 0x80 else bytes([0x80 | (n >> 8), n & 0xFF])
            data += e + b'\0'
        else:
            e = s.encode('utf-16-le')
            n = len(e) // 2
            data += struct.pack('<H', n) if n < 0x8000 else struct.pack('<HH', 0x8000 | (n >> 16), n & 0xFFFF)
            data += e + b'\0\0'
    while len(data) % 4:
        data += b'\0'
    hsz = 28
    sstart = hsz + 4 * len(strs)
    size = sstart + len(data)
    return struct.pack('<HHIIIIII', RES_STRING_POOL, hsz, size, len(strs), 0, flags, sstart, 0) + \
        struct.pack('<%dI' % len(strs), *offs) + bytes(data)


def nodes(b, o, end):
    while o < end:
        typ, hsz, size = struct.unpack_from('<HHI', b, o)
        yield o, typ, hsz, size
        o += size


def patch(data, activities=None):
    """Returns (new manifest bytes, number of activities locked now) or (data, 0) when all were already locked."""
    activities = list(activities or ACTIVITIES)
    b = bytes(data)
    typ, hsz, total = struct.unpack_from('<HHI', b, 0)
    assert typ == RES_XML, 'not a binary XML file'
    po = hsz
    strs, flags, psize = read_pool(b, po)
    mo = po + psize
    mtyp, mhsz, msize = struct.unpack_from('<HHI', b, mo)
    assert mtyp == RES_XML_RESOURCE_MAP, 'no resource map'
    resids = list(struct.unpack_from('<%dI' % ((msize - mhsz) // 4), b, mo + mhsz))
    body = mo + msize

    def s(i):
        return None if i == NONE else strs[i]

    # find the <activity android:name=".X"> (or the full class name) of every wanted activity
    targets = set()
    found = set()
    for o, typ, nhsz, size in nodes(b, body, total):
        if typ != RES_XML_START_ELEMENT:
            continue
        ns, name, astart, asize, acount = struct.unpack_from('<IIHHH', b, o + nhsz)
        if s(name) != 'activity':
            continue
        attrs = [struct.unpack_from('<IIIHBBI', b, o + nhsz + astart + k * asize) for k in range(acount)]
        ids = [resids[a[1]] if a[1] < len(resids) else 0 for a in attrs]
        names = [s(a[2]) for a, i in zip(attrs, ids) if i == ATTR_NAME]
        for act in activities:
            if names and names[0] in (act, PACKAGE + act):
                found.add(act)
                if ATTR_PERMISSION not in ids:
                    targets.add(o)
    missing = [a for a in activities if a not in found]
    if missing:
        raise SystemExit('ProjectorSettings: <activity %s> not found in the manifest' % ', '.join(missing))
    if not targets:
        return data, 0

    # The attribute name must sit in the resource-mapped part of the pool: insert it at index N
    # (N = mapped strings) and shift every later string reference by one. The value goes at the end.
    n = len(resids)
    strs.insert(n, 'permission')
    resids.append(ATTR_PERMISSION)
    strs.append(PERMISSION)
    vidx = len(strs) - 1
    nsidx = strs.index(ANDROID_NS)

    def r(i):
        return i + 1 if i != NONE and i >= n else i

    out = bytearray()
    for o, typ, nhsz, size in nodes(b, body, total):
        chunk = bytearray(b[o:o + size])
        if typ in (RES_XML_START_NS, RES_XML_END_NS, RES_XML_START_ELEMENT, RES_XML_END_ELEMENT, RES_XML_CDATA):
            struct.pack_into('<I', chunk, 12, r(struct.unpack_from('<I', chunk, 12)[0]))   # comment
        if typ in (RES_XML_START_NS, RES_XML_END_NS, RES_XML_END_ELEMENT):
            a, c = struct.unpack_from('<II', chunk, nhsz)
            struct.pack_into('<II', chunk, nhsz, r(a), r(c))
        elif typ == RES_XML_CDATA:
            d, tsz, z, dt, v = struct.unpack_from('<IHBBI', chunk, nhsz)
            struct.pack_into('<IHBBI', chunk, nhsz, r(d), tsz, z, dt, r(v) if dt == TYPE_STRING else v)
        elif typ == RES_XML_START_ELEMENT:
            ns, name, astart, asize, acount = struct.unpack_from('<IIHHH', chunk, nhsz)
            struct.pack_into('<II', chunk, nhsz, r(ns), r(name))
            attrs = []
            for k in range(acount):
                ans, an, raw, tsz, z, dt, v = struct.unpack_from('<IIIHBBI', chunk, nhsz + astart + k * asize)
                attrs.append([r(ans), r(an), r(raw), tsz, z, dt, r(v) if dt == TYPE_STRING else v])
            assert asize == 20, 'unexpected attribute size'
            hdr = chunk[:nhsz + astart]
            if o in targets:
                orig = [list(a) for a in attrs]
                # attributes stay sorted by resource id (the framework's attribute finder relies on it)
                attrs.append([nsidx, n, vidx, 8, 0, TYPE_STRING, vidx])
                attrs.sort(key=lambda a: resids[a[1]] if a[1] < len(resids) else 0xFFFFFFFF)
                struct.pack_into('<H', hdr, nhsz + 12, acount + 1)
                # idIndex/classIndex/styleIndex are 1-based attribute positions: keep them on the same attributes
                for f in (14, 16, 18):
                    pos = struct.unpack_from('<H', hdr, nhsz + f)[0]
                    if pos:
                        struct.pack_into('<H', hdr, nhsz + f, attrs.index(orig[pos - 1]) + 1)
            chunk = hdr + b''.join(struct.pack('<IIIHBBI', *a) for a in attrs)
            struct.pack_into('<I', chunk, 4, len(chunk))
        out += chunk

    pool = write_pool(strs, flags)
    rmap = struct.pack('<HHI', RES_XML_RESOURCE_MAP, 8, 8 + 4 * len(resids)) + struct.pack('<%dI' % len(resids), *resids)
    rest = pool + rmap + bytes(out)
    return struct.pack('<HHI', RES_XML, hsz, hsz + len(rest)) + b[8:hsz] + rest, len(targets)


def main():
    p = sys.argv[1]
    acts = sys.argv[2:] or None
    with open(p, 'rb') as f:
        data = f.read()
    new, done = patch(data, acts)
    if done:
        with open(p, 'wb') as f:
            f.write(new)
    print(done)


if __name__ == '__main__':
    main()
