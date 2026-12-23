/*
 * VAVA Chroma boot logger: the /init of a tiny ramdisk added to boot.img.
 *
 * The stock boot.img has no ramdisk: the kernel mounts system (mmcblk0p23) as / and runs /init.
 * With this ramdisk the kernel runs this program first. It:
 *   1. mounts devtmpfs and the cache partition (mmcblk0p24, ext4),
 *   2. starts a child that copies every kernel message (/dev/kmsg, which also carries init's
 *      own messages) to /cache/chroma-boot.log, syncing after each line, for LOG_SECONDS,
 *   3. mounts system read-only and hands over to its /init, as the kernel did before.
 * The previous log is kept as /cache/chroma-boot.prev.log. A second child writes a heartbeat
 * (uptime, load, memory, the 3 biggest programs) once a second to /cache/chroma-heartbeat.log, HB_SECONDS
 * times (default LOG_SECONDS = 180, a bit over 3 minutes: each round sleeps 1 s), then ends; it never runs
 * for the whole session, so the eMMC is not written every second after the first minutes.
 *
 * If anything needed for step 3 fails, it logs why, waits, and restarts the projector.
 *
 * Before step 2 (release builds too) it mounts system read-only and runs the wipe step of Prism's "Restore
 * Factory Settings" (erase.c): it mounts cache, and only when Prism asked for an erase (/cache/chroma/erase.req)
 * it erases userdata, before Android's init can see it. On a normal start that is one cache mount and unmount.
 * Build: zig cc -target arm-linux-musleabi -static -Os -o init starter.c erase.c ../ota/tweetnacl.c
 *
 * Release builds use it too, WITH the logger (user decision 2026-12-20, "option 1"): built with -DHB_SECONDS=180
 * (tools/bootlog/build-boot-release.sh), they keep the kernel log and heartbeat of the first 3 minutes of each
 * start on /cache (overwritten at every start, never sent anywhere). The -DNO_LOG build (no logger, no heartbeat,
 * only the erase step, the read-only system mount and the hand-over) never started Android 13 on the device
 * (2026-12-20: VAVA logo, dark screen 1-2 min, restart into standby; cause unknown) and must not be shipped; the
 * logger build started the same system. -DNO_LOG is kept only for bisecting that on a device.
 * Android 16 builds: -DCHROMA_ANDROID=16 (build-boot-release.sh with CHROMA_ANDROID=16): erase16.* requests and the
 * rollback guard for 13 (erase.c), and the string "chroma-android=16" for the pack tools. Without it: Android 13,
 * byte for byte the 1.0 release starter (which has no such string: none means 13).
 * VAVA's own boot image cannot start Android 13: its kernel mounts system read-write (no "ro" in the bootloader's
 * arguments), and our system images have the read-only-only ext4 feature shared_blocks.
 */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#include "erase.h"
#ifdef OTA_TEST
void ota_test_start(void);
#endif

#define SYSTEM_DEV "/dev/mmcblk0p23"   /* same on every VAVA Chroma (VAVA's partition table) */
#define CACHE_DEV "/dev/mmcblk0p24"
#define LOG "/cache/chroma-boot.log"
#define PREV "/cache/chroma-boot.prev.log"
#define HBLOG "/cache/chroma-heartbeat.log"
#define LOG_SECONDS 180
/* rounds of the heartbeat (one a second, then it ends); release builds set it explicitly (-DHB_SECONDS=180) */
#ifndef HB_SECONDS
#define HB_SECONDS LOG_SECONDS
#endif

static int logfd = -1;

static void say(const char *fmt, ...)
{
    char b[512];
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(b, sizeof b - 2, fmt, ap);
    va_end(ap);
    if (n < 0)
        return;
    if (n > (int)sizeof b - 2)
        n = sizeof b - 2;
    b[n++] = '\n';
    int k = open("/dev/kmsg", O_WRONLY | O_CLOEXEC);
    if (k >= 0) {
        char t[540];
        int m = snprintf(t, sizeof t, "<3>chroma-starter: %.*s", n, b);
        if (write(k, t, m) < 0) {}
        close(k);
    } else if (logfd >= 0) {
        if (write(logfd, b, n) < 0) {}
        fsync(logfd);
    }
}

static void fail_and_restart(const char *what) __attribute__((noreturn));
static void fail_and_restart(const char *what)
{
    say("FAILED: %s (errno %d: %s); restarting in 15 s", what, errno, strerror(errno));
    sleep(15);
    /* none of these failures is fixed by a restart: the old restart into MBOOT standby (no misc link, so the
       kernel notes no boot-poweron), never an endless ON loop at the logo without fan control (review I2) */
    erase_restart_standby();
}

