/*
 * VAVA Chroma boot logger: the /init of a tiny ramdisk added to boot.img.
 *
 * The stock boot.img has no ramdisk: the kernel mounts system (mmcblk0p23) as / and runs /init.
 * With this ramdisk the kernel runs this program first. It:
 *   1. mounts devtmpfs and the cache partition (mmcblk0p24, ext4),
 *   2. starts a child that copies every kernel message (/dev/kmsg, which also carries init's
 *      own messages) to /cache/chroma-boot.log, syncing after each line, for LOG_SECONDS,
 *   3. mounts system read-only and hands over to its /init, as the kernel did before.
 * The previous log is kept as /cache/chroma-boot.prev.log.
 *
 * If anything needed for step 3 fails, it logs why, waits, and restarts the projector.
 * Build: zig cc -target arm-linux-musleabi -static -Os -o init starter.c
 */
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/reboot.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>

#define SYSTEM_DEV "/dev/mmcblk0p23"
#define CACHE_DEV "/dev/mmcblk0p24"
#define LOG "/cache/chroma-boot.log"
#define PREV "/cache/chroma-boot.prev.log"
#define LOG_SECONDS 180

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

static void fail_and_restart(const char *what)
{
    say("FAILED: %s (errno %d: %s); restarting in 15 s", what, errno, strerror(errno));
    sleep(15);
    sync();
    reboot(RB_AUTOBOOT);
    for (;;)
        pause();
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

    if (mount(CACHE_DEV, "/cache", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL) == 0) {
        rename(LOG, PREV);
        logfd = open(LOG, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
        if (logfd >= 0) {
            const char m[] = "== chroma-starter: kernel log from this boot ==\n";
            if (write(logfd, m, sizeof m - 1) < 0) {}
            pid_t p = fork();
            if (p == 0)
                logger();
            /* parent: the child keeps the file (and so the cache mount) open */
            close(logfd);
            logfd = -1;
        }
        umount2("/cache", MNT_DETACH);
    } else {
        say("cache not mounted (errno %d), no log this boot", errno);
    }

    if (mount(SYSTEM_DEV, "/newroot", "ext4", MS_RDONLY, NULL))
        fail_and_restart("mount system");
    if (access("/newroot/init", X_OK))
        fail_and_restart("no /init on system");
    say("handing over to /init on system");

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
    argv[0] = "/init";
    execv("/init", argv);
    fail_and_restart("exec /init");
    return 1;
}
