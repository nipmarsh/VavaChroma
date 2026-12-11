#!/usr/bin/env python3
"""Chroma root kit: advanced install for the VAVA Chroma (VA-SP003), on Windows, macOS or Linux.

Works through the projector's network ADB and its userdebug "su". Needs Python 3 and adb (Android
platform-tools: on the PATH, in a "platform-tools" folder next to this file, or given by the ADB variable).

    python chroma-root.py <projector-ip> backup <folder>   read-only backup of every partition (~2.5 GB)
    python chroma-root.py <projector-ip> install           patched services.jar + boot hook + root watcher
    python chroma-root.py <projector-ip> reboot            restart the projector
    python chroma-root.py <projector-ip> status            what is installed and running, recent log
    python chroma-root.py <projector-ip> patch-off         back to VAVA's services.jar (next start)
    python chroma-root.py <projector-ip> patch-on          the patched services.jar again (next start)
    python chroma-root.py <projector-ip> uninstall         removes everything (then restart)

On Windows, "py" instead of "python" if that is how Python was installed.

What install writes: /system/etc/init/chroma.rc and /system/etc/chroma/ (system partition, ~7 KB), and
/data/chroma/services.jar (the patched copy; the original file is never modified). Only for firmware
LV068_V1.8.5_20221020: checked before anything is written.
"""
import hashlib
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

FIRMWARE = "LV068_V1.8.5_20221020.152858"
HERE = Path(__file__).resolve().parent
JAR = "/system/framework/services.jar"
STAGE = "/data/local/tmp/chroma-install"


def find(name):
    """A kit file: next to this script (release kit) or in the repository."""
    for p in (HERE / name, HERE.parent / "app" / "assets" / name):
        if p.is_file():
            return p
    sys.exit(f"missing kit file: {name}")


def find_adb():
    exe = "adb.exe" if os.name == "nt" else "adb"
    candidates = [os.environ.get("ADB"), shutil.which("adb"), HERE / "platform-tools" / exe,
                  Path.home() / "Library/Android/sdk/platform-tools" / exe,
                  Path(os.environ.get("LOCALAPPDATA", "")) / "Android/Sdk/platform-tools" / exe]
    for c in candidates:
        if c and Path(c).is_file():
            return str(c)
    sys.exit("adb not found: install Android platform-tools, or put its folder next to this file as platform-tools")


class Projector:
    def __init__(self, ip):
        self.adb = find_adb()
        self.serial = ip if ":" in ip else ip + ":5555"
        out = subprocess.run([self.adb, "connect", self.serial], capture_output=True, encoding="utf-8",
                             errors="replace").stdout
        if "connected" not in out:
            sys.exit(f"cannot reach {self.serial}: {out.strip()} (projector on, USB debugging on, same network?)")

    def run(self, *args, check=True, **kw):
        return subprocess.run([self.adb, "-s", self.serial, *args], check=check, **kw)

    def shell(self, command, check=False):
        r = self.run("shell", command, check=check, capture_output=True, encoding="utf-8", errors="replace")
        return r.stdout.replace("\r", "").strip()

    def su(self, script):
        """Runs a shell script as root; stops on its first error."""
        r = self.run("shell", "su 0 sh -c " + shlex.quote("set -e\n" + script + "\necho CHROMA-OK"),
                     check=False, capture_output=True, encoding="utf-8", errors="replace")
        out = r.stdout.replace("\r", "")
        if "CHROMA-OK" not in out:
            sys.exit(f"failed on the projector:\n{out}{r.stderr}")
        return out.replace("CHROMA-OK", "").strip()

    def check(self):
        if self.shell("su 0 id -u") != "0":
            sys.exit("no root through su: is this a VAVA Chroma with its original userdebug firmware?")
        fw = self.shell("getprop ro.build.version.incremental")
        if fw != FIRMWARE:
            sys.exit(f"firmware {fw}, not {FIRMWARE}: stopping, nothing written")

    def patched_mounted(self):
        return f" {JAR} " in self.shell("cat /proc/mounts")


def backup(p, folder):
    out = Path(folder)
    out.mkdir(parents=True, exist_ok=True)
    names = [n for n in p.shell("ls /dev/block/by-name").split() if n not in ("userdata", "cache")]
    devices = [(n, "/dev/block/by-name/" + n) for n in names]
    devices += [(n, "/dev/block/" + n) for n in ("mmcblk0boot0", "mmcblk0boot1")]
    log, bad = [], False
    for name, dev in devices:
        sha = hashlib.sha1()
        size = 0
        with open(out / f"{name}.img", "wb") as f:
            proc = subprocess.Popen([p.adb, "-s", p.serial, "exec-out", f"su 0 dd if={dev} bs=1048576 2>/dev/null"],
                                    stdout=subprocess.PIPE)
            for chunk in iter(lambda: proc.stdout.read(1 << 20), b""):
                f.write(chunk)
                sha.update(chunk)
                size += len(chunk)
            proc.wait()
        remote = p.shell(f"su 0 sha1sum {dev}").split(" ")[0]
        ok = remote == sha.hexdigest()
        bad |= not ok
        line = f"{'OK ' if ok else 'BAD'} {name} {size} {sha.hexdigest()}"
        print(line, flush=True)
        log.append(line)
    (out / "backup-log.txt").write_text("\n".join(log) + "\n")
    (out / "device-info.txt").write_text(p.shell("getprop; cat /proc/partitions; su 0 cat /proc/cmdline"))
    if bad:
        sys.exit("some images do not match the projector: run the backup again")
    print(f"backup complete in {out} (it contains your projector's own keys: keep it private)")