static void logger(void)
{
    int k = open("/dev/kmsg", O_RDONLY | O_CLOEXEC);
    if (k < 0)
        _exit(1);
    char b[2048];
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now); /* the wall clock jumps when Android sets the date */
    time_t end = now.tv_sec + LOG_SECONDS;
    while (clock_gettime(CLOCK_MONOTONIC, &now) == 0 && now.tv_sec < end) {
        ssize_t n = read(k, b, sizeof b - 1);
        if (n < 0) {
            if (errno == EPIPE || errno == EINTR) /* overwritten records: keep going */
                continue;
            break;
        }
        if (n == 0)
            continue;
        if (b[n - 1] != '\n')
            b[n++] = '\n';
        if (write(logfd, b, n) < 0)
            break;
        fdatasync(logfd);
    }
    const char m[] = "== chroma-starter: logging stopped ==\n";
    if (write(logfd, m, sizeof m - 1) < 0) {}
    fsync(logfd);
    _exit(0);
}

/* Once a second: uptime, load, memory and the three programs using most memory, each line synced,
   so a power cut shows when it came and what the system was doing just before. The /proc files
   (and /proc itself) are opened before the ramdisk's /proc is detached: an open file keeps
   working, pread(0) gives fresh values, and openat() on the /proc folder still finds programs. */
static long field(const char *m, const char *name)
{
    const char *p = strstr(m, name);
    return p ? strtol(p + strlen(name), NULL, 10) : -1;
}

