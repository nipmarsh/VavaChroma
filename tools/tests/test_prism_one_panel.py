"""One Prism panel on screen at a time, inside a screen too (user rule, seen on the projector 2026-12-19: the factory
reset's confirm card and cooling card showed at the left while General's list stayed at the right).

A card, dialog or page shown over a screen's panel hides that panel completely (Ui.Cover: INVISIBLE, not only
focus-blocked); when the card goes, the panel comes back with the row that had the focus (Ui.Cover.show, the
technique of Ui.reveal). Host-only: reads the tree, never touches the projector. Run:
    python3 -m unittest tools.tests.test_prism_one_panel -v
"""
import os
import re
import unittest

import sys  # noqa: E402
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
from tools.tests.test_ota_texts import SRC, read


def src(name):
    return read(os.path.join(SRC, name + ".java"))


def body(text, signature):
    """The body of the first method / class whose header matches the regex {@code signature} (brace matched)."""
    m = re.search(signature, text)
    if not m:
        raise AssertionError("not found: " + signature)
    start = text.index("{", m.start())
    depth = 0
    for i in range(start, len(text)):
        if text[i] == "{":
            depth += 1
        elif text[i] == "}":
            depth -= 1
            if depth == 0:
                return text[start:i + 1]
    raise AssertionError("unbalanced: " + signature)


class CoverHelper(unittest.TestCase):
    def test_ui_has_the_cover(self):
        cover = body(src("Ui"), r"static final class Cover\s*")
        hide = body(cover, r"void hide\(View\.\.\. views\)\s*")
        self.assertIn("View.INVISIBLE", hide)
        self.assertIn("findFocus()", hide)          # the row focused before, remembered once
        self.assertRegex(cover, r"void hideChildren\(ViewGroup \w+\)")
        show = body(cover, r"void show\(\)\s*")
        self.assertIn("View.VISIBLE", show)
        self.assertIn("FOCUS_BLOCK_DESCENDANTS", show)   # no auto-focus of row 0 while turning visible
        self.assertIn("requestFocus()", show)


class GeneralFactoryCards(unittest.TestCase):
    """Confirm, cooling, refusal / failure and update-in-progress cards: General's list hidden meanwhile."""

    def setUp(self):
        self.f = src("GeneralFactory")

    def test_every_card_hides_the_list(self):
        card = body(self.f, r"private void card\([^)]*\)\s*")
        self.assertRegex(card, r"cover\.hide\(under\)")
        # hidden before the card is added (the focused row is remembered before the card takes the focus)
        self.assertLess(card.index("cover.hide(under)"), card.index("content.addView("))

    def test_dismiss_shows_the_list_with_the_row_focused(self):
        d = body(self.f, r"void dismiss\(\)\s*")
        self.assertIn("cover.show()", d)
        # focusability back first, so the remembered row can take the focus
        self.assertLess(d.index("FOCUS_AFTER_DESCENDANTS"), d.index("cover.show()"))

    def test_cooling_keeps_the_list_hidden(self):
        # removeCard (the cooling screen took the progress card's place) must not bring the list back
        self.assertNotIn("cover.show", body(self.f, r"private void removeCard\(\)\s*"))
        self.assertRegex(self.f, r"boolean back\(\) \{\s+if \(busy\) return true;")

    def test_refusal_and_failure_go_through_a_card(self):
        self.assertIn("message(", body(self.f, r"private void done\([^)]*\)\s*"))
        self.assertIn("message(R.string.general_factory_refused_update)", body(self.f, r"void open\(ViewGroup under\)\s*"))

    def test_general_activity_passes_its_whole_panel(self):
        self.assertIn("factory.open(panel.root)", src("GeneralActivity"))


class CoolingScreen(unittest.TestCase):
    def test_cooling_hides_the_rest_of_the_screen(self):
        g = src("CoolDownGate")
        show = body(g, r"private void show\(\)\s*")
        self.assertIn("cover.hideChildren(content)", show)
        self.assertLess(show.index("cover.hideChildren(content)"), show.index("content.addView("))
        hide = body(g, r"private void hide\(\)\s*")
        self.assertIn("cover.show()", hide)
        self.assertLess(hide.index("setDescendantFocusability(focusBefore"), hide.index("cover.show()"))


