"""OTA "write only the changed system pieces" (release-prep, 2026-12-19; report
.superpowers/sdd/release-prep/ota-delta-report.md).

Before it arms MBOOT, chroma-ota hashes each 32 MiB piece of the running system partition (read only) and of the
staged system.img (in the same pass whose whole sha256 must equal the signed manifest's), and MTKUpgrade.bin holds
the signed apply script minus the load + write line pairs of the system pieces that are already equal. Anything
odd: the whole signed script, as before. Boot is always written; the rollback script stays the full one.

Host only: a fake system of 3 pieces of 32 MiB + 4 MiB (sparse), and a small MBOOT stand-in that runs the script
lines (ext4partload / mmc write) on copies of the fake partitions, for the power-cut cases.
"""
import hashlib, os, re, shutil, subprocess, tempfile, unittest

from test_chroma_ota import (BYNAME, FIEMAP_PHYS, NEW_BOOT, OTA, RB_BOOT, TPL_SIZE, Base, HelperBase, footer_ok,
                             hexsha, script_file)

PIECE = 0x2000000
DELTA_SYS = 3 * PIECE + 4 * 1024 * 1024          # 4 pieces, the last one short (as the real 57th: 8 MiB)
END_MARK = b"% <- this is end of file symbol\n"
SYS_LOAD = "ext4partload mmc 0:29 25000000 /chroma/ota/staged/system.img "


def script_lines(data):
    return data[:data.index(END_MARK)].decode().split("\n")[:-1]


