"""Prism fix wave after the static UI audit (2026-12-19, .superpowers/sdd/release-prep/ui-static-audit.md).

Source rules for the behaviour fixes whose logic sits in Android code (the decisions themselves are JUnit-tested in
core: CardBack, HookGate, OneOverlay.hideAll/uncover, AudioSession.focusOnReturn, BluetoothDeviceSession
.declineOnClose). Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools.tests.test_prism_fix_wave -v
"""
import os
import re
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import PRISM, RES, SRC, read, strings  # noqa: E402
from tools.tests.test_prism_one_panel import body, src  # noqa: E402

MANIFEST = os.path.join(PRISM, "AndroidManifest.xml")


def all_strings(folder):
    out = {}
    for f in os.listdir(os.path.join(RES, folder)):
        if f.endswith(".xml"):
            out.update(strings(os.path.join(RES, folder, f)))
    return out


class TestEntriesGated(unittest.TestCase):
    """S5: the *Hook aliases and StatusActivity stay, but a release (user) build refuses them."""

    def test_app_refuses_before_on_create(self):
        app = src("PrismApp")
        pre = body(app, r"public void onActivityPreCreated\(Activity a, Bundle b\)\s*")
        self.assertIn("HookGate.refuse(name, debuggable())", pre)
        self.assertIn("a.setIntent(new Intent(a, a.getClass()))", pre)   # no alias, no extra left to read
        self.assertIn("a.finish()", pre)
        self.assertIn('"1".equals(SystemProperties.get("ro.debuggable"', src("OtaStore"))

    def test_status_screen_refuses(self):
        create = body(src("StatusActivity"), r"protected void onCreate\(Bundle b\)\s*")
        self.assertLess(create.index("PrismApp.debuggable()"), create.index("HardwareGuard.get("))

    def test_hook_aliases_are_named_hook(self):
        # HookGate keys on the name: every test alias ends in Hook (29 at the audit); production code never starts one
        hooks = [h for h in re.findall(r'activity-alias android:name="\.(\w+)"', read(MANIFEST)) if h.endswith("Hook")]
        self.assertGreaterEqual(len(hooks), 29)
        for f in os.listdir(SRC):
            if f.endswith(".java"):
                for h in hooks:
                    self.assertNotRegex(read(os.path.join(SRC, f)), r"setClassName\([^)]*%s|\.%s\.class" % (h, h), f)


class FilesCards(unittest.TestCase):
    """S6, S7, S13: Files cards hide the page, Cancel/Back returns to the Delete row, no card traps the remote."""

    def setUp(self):
        self.menu = src("FilesMenu")

    def test_card_hides_the_page_and_shows_it_back(self):
        card = body(self.menu, r"abstract static class Card\s*")
        ctor = body(card, r"Card\(FrameLayout root, int width\)\s*")
        self.assertLess(ctor.index("cover.hideChildren(root)"), ctor.index("root.addView("))
        self.assertIn("cover.show()", body(card, r"void dismiss\(\)\s*"))

    def test_delete_cancel_reopens_the_menu_at_delete(self):
        b = src("FilesBrowser")
        ask = body(b, r"private void askDelete\(final Item it\)\s*")
        self.assertIn("menu.openAtDelete()", ask)
        self.assertIn("deleteRow = host.hasItem() ? rowViews.size() : -1;", self.menu)
        at = body(self.menu, r"void openAtDelete\(\)\s*")
        self.assertIn("focusRow(deleteRow, 1)", at)

    def test_copy_card_back(self):
        copy = body(self.menu, r"static final class CopyCard extends Card\s*")
        key = body(copy, r"boolean onKey\(KeyEvent e\)\s*")
        self.assertIn("KeyEvent.KEYCODE_BACK", key)
        self.assertIn("CardBack.copy(FileCopyService.running, stopSent)", key)
        self.assertIn("onBack.run()", key)
        act = src("FilesActivity")
        self.assertIn("closeCopyCard();", body(act, r"private void showCopyCard\(boolean move\)\s*"))
        resume = body(act, r"protected void onResume\(\)\s*")
        self.assertIn("CardBack.staleCopyCard(", resume)
        self.assertIn("if (copyCardClosed) return;", body(act, r"private void onProgress\(Intent i\)\s*"))

    def test_deleting_card_has_a_late_escape(self):
        busy = body(self.menu, r"static final class Busy extends Card\s*")
        self.assertIn("CardBack.busy(shownAt", busy)
        self.assertIn("if (a.card == busy) a.showCard(null);", src("FilesBrowser"))


