"""Every hunk of every Android 16 patch (tools/aosp/patches-16/*.diff) carries its reason: one added line with a chroma
comment ("// chroma:", "# chroma:", "<!-- chroma:", "/* chroma:" ...). Whole-file deletions are not allowed (a deleted
file can't hold the comment): such a file becomes a stub holding only the comment. Binary patches can't carry one
either, so none may appear. No exemptions. Host-only, reads the patch files. Run:
    python3 -m unittest tools/tests/test_patches16_comments.py -v
"""
import glob
import os
import re
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PATCHES = os.path.join(ROOT, "tools", "aosp", "patches-16")
COMMENT = re.compile(r"(//|#|/\*|<!--|--|;)\s*chroma\b", re.I)


def file_blocks(path):
    """(file path in the project, text of its diff block) for each file a patch touches."""
    with open(path, errors="replace") as f:
        text = f.read()
    for block in re.split(r"(?m)^diff --git ", text)[1:]:
        yield block.split("\n", 1)[0].split(" b/", 1)[-1], block


def hunks(block):
    return re.split(r"(?m)^(?=@@ )", block)[1:]


class Patches16Comments(unittest.TestCase):
    def setUp(self):
        self.patches = sorted(glob.glob(os.path.join(PATCHES, "*.diff")))
        self.assertTrue(self.patches, "no patches-16 diffs")

    def test_every_hunk_has_chroma_comment(self):
        bad = []
        for patch in self.patches:
            for name, block in file_blocks(patch):
                for h in hunks(block):
                    added = [l for l in h.splitlines()[1:] if l.startswith("+")]
                    if not any(COMMENT.search(l) for l in added):
                        bad.append("%s: %s %s" % (os.path.basename(patch), name, h.splitlines()[0]))
        self.assertFalse(bad, "%d hunk(s) without a chroma comment:\n" % len(bad) + "\n".join(bad[:20]))

    def test_no_whole_file_deletions(self):
        for patch in self.patches:
            for name, block in file_blocks(patch):
                self.assertNotRegex(block, r"(?m)^deleted file mode", "%s deletes %s; make it a comment-only stub"
                                    % (os.path.basename(patch), name))

    def test_no_binary_patches(self):
        for patch in self.patches:
            for name, block in file_blocks(patch):
                self.assertNotIn("GIT binary patch", block, "%s: %s" % (os.path.basename(patch), name))

    def test_v28_notice_lines_replaced_one_for_one(self):
        # Each v28 hunk removes exactly one notice line and puts the comment in its place, nothing else.
        for name, block in file_blocks(os.path.join(PATCHES, "prebuilts-vndk-v28.diff")):
            for h in hunks(block):
                body = h.splitlines()[1:]
                removed = [l for l in body if l.startswith("-")]
                added = [l for l in body if l.startswith("+")]
                self.assertEqual(len(removed), 1, h.splitlines()[0])
                self.assertRegex(removed[0], r"^-\s*notice: ")
                self.assertEqual(added, ["+    // chroma: Soong 16 has no 'notice' property "
                                         "(the v28 snapshot's notice line was here)"], name)


if __name__ == "__main__":
    unittest.main()
