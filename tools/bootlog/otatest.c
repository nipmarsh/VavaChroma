/*
 * TEST BUILDS ONLY (-DOTA_TEST, build-boot-release.sh with CHROMA_OTA_TEST=1). Never in a release: the public 1.0 takes
 * updates only from the GitHub channel, so a 1.0 -> 16 test would have to be offered to everybody. With this starter a
 * test projector gets the same signed files from a USB stick or over ADB instead, put where Prism's own download leaves
 * them (/data/chroma/ota/incoming/ + READY). The system image stays untouched: Prism's update screen and the root
 * helper do the rest, with their real key and every check.
 *
 * Source: chroma-ota-test/{ota.json,ota.json.sig,system.img,boot.img,ota-apply.bin} and an empty DELIVER, on a FAT32
 * stick (first half hour) or in /data/local/tmp (adb push). DELIVER is renamed DELIVERED, the result goes to
 * chroma-ota-test/result.txt. Everything on userdata goes through the running Android (/proc/1/root): this program
 * mounts nothing but the stick, and only in its own mount namespace.
 *
 * -DOTA_ADBKEY="..." (CHROMA_OTA_ADBKEY=~/.android/adbkey.pub): once Android runs, does what Settings > Toolbox >
 * Network debugging does, with that one computer's public key already accepted. No root: adbd stays the release's.
 *
 * -DOTA_BREAK (CHROMA_OTA_BREAK=1), rollback test: this start never finishes. Restart into standby (no fan control during a
 * start, so never a loop with the lamp on) 8 s after Android mounted userdata, long before the boot token.
 *
 * chroma-ota-test/DISARM in /data/local/tmp: 1.0 installed as an "update" over 16 erases userdata, and with it the note
 * of the running install, while MBOOT stays armed; 1.0's helper then refuses every update. A note it cannot read makes
 * the helper disarm MBOOT itself at the next start (chroma-ota booted). Written only when there is none.
 */
#ifndef OTATEST_HOST
#define _GNU_SOURCE
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <sys/mount.h>
#endif
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define T_DIR "chroma-ota-test"
static const char *const FILES[] = {"ota.json", "ota.json.sig", "boot.img", "ota-apply.bin", "system.img"};
#define NFILES 5

static int flush_file(int fd)
{
#ifdef __linux__
    return fdatasync(fd);
#else
    return fsync(fd);
#endif
}