static void heartbeat(int fd)
{
    int up = open("/proc/uptime", O_RDONLY | O_CLOEXEC);
    int la = open("/proc/loadavg", O_RDONLY | O_CLOEXEC);
    int mi = open("/proc/meminfo", O_RDONLY | O_CLOEXEC);
    int pd = open("/proc", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    int oom = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
    if (oom >= 0) {
        if (write(oom, "-1000", 5) < 0) {}
        close(oom);
    }
    if (up < 0 || la < 0 || mi < 0)
        _exit(1);
    DIR *dir = pd >= 0 ? fdopendir(dup(pd)) : NULL;
    long page = sysconf(_SC_PAGESIZE) / 1024;
    for (int s = 0; s < HB_SECONDS; s++) {
        char u[64] = "", l[96] = "", m[4096] = "", out[1024];
        ssize_t n;
        if ((n = pread(up, u, sizeof u - 1, 0)) > 0) u[n] = 0;
        if ((n = pread(la, l, sizeof l - 1, 0)) > 0) l[n] = 0;
        if ((n = pread(mi, m, sizeof m - 1, 0)) > 0) m[n] = 0;
        u[strcspn(u, " \n")] = 0;
        l[strcspn(l, "\n")] = 0;
        int k = snprintf(out, sizeof out,
            "HB up=%s load=[%s] free=%ldk avail=%ldk anon=%ldk cached=%ldk shmem=%ldk slab=%ldk"
            " vmalloc=%ldk cmafree=%ldk swapfree=%ldk top:",
            u, l, field(m, "MemFree:"), field(m, "MemAvailable:"), field(m, "AnonPages:"),
            field(m, "\nCached:"), field(m, "Shmem:"), field(m, "Slab:"), field(m, "VmallocUsed:"),
            field(m, "CmaFree:"), field(m, "SwapFree:"));
        if (dir) {
            long best[3] = {0, 0, 0};
            char who[3][48] = {"", "", ""};
            struct dirent *e;
            rewinddir(dir);
            while ((e = readdir(dir))) {
                if (e->d_name[0] < '1' || e->d_name[0] > '9')
                    continue;
                char path[64], b[128];
                snprintf(path, sizeof path, "%s/statm", e->d_name);
                int f = openat(pd, path, O_RDONLY | O_CLOEXEC);
                if (f < 0)
                    continue;
                n = read(f, b, sizeof b - 1);
                close(f);
                if (n <= 0)
                    continue;
                b[n] = 0;
                long rss = 0;
                char *sp = strchr(b, ' ');
                if (sp)
                    rss = strtol(sp + 1, NULL, 10) * page;
                if (rss <= best[2])
                    continue;
                char name[32] = "?";
                snprintf(path, sizeof path, "%s/comm", e->d_name);
                f = openat(pd, path, O_RDONLY | O_CLOEXEC);
                if (f >= 0) {
                    n = read(f, name, sizeof name - 1);
                    close(f);
                    name[n > 0 ? n : 0] = 0;
                    name[strcspn(name, "\n")] = 0;
                }
                int i = 2;
                while (i > 0 && rss > best[i - 1]) {
                    best[i] = best[i - 1];
                    memcpy(who[i], who[i - 1], sizeof who[i]);
                    i--;
                }
                best[i] = rss;
                snprintf(who[i], sizeof who[i], "%s(%s)", name, e->d_name);
            }
            for (int i = 0; i < 3 && k < (int)sizeof out - 80; i++)
                k += snprintf(out + k, sizeof out - k, " %s=%ldk", who[i], best[i]);
        }
        if (k > (int)sizeof out - 2)
            k = sizeof out - 2;
        out[k++] = '\n';
        if (write(fd, out, k) < 0)
            break;
        fdatasync(fd);
        sleep(1);
    }
    _exit(0);
}

#ifdef USB_LOG
/* Test builds only (-DUSB_LOG, build-boot-release.sh with CHROMA_USB_LOG=1): copies this start's kernel log and
   heartbeat, and the previous start's log, into chroma-logs/ on the USB stick (FAT, first partition), once a second
   for USB_SECONDS, so a start that dies before the network leaves its log where a computer can read it. Writes
   nothing to the eMMC. No stick within 10 s: logged, the start goes on. */
#define USB_SECONDS 200   /* polled every 0.1 s: a start that dies within a second still leaves its last lines */
#define HBPREV "/cache/chroma-heartbeat.prev.log"
static void copy_new(int from, int to, off_t *at)
{
    char b[8192];
    ssize_t n;
    int wrote = 0;
    while ((n = pread(from, b, sizeof b, *at)) > 0) {
        if (write(to, b, n) != n)
            return;
        *at += n;
        wrote = 1;
    }
    if (wrote)
        fdatasync(to);
}

static int usb_file(int dir, int boot, const char *what)
{
    char name[64];
    snprintf(name, sizeof name, "a16-%03d-%s.log", boot, what);
    return openat(dir, name, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
}

static void usb_start(void)
{
    static const char *devs[] = {"/dev/sda1", "/dev/sdb1", "/dev/sda", "/dev/sdb"};
    int mounted = 0;
    mkdir("/usb", 0755);
    for (int i = 0; i < 100 && !mounted; i++) {   /* up to 10 s for the stick to show up */
        for (unsigned d = 0; d < sizeof devs / sizeof *devs && !mounted; d++)
            if (access(devs[d], F_OK) == 0 && mount(devs[d], "/usb", "vfat", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL) == 0) {
                mounted = 1;
                say("usb log: %s mounted", devs[d]);
            }
        if (!mounted)
            usleep(100000);
    }
    if (!mounted) {
        say("usb log: no FAT stick found in 10 s");
        return;
    }
    mkdir("/usb/chroma-logs", 0755);
    int dir = open("/usb/chroma-logs", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dir < 0) {
        say("usb log: no chroma-logs folder (errno %d)", errno);
        umount2("/usb", 0);
        return;
    }
    int boot = 1;   /* the first free number: a16-NNN-boot.log */
    for (; boot < 999; boot++) {
        char name[64];
        snprintf(name, sizeof name, "a16-%03d-boot.log", boot);
        if (faccessat(dir, name, F_OK, 0))
            break;
    }
    int rlog = open(LOG, O_RDONLY | O_CLOEXEC), rhb = open(HBLOG, O_RDONLY | O_CLOEXEC);
    int rprev = open(PREV, O_RDONLY | O_CLOEXEC);
    int wlog = usb_file(dir, boot, "boot"), whb = usb_file(dir, boot, "heartbeat");
    int rhbprev = open(HBPREV, O_RDONLY | O_CLOEXEC);
    if (rhbprev >= 0) {   /* the previous start's heartbeat: how long it really lived */
        int w = usb_file(dir, boot, "prev-heartbeat");
        off_t at = 0;
        if (w >= 0) {
            copy_new(rhbprev, w, &at);
            close(w);
        }
        close(rhbprev);
    }
    if (rprev >= 0) {
        int wprev = usb_file(dir, boot, "prev");
        off_t at = 0;
        if (wprev >= 0) {
            copy_new(rprev, wprev, &at);
            close(wprev);
        }
        close(rprev);
    }
    /* the kernel's own last messages of the previous start (ramoops in RAM, kept over a warm restart): what a
       panic or a watchdog restart printed after our logger could no longer run */
    mkdir("/sys", 0555);
    if (mount("sysfs", "/sys", "sysfs", 0, NULL) == 0) {
        if (mount("pstore", "/sys/fs/pstore", "pstore", 0, NULL) == 0) {
            DIR *ps = opendir("/sys/fs/pstore");
            struct dirent *e;
            int n = 0;
            while (ps && (e = readdir(ps))) {
                if (e->d_name[0] == '.')
                    continue;
                char from[300], what[96];
                snprintf(from, sizeof from, "/sys/fs/pstore/%s", e->d_name);
                snprintf(what, sizeof what, "pstore-%.80s", e->d_name);
                int r = open(from, O_RDONLY | O_CLOEXEC), w = usb_file(dir, boot, what);
                off_t at = 0;
                if (r >= 0 && w >= 0)
                    copy_new(r, w, &at);
                if (r >= 0) close(r);
                if (w >= 0) close(w);
                n++;
            }
            if (ps) closedir(ps);
            say("usb log: %d pstore file(s) copied", n);
            umount2("/sys/fs/pstore", 0);
        } else {
            say("usb log: pstore mount failed (errno %d)", errno);
        }
        umount2("/sys", 0);
    }
    fsync(dir);
    say("usb log: writing chroma-logs/a16-%03d-*.log", boot);
    if (fork() == 0) {
        int oom = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
        if (oom >= 0) {
            if (write(oom, "-1000", 5) < 0) {}
            close(oom);
        }
        off_t al = 0, ah = 0;
        for (int s = 0; s < USB_SECONDS * 10; s++) {
            if (rlog >= 0 && wlog >= 0)
                copy_new(rlog, wlog, &al);
            if (rhb >= 0 && whb >= 0)
                copy_new(rhb, whb, &ah);
            usleep(100000);
        }
        if (wlog >= 0) close(wlog);
        if (whb >= 0) close(whb);
        fsync(dir);
        _exit(0);
    }
    /* parent: the child keeps the files (and so the stick's mount) open */
    if (rlog >= 0) close(rlog);
    if (rhb >= 0) close(rhb);
    if (wlog >= 0) close(wlog);
    if (whb >= 0) close(whb);
    close(dir);
    umount2("/usb", MNT_DETACH);
}
#endif

int main(int argc, char **argv)
{
    (void)argc;
    mkdir("/dev", 0755);
    mkdir("/proc", 0555);
    mkdir("/cache", 0770);
    mkdir("/newroot", 0755);
    if (mount("devtmpfs", "/dev", "devtmpfs", 0, "mode=0755"))
        fail_and_restart("mount devtmpfs");
    mount("proc", "/proc", "proc", 0, NULL);

    /* the eMMC may still be probing when the ramdisk starts */
    for (int i = 0; i < 100 && (access(SYSTEM_DEV, F_OK) || access(CACHE_DEV, F_OK)); i++)
        usleep(100000);

    /* system first (read-only): the erase step reads its template from it */
    if (mount(SYSTEM_DEV, "/newroot", "ext4", MS_RDONLY, NULL))
        fail_and_restart("mount system");
    erase_boot_step();

#ifndef NO_LOG
    if (mount(CACHE_DEV, "/cache", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL) == 0) {
        rename(LOG, PREV);
        logfd = open(LOG, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (logfd >= 0) {
            const char m[] = "== chroma-starter: kernel log from this boot ==\n";
            if (write(logfd, m, sizeof m - 1) < 0) {}
#ifdef USB_LOG
            rename(HBLOG, HBPREV);
#endif
            int hb = open(HBLOG, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
            if (hb >= 0) {
                if (fork() == 0)
                    heartbeat(hb);
                close(hb);
            }
            pid_t p = fork();
            if (p == 0) {
                int oom = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
                if (oom >= 0) {
                    if (write(oom, "-1000", 5) < 0) {}
                    close(oom);
                }
                logger();
            }
            /* parent: the child keeps the file (and so the cache mount) open */
            close(logfd);
            logfd = -1;
#ifdef USB_LOG
            usb_start();
#endif
        }
        umount2("/cache", MNT_DETACH);
    } else {
        say("cache not mounted (errno %d), no log this boot", errno);
    }
#endif

    /* /init may be a symlink to /system/bin/init (Android 10+): its absolute target only
       resolves inside the new root, so check it after the chroot, not here. */
    struct stat st;
    if (lstat("/newroot/init", &st))
        fail_and_restart("no /init on system");
#if CHROMA_ANDROID == 16
    say("%s", "chroma-android=16");   /* the pack tools' mixed-image check reads this string (13: none, as 1.0) */
#endif
#ifdef OTA_TEST
    ota_test_start();   /* test builds only (otatest.c): an update from the USB stick, put where Prism's download goes */
#endif
    say("handing over to /init on system (%s)", S_ISLNK(st.st_mode) ? "symlink" : "file");

    umount2("/proc", MNT_DETACH);
    umount2("/dev", MNT_DETACH);
    if (chdir("/newroot"))
        fail_and_restart("chdir newroot");
    if (mount(".", "/", NULL, MS_MOVE, NULL))
        fail_and_restart("move root");
    if (chroot("."))
        fail_and_restart("chroot");
    if (chdir("/"))
        fail_and_restart("chdir /");
    if (access("/init", X_OK))
        fail_and_restart("/init not executable inside system");
    argv[0] = "/init";
    execv("/init", argv);
    fail_and_restart("exec /init");
    return 1;
}
