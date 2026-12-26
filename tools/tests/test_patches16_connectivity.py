"""Static check of the Android 16 Connectivity patch (tools/aosp/patches-16/packages-modules-Connectivity.diff).

VAVA Chroma's kernel is 4.9.118 and cannot be upgraded. Android 16's netbpfload refuses kernels under
4.14/4.19/5.4 (init then reboots, 'reboot_on_failure'), netd's BpfHandler refuses them too (abort), and
ConnectivityService throws when the LPM_TRIE local_net_access map is missing. The patch removes those minimums,
skips the 4.13/4.14-only loader steps, and turns LPM_TRIE into HASH below 4.14. See
docs/superpowers/specs/2026-12-20-android-16-port-design.md ("What the Android 16 source says").

Reads only the diff: no AOSP tree, no device.
"""
import os, re, unittest

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DIFF = os.path.join(REPO, "tools", "aosp", "patches-16", "packages-modules-Connectivity.diff")
LOADER = "bpf/loader/NetBpfLoad.cpp"
HANDLER = "bpf/netd/BpfHandler.cpp"
COMMENT = ("// chroma: VAVA Chroma kernel 4.9.118 (no upgrade possible), "
           "see docs/superpowers/specs/2026-12-20-android-16-port-design.md")


def files():
    """{path: [hunk text, ...]} from the git-style diff."""
    with open(DIFF, encoding="utf-8") as f:
        text = f.read()
    out = {}
    for block in re.split(r"^diff --git ", text, flags=re.M)[1:]:
        m = re.match(r"a/(\S+) b/(\S+)\n", block)
        assert m and m.group(1) == m.group(2), block[:120]
        out[m.group(1)] = re.split(r"^(?=@@ )", block, flags=re.M)[1:]
    return out


def lines(hunks, sign):
    return [l[1:] for h in hunks for l in h.splitlines()[1:] if l.startswith(sign)]


class KernelMinimumsRemoved(unittest.TestCase):
    def setUp(self):
        self.files = files()

    def test_kernel_minimums_removed(self):
        for path in (LOADER, HANDLER):
            self.assertIn(path, self.files)
            removed = lines(self.files[path], "-")
            added = lines(self.files[path], "+")
            for ver in ("(4, 14", "(4, 19", "(5, 4"):
                gate = "!isAtLeastKernelVersion" + ver
                self.assertTrue(any(gate in l for l in removed), f"{path}: no removed {gate}")
                self.assertFalse(any(gate in l and "isAtLeast" in l.split(gate)[0] and "&&" in l
                                     for l in added), f"{path}: {gate} minimum added back")
        loader_added = "\n".join(lines(self.files[LOADER], "+"))
        self.assertNotRegex(loader_added, r"return [456];")
        self.assertIn("bpf_jit_kallsyms", loader_added)
        self.assertIn("isAtLeastKernelVersion(4, 13, 0)", loader_added)
        all_added = "\n".join(l for hs in self.files.values() for l in lines(hs, "+"))
        self.assertIn("LPM_TRIE", all_added)
        self.assertRegex(all_added, r"BPF_MAP_TYPE_LPM_TRIE[^\n]*!isAtLeastKernelVersion\(4, 14\)")

    def test_25q4_minimum_removed(self):
        # A later 16 QPR platform (36.1 = 25Q4) would otherwise refuse anything under 5.10.
        removed = "\n".join(lines(self.files[LOADER], "-"))
        added = "\n".join(lines(self.files[LOADER], "+"))
        self.assertIn("if (isAtLeast25Q4 && !isAtLeastKernelVersion(5, 10)) {", removed)
        self.assertIn("return 7;", removed)
        self.assertNotIn("return 7;", added)
        self.assertNotIn("isAtLeast25Q4", added)

    def test_get_next_prog_id_only_on_4_14(self):
        hunks = self.files[LOADER]
        hit = [h for h in hunks if "bpfGetNextProgId" in h]
        self.assertTrue(hit, "bpfGetNextProgId not touched")
        self.assertTrue(any(re.search(r"^\+.*isAtLeastKernelVersion\(4, 14\)", h, re.M) for h in hit))

    def test_every_hunk_has_chroma_comment(self):
        for path, hunks in self.files.items():
            for h in hunks:
                self.assertTrue(any("// chroma: " in l for l in lines([h], "+")),
                                f"{path}: hunk without chroma comment: {h.splitlines()[0]}")


if __name__ == "__main__":
    unittest.main()
