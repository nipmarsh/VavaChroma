#!/usr/bin/env python3
"""Removes the MethodParameters attribute from every class of an AAR's classes.jar (and libs/*.jar), or of a jar.

Why: Media3 1.6.1 was compiled with javac -parameters, and javac writes MethodParameters entries without a name
(name_index 0) on synthetic bridge methods. Android 13's D8/R8 (3.3.20) crashes on them with
"NullPointerException: Cannot invoke String.length() because <parameter1> is null" (first hit:
androidx/media3/common/DrmInitData$1.class). The attribute only feeds reflection
(java.lang.reflect.Parameter.getName), which Media3 does not use, so removing it changes no behaviour.
Everything else in the archive is copied unchanged (entries in the same order, fixed timestamps).

usage: strip_method_parameters.py IN.aar|IN.jar OUT.aar|OUT.jar
       strip_method_parameters.py --scan IN.aar|IN.jar    counts classes with MethodParameters (named / unnamed)
"""
import io
import struct
import sys
import zipfile

# Constant pool entry sizes after the tag byte (Utf8, tag 1, has its own length).
FIXED = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}


def _cp(data):
    """Returns (utf8 strings by index, offset after the constant pool)."""
    count = struct.unpack_from(">H", data, 8)[0]
    utf8 = {}
    pos, i = 10, 1
    while i < count:
        tag = data[pos]
        if tag == 1:
            n = struct.unpack_from(">H", data, pos + 1)[0]
            utf8[i] = data[pos + 3:pos + 3 + n].decode("utf-8", "replace")
            pos += 3 + n
        elif tag in FIXED:
            pos += 1 + FIXED[tag]
            if tag in (5, 6):  # long and double take two slots
                i += 1
        else:
            raise ValueError("unknown constant pool tag %d" % tag)
        i += 1
    return utf8, pos


def strip_class(data, stats):
    """Returns the class bytes without MethodParameters attributes on methods."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        return data
    utf8, pos = _cp(data)
    head = pos + 6  # access_flags, this_class, super_class
    n_if = struct.unpack_from(">H", data, head)[0]
    pos = head + 2 + 2 * n_if
    out = bytearray(data[:pos])
    found = unnamed = 0

    def members(pos, strip):
        nonlocal found, unnamed
        n = struct.unpack_from(">H", data, pos)[0]
        buf = bytearray(data[pos:pos + 2])
        pos += 2
        for _ in range(n):
            buf += data[pos:pos + 6]  # access_flags, name_index, descriptor_index
            n_attr = struct.unpack_from(">H", data, pos + 6)[0]
            pos += 8
            kept = []
            for _ in range(n_attr):
                name_i, length = struct.unpack_from(">HI", data, pos)
                attr = data[pos:pos + 6 + length]
                pos += 6 + length
                if strip and utf8.get(name_i) == "MethodParameters":
                    found += 1
                    for k in range(attr[6]):
                        if struct.unpack_from(">H", attr, 7 + 4 * k)[0] == 0:
                            unnamed += 1
                    continue
                kept.append(attr)
            buf += struct.pack(">H", len(kept))
            for a in kept:
                buf += a
        return buf, pos

    fields, pos = members(pos, False)
    methods, pos = members(pos, True)
    out += fields + methods + data[pos:]
    if found:
        stats["classes"] += 1
        if unnamed:
            stats["unnamed"] += 1
    return bytes(out)


def _rezip(raw, transform):
    src = zipfile.ZipFile(io.BytesIO(raw))
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as dst:
        for info in src.infolist():
            body = transform(info.filename, src.read(info.filename))
            z = zipfile.ZipInfo(info.filename, date_time=(2010, 1, 1, 0, 0, 0))
            z.compress_type = zipfile.ZIP_DEFLATED
            z.external_attr = info.external_attr
            dst.writestr(z, body)
    return buf.getvalue()


def strip_jar(raw, stats):
    return _rezip(raw, lambda name, body: strip_class(body, stats) if name.endswith(".class") else body)


def strip_archive(path, stats):
    raw = open(path, "rb").read()
    if path.endswith(".jar"):
        return strip_jar(raw, stats)

    def aar_entry(name, body):
        if name == "classes.jar" or (name.startswith("libs/") and name.endswith(".jar")):
            return strip_jar(body, stats)
        return body
    return _rezip(raw, aar_entry)


def main(argv):
    stats = {"classes": 0, "unnamed": 0}
    if len(argv) == 3 and argv[1] == "--scan":
        strip_archive(argv[2], stats)
        print("%s: %d classes with MethodParameters, %d with unnamed entries"
              % (argv[2], stats["classes"], stats["unnamed"]))
        return 0
    if len(argv) != 3:
        sys.stderr.write(__doc__)
        return 2
    data = strip_archive(argv[1], stats)
    with open(argv[2], "wb") as f:
        f.write(data)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