def install(p):
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        jar = None
        if p.patched_mounted():
            print("patched services.jar already mounted: keeping /data/chroma/services.jar")
        else:
            p.run("pull", JAR, str(tmp / "orig.jar"), capture_output=True)
            jar = tmp / "services.jar"
            subprocess.run([sys.executable, "-I", str(find("patch-services.py")), str(tmp / "orig.jar"), str(jar)],
                           check=True)
        p.shell(f"rm -rf {STAGE} && mkdir {STAGE}", check=True)
        files = [find("chroma.rc"), find("chroma-hook.sh"), find("chroma-cec-standby.sh")] + ([jar] if jar else [])
        for f in files:
            data = f.read_bytes()
            if f.suffix in (".sh", ".rc") and b"\r\n" in data:  # a Windows editor or git checkout added CRLF
                (tmp / f.name).write_bytes(data.replace(b"\r\n", b"\n"))
                f = tmp / f.name
            p.run("push", str(f), f"{STAGE}/{f.name}", capture_output=True)
    p.su(f"""S={STAGE}
mount -o remount,rw /
mkdir -p /system/etc/chroma
cp $S/chroma.rc /system/etc/init/chroma.rc
cp $S/chroma-hook.sh $S/chroma-cec-standby.sh /system/etc/chroma/
chmod 644 /system/etc/init/chroma.rc; chmod 755 /system/etc/chroma; chmod 644 /system/etc/chroma/*
chcon -R u:object_r:system_file:s0 /system/etc/init/chroma.rc /system/etc/chroma
sync; mount -o remount,ro /
mkdir -p /data/chroma; chmod 700 /data/chroma
if [ -f $S/services.jar ]; then cp $S/services.jar /data/chroma/services.jar; chmod 644 /data/chroma/services.jar; fi
rm -f /data/chroma/disabled /data/chroma/boots /data/chroma/zygote
rm -rf $S; sync""")
    # the watcher Chroma Toolbox started as the shell user gives way to the root one at the next start
    p.shell("sh /data/local/tmp/chroma-cec-standby.sh stop")
    print("installed: now restart the projector (command: reboot)")


def status(p):
    rc = p.shell("ls /system/etc/init/chroma.rc 2>/dev/null")
    state = p.su("ls /data/chroma 2>/dev/null || true")
    print("boot hook:          " + ("installed" if rc else "not installed"))
    print("services.jar patch: " + ("in use" if p.patched_mounted() else "not in use")
          + (" (turned off)" if "disabled" in state.split() else ""))
    watcher = p.shell("ps -A -o USER,ARGS | grep [c]hroma-cec-standby")
    print("watcher:            " + (watcher or "not running"))
    print("\nrecent log:")
    print(p.shell("logcat -d -s ChromaHook ChromaCec ChromaLight | grep -v beginning | tail -n 15"))


def main():
    for stream in (sys.stdout, sys.stderr):  # a Windows console may not print every character of the log
        stream.reconfigure(errors="replace")
    commands = ("backup", "install", "reboot", "status", "patch-off", "patch-on", "uninstall")
    if len(sys.argv) < 3 or sys.argv[2] not in commands or (sys.argv[2] == "backup") != (len(sys.argv) == 4):
        sys.exit(__doc__)
    p = Projector(sys.argv[1])
    cmd = sys.argv[2]
    if cmd == "reboot":
        p.run("reboot")
        print("restarting: about a minute")
        return
    p.check()
    if cmd == "backup":
        backup(p, sys.argv[3])
    elif cmd == "install":
        install(p)
    elif cmd == "status":
        status(p)
    elif cmd == "uninstall":
        p.su("""mount -o remount,rw /
rm -f /system/etc/init/chroma.rc; rm -rf /system/etc/chroma
sync; mount -o remount,ro /
rm -rf /data/chroma; sync""")
        print("removed: now restart the projector (command: reboot)")
    elif cmd == "patch-off":
        p.su("touch /data/chroma/disabled")
        print("services.jar patch off from the next start")
    elif cmd == "patch-on":
        p.su("rm -f /data/chroma/disabled /data/chroma/boots /data/chroma/zygote")
        print("services.jar patch on from the next start")


if __name__ == "__main__":
    main()