class MediaMenusReturnToTheirRow(unittest.TestCase):
    """S8, S9, S10: Back/Cancel on a card or child screen opened from a media menu reopens it on the same row."""

    def test_photo_delete_cancel(self):
        v = src("PhotoViewerActivity")
        cancel = body(v, r"private void cancelDelete\(\)\s*")
        self.assertIn("menu.openAtDelete()", cancel)
        key = body(v, r"private boolean deleteKey\(KeyEvent e\)\s*")
        self.assertEqual(key.count("cancelDelete()"), 2)       # Back/Menu and the Cancel button
        self.assertIn("deleteRow = rows.size();", src("PhotoMenu"))

    def test_video_menu_rows_in_id_order(self):
        main = body(src("VideoMenu"), r"private void showMain\(\)\s*")
        ids = re.findall(r"addRow\((I_[A-Z]+),", main)
        self.assertEqual(ids, ["I_IMAGE", "I_AUDIO", "I_RATIO", "I_ZOOM", "I_CC", "I_TRACK", "I_SPEED", "I_LOOP",
                               "I_AB", "I_JUMP", "I_INFO"])                    # openAt(id) focuses row id - 1
        values = dict(re.findall(r"(I_[A-Z]+) = (\d+)", src("VideoMenu")))
        self.assertEqual([int(values[i]) for i in ids], list(range(1, 12)))

    def test_video_jump_back(self):
        jump = body(src("VideoPlayerActivity"), r"void openJump\(\)\s*")
        self.assertIn("menu.openAt(VideoMenu.I_JUMP)", jump)

    def test_video_image_and_audio_mode_return(self):
        v = src("VideoPlayerActivity")
        self.assertIn("menuReturn = VideoMenu.I_IMAGE;", body(v, r"void openImageMode\(\)\s*"))
        self.assertIn("menuReturn = VideoMenu.I_AUDIO;", body(v, r"void openAudioMode\(\)\s*"))
        self.assertIn("menu.openAt(r)", body(v, r"protected void onResume\(\)\s*"))
        self.assertIn("menuReturn = 0;", body(v, r"protected void onStop\(\)\s*"))

    def test_music_audio_mode_return(self):
        m = src("MusicPlayerActivity")
        self.assertIn("menuReturn = true;", body(m, r"void openAudioMode\(\)\s*"))
        resume = body(m, r"protected void onResume\(\)\s*")
        self.assertLess(resume.index("menu.open()"), resume.index("refocus()"))

    def test_video_error_card_alone(self):
        self.assertIn("closeForMenu();", body(src("VideoPlayerActivity"), r"private void showError\(\)\s*"))


class OverEverything(unittest.TestCase):
    """S11 / S12: windows over everything. The countdown hides every Prism panel; the OTA notice is a toast."""

    def test_countdown_hides_and_restores_the_panels(self):
        o = src("ShutdownCountdownOverlay")
        show = body(o, r"boolean show\(\)\s*")
        self.assertLess(show.index("wm.addView(root, lp)"), show.index("PrismApp.overAll(context, true)"))
        self.assertIn("PrismApp.overAll(context, false)", body(o, r"private void remove\(\)\s*"))
        app = src("PrismApp")
        self.assertIn("one.hideAll()", app)
        self.assertIn("one.uncover()", app)

    def test_only_known_system_windows(self):
        found = sorted(f for f in os.listdir(SRC) if f.endswith(".java")
                       and "TYPE_APPLICATION_OVERLAY" in read(os.path.join(SRC, f)))
        self.assertEqual(found, ["BootCoolCard.java", "OtaResultNoticeJob.java", "ShutdownCountdownOverlay.java"])
        self.assertIn("FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE", src("BootCoolCard"))
        self.assertIn("It is a toast, not a panel", src("OtaResultNoticeJob"))
        self.assertIn("FLAG_NOT_FOCUSABLE", src("OtaResultNoticeJob"))


