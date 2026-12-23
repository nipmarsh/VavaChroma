"""Voice typing's languages: the download list, the hand-over to the speech app, the archive reader (run with javac on
the host; on the real archives too when CHROMA_SPEECH_ARCHIVES names their folder)."""
import io, os, re, shutil, subprocess, tarfile, tempfile, unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
APPS = os.path.join(ROOT, "tools/aosp/device/chroma/apps")
CORE = os.path.join(APPS, "Prism/core/org/prism/projector/core/SpeechLanguages.java")
SPEECH = os.path.join(APPS, "PrismSpeech/src/org/prism/speech")
FILES = {"encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"}
PHRASES = {"encoder_model.ort", "decoder_model_merged.ort", "tokens.txt"}
ROW = r'new Language\("(\w\w)", (?:KROKO \+ )?"([\w.-]+)", (\d+), (\d+),\s+"([0-9a-f]{64})"\)'
MAIN = """package org.prism.speech;
import java.io.*;
public class Main { public static void main(String[] a) throws Exception {
  TarFiles.read(new BufferedInputStream(new FileInputStream(a[0])),
      n -> LanguageFiles.file(n) == null ? null : new FileOutputStream(new File(a[1], LanguageFiles.file(n)))); } }"""


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


class Languages(unittest.TestCase):
    def test_list(self):
        rows = re.findall(ROW, read(CORE))
        self.assertEqual([r[0] for r in rows], ["en", "de", "fr", "es", "ja", "ru", "zh"])
        self.assertEqual(len({r[4] for r in rows}), 7)
        self.assertEqual(len({r[1] for r in rows}), 7)
        g = read(os.path.join(APPS, "Prism/src/org/prism/projector/GeneralActivity.java"))
        for r in rows:
            self.assertIn('case "%s": return getText(R.string.general_lang_' % r[0], g)
        self.assertIn('"https://github.com/k2-fsa/sherpa-onnx/releases/download/', read(CORE))

    def test_same_setting_in_both_apps(self):
        for p in (CORE, os.path.join(SPEECH, "Models.java")):
            self.assertIn('"prism_dictation_language"', read(p))

    def test_speech_app_has_no_internet_and_a_guarded_door(self):
        m = read(os.path.join(APPS, "PrismSpeech/AndroidManifest.xml"))
        self.assertNotIn("android.permission.INTERNET", m)
        self.assertNotIn("sharedUserId", m)
        self.assertRegex(m, r'permission\.LANGUAGES" android:protectionLevel="signature"')
        self.assertRegex(m, r'<provider[^>]*android:permission="org.prism.speech.permission.LANGUAGES"')
        self.assertIn("enforceCallingPermission", read(os.path.join(SPEECH, "LanguageProvider.java")))

    def test_memory_is_given_back(self):
        app, d = read(os.path.join(SPEECH, "SpeechApp.java")), read(os.path.join(SPEECH, "Dictation.java"))
        self.assertIn('"com.android.inputmethod.leanback.action.IME_OPEN"', app)
        self.assertIn("h.post(() -> Models.sync(this));", app)          # nothing loaded at startup
        self.assertIn("ENGINE.schedule(Dictation::drop, IDLE_MINUTES", d)

    def test_checked_before_it_is_installed(self):
        s = read(os.path.join(APPS, "Prism/src/org/prism/projector/SpeechDownloads.java"))
        self.assertLess(s.index("l.sha256.contentEquals"), s.index('"install"'))

    def test_texts_and_credits_in_every_language(self):
        res = os.path.join(APPS, "Prism/res")
        dirs = [d for d in os.listdir(res) if d == "values" or os.path.exists(os.path.join(res, d, "strings_general.xml"))]
        self.assertEqual(len(dirs), 10)
        for d in dirs:
            g, a = read(os.path.join(res, d, "strings_general.xml")), read(os.path.join(res, d, "strings_about.xml"))
            for n in ("", "_get", "_installing", "_failed", "_space"):
                self.assertEqual(g.count('"general_dictation%s"' % n), 1, d)
            for w in ("sherpa-onnx", "ONNX Runtime", "Kroko-ASR", "Banafo", "Vosk", "Powered by Moonshine AI"):
                self.assertIn(w, a, d)


@unittest.skipUnless(shutil.which("javac") and shutil.which("java"), "no java")
class Archive(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t = tempfile.mkdtemp()
        cls.addClassCleanup(shutil.rmtree, cls.t)
        main = os.path.join(cls.t, "Main.java")
        with open(main, "w") as f:
            f.write(MAIN)
        subprocess.run(["javac", "-d", cls.t, os.path.join(SPEECH, "TarFiles.java"),
                        os.path.join(SPEECH, "LanguageFiles.java"), main], check=True)

    def unpack(self, tar):
        out = tempfile.mkdtemp(dir=self.t)
        r = subprocess.run(["java", "-cp", self.t, "org.prism.speech.Main", tar, out], capture_output=True, text=True)
        return r, out

    def make(self, sizes):
        p = tempfile.mkstemp(dir=self.t)[1]
        with tarfile.open(p, "w", format=tarfile.GNU_FORMAT) as t:
            d = tarfile.TarInfo("x-kroko"); d.type = tarfile.DIRTYPE; t.addfile(d)
            for n, s in sizes.items():
                i = tarfile.TarInfo("x-kroko/" + n); i.size = s; t.addfile(i, io.BytesIO(n[:1].encode() * s))
        return p

    def test_sizes_around_a_block(self):
        sizes = {"encoder.int8.onnx": 200000, "README.md": 55, "decoder.onnx": 512, "joiner.onnx": 513, "tokens.txt": 0}
        r, out = self.unpack(self.make(sizes))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual({f: os.path.getsize(os.path.join(out, f)) for f in os.listdir(out)},
                         {k.replace(".int8", ""): v for k, v in sizes.items() if k != "README.md"})
        self.assertEqual(read(os.path.join(out, "joiner.onnx")), "j" * 513)

    def test_cut_short_fails(self):
        p = self.make({"encoder.onnx": 5000})
        with open(p, "r+b") as f:
            f.truncate(3000)
        r, _ = self.unpack(p)
        self.assertNotEqual(r.returncode, 0)
        self.assertIn("cut short", r.stderr)

    @unittest.skipUnless(os.environ.get("CHROMA_SPEECH_ARCHIVES"), "CHROMA_SPEECH_ARCHIVES not set")
    def test_real_archives(self):
        d = os.environ["CHROMA_SPEECH_ARCHIVES"]
        known = [r for r in re.findall(ROW, read(CORE))]
        for f in os.listdir(d):
            code, _, size, unpacked, sha = next(r for r in known if f.endswith(r[1] + ".tar.bz2"))
            path, tar = os.path.join(d, f), os.path.join(self.t, code)
            self.assertEqual(os.path.getsize(path), int(size))
            self.assertEqual(subprocess.check_output(["shasum", "-a", "256", path], text=True).split()[0], sha)
            with open(tar, "wb") as o:
                subprocess.run(["bzcat", path], stdout=o, check=True)
            r, out = self.unpack(tar)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertIn(set(os.listdir(out)), (FILES, PHRASES))
            self.assertLessEqual(sum(os.path.getsize(os.path.join(out, x)) for x in os.listdir(out)), int(unpacked), code)


if __name__ == "__main__":
    unittest.main()
