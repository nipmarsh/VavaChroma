#!/usr/bin/env python3
"""Turns the VAVA files of a stock Android 9 VAVA Chroma into the prebuilts the Android 13 build uses.

VAVA's apps and libraries are proprietary: the repository does not hold them, each user takes them from
their own projector (tools/aosp/extract-vava.sh does the copying, then runs this).

  prepare-vava.py --list                 the files needed, as paths inside the projector's /system
  prepare-vava.py STAGE                  STAGE holds those files at the same paths (STAGE/app/..., ...);
                                         writes device/chroma/prebuilt/{vava9,app,framework,lib}/

Changes made on the way (everything else is copied unchanged):
  - vendor.smc.hardware.*@1.0.so: their dependency libhidltransport.so (gone in Android 13) is renamed
    to libchroma_hidlp9.so, our shim (prebuilt/lib/shim.c) that provides the one symbol they need.
  - SmcService.apk: one call that lists /storage (refused on Android 13, crashed the fan service) is
    removed from classes.dex; the build signs it with the platform key.
  - GFSettings, GFBootWizard, AutoPair, ProjectorSettings, EAirPlay: patched later, at each build, by
    patch-vava-apks.sh.
Aptoide TV is not VAVA's: it is downloaded from Aptoide (official build), checked against its sha256.
"""
import hashlib, os, shutil, struct, sys, urllib.request, zipfile, zlib

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.environ.get("CHROMA_PREBUILT_OUT", os.path.join(HERE, "device/chroma/prebuilt"))

APPS = ("A2dpSinkPlayer AIPQDisplay AVS AppStore Arbitratorservice AutoPair BootVideo EAirPlay EDLNA "
        "EShareServer GFBootWizard GFSettings HotKeyDispatcher Launcher LiveTV LiveTVSetupWizard MLocalMM2 "
        "MtkNetworkMonitorService MtkTvInput MultiMediaPlayer PowerMenu ProjectorSettings RCVoiceDemo "
        "VendorDisclaimer WFDSinkTest XMExplorer XMGallery XMMusicPlayer XMVideoPlayer moffice").split()
APP_DIRS = ["app", "priv-app", "product/app", "product/priv-app"]
SOUNDS = "error scroll_down scroll_left scroll_right scroll_up select".split()
VNDK28 = ("android.hardware.media.omx@1.0 libmedia_omx libstagefright_bufferqueue_helper "
          "libstagefright_foundation libstagefright_omx libstagefright_omx_utils libstagefright_xmlparser").split()
SMC_LIBS = [f"lib{n}manager_{k}" for n in ("fan", "keytouch", "led", "light", "motor", "projector")
            for k in ("hidl", "jni")] + ["libserialmanager_jni", "libsmcmanager_jni"]
HIDL = [f"vendor.smc.hardware.{n}@1.0" for n in ("fan", "keytouch", "led", "light", "motor", "projector")]

# (path in /system, destination under prebuilt/)
FILES = [
    ("media/bootanimation.zip", "vava9/bootanimation.zip"),
    ("ecloud/eeshare_settings.xml", "vava9/ecloud/eeshare_settings.xml"),
    ("ecloud/ecloud.user.sn", "vava9/ecloud/ecloud.user.sn"),
    ("product/framework/com.smc.android.jar", "app/com.smc.android.jar"),
    ("priv-app/SmcService/SmcService.apk", "app/SmcService.apk"),
    ("product/framework/com.mstar.android.jar", "framework/com.mstar.android.jar"),
    ("framework/com.mediatek.PhotoRender.jar", "framework/com.mediatek.PhotoRender.jar"),
    ("framework/com.mediatek.common.PhotoPlayer.jar", "framework/com.mediatek.common.PhotoPlayer.jar"),
] + [(f"media/audio/ui/android_TV_{s}.ogg", f"vava9/ui/android_TV_{s}.ogg") for s in SOUNDS] \
  + [(f"lib/vndk-28/{l}.so", f"vava9/vndk28/{l}.so") for l in VNDK28] \
  + [(f"lib/{l}.so", f"lib/{l}.so") for l in SMC_LIBS + HIDL]

APTOIDE = ("https://pool.apk.aptoide.com/aptoide-web/cm-aptoidetv-pt-542-72049304-6212d8ef0991eaf05b32f8f0141dadb8.apk",
           "9118ef8d92dec8629ce8e3440b536c2975dcfdc068ae220b504304ad9da2c74d")