class OtherScreens(unittest.TestCase):
    def test_network_confirm(self):
        n = src("NetworkActivity")
        show = body(n, r"static Confirm show\([^)]*\)\s*")
        self.assertIn("cover.hide(under)", show)
        self.assertLess(show.index("cover.hide(under)"), show.index("content.addView("))
        d = body(n, r"void dismiss\(\)\s*")
        self.assertLess(d.index("FOCUS_AFTER_DESCENDANTS"), d.index("cover.show()"))

    def test_image_reset_confirm(self):
        i = src("ImageActivity")
        o = body(i, r"private void openConfirm\(int kind\)\s*")
        self.assertIn("confirmCover.hideChildren(shown)", o)
        self.assertLess(o.index("confirmCover.hideChildren(shown)"), o.index("ImageUi.confirm("))
        self.assertIn("confirmCover.show()", body(i, r"private void closeConfirm\(\)\s*"))

    def test_update_release_notes(self):
        u = src("AboutUpdateActivity")
        self.assertIn("notesCover.hide(panel.box)", body(u, r"private void showNotes\([^)]*\)\s*"))
        self.assertIn("notesCover.show()", body(u, r"private void closeNotes\(\)\s*"))
        self.assertIn("p.box = panel;", body(src("Ui"), r"static Panel sidePanel\([^)]*\)\s*"))

    def test_bluetooth_device_dialog(self):
        b = src("BluetoothDevicesActivity")
        d = body(b, r"Dialog\(BluetoothDevice d, int type\)\s*")
        self.assertIn("cover.hide(page)", d)
        self.assertLess(d.index("cover.hide(page)"), d.index("root.addView(layout.root"))
        self.assertIn("cover.show()", body(b, r"void close\(boolean animate\)\s*"))

    def test_setup_network_choice(self):
        s = src("SetupNetworkStep")
        c = body(s, r"void choice\([^)]*\)\s*")
        self.assertIn("choiceCover.hide(", c)
        self.assertLess(c.index("choiceCover.hide("), c.index("page.addView(d"))
        self.assertIn("choiceCover.show()", body(s, r"void closeChoice\(\)\s*"))

    def test_audio_reset_confirm_still_hides(self):
        a = src("AudioActivity")
        self.assertIn("sideView().setVisibility(View.INVISIBLE)", body(a, r"private void showConfirm\(\)\s*"))


class NoBlockWithoutHide(unittest.TestCase):
    """Every place that blocks a panel's focus for a card on top also hides it (the old pattern left it drawn)."""

    # files whose FOCUS_BLOCK_DESCENDANTS is not a card over a visible panel
    ALLOWED = {
        "Ui.java": "Ui.reveal / Ui.Cover block auto-focus while turning a hidden panel visible again",
        "AboutHelpActivity.java": "the Help answer is an opaque full-screen page over the list (nothing shows through)",
        "StatusActivity.java": "a read-only scroll that must not take the focus, no card",
    }
    HIDE = re.compile(r"[Cc]over\.hide|\.setVisibility\(View\.INVISIBLE\)")

    def test_block_comes_with_hide(self):
        bad = []
        for f in sorted(os.listdir(SRC)):
            if not f.endswith(".java") or f in self.ALLOWED:
                continue
            lines = read(os.path.join(SRC, f)).split("\n")
            for n, line in enumerate(lines):
                if "FOCUS_BLOCK_DESCENDANTS" not in line:
                    continue
                window = "\n".join(lines[max(0, n - 12):n + 13])
                if not self.HIDE.search(window):
                    bad.append("%s:%d" % (f, n + 1))
        self.assertEqual(bad, [], "a panel blocked for a card but left visible")



class KeyModalCards(unittest.TestCase):
    """Cards made modal by dispatchKeyEvent (not FOCUS_BLOCK_DESCENDANTS) and windows over everything (audit S12)."""

    def test_files_cards_hide_the_page(self):
        card = body(src("FilesMenu"), r"abstract static class Card\s*")
        self.assertIn("cover.hideChildren(root)", card)
        self.assertIn("cover.show()", body(card, r"void dismiss\(\)\s*"))

    def test_photo_delete_card_comes_from_a_closed_menu(self):
        m = src("PhotoMenu")
        self.assertRegex(m, r"addRow\(I_DELETE,[^\n]*\n\s+close\(\);\n\s+host\.askDelete\(\);")

    def test_jump_card_comes_from_a_closed_menu(self):
        self.assertRegex(src("VideoMenu"), r"close\(\);\n\s+a\.openJump\(\);")

    def test_video_error_card_hides_the_bar(self):
        e = body(src("VideoPlayerActivity"), r"private void showError\(\)\s*")
        self.assertIn("menu.close()", e)
        self.assertIn("closeForMenu();", e)
        self.assertIn("setBarVisible(false)", body(src("VideoPlayerActivity"), r"private void closeForMenu\(\)\s*"))

    def test_window_manager_overlays(self):
        found = sorted(f for f in os.listdir(SRC) if f.endswith(".java")
                       and "TYPE_APPLICATION_OVERLAY" in read(os.path.join(SRC, f)))
        # the countdown hides every Prism panel while it shows; the OTA notice is a non-focusable toast (ruling)
        self.assertEqual(found, ["BootCoolCard.java", "OtaResultNoticeJob.java", "ShutdownCountdownOverlay.java"])
        # the card while the fans cool the projector after an update takes no key, and goes while any of the others is up
        self.assertIn("FLAG_NOT_FOCUSABLE", src("BootCoolCard"))
        for other, who in (("OtaFinishActivity", "finish"), ("OtaResultNoticeJob", "notice"), ("PrismApp", "countdown")):
            self.assertIn('BootCoolCard.aside("%s", ' % who, src(other))
        self.assertIn("PrismApp.overAll(context, true)", src("ShutdownCountdownOverlay"))


if __name__ == "__main__":
    unittest.main()
