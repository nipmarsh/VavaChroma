"""Prism Help animations (tools/make-help-anims.swift): every storyboard answer has its clip or is in TODO.md, every
clip is small, silent (no audio track at all), baseline H.264, and every picture in tools/help-anims/shots has a
reviewed privacy entry in masks.json. Nothing touches the projector."""
import glob
import json
import os
import re
import struct
import unittest

TOOLS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
ANIMS = os.path.join(TOOLS, "help-anims")
RAW = os.path.join(TOOLS, "aosp", "device", "chroma", "apps", "Prism", "res", "raw")
STRINGS = os.path.join(TOOLS, "aosp", "device", "chroma", "apps", "Prism", "res", "values", "strings_about.xml")


def boxes(data, start=0, end=None):
    """(type, payload start, payload end) of the MP4 boxes in data[start:end]."""
    end = len(data) if end is None else end
    i = start
    while i + 8 <= end:
        size, kind = struct.unpack(">I4s", data[i:i + 8])
        head = 8
        if size == 1:
            size = struct.unpack(">Q", data[i + 8:i + 16])[0]
            head = 16
        elif size == 0:
            size = end - i
        if size < head or i + size > end:
            raise ValueError("broken box %r at %d" % (kind, i))
        yield kind.decode("latin-1"), i + head, i + size
        i += size


def child(data, start, end, kind):
    return [(s, e) for k, s, e in boxes(data, start, end) if k == kind]


def read(path, mode="r"):
    with open(path, mode) as f:
        return f.read()


def tracks(data):
    """Handler type and, for video, the avcC profile of each track."""
    out = []
    for ms, me in child(data, 0, None, "moov"):
        for ts, te in child(data, ms, me, "trak"):
            for ds, de in child(data, ts, te, "mdia"):
                handler = None
                for hs, he in child(data, ds, de, "hdlr"):
                    handler = data[hs + 8:hs + 12].decode("latin-1")     # version/flags, pre_defined, handler
                profile = None
                m = re.search(b"avcC", data[ds:de])
                if m:
                    profile = data[ds + m.end() + 1]                     # configurationVersion, then AVCProfileIndication
                out.append((handler, profile))
    return out


class HelpAnims(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.board = json.loads(read(os.path.join(ANIMS, "storyboards.json")))
        cls.todo = read(os.path.join(ANIMS, "TODO.md"))
        cls.masks = json.loads(read(os.path.join(ANIMS, "masks.json")))["shots"]

    def clip(self, aid):
        return os.path.join(RAW, "help_%s.mp4" % aid)

    def test_answers_match_the_help_strings(self):
        ids = [a["id"] for a in self.board["answers"]]
        answers = re.findall(r'name="about_help_(a\d+)"', read(STRINGS))
        self.assertEqual(sorted(ids), sorted(answers))

    def test_every_answer_has_its_clip_or_is_in_todo(self):
        for a in self.board["answers"]:
            aid = a["id"]
            if not os.path.exists(self.clip(aid)):
                self.assertRegex(self.todo, r"\*\*%s\*\*: no clip" % aid, "%s: no clip and not in TODO.md" % aid)

    def test_answers_with_steps_and_no_todo_have_their_clip(self):
        # a10 (the drawn projector: power button held, USB stick plugged) and every answer without a todo note
        for a in self.board["answers"]:
            if a["steps"] and not a.get("todo"):
                self.assertTrue(os.path.exists(self.clip(a["id"])), "%s: storyboard has steps but no clip" % a["id"])
        a10 = next(a for a in self.board["answers"] if a["id"] == "a10")
        self.assertEqual(a10.get("scene"), "projector")
        self.assertTrue(os.path.exists(self.clip("a10")), "a10: no clip")

    def test_no_stray_clips(self):
        ids = {a["id"] for a in self.board["answers"]}
        for f in glob.glob(os.path.join(RAW, "help_*.mp4")):
            self.assertIn(re.match(r"help_(.*)\.mp4$", os.path.basename(f)).group(1), ids, f)
            self.assertRegex(os.path.basename(f), r"^[a-z0-9_]+\.mp4$")        # res/raw name rule

    def test_res_raw_holds_only_valid_resource_names(self):
        # aapt2: lowercase letters, digits and _ then one extension (no render side files such as .mp4.sb-*)
        for name in os.listdir(RAW):
            self.assertRegex(name, r"^[a-z0-9_]+\.[a-z0-9]+$", "res/raw/%s is not a valid resource file name" % name)

    def test_clips_are_small_silent_baseline_video(self):
        limit = self.board["max_bytes"]
        clips = glob.glob(os.path.join(RAW, "help_*.mp4"))
        self.assertTrue(clips, "no clip rendered")
        for f in clips:
            self.assertLessEqual(os.path.getsize(f), limit, f)
            data = read(f, "rb")
            self.assertEqual(data[4:8], b"ftyp", f)
            t = tracks(data)
            self.assertEqual([h for h, _ in t], ["vide"], "%s: tracks %r (must be one video track, no sound)" % (f, t))
            self.assertEqual(t[0][1], 66, "%s: H.264 profile %r, want Baseline (66)" % (f, t[0][1]))
            kinds = [k for k, _, _ in boxes(data)]
            self.assertLess(kinds.index("moov"), kinds.index("mdat"), "%s: moov after mdat (not fast-start)" % f)

    def test_every_shot_has_a_reviewed_privacy_entry(self):
        shots = glob.glob(os.path.join(ANIMS, "shots", "*.png"))
        self.assertTrue(shots)
        for f in shots:
            name = os.path.basename(f)
            self.assertIn(name, self.masks, "%s has no privacy entry in masks.json" % name)
            e = self.masks[name]
            self.assertTrue(e.get("reviewed", "").strip(), "%s: privacy entry not reviewed" % name)
            for m in e.get("masks", []):
                self.assertEqual(len(m), 4, "%s: mask %r is not [x, y, w, h]" % (name, m))

    def test_storyboard_shots_without_picture_are_in_todo(self):
        for a in self.board["answers"]:
            for s in a["steps"]:
                shot = s.get("shot")
                if shot and not os.path.exists(os.path.join(ANIMS, "shots", shot)):
                    self.assertIn("`%s`" % shot, self.todo, "%s: %s neither captured nor in TODO.md" % (a["id"], shot))


if __name__ == "__main__":
    unittest.main()
