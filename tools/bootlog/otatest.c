/*
 * TEST BUILDS ONLY (-DOTA_TEST, build-boot-release.sh with CHROMA_OTA_TEST=1). Never in a release: the public 1.0 takes
 * updates only from the GitHub channel, so a 1.0 -> 16 test would have to be offered to everybody. With this starter a
 * test projector gets the same signed files from a USB stick instead, put where Prism's own download leaves them
 * (/data/chroma/ota/incoming/ + READY). 1.0's system stays untouched: Prism's update screen and the root helper do the
 * rest, with their real key and every check.
 *
 * Stick (FAT32): chroma-ota-test/{ota.json,ota.json.sig,system.img,boot.img,ota-apply.bin} and an empty DELIVER.
 * A child, in its own mount namespace, waits until Android runs (fans under control), then copies once: DELIVER is
 * renamed DELIVERED and the result goes to chroma-ota-test/result.txt. userdata is mounted only after Android has
 * mounted it itself (never before its file check). No other partition is opened.
 */
#ifndef OTATEST_HOST
#define _GNU_SOURCE
#include <poll.h>
#include <sched.h>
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

#ifndef OTATEST_HOST
#define OT_DATA "/dev/mmcblk0p29"
#ifndef OT_SYS                         /* the rehearsal (tools/tests/otatest-linux.sh) sets its own file and wait */
#define OT_SYS  "/sys/class/block/mmcblk0p29/uevent"
#define OT_WAIT 150
#endif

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

/* Called just before the hand-over, with /dev and /proc of the ramdisk mounted. Returns once the child has its own
 * mounts (3 s at most). */
void ota_test_start(void)
{
    static const char *devs[] = {"/dev/sda1", "/dev/sdb1", "/dev/sda", "/dev/sdb"};
    int go[2];
    if (pipe2(go, O_CLOEXEC))
        return;
    pid_t pid = fork();
    if (pid != 0) {                 /* wait (at most 3 s) for the child's own mounts: the starter moves the root next */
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
    umount2("/newroot", MNT_DETACH);
    mkdir("/sys", 0555); mkdir("/otdata", 0700); mkdir("/otusb", 0700);
    mount("sysfs", "/sys", "sysfs", 0, NULL);
    if (!file_has(OT_SYS, "PARTNAME=userdata")) { ot_say("partition 29 is not userdata, nothing done"); _exit(1); }
    for (int i = 0; i < 360; i++) {                      /* 2.5 min, then every 5 s for half an hour */
        sleep(i ? 5 : OT_WAIT);
        if (!file_has("/proc/1/mounts", " /data ext4 "))
            continue;                                    /* Android has not mounted userdata yet */
        if (mount(OT_DATA, "/otdata", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL)) { ot_say("userdata does not mount"); continue; }
        if (access("/otdata/chroma/ota/incoming", F_OK) == 0)
            for (unsigned d = 0; d < sizeof devs / sizeof *devs; d++) {
                char m[160] = "";
                if (access(devs[d], F_OK) || mount(devs[d], "/otusb", "vfat", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL))
                    continue;
                int rc = ota_test_deliver("/otusb", "/otdata/chroma/ota/incoming", m, sizeof m);
                umount("/otusb");
                if (rc <= 0) { ot_say(m); umount("/otdata"); _exit(0); }
            }
        umount("/otdata");
    }
    ot_say("no stick with chroma-ota-test/DELIVER, ended");
    _exit(0);
}
#else
int main(int c, char **v)
{
    char m[160] = "";
    int r = c == 3 ? ota_test_deliver(v[1], v[2], m, sizeof m) : 9;
    printf("%d %s\n", r, m);
    return 0;
}
#endif
