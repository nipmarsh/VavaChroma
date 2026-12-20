#!/usr/bin/env python3
"""Fails when a system image still holds an app that was dropped from the product.

Incremental Android builds never remove installed files of removed modules, so an old app can ride along
in every image (ChromaProjector did, 2026-12-17). usage: check-stale-apps.py system.img [debugfs-path]
Read-only. Exit 1 when a denied app folder is present."""
import os
import subprocess
import sys

DEBUGFS = os.environ.get("DEBUGFS", "/opt/homebrew/opt/e2fsprogs/sbin/debugfs")
APP_DIRS = ["/system/app", "/system/priv-app", "/system/product/app", "/system/product/priv-app",
            "/system/system_ext/app", "/system/system_ext/priv-app"]
# module names of apps that were removed on purpose (add to this list whenever one is dropped)
DENY = {"ChromaProjector": "old org.chroma.projector, replaced by Prism",
        "VavaMenu": "removed 2026-12-16 (Prism took over)",
        "BootVideo": "removed (boot video app)",
        "moffice": "WPS Office, removed 2026-12-16/17"}


def parse_ls(text):
    """Names from `debugfs ls -p` output ('/inode/mode/uid/gid/name/size/'), without . and .."""
    names = []
    for ln in text.splitlines():
        f = ln.split("/")
        if len(f) >= 6 and f[5] not in ("", ".", ".."):
            names.append(f[5])
    return names


def list_dir(img, path):
    r = subprocess.run([DEBUGFS, "-R", "ls -p " + path, img], capture_output=True, text=True)
    return parse_ls(r.stdout)


def check(listing):
    """listing: {dir: [names]} -> list of problem strings."""
    bad = []
    for d, names in listing.items():
        for n in names:
            if n in DENY:
                bad.append("%s/%s present: %s" % (d, n, DENY[n]))
    return bad


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    listing = {d: list_dir(argv[1], d) for d in APP_DIRS}
    for d, names in listing.items():
        print("  %s: %s" % (d, " ".join(sorted(names)) or "-"))
    bad = check(listing)
    for b in bad:
        print("FAIL stale app: " + b)
    if not bad:
        print("OK no stale apps in the system image")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