class FocusRestore(unittest.TestCase):
    """S14, S15, N8, N9: the focus never ends nowhere."""

    def test_release_notes_close(self):
        close = body(src("AboutUpdateActivity"), r"private void closeNotes\(\)\s*")
        self.assertIn("buttons.getChildAt(0).requestFocus()", close)

    def test_wifi_off_elsewhere(self):
        rb = body(src("NetworkWifiActivity"), r"private void rebuild\(\)\s*")
        off = rb[:rb.index("return;")]
        self.assertIn("sw.requestFocus()", off)

    def test_audio_greyed_row(self):
        self.assertIn("AudioSession.focusOnReturn(lastIndex, on)", src("AudioActivity"))

    def test_child_cover_on_resume(self):
        cc = body(src("Ui"), r"static final class ChildCover\s*")
        self.assertIn("onActivityPostResumed", cc)
        self.assertIn("a.hasWindowFocus()", cc)


class BluetoothPairing(unittest.TestCase):
    """S16, N10: an unanswered pairing request is declined; no crash without BLUETOOTH_CONNECT."""

    def test_decline_on_every_close(self):
        p = src("BluetoothPairingActivity")
        fin = body(p, r"public void finish\(\)\s*")
        self.assertIn("BluetoothDeviceSession.declineOnClose(shown, answered, ended)", fin)
        self.assertIn("BluetoothCalls.cancelBondProcess(device)", fin)
        self.assertIn("answered = true;", p)
        self.assertGreaterEqual(p.count("ended = true;"), 2)
        self.assertIn("catch (SecurityException e)", p)
        self.assertIn("catch (SecurityException e)", src("BluetoothDevicesActivity"))

    def test_inputs_without_tv_service(self):
        create = body(src("InputsActivity"), r"protected void onCreate\(Bundle b\)\s*")
        self.assertIn("if (tim == null)", create)


class Translations(unittest.TestCase):
    """S1-S4, N1-N3: English leftovers gone; one register per language."""

    def test_fixed_words(self):
        es, de, it = all_strings("values-es"), all_strings("values-de"), all_strings("values-it")
        self.assertEqual(es["network_saved"], "Guardada")
        self.assertEqual(es["network_save"], "Guardar")
        self.assertEqual(de["network_saved"], "Gespeichert")
        self.assertEqual(it["audio_device_headphone"], "Cuffie")
        for k in ("keystone_reset", "audio_reset", "image_reset"):
            self.assertEqual(es[k], "Restablecer", k)
        self.assertIn("Restablecer", es["about_help_a2"])
        self.assertNotIn("Reset", es["about_help_a2"])

    def test_german_sie(self):
        for k, v in all_strings("values-de").items():
            self.assertNotRegex(v, r"\b(du|Du|dein\w*|Dein\w*|dich|dir)\b", k)

    def test_spanish_usted(self):
        tu = r"\b(tú|tu|tus|puedes|Abre|Elige|Pulsa|Usa|Ve|Mantén|Comprueba|Inténtalo|Reinicia|encontrarás|instalas" \
             r"|consulta|hiciste|contactes)\b"
        for k, v in all_strings("values-es").items():
            self.assertNotRegex(v, tu, k)

    def test_portuguese_european(self):
        for k, v in all_strings("values-pt").items():
            self.assertNotRegex(v, r"\b(Você|você|seus apps|arquivo|aplicativo\w*|usuário)\b", k)


class RowLabels(unittest.TestCase):
    def test_long_labels_end_with_an_ellipsis(self):
        ui = src("Ui")
        self.assertEqual(ui.count("setEllipsize(android.text.TextUtils.TruncateAt.END)"), 3)


if __name__ == "__main__":
    unittest.main()