def system_pairs(lines):
    """[(index of the load line, piece number)] of the template's system piece pairs"""
    out = []
    for i, l in enumerate(lines):
        if l.startswith(SYS_LOAD) and i + 1 < len(lines) and lines[i + 1].startswith("mmc write.p.continue 0x25000000 system "):
            off = int(l.split()[5], 16)
            out.append((i, off // PIECE))
    return out


def without_pieces(lines, skip):
    """the template's lines minus the pairs of the pieces in skip (the reference for the helper's subset)"""
    drop = set()
    for i, k in system_pairs(lines):
        if k in skip:
            drop |= {i, i + 1}
    return [l for i, l in enumerate(lines) if i not in drop]


class Mboot:
    """runs a script's lines as MBOOT would for what the OTA scripts use: ext4partload from userdata (the fake root's
    data/), mmc write.p.continue to a partition (copies in parts), setenv/saveenv, mw.b; stops at a failed command.
    cut=N: the power fails right after the Nth mmc write. Returns 'reset', 'cut' or 'error'."""

    def __init__(self, root, parts):
        self.root, self.parts, self.env, self.writes = root, parts, {}, []

    def run(self, data, cut=None):
        buf, n = b"", 0
        for l in script_lines(data):
            w = l.split()
            if not w or l.startswith("#") or w[0] == "saveenv":
                continue
            if w[0] == "setenv":
                self.env[w[1]] = " ".join(w[2:])
            elif w[0] == "mw.b":
                buf = b"\0" * int(w[3], 16)
            elif w[0] == "ext4partload":
                path, off, ln = os.path.join(self.root, "data" + w[4]), int(w[5], 16), int(w[6], 16)
                if not os.path.exists(path):
                    return "error"
                with open(path, "rb") as f:
                    f.seek(off)
                    buf = f.read(ln)
                if len(buf) != ln:
                    return "error"
            elif w[0] == "mmc":
                part, sec, ln = w[3], int(w[4], 16), int(w[5], 16)
                self.writes.append((part, sec * 512, ln))
                if part in self.parts:
                    with open(self.parts[part], "r+b") as f:
                        f.seek(sec * 512)
                        f.write(buf[:ln])
                n += 1
                if cut is not None and n >= cut:
                    return "cut"
            elif w[0] == "reset":
                return "reset"
            else:
                return "error"
        return "error"


class SubsetBase(HelperBase):
    system_size = DELTA_SYS

    def set_partition(self, changed):
        """the running system = the new image, except the pieces in changed (one byte flipped at their start)"""
        shutil.copyfile(self.sys_img, self.p(BYNAME + "/system"))
        with open(self.p(BYNAME + "/system"), "r+b") as f:
            for k in changed:
                f.seek(k * PIECE + 100)
                b = f.read(1)
                f.seek(k * PIECE + 100)
                f.write(bytes([b[0] ^ 0xFF]))
        self.before = self.snapshot()

    def mtk(self):
        return self.read("data/vendor/3rd_rw/upgrade/MTKUpgrade.bin")

    def filled_template_lines(self):
        return [l.replace("0xSSSSSSSS", "0x%08x" % (FIEMAP_PHYS // 512)) for l in script_lines(self.tpl)]

    def assert_written(self, skip):
        final = self.mtk()
        self.assertEqual(len(final), TPL_SIZE)
        self.assertTrue(footer_ok(final))
        self.assertEqual(final[0x4000:0x5000], b"\xff" * 0x1000)
        end = final.index(END_MARK) + len(END_MARK)
        self.assertEqual(final[end:0x4000], b"\xff" * (0x4000 - end))
        self.assertEqual(script_lines(final), without_pieces(self.filled_template_lines(), skip))
        self.assertEqual(self.read("data/chroma/ota/oad-allow").decode(),
                         "%s  MTKUpgrade.bin\n%s  ota-rb.bin\n" % (hexsha(final), hexsha(self.rb)))
        return final


class DeltaApplyTest(SubsetBase):
    def test_template_has_four_system_pieces(self):
        self.assertEqual([k for _, k in system_pairs(script_lines(self.tpl))], [0, 1, 2, 3])

    def test_only_changed_pieces_written(self):
        self.set_partition({0, 2})
        self.applied()
        self.assert_written({1, 3})
        self.assertIn("system pieces written: 2 of 4", self.read("data/chroma/ota/log").decode())

    def test_last_short_piece_alone(self):
        self.set_partition({3})
        self.applied()
        self.assert_written({0, 1, 2})

    def test_identical_system_boot_still_written(self):
        self.set_partition(set())
        self.applied()
        final = self.assert_written({0, 1, 2, 3})
        lines = script_lines(final)
        self.assertFalse([l for l in lines if l.startswith("mmc write.p.continue 0x25000000 system ")])
        self.assertTrue([l for l in lines if l.startswith("mmc write.p.continue 0x25000000 boot ")])
        # the preflight read of system.img's last 512 bytes stays (a missing file still stops MBOOT before writes)
        self.assertIn(SYS_LOAD + "%x 200" % (DELTA_SYS - 512), lines)
        self.assertIn("setenv chroma_ota system", lines)

    def test_all_changed_is_the_signed_script(self):
        self.applied()                        # setUp's partition differs in every piece
        self.assert_written(set())
        final = self.mtk()
        pos = self.tpl.find(b"0xSSSSSSSS")
        allowed = set(range(pos + 2, pos + 10)) | set(range(0x5008, 0x5020))
        self.assertTrue({i for i in range(TPL_SIZE) if final[i] != self.tpl[i]} <= allowed)

    def test_partition_unreadable_full_script(self):
        self.set_partition({1})
        self.staged()
        self.run_helper("apply", extra={"CHROMA_OTA_TEST_PIECE_READ_FAIL": "1"})
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        self.assert_written(set())
        self.assertIn("whole system written", self.read("data/chroma/ota/log").decode())

    def test_partition_not_the_rollback_copy_full_script(self):
        # something changed the running system after the stage's copy: the copy no longer covers it -> full write
        self.set_partition({1})
        self.staged()
        self.set_partition({1, 2})
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        self.assert_written(set())
        self.assertIn("not the rollback copy", self.read("data/chroma/ota/log").decode())

    def test_install_again_keeps_the_subset(self):
        self.set_partition({2})
        self.applied()
        first = self.assert_written({0, 1, 3})
        os.remove(self.p("powerctl"))
        self.run_helper("apply")
        self.assertEqual(self.status(), "APPLYING 5 1.2.0\n", self.last_stderr)
        self.assertEqual(self.mtk(), first)
        self.assertEqual(self.read("powerctl"), b"reboot,ota")

    def test_progress_counts_the_partition_read(self):
        self.set_partition({0})
        self.staged()
        self.run_helper("apply", kill_at="tpl_written")
        t = self.read("data/chroma/ota/progress").decode().split()
        total = TPL_SIZE + NEW_BOOT + DELTA_SYS + RB_BOOT + DELTA_SYS + TPL_SIZE + DELTA_SYS
        self.assertEqual((t[0], int(t[2])), ("apply", total))
        self.assertTrue(total * 9 // 10 <= int(t[1]) <= total)


class PowerCutTest(SubsetBase):
    """MBOOT stand-in on copies of the partitions: a subset script cut after any write still ends on the new system
    when run again (MBOOT's re-run, or chroma_check's OAD before the swap), and the full rollback script always
    puts back the old one."""

    def sim_parts(self):
        d = tempfile.mkdtemp(prefix="sim-", dir=self.tmp)
        parts = {}
        for name in ("system", "boot"):
            parts[name] = os.path.join(d, name)
            shutil.copyfile(self.p(BYNAME + "/" + name), parts[name])
        return parts

    def test_cut_anywhere_then_rerun_or_rollback(self):
        self.set_partition({0, 2})
        old_sys = self.file_sha(self.p(BYNAME + "/system"))
        old_boot = hexsha(self.read(BYNAME + "/boot")[:RB_BOOT])
        self.applied()
        script = self.mtk()
        new_sys = self.file_sha(self.sys_img)
        writes = len([l for l in script_lines(script) if l.startswith("mmc ")])
        self.assertEqual(writes, 2 + 1 + 1)       # boot (one piece), system pieces 0 and 2, the swap
        # whole run
        parts = self.sim_parts()
        self.assertEqual(Mboot(self.root, parts).run(script), "reset")
        self.assertEqual(self.file_sha(parts["system"]), new_sys)
        with open(parts["boot"], "rb") as f:
            self.assertEqual(f.read(NEW_BOOT), self.boot_img)
        for cut in range(1, writes + 1):
            with self.subTest(cut=cut):
                parts = self.sim_parts()
                self.assertEqual(Mboot(self.root, parts).run(script, cut=cut), "cut")
                # MBOOT runs MTKUpgrade.bin again (before the swap it is still this subset script)
                again = dict(parts)
                for k in again:
                    shutil.copyfile(parts[k], parts[k] + ".b")
                self.assertEqual(Mboot(self.root, parts).run(script), "reset")
                self.assertEqual(self.file_sha(parts["system"]), new_sys)
                # or the rollback script from the stage's full copy (after the swap, or the fallback)
                rb_parts = {k: v + ".b" for k, v in again.items()}
                self.assertEqual(Mboot(self.root, rb_parts).run(self.rb), "reset")
                self.assertEqual(self.file_sha(rb_parts["system"]), old_sys)
                with open(rb_parts["boot"], "rb") as f:
                    self.assertEqual(hexsha(f.read(RB_BOOT)), old_boot)

    def test_subset_never_writes_a_skipped_piece(self):
        self.set_partition({1})
        self.applied()
        m = Mboot(self.root, {})
        self.assertEqual(m.run(self.mtk()), "reset")
        sys_w = [(off, ln) for p, off, ln in m.writes if p == "system"]
        self.assertEqual(sys_w, [(PIECE, PIECE)])


class SubsetCheckTest(SubsetBase):
    """the checker: MTKUpgrade.bin = the signed script minus whole system piece pairs, exactly the skipped ones"""

    def check(self, out, skip, tpl=None):
        d = tempfile.mkdtemp(prefix="chk-", dir=self.tmp)
        with open(os.path.join(d, "t"), "wb") as f:
            f.write(tpl if tpl is not None else self.tpl)
        with open(os.path.join(d, "o"), "wb") as f:
            f.write(out)
        mask = "".join("1" if k in skip else "0" for k in range(4))
        r = subprocess.run([self.helper, "test-subset-check", os.path.join(d, "t"), os.path.join(d, "o"), mask],
                           capture_output=True, text=True)
        shutil.rmtree(d)
        return r.returncode

    def lines(self):
        return script_lines(self.tpl)

    def test_good_subsets_accepted(self):
        for skip in (set(), {0}, {3}, {1, 2}, {0, 1, 2, 3}):
            with self.subTest(skip=skip):
                self.assertEqual(self.check(script_file(without_pieces(self.lines(), skip), self.tmp), skip), 0)

    def test_bad_outputs_refused(self):
        L = self.lines()
        pairs = system_pairs(L)
        i1 = pairs[1][0]
        boot_w = next(i for i, l in enumerate(L) if l.startswith("mmc write.p.continue 0x25000000 boot "))
        pre = next(i for i, l in enumerate(L) if l.startswith(SYS_LOAD) and l.endswith(" 200"))
        cases = {
            "mask says 1, nothing removed": (L, {1}),
            "removed but mask 0": (without_pieces(L, {1}), set()),
            "other piece removed": (without_pieces(L, {2}), {1}),
            "load line only": (L[:i1] + L[i1 + 1:], {1}),
            "write line only": (L[:i1 + 1] + L[i1 + 2:], {1}),
            "boot pair removed": (L[:boot_w - 1] + L[boot_w + 1:], set()),
            "preflight removed": (L[:pre] + L[pre + 1:], set()),
            "pieces swapped": (L[:pairs[1][0]] + L[pairs[2][0]:pairs[2][0] + 2] + L[pairs[1][0]:pairs[1][0] + 2] +
                               L[pairs[2][0] + 2:], set()),
            "line added": (L[:3] + ["saveenv"] + L[3:], set()),
            "line changed": ([l.replace("setenv chroma_ota system", "setenv chroma_ota done") for l in L], set()),
        }
        for name, (lines, skip) in cases.items():
            with self.subTest(name=name):
                self.assertEqual(self.check(script_file(lines, self.tmp), skip), 1)

    def test_bad_file_bytes_refused(self):
        good = script_file(without_pieces(self.lines(), {1}), self.tmp)
        self.assertEqual(self.check(good, {1}), 0)
        end = good.index(END_MARK) + len(END_MARK)
        for name, pos in (("header crc", 0x5008), ("data area", 0x4800), ("after the end mark", end + 5),
                          ("footer copy", 0x5012)):
            with self.subTest(name=name):
                b = bytearray(good)
                b[pos] ^= 0x01
                self.assertEqual(self.check(bytes(b), {1}), 1)
        self.assertEqual(self.check(good[:-1], {1}), 1)

    def test_template_not_paired_refused(self):
        # a template whose system load and write of a piece do not match: no subset at all
        L = self.lines()
        i = system_pairs(L)[1][0]
        bad = list(L)
        bad[i] = bad[i].replace("/system.img 2000000 ", "/system.img 4000000 ")
        tpl = script_file(bad, self.tmp)
        self.assertEqual(self.check(script_file(without_pieces(bad, {0}), self.tmp), {0}, tpl=tpl), 1)


class PiecesHashTest(Base):
    def test_pieces_match_python(self):
        data = os.urandom(5 * 1024 * 1024 + 512)
        path = self.put("f", data)
        for limit, piece in ((-1, 1 << 20), (len(data), 2 << 20), (4 << 20, 3 << 20), (len(data), 1 << 23)):
            with self.subTest(limit=limit, piece=piece):
                rc, out = self.drive("sha256-pieces", path, str(limit), str(piece))
                self.assertEqual(rc, 0)
                d = data if limit < 0 else data[:limit]
                self.assertEqual(out["sha256"], hashlib.sha256(d).hexdigest())
                want = [hashlib.sha256(d[o:o + piece]).hexdigest() for o in range(0, len(d), piece)]
                self.assertEqual([out["piece%d" % k] for k in range(len(want))], want)
                self.assertNotIn("piece%d" % len(want), out)

    def test_short_file_and_too_many_pieces(self):
        path = self.put("f", os.urandom(3000))
        rc, _ = self.drive("sha256-pieces", path, "4000", "1024")
        self.assertEqual(rc, -1)
        rc, _ = self.drive("sha256-pieces", path, "3000", "8")      # 375 pieces: more than the 64 the caller has
        self.assertEqual(rc, -1)


if __name__ == "__main__":
    unittest.main()