static int copy_one(int from, int to, const char *name, uid_t u, gid_t g)
{
    static char b[1 << 20];
    int in = openat(from, name, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (in < 0)
        return -1;
    int out = openat(to, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    int bad = out < 0, k = 0;
    ssize_t n = 0;
    while (!bad && (n = read(in, b, sizeof b)) > 0) {
        for (ssize_t o = 0, w; o < n; o += w)
            if ((w = write(out, b + o, n - o)) <= 0) { bad = 1; break; }
        if (!bad && ++k % 16 == 0)      /* every 16 MB: never much unwritten memory while Android runs */
            bad = flush_file(out) != 0;
    }
    if (out >= 0 && (n < 0 || fchown(out, u, g) || fchmod(out, 0600) || fsync(out)))
        bad = 1;
    if (out >= 0) close(out);
    close(in);
    return bad ? -1 : 0;
}

/* stick/chroma-ota-test -> incoming (Prism's folder, its owner kept). 1: nothing asked, 0: delivered, -1: failed. */
int ota_test_deliver(const char *stick, const char *incoming, char *msg, size_t len)
{
    char p[256];
    struct stat st, s;
    snprintf(p, sizeof p, "%s/" T_DIR, stick);
    int from = open(p, O_RDONLY | O_DIRECTORY | O_CLOEXEC), to = -1, rc = -1;
    if (from < 0 || faccessat(from, "DELIVER", F_OK, 0)) {
        if (from >= 0) close(from);
        return 1;
    }
    to = open(incoming, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (to < 0 || fstat(to, &st)) { snprintf(msg, len, "FAILED no download folder"); goto end; }
    for (int i = 0; i < NFILES; i++)
        if (fstatat(from, FILES[i], &s, AT_SYMLINK_NOFOLLOW) || !S_ISREG(s.st_mode) || s.st_size == 0) {
            snprintf(msg, len, "FAILED %s is not on the stick", FILES[i]);
            goto end;
        }
    unlinkat(to, "READY", 0);
    for (int i = 0; i < NFILES; i++) {
        unlinkat(to, FILES[i], 0);
        if (copy_one(from, to, FILES[i], st.st_uid, st.st_gid)) {
            snprintf(msg, len, "FAILED copying %s (errno %d)", FILES[i], errno);
            for (int j = 0; j <= i; j++) unlinkat(to, FILES[j], 0);
            goto end;
        }
    }
    int r = openat(to, "READY", O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (r < 0 || fchown(r, st.st_uid, st.st_gid) || fsync(r)) { snprintf(msg, len, "FAILED READY (errno %d)", errno); unlinkat(to, "READY", 0); if (r >= 0) close(r); goto end; }
    close(r);
    fsync(to);
    snprintf(msg, len, "DELIVERED");
    rc = 0;
end:
    renameat(from, "DELIVER", from, rc ? "DELIVER.failed" : "DELIVERED");
    r = openat(from, "result.txt", O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (r >= 0) { if (write(r, msg, strlen(msg)) < 0 || write(r, "\n", 1) < 0) {} fsync(r); close(r); }
    if (to >= 0) close(to);
    close(from);
    return rc;
}

/* 1: nothing asked, 0: note written, -1: not possible (there is a note, or no folder) */
int ota_test_disarm(const char *from, const char *ota)
{
    char a[256], b[256];
    snprintf(a, sizeof a, "%s/" T_DIR "/DISARM", from);
    if (access(a, F_OK))
        return 1;
    snprintf(b, sizeof b, "%s/pending", ota);
    int fd = open(b, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    int bad = fd < 0 || write(fd, "test\n", 5) != 5 || fsync(fd);
    if (fd >= 0) close(fd);
    snprintf(b, sizeof b, "%s/" T_DIR "/%s", from, bad ? "DISARM.failed" : "DISARMED");
    rename(a, b);
    return bad ? -1 : 0;
}

#ifndef OTATEST_HOST
#ifdef OTA_BREAK
#include "erase.h"
#endif
#ifndef OT_WAIT                        /* the rehearsal (tools/tests/otatest-linux.sh) sets a short one */
#define OT_WAIT 150
#endif
#define OT_ROOT "/proc/1/root"         /* Android's own view */

static int file_has(const char *path, const char *word)
{
    static char b[65536];
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    size_t n = 0;
    ssize_t r;
    if (fd < 0)
        return 0;
    while (n < sizeof b - 1 && (r = read(fd, b + n, sizeof b - 1 - n)) > 0)
        n += r;
    close(fd);
    b[n] = 0;
    return strstr(b, word) != NULL;
}

static void ot_say(const char *m)
{
    char t[300];
    int k = open("/dev/kmsg", O_WRONLY | O_CLOEXEC), n = snprintf(t, sizeof t, "<3>chroma-ota-test: %s\n", m);
    if (k >= 0) { if (write(k, t, n) < 0) {} close(k); }
}

#ifdef OTA_ADBKEY
/* the same three steps as chroma-probe.sh "netadb on", run inside Android's mount namespace */
static void ot_adb(void)
{
    static char *const env[] = {"PATH=/system/bin:/system/xbin", "ANDROID_ROOT=/system", "ANDROID_DATA=/data",
        "ANDROID_ART_ROOT=/apex/com.android.art", "ANDROID_I18N_ROOT=/apex/com.android.i18n",
        "ANDROID_TZDATA_ROOT=/apex/com.android.tzdata", NULL};
    static const char sh[] =
        "until [ \"$(getprop sys.boot_completed)\" = 1 ]; do sleep 2; done; sleep 15\n"
        "F=/data/misc/adb/adb_keys; grep -qF \"$1\" $F 2>/dev/null || echo \"$1\" >> $F\n"
        "chown 1000:2000 $F; chmod 640 $F; restorecon $F\n"
        "settings put global adb_enabled 1; sleep 3\n"
        "setprop service.adb.tcp.port 5555; setprop ctl.restart adbd\n";
    if (fork() != 0)
        return;
    int ns = open("/proc/1/ns/mnt", O_RDONLY | O_CLOEXEC), root = open(OT_ROOT, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (ns < 0 || root < 0 || setns(ns, CLONE_NEWNS) || fchdir(root) || chroot(".")) { ot_say("adb: Android's root not entered"); _exit(1); }
    execle("/system/bin/sh", "sh", "-c", sh, "sh", OTA_ADBKEY, (char *)NULL, env);
    _exit(1);
}
#endif

/* Called just before the hand-over, with /dev and /proc of the ramdisk mounted. Returns once the child has its own
 * mounts (3 s at most). */
void ota_test_start(void)
{
    static const char *devs[] = {"/dev/sda1", "/dev/sdb1", "/dev/sda", "/dev/sdb"};
    static const char inc[] = OT_ROOT "/data/chroma/ota/incoming";
    int go[2];
    if (pipe2(go, O_CLOEXEC))
        return;
    pid_t pid = fork();
    if (pid != 0) {                 /* wait for the child's own mounts: the starter moves the root next */
        struct pollfd p = {go[0], POLLIN, 0};
        char c;
        close(go[1]);
        if (pid > 0 && poll(&p, 1, 3000) > 0 && read(go[0], &c, 1) < 0) {}
        close(go[0]);
        return;
    }
    close(go[0]);
    int alone = unshare(CLONE_NEWNS) == 0;
    if (alone && mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL)) alone = 0;
    if (write(go[1], "x", 1) < 0) {}
    close(go[1]);
    if (!alone) { ot_say("no own mount namespace, nothing done"); _exit(1); }
    signal(SIGCHLD, SIG_IGN);
    umount2("/newroot", MNT_DETACH);
    mkdir("/otusb", 0700);
#ifdef OTA_BREAK
    for (int i = 0; i < 40 && !file_has("/proc/1/mounts", " /data ext4 "); i++)
        sleep(1);
    sleep(8);
    ot_say("rollback test: this start ends here");
    erase_restart_standby();
#endif
    sleep(OT_WAIT);                                      /* Android up, fans under control */
    while (!file_has("/proc/1/mounts", " /data ext4 "))  /* never before Android's own check and mount of userdata */
        sleep(5);
#ifdef OTA_ADBKEY
    ot_adb();
#endif
    for (int i = 0;; i++) {
        char m[160] = "";
        int d0 = ota_test_disarm(OT_ROOT "/data/local/tmp", OT_ROOT "/data/chroma/ota");
        if (d0 <= 0) ot_say(d0 ? "DISARM not possible" : "DISARM: note written, restart now");
        if (access(inc, F_OK) == 0) {
            if (ota_test_deliver(OT_ROOT "/data/local/tmp", inc, m, sizeof m) <= 0) ot_say(m);
            for (unsigned d = 0; i < 360 && d < sizeof devs / sizeof *devs; d++) {
                if (access(devs[d], F_OK) || mount(devs[d], "/otusb", "vfat", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL))
                    continue;
                if (ota_test_deliver("/otusb", inc, m, sizeof m) <= 0) ot_say(m);
                umount("/otusb");
            }
        }
        sleep(5);
    }
}
#else
int main(int c, char **v)
{
    char m[160] = "";
    int r = c == 3 ? ota_test_deliver(v[1], v[2], m, sizeof m) : c == 4 ? ota_test_disarm(v[1], v[2]) : 9;
    printf("%d %s\n", r, m);
    return 0;
}
#endif