SMC_DEX_CALL = (0x17b2fa, bytes.fromhex("7010324a0400"))   # invoke-direct of the /storage listing


def app_candidates(name):
    return [f"{d}/{name}/{name}.apk" for d in APP_DIRS]


def extract_screensaver(apk, outdir):
    """GFSettings' three bundled screensaver pictures (assets/screen_saver/*.png) -> outdir; idempotent."""
    z = zipfile.ZipFile(apk)
    os.makedirs(outdir, exist_ok=True)
    n = 0
    for i in z.infolist():
        if i.filename.startswith("assets/screen_saver/") and i.filename.endswith(".png"):
            out = os.path.join(outdir, os.path.basename(i.filename))
            if not (os.path.isfile(out) and os.path.getsize(out) == i.file_size):
                open(out, "wb").write(z.read(i))
            n += 1
    return n


def fix_hidl(data):
    old, new = b"\0libhidltransport.so\0", b"\0libchroma_hidlp9.so\0"
    assert data.count(old) == 1, "unexpected library (not VAVA's Android 9 build?)"
    return data.replace(old, new)


def fix_smc(src, dst):
    z = zipfile.ZipFile(src)
    d = bytearray(z.read("classes.dex"))
    off, code = SMC_DEX_CALL
    assert d[off:off + len(code)] == code, "SmcService.apk is not the expected VAVA version"
    d[off:off + len(code)] = b"\0" * len(code)                     # nop x3
    d[12:32] = hashlib.sha1(d[32:]).digest()                       # dex signature
    d[8:12] = struct.pack("<I", zlib.adler32(bytes(d[12:])) & 0xffffffff)
    with zipfile.ZipFile(dst, "w") as out:                          # unsigned: the build signs it
        for i in z.infolist():
            if i.filename.startswith("META-INF/"):
                continue
            out.writestr(i, bytes(d) if i.filename == "classes.dex" else z.read(i.filename))


def main():
    if sys.argv[1:] == ["--list"]:
        for p, _ in FILES:
            print(p)
        for a in APPS:
            print(" ".join(app_candidates(a)))      # one line per app: the places it may be
        return
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    stage = sys.argv[1]
    missing = []

    def src(p):
        f = os.path.join(stage, p)
        return f if os.path.isfile(f) else None

    for p, d in FILES:
        f = src(p)
        if not f:
            missing.append(p); continue
        out = os.path.join(OUT, d); os.makedirs(os.path.dirname(out), exist_ok=True)
        if d.startswith("lib/vendor.smc.hardware."):
            open(out, "wb").write(fix_hidl(open(f, "rb").read()))
        elif d == "app/SmcService.apk":
            fix_smc(f, out)
        else:
            shutil.copyfile(f, out)
    for a in APPS:
        f = next((src(c) for c in app_candidates(a) if src(c)), None)
        if not f:
            missing.append(a + ".apk"); continue
        out = os.path.join(OUT, "vava9", a + ".apk")
        shutil.copyfile(f, out)
        if os.path.exists(out + ".orig"):           # patch-vava-apks.sh starts again from this copy
            shutil.copyfile(f, out + ".orig")
    if missing:
        sys.exit("Missing from the projector's files (not a stock VAVA Chroma Android 9?):\n  " + "\n  ".join(missing))

    if extract_screensaver(os.path.join(OUT, "vava9", "GFSettings.apk"), os.path.join(OUT, "vava9", "screensaver")) != 3:
        sys.exit("GFSettings.apk does not hold the three screensaver pictures (not a stock VAVA Chroma Android 9?)")

    apt = os.path.join(OUT, "vava9", "AptoideTV.apk")
    if not (os.path.exists(apt) and hashlib.sha256(open(apt, "rb").read()).hexdigest() == APTOIDE[1]):
        print("Downloading Aptoide TV from aptoide.com...")
        data = urllib.request.urlopen(APTOIDE[0], timeout=300).read()
        if hashlib.sha256(data).hexdigest() != APTOIDE[1]:
            sys.exit("Aptoide TV download does not match its expected sha256: not used")
        open(apt, "wb").write(data)
    print(f"VAVA FILES READY in {OUT}")


if __name__ == "__main__":
    main()
