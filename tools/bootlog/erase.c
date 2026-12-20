/*
 * erase.c: the wipe step of Prism's "Restore Factory Settings" (spec
 * docs/superpowers/specs/2026-12-17-prism-erase-user-data-design.md, approach A), run by starter.c (our boot
 * image's /init) before Android's init, with userdata not mounted.
 *
 * At each start: sysfs on /sys, the cache partition (checked: PARTNAME=cache) read-write on /cache,
 * /cache/chroma (root 0700) made, /cache/chroma/erase.support = this start's boot id (chroma-ota booted compares it
 * with /proc/sys/kernel/random/boot_id: the running boot image can erase, spec R9). No erase.req: cache unmounted,
 * nothing else. Cache named cache but not mountable, or /cache/chroma not usable (review I5): the state cannot be
 * read, so userdata is handed over only if it mounts as ext4 (or is not named userdata), else a standby restart
 * (cache_unusable). Test builds: /cache/chroma/erase.kmsg = this start's kernel log after any handled request.
 *
 * /cache/chroma/erase.req (written by `chroma-ota erase`, root 0600): "chroma-erase 1 <real|dry> <32 hex nonce>\n".
 *   checks (nothing changed yet): request format, sysfs PARTNAME of mmcblk0p29 = userdata and mmcblk0p24 = cache,
 *     userdata not mounted, the template /newroot/system/etc/chroma/userdata-empty.tpl (magic, version, SHA-512,
 *     tables), userdata's size = the template's, erase.state writable. Any failure: erase.req renamed erase.failed,
 *     erase.result "refused <why>", normal start.
 *   dry: logs the checks and the eMMC's discard facts, times a FITRIM of /cache, deletes erase.req, erase.result
 *     "dry ok ...". userdata is never opened for writing.
 *   real: erase.state "attempt <n> <nonce>" (from here on userdata may be garbage: the point of no return), whole
 *     partition discarded in 256 MiB chunks (BLKSECDISCARD, else BLKDISCARD; both unsupported on the first chunk:
 *     nothing changed, refused "no-discard"), the template's in-use ranges zeroed (BLKZEROOUT, plain zero writes
 *     if it fails), its non-zero runs written, flushed, read back; userdata closed (open O_EXCL the kernel refuses
 *     every mount of it: EBUSY, the restart loop of device 2026-12-19), mounted as ext4 on /mnt, only the
 *     template's root entries there, /mnt/chroma/erase-done = nonce; erase.state "data-done <nonce>"; cache emptied
 *     except chroma/erase.* and chroma/testkit (and lost+found), FITRIM; erase.req and erase.state deleted;
 *     erase.result "done <attempts> <seconds> <secdiscard|discard|->[ unchecked|unverified]".
 *   A failed wipe is tried once more in the same start. Then: read back exactly but the mount check failed: handed
 *   over ("unchecked"); writes without error but the read-back differs: restart, after MAX_ATTEMPTS starts handed
 *   over ("unverified"); an open, zero or write error (or a check failing after the point of no return): restart,
 *   after MAX_ATTEMPTS starts erase.result "failed <step> <n>" and a restart into MBOOT standby (no misc link), the
 *   request kept: each wake-up tries once more. erase.state not writable after the point of no return: standby too
 *   (nothing can count the restarts). A flush error is only logged: the read-back decides. Never hands userdata to
 *   Android's init that was not written without error: an unmountable /data would make init ask VAVA's Android 9
 *   recovery for a wipe (spec "Why a broken /data is the worst case"). A restart writes nothing itself; it gives
 *   the kernel the misc by-name link its reboot notifier needs to note "boot-poweron" (see erase_restart).
 *
 * Android 16 builds (-DCHROMA_ANDROID=16): every erase file above is erase16.* instead (erase16.req, .state, .result,
 * .failed, .support, .kmsg); erase.req is never read as a request. Before the erase16 step, at every start with
 * cache usable, erase_guard_for_13 keeps a valid "chroma-erase 1 real <nonce>" in /cache/chroma/erase.req: if MBOOT
 * rolls back to 13, 1.0's starter wipes the 16-upgraded userdata (13 cannot read it). The cache clean-up keeps both
 * erase.* and erase16.*. 13 builds (the default) are unchanged byte for byte.
 *
 * Writes no MBOOT env key, opens no partition other than cache and userdata (both checked by name first).
 *
 * Host tests (tools/tests/test_erase_starter.py) build it with -DHOST_TEST: every path is under
 * $CHROMA_ERASE_ROOT, userdata is the file dev/mmcblk0p29 there, mounts are skipped, discard / zero-out are hole
 * punches or writes chosen by $CHROMA_ERASE_DISCARD, the ext4 check is a superblock check (the test runs e2fsck),
 * a mount while userdata is open O_EXCL fails with EBUSY as in the kernel, $CHROMA_ERASE_ZEROOUT_FAIL /
 * _WRITE_FAIL / _READBACK_FAIL / _MOUNT_FAIL make that step fail, restart exits 75 (after making the misc link
 * under the root), the standby restart 76, $CHROMA_ERASE_FLUSH_FAIL / _ZEROWRITE_FAIL too, $CHROMA_ERASE_CALL
 * calls starter.c's restarts directly, and $CHROMA_ERASE_KILL_AT=<point> stops it like a power cut (exit 137).
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
#ifndef HOST_TEST
#include <sys/ioctl.h>
#include <sys/reboot.h>
#include <sys/syscall.h>
#include <linux/fs.h>
#include <linux/reboot.h>
#endif
#include "erase.h"
#include "../ota/tweetnacl.h"

/* TweetNaCl's key generation needs randombytes(); only the hash is used here */
void randombytes(unsigned char *x, unsigned long long n) { (void)x; (void)n; abort(); }

#define CHUNK_SIZE   (256ULL << 20)        /* discard and zero-out step */
#define SEC_LIMIT_MS 10000                 /* first secure-discard chunk slower than this: plain discard */
#define TPL_MAX      (256u << 20)          /* template file size cap */
#define TPL_MAGIC    "CHRERASE"
#define TPL_VERSION  1
#define TPL_HDR      48
#define BLK          4096

#define DIR_C     "/cache/chroma"
#if CHROMA_ANDROID == 16
#define ERASE_PFX "erase16."               /* 16's own erase files; erase.req is the rollback guard for 13 */
#define F_GUARD   DIR_C "/erase.req"
#define F_GUARD_TMP DIR_C "/.erase.req.tmp"
#else
#define ERASE_PFX "erase."
#endif
#define F_REQ     DIR_C "/" ERASE_PFX "req"
#define F_STATE   DIR_C "/" ERASE_PFX "state"
#define F_RESULT  DIR_C "/" ERASE_PFX "result"
#define F_FAILED  DIR_C "/" ERASE_PFX "failed"
#define F_SUPPORT DIR_C "/" ERASE_PFX "support"
#define F_TPL     "/newroot/system/etc/chroma/userdata-empty.tpl"
#define DATA_DEV  "/dev/mmcblk0p29"        /* by number, but only after PARTNAME=userdata is checked */
#define CACHE_DEV "/dev/mmcblk0p24"
#define DATA_SYS  "/sys/class/block/mmcblk0p29/uevent"
#define CACHE_SYS "/sys/class/block/mmcblk0p24/uevent"
#define BOOT_ID   "/proc/sys/kernel/random/boot_id"

enum { M_NONE = 0, M_PLAIN = 1, M_SEC = 2 };
/* a wipe's outcome. WIPE_IO: a zero-out fall back, a write or the flush failed (the data may not be there);
 * WIPE_READBACK: every write and the flush succeeded, the read-back differs; WIPE_MOUNT: read back exactly, the
 * mount check failed */
enum { WIPE_OK = 0, WIPE_IO = -1, WIPE_NODISCARD = -2, WIPE_READBACK = -3, WIPE_MOUNT = -4 };
#define MAX_ATTEMPTS 3                     /* starts that may wipe before a fault is no longer retried by restarts */

/* ------------------------------------------------------------------ paths, log, test hooks */

#ifdef HOST_TEST
static uint64_t g_chunk = CHUNK_SIZE;                /* $CHROMA_ERASE_CHUNK: several chunks on a small image */
#define CHUNK g_chunk
static char g_root[400];
static long long g_fake_ms;
static const char *pth(const char *abs) {
  static char b[4][600];
  static int i;
  i = (i + 1) & 3;
  snprintf(b[i], sizeof b[i], "%s%s", g_root, abs);
  return b[i];
}
static void kill_point(const char *name) {
  const char *k = getenv("CHROMA_ERASE_KILL_AT");
  if (k && !strcmp(k, name)) _exit(137);
}
/* the kernel's rule for a mount while userdata is open O_EXCL (fs/block_dev.c bd_may_claim: the open file and the
 * mount's fs type are two holders): EBUSY */
static int g_excl;
static int busy_mount(void) {
  if (!g_excl) return 0;
  errno = EBUSY;
  return 1;
}
static const char *discard_mode(void) {
  const char *m = getenv("CHROMA_ERASE_DISCARD");
  return m && *m ? m : "zero";
}
/* $CHROMA_ERASE_<what> set: that step fails (EIO) */
static int fault(const char *what) {
  char k[64];
  snprintf(k, sizeof k, "CHROMA_ERASE_%s", what);
  const char *v = getenv(k);
  if (!v || !*v) return 0;
  errno = EIO;
  return 1;
}
#else
#define CHUNK CHUNK_SIZE
#define pth(abs) (abs)
#define kill_point(name) ((void)0)
#endif

static void elog(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void elog(const char *fmt, ...) {
  char b[480], t[540];
  va_list ap;
  va_start(ap, fmt);
  int n = vsnprintf(b, sizeof b, fmt, ap);
  va_end(ap);
  if (n < 0) return;
  if (n >= (int)sizeof b) n = sizeof b - 1;
#ifdef HOST_TEST
  fprintf(stderr, "chroma-erase: %.*s\n", n, b);
  int k = open(pth("/dev/kmsg"), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);   /* the fake kernel log */
  if (k >= 0) {
    int m = snprintf(t, sizeof t, "<3>chroma-erase: %.*s\n", n, b);
    if (write(k, t, m) < 0) {}
    close(k);
  }
#else
  int k = open("/dev/kmsg", O_WRONLY | O_CLOEXEC);
  if (k < 0) return;
  int m = snprintf(t, sizeof t, "<3>chroma-erase: %.*s\n", n, b);
  if (write(k, t, m) < 0) {}
  close(k);
#endif
  (void)t;
}

static long long now_ms(void) {
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
#ifdef HOST_TEST
  return ts.tv_sec * 1000LL + ts.tv_nsec / 1000000 + g_fake_ms;
#else
  return ts.tv_sec * 1000LL + ts.tv_nsec / 1000000;
#endif
}

static ssize_t read_kfile(const char *abs, char *buf, size_t cap);
static int write_all(int fd, const void *p, size_t n, off_t off);
static int fsync_dir(const char *abs);

/* ------------------------------------------------------------------ restarts: back on, or into standby
 *
 * A restart must come back ON. VAVA's kernel (4.9.118, boot.img's Image, MStar chip_arch.c) has a reboot notifier
 * that, on a restart whose command is NULL, "" or "shell", prints "Enter Direct PowerOn Mode" and writes
 * "boot-poweron" into /dev/block/platform/mstar_mci.0/by-name/misc through the VFS of the calling task (any other
 * command: "boot-<command>", e.g. "boot-ota"; a power off: nothing, "enter to standby"). MBOOT starts powered on
 * only with that word. Android's ueventd makes the by-name link; the starter's devtmpfs has none, so the kernel's
 * open failed and the projector came back in standby (device 2026-12-19, as "reboot,ota" did on 2026-12-18).
 * So the link is made first (the partition found by PARTNAME=misc, never by number) and the restart is Android's
 * plain "reboot": reboot(2) LINUX_REBOOT_CMD_RESTART2 with "" (init's reboot_utils.cpp RebootSystem). The
 * starter never opens misc itself: the kernel writes it, the same bytes as at every Android restart. */

/* /dev/block/platform/mstar_mci.0/by-name/misc -> /dev/mmcblk0p<n> of the one partition named misc */
static void misc_link(void) {
  char want[64] = "", ue[600], b[4097];
  int found = 0;
#ifndef HOST_TEST
  if (access("/dev/mmcblk0", F_OK)) {
    mkdir("/dev", 0755);
    mount("devtmpfs", "/dev", "devtmpfs", 0, "mode=0755");
  }
  if (access("/sys/class/block", F_OK)) {
    mkdir("/sys", 0755);
    mount("sysfs", "/sys", "sysfs", 0, NULL);
  }
#endif
  DIR *d = opendir(pth("/sys/class/block"));
  struct dirent *e;
  while (d && (e = readdir(d))) {
    if (strncmp(e->d_name, "mmcblk0p", 8) || strlen(e->d_name) > 16) continue;
    snprintf(ue, sizeof ue, "/sys/class/block/%s/uevent", e->d_name);
    if (read_kfile(ue, b, sizeof b) < 0) continue;
    for (char *l = strtok(b, "\n"); l; l = strtok(NULL, "\n"))
      if (!strcmp(l, "PARTNAME=misc")) {
        found++;
        snprintf(want, sizeof want, "/dev/%s", e->d_name);
      }
  }
  if (d) closedir(d);
  if (found != 1) { elog("no partition named misc (%d found): the kernel cannot note boot-poweron", found); return; }
  mkdir(pth("/dev/block"), 0755);
  mkdir(pth("/dev/block/platform"), 0755);
  mkdir(pth("/dev/block/platform/mstar_mci.0"), 0755);
  mkdir(pth("/dev/block/platform/mstar_mci.0/by-name"), 0755);
  const char *link = pth("/dev/block/platform/mstar_mci.0/by-name/misc");
  unlink(link);
  if (symlink(want, link)) elog("misc link not made: errno %d", errno);
  else elog("misc link -> %s (for the kernel's boot-poweron)", want);
}

/* The old restart (reboot(2) RESTART, no command) with no misc link made: the kernel's misc write fails and MBOOT
 * starts in standby, the behaviour proven on the projector (wakes by remote and voice). For every stop: a failure a
 * restart cannot change. No power off anywhere: a power off from before Android is unproven on this hardware
 * (coordinator 2026-12-19: may halt hot, may not wake by the remote). */
void erase_restart_standby(void) {
  elog("restarting into standby (no boot-poweron for the kernel to note)");
  sync();
#ifdef HOST_TEST
  _exit(76);
#else
  for (int i = 0; i < 2; i++) {
    reboot(RB_AUTOBOOT);
    elog("standby restart returned: errno %d", errno);
    sleep(1);
  }
  for (;;) pause();
#endif
}

void erase_restart(void) {
  misc_link();
  sync();
#ifdef HOST_TEST
  _exit(75);
#else
  syscall(SYS_reboot, LINUX_REBOOT_MAGIC1, LINUX_REBOOT_MAGIC2, LINUX_REBOOT_CMD_RESTART2, "");
  elog("restart returned: errno %d; once more", errno);
  sleep(1);
  syscall(SYS_reboot, LINUX_REBOOT_MAGIC1, LINUX_REBOOT_MAGIC2, LINUX_REBOOT_CMD_RESTART2, "");
  erase_restart_standby();
#endif
}

/* test builds: this start's kernel log to /cache/chroma/erase.kmsg (kept by the cache clean-up; chroma-ota erase
 * removes the one of an earlier request) at the end of every start that handled a request: before a restart (back
 * on or into standby), which comes before the starter's logger and would lose it (device 2026-12-19: no log left),
 * and after a finished wipe, a dry run or a refusal (boot-log6 2026-12-19: a good wipe left no erase.kmsg, it was
 * only saved before restarts). Release builds too since 2026-12-20 (they are the logger build, -DHB_SECONDS=180):
 * it only runs on a start that handles an erase request, the file stays on cache and holds only this start's kernel
 * log. Only a -DNO_LOG bisect build leaves it out. */
static void save_kmsg(void) {
#ifndef NO_LOG
  char b[2048];
  int k = open(pth("/dev/kmsg"), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
  int o = open(pth(DIR_C "/" ERASE_PFX "kmsg"), O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (k >= 0 && o >= 0) {
    for (;;) {
      ssize_t n = read(k, b, sizeof b - 1);
      if (n < 0 && errno == EPIPE) continue;          /* overwritten records */
      if (n <= 0) break;                              /* EAGAIN: the end */
      if (b[n - 1] != '\n') b[n++] = '\n';
      if (write_all(o, b, (size_t)n, -1)) break;
    }
    fsync(o);
  }
  if (k >= 0) close(k);
  if (o >= 0) close(o);
  fsync_dir(DIR_C);
#endif
}

/* the request stays on cache: the next start does the whole wipe again before Android */
static void restart(void) __attribute__((noreturn));
static void restart(void) {
  elog("restarting the projector; the erase is done again at the next start");
  save_kmsg();
#ifndef HOST_TEST
  sleep(5);
#endif
  erase_restart();
  for (;;) {}
}

/* a stop: the request stays on cache, the projector goes to MBOOT standby; a wake-up (remote, voice) tries once
 * more. Used at the attempt cap and when a restart cannot be counted. Never handed to Android half erased: its init
 * would send it to VAVA's recovery. */
static void stop_standby(const char *why) __attribute__((noreturn));
static void stop_standby(const char *why) {
  elog("%s: no more restarts that come back on; the erase is tried again at the next wake-up", why);
  save_kmsg();
#ifndef HOST_TEST
  sleep(5);
#endif
  erase_restart_standby();
}

/* ------------------------------------------------------------------ small file helpers */

static uint64_t le64(const unsigned char *p) {
  uint64_t v = 0;
  for (int i = 7; i >= 0; i--) v = v << 8 | p[i];
  return v;
}
static uint32_t le32(const unsigned char *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

static int write_all(int fd, const void *p, size_t n, off_t off) {
  const unsigned char *b = p;
  while (n) {
    ssize_t r = off < 0 ? write(fd, b, n) : pwrite(fd, b, n, off);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) return -1;
    b += r; n -= (size_t)r;
    if (off >= 0) off += r;
  }
  return 0;
}

static ssize_t read_full(int fd, void *p, size_t n, off_t off) {
  unsigned char *b = p;
  size_t got = 0;
  while (got < n) {
    ssize_t r = pread(fd, b + got, n - got, off + (off_t)got);
    if (r < 0 && errno == EINTR) continue;
    if (r < 0) return -1;
    if (r == 0) break;
    got += (size_t)r;
  }
  return (ssize_t)got;
}

/* a small regular file (no link), at most cap-1 bytes, NUL-terminated; -1 when missing or not one */
static ssize_t read_small(const char *abs, char *buf, size_t cap) {
  int fd = open(pth(abs), O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  struct stat st;
  if (fd < 0) return -1;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size >= (off_t)cap) { close(fd); return -1; }
  ssize_t n = read_full(fd, buf, cap - 1, 0);
  close(fd);
  if (n < 0) return -1;
  buf[n] = 0;
  return n;
}

/* a sysfs/procfs/debugfs file: those report st_size 4096 (sysfs) or 0 whatever they hold, so read_small's size test
 * refused every sysfs file on the projector (device test 2026-12-18: "mmcblk0p24 is not named cache" at each start).
 * Whole content in at most cap-1 bytes (checked by reading to the end), NUL-terminated; -1 otherwise. */
static ssize_t read_kfile(const char *abs, char *buf, size_t cap) {
  int fd = open(pth(abs), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
  struct stat st;
  char extra;
  if (fd < 0) return -1;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode)) { close(fd); return -1; }
  ssize_t n = read_full(fd, buf, cap - 1, 0);
  if (n >= 0 && read_full(fd, &extra, 1, n) != 0) n = -1;          /* more than cap-1 bytes */
  close(fd);
  if (n < 0) return -1;
  buf[n] = 0;
  return n;
}

static int fsync_dir(const char *abs) {
  int d = open(pth(abs), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  if (d < 0) return -1;
  int r = fsync(d);
  close(d);
  return r;
}

/* temp file + fsync + rename + fsync of /cache/chroma; root 0600 */
static int put_file(const char *abs, const char *text) {
  char tmp[300];
  snprintf(tmp, sizeof tmp, "%s.tmp", abs);
  unlink(pth(tmp));
  int fd = open(pth(tmp), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (fd < 0) return -1;
  if (fchmod(fd, 0600) || write_all(fd, text, strlen(text), -1) || fsync(fd)) {
    close(fd);
    unlink(pth(tmp));
    return -1;
  }
  close(fd);
  if (rename(pth(tmp), pth(abs))) { unlink(pth(tmp)); return -1; }
  return fsync_dir(DIR_C);
}

static int drop_file(const char *abs) {
  if (unlink(pth(abs)) && errno != ENOENT) return -1;
  return fsync_dir(DIR_C);
}

/* "PARTNAME=<name>" line in a sysfs uevent file */
static int partname_is(const char *uevent, const char *name) {
  char b[4097];
  if (read_kfile(uevent, b, sizeof b) < 0) return 0;
  for (char *l = strtok(b, "\n"); l; l = strtok(NULL, "\n"))
    if (!strncmp(l, "PARTNAME=", 9) && !strcmp(l + 9, name)) return 1;
  return 0;
}

/* ------------------------------------------------------------------ mounts */

static int mount_cache(void) {
#ifdef HOST_TEST
  struct stat st;
  return stat(pth("/cache"), &st) || !S_ISDIR(st.st_mode) ? -1 : 0;
#else
  mkdir("/cache", 0770);
  return mount(CACHE_DEV, "/cache", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL);
#endif
}

static void umount_cache(void) {
  sync();
#ifndef HOST_TEST
  if (umount("/cache")) { elog("cache unmount: errno %d, detached", errno); umount2("/cache", MNT_DETACH); }
#endif
}

/* /cache/chroma: a real directory, root's, 0700 (anything else there is removed first) */
static int ensure_dir(void) {
  struct stat st;
  if (!lstat(pth(DIR_C), &st) && !S_ISDIR(st.st_mode)) unlink(pth(DIR_C));
  if (mkdir(pth(DIR_C), 0700) && errno != EEXIST) return -1;
  int fd = open(pth(DIR_C), O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) return -1;
  int bad = fstat(fd, &st) != 0;
#ifndef HOST_TEST
  if (!bad && (st.st_uid != 0 || st.st_gid != 0)) bad = fchown(fd, 0, 0) != 0;
#endif
  if (!bad && (st.st_mode & 07777) != 0700) bad = fchmod(fd, 0700) != 0;
  close(fd);
  return bad ? -1 : 0;
}

/* userdata is not mounted anywhere (/proc/mounts) */
static int data_unmounted(void) {
  char b[16384];
  int fd = open(pth("/proc/mounts"), O_RDONLY | O_CLOEXEC);
  if (fd < 0) return 0;
  ssize_t n = read_full(fd, b, sizeof b - 1, 0);
  close(fd);
  if (n < 0 || n == (ssize_t)sizeof b - 1) return 0;
  b[n] = 0;
  for (char *l = strtok(b, "\n"); l; l = strtok(NULL, "\n")) {
    char dev[256];
    if (sscanf(l, "%255s", dev) != 1) continue;
    if (strstr(dev, "mmcblk0p29") || strstr(dev, "by-name/userdata")) return 0;
  }
  return 1;
}

/* ------------------------------------------------------------------ the template */

struct tpl {
  unsigned char *buf;
  size_t len;
  uint64_t part, data_len, zero_bytes;
  uint32_t nz, nr, names_len;
  const unsigned char *zt, *rt, *names, *data;
};

static int ranges_ok(const unsigned char *t, uint32_t n, uint64_t part, uint64_t *sum) {
  uint64_t end = 0;
  *sum = 0;
  for (uint32_t i = 0; i < n; i++) {
    uint64_t o = le64(t + 16 * i), l = le64(t + 16 * i + 8);
    if (!l || o % BLK || l % BLK || o < end || o > part || l > part - o) return 0;
    end = o + l;
    *sum += l;
  }
  return 1;
}

/* zero ranges and runs never overlap (each list is sorted) */
static int lists_disjoint(const struct tpl *t) {
  uint32_t i = 0, j = 0;
  while (i < t->nz && j < t->nr) {
    uint64_t zo = le64(t->zt + 16 * i), zl = le64(t->zt + 16 * i + 8);
    uint64_t ro = le64(t->rt + 16 * j), rl = le64(t->rt + 16 * j + 8);
    if (zo < ro + rl && ro < zo + zl) return 0;
    if (zo < ro) i++; else j++;
  }
  return 1;
}

static const char *tpl_load(struct tpl *t) {
  struct stat st;
  memset(t, 0, sizeof *t);
  int fd = open(pth(F_TPL), O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) return "template-missing";
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size < TPL_HDR + 64 || st.st_size > TPL_MAX) {
    close(fd);
    return "template-size";
  }
  t->len = (size_t)st.st_size;
  t->buf = malloc(t->len);
  if (!t->buf) { close(fd); return "template-memory"; }
  ssize_t n = read_full(fd, t->buf, t->len, 0);
  close(fd);
  if (n != (ssize_t)t->len) return "template-read";
  unsigned char h[64];
  crypto_hash(h, t->buf, t->len - 64);
  if (memcmp(h, t->buf + t->len - 64, 64)) return "template-hash";
  const unsigned char *b = t->buf;
  if (memcmp(b, TPL_MAGIC, 8) || le32(b + 8) != TPL_VERSION || le32(b + 12) != 0) return "template-version";
  t->part = le64(b + 16);
  t->nz = le32(b + 24);
  t->nr = le32(b + 28);
  t->data_len = le64(b + 32);
  uint32_t nnames = le32(b + 40);
  t->names_len = le32(b + 44);
  if (t->nz > (1u << 22) || t->nr > (1u << 22) || t->names_len > 4096 || !nnames || t->part % BLK ||
      t->part < (1u << 20))
    return "template-header";
  uint64_t want = (uint64_t)TPL_HDR + 16ULL * t->nz + 16ULL * t->nr + t->names_len + t->data_len + 64;
  if (want != t->len) return "template-length";
  t->zt = b + TPL_HDR;
  t->rt = t->zt + 16 * (size_t)t->nz;
  t->names = t->rt + 16 * (size_t)t->nr;
  t->data = t->names + t->names_len;
  uint64_t rsum;
  if (!ranges_ok(t->zt, t->nz, t->part, &t->zero_bytes) || !ranges_ok(t->rt, t->nr, t->part, &rsum) ||
      rsum != t->data_len || !lists_disjoint(t))
    return "template-ranges";
  /* names: nnames NUL-terminated names, none empty, no '/' */
  uint32_t k = 0, cnt = 0;
  while (k < t->names_len) {
    const unsigned char *e = memchr(t->names + k, 0, t->names_len - k);
    if (!e || e == t->names + k || memchr(t->names + k, '/', (size_t)(e - t->names - k))) return "template-names";
    k = (uint32_t)(e - t->names) + 1;
    cnt++;
  }
  if (cnt != nnames) return "template-names";
  /* the first run must hold the ext4 superblock (offset 1024 in block 0) */
  if (!t->nr || le64(t->rt) != 0) return "template-superblock";
  if (t->data[1080] != 0x53 || t->data[1081] != 0xEF) return "template-superblock";
  return NULL;
}

static int name_allowed(const struct tpl *t, const char *name) {
  uint32_t k = 0;
  while (k < t->names_len) {
    const char *s = (const char *)t->names + k;
    if (!strcmp(s, name)) return 1;
    k += (uint32_t)strlen(s) + 1;
  }
  return 0;
}

/* ------------------------------------------------------------------ block device operations */

static int dev_size(int fd, uint64_t *out) {
#ifdef HOST_TEST
  struct stat st;
  if (fstat(fd, &st)) return -1;
  *out = (uint64_t)st.st_size;
  return 0;
#else
  return ioctl(fd, BLKGETSIZE64, out);
#endif
}

#ifdef HOST_TEST
static int host_fill(int fd, uint64_t off, uint64_t len, unsigned char v) {
  static unsigned char b[1 << 20];
  memset(b, v, sizeof b);
  while (len) {
    size_t n = len < sizeof b ? (size_t)len : sizeof b;
    if (write_all(fd, b, n, (off_t)off)) return -1;
    off += n; len -= n;
  }
  return 0;
}

/* a hole in the file (reads give zeros) */
static int host_punch(int fd, uint64_t off, uint64_t len) {
#if defined(__APPLE__)
  struct fpunchhole ph = { 0, 0, (off_t)off, (off_t)len };
  if (!fcntl(fd, F_PUNCHHOLE, &ph)) return 0;
#elif defined(__linux__)
  if (!fallocate(fd, FALLOC_FL_PUNCH_HOLE | FALLOC_FL_KEEP_SIZE, (off_t)off, (off_t)len)) return 0;
#endif
  return host_fill(fd, off, len, 0);
}
#endif

/* secure 1: BLKSECDISCARD; 0: BLKDISCARD. -1 with errno */
static int dev_discard(int fd, uint64_t off, uint64_t len, int secure) {
#ifdef HOST_TEST
  const char *m = discard_mode();
  if (secure && !strcmp(m, "sec-eio")) { errno = EIO; return -1; }   /* a buggy secure trim, plain discard works */
  if (!strcmp(m, "none") || (secure && strcmp(m, "zero") && strcmp(m, "garbage") && strcmp(m, "slow"))) {
    errno = EOPNOTSUPP;
    return -1;
  }
  if (!strcmp(m, "fail-later") && off > 0) { errno = EIO; return -1; }
  if (secure && !strcmp(m, "slow")) g_fake_ms += SEC_LIMIT_MS + 1000;
  if (!strcmp(m, "garbage")) return host_fill(fd, off, len, 0xA5);   /* a discard that does not zero */
  return host_punch(fd, off, len);
#else
  uint64_t r[2] = { off, len };
  return ioctl(fd, secure ? BLKSECDISCARD : BLKDISCARD, r);
#endif
}

static int dev_zeroout(int fd, uint64_t off, uint64_t len) {
#ifdef HOST_TEST
  if (fault("ZEROOUT_FAIL")) return -1;
  return host_fill(fd, off, len, 0);
#else
  uint64_t r[2] = { off, len };
  return ioctl(fd, BLKZEROOUT, r);
#endif
}

/* data on the eMMC, buffer cache dropped (the read-back reads the device) */
static void dev_flush(int fd) {
#ifdef HOST_TEST
  if (fault("FLUSH_FAIL")) { elog("flush: errno %d (warning: the read-back decides)", errno); return; }
#endif
  if (fdatasync(fd)) elog("flush: errno %d (warning: the read-back decides)", errno);
#ifndef HOST_TEST
  if (ioctl(fd, BLKFLSBUF, 0)) {
    /* the read-back must read the eMMC, not the page cache: drop the clean pages another way */
    elog("BLKFLSBUF: errno %d (warning: page cache dropped with fadvise)", errno);
    if (posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED)) elog("fadvise: failed (the read-back may read the cache)");
  }
#endif
}

/* ------------------------------------------------------------------ the wipe */

static const char *method_word(int m) { return m == M_SEC ? "secdiscard" : m == M_PLAIN ? "discard" : "nodiscard"; }

/* the whole partition discarded; *method M_SEC at the start, M_PLAIN after a fall back. A discard error never
 * fails the wipe (review 2026-12-18: after the point of no return that was a restart loop): a secure-discard error
 * falls back to plain discard, a plain-discard error leaves the rest undiscarded (M_NONE) and the wipe goes on with
 * the zero-out and the template, which rewrite every block the new file system uses. Only an EOPNOTSUPP on the very
 * first chunk returns WIPE_NODISCARD (the caller refuses on a first attempt, nothing written yet). */
static int discard_all(int fd, uint64_t size, int *method) {
  int pct = -1;
  if (*method == M_NONE) { elog("discard skipped"); return WIPE_OK; }
  for (uint64_t off = 0; off < size; off += CHUNK) {
    uint64_t len = size - off < CHUNK ? size - off : CHUNK;
    if (*method == M_SEC) {
      long long t0 = now_ms();
      if (!dev_discard(fd, off, len, 1)) {
        if (off == 0 && now_ms() - t0 > SEC_LIMIT_MS) {
          elog("secure discard of the first chunk took %lld ms: plain discard for the rest", now_ms() - t0);
          *method = M_PLAIN;
        }
        goto progress;
      }
      elog("secure discard at %llu: errno %d: plain discard from here", (unsigned long long)off, errno);
      *method = M_PLAIN;
    }
    if (dev_discard(fd, off, len, 0)) {
      if (off == 0 && errno == EOPNOTSUPP) return WIPE_NODISCARD;
      elog("discard at %llu: errno %d: the rest is not discarded, the wipe goes on", (unsigned long long)off, errno);
      *method = M_NONE;
      return WIPE_OK;
    }
progress:
    kill_point("mid_discard");
    {
      int p = (int)((off + len) * 100 / size);
      if (p / 10 != pct / 10) { elog("discard %d%%", p); pct = p; }
    }
  }
  return WIPE_OK;
}

/* plain zero writes (a BLKZEROOUT the eMMC or its driver refuses) */
static int write_zeros(int fd, uint64_t o, uint64_t l) {
  static const unsigned char z[1 << 20];
#ifdef HOST_TEST
  if (fault("ZEROWRITE_FAIL")) return -1;
#endif
  while (l) {
    size_t n = l < sizeof z ? (size_t)l : sizeof z;
    if (write_all(fd, z, n, (off_t)o)) return -1;
    o += n; l -= n;
  }
  return 0;
}

static int zero_ranges(int fd, const struct tpl *t) {
  int said = 0;
  for (uint32_t i = 0; i < t->nz; i++) {
    uint64_t o = le64(t->zt + 16 * i), l = le64(t->zt + 16 * i + 8);
    while (l) {
      uint64_t n = l < CHUNK ? l : CHUNK;
      if (dev_zeroout(fd, o, n)) {
        if (!said++) elog("zero-out at %llu: errno %d: written as zeros", (unsigned long long)o, errno);
        if (write_zeros(fd, o, n)) { elog("zero write at %llu: errno %d", (unsigned long long)o, errno); return -1; }
      }
      o += n; l -= n;
    }
  }
  return 0;
}

static int write_runs(int fd, const struct tpl *t) {
  const unsigned char *d = t->data;
  for (uint32_t i = 0; i < t->nr; i++) {
    uint64_t o = le64(t->rt + 16 * i), l = le64(t->rt + 16 * i + 8);
#ifdef HOST_TEST
    if (fault("WRITE_FAIL")) { elog("write at %llu: errno %d", (unsigned long long)o, errno); return -1; }
#endif
    if (write_all(fd, d, (size_t)l, (off_t)o)) { elog("write at %llu: errno %d", (unsigned long long)o, errno); return -1; }
    d += l;
    if (i == t->nr / 2) kill_point("mid_runs");
  }
  return 0;
}

static int read_back(int fd, const struct tpl *t) {
  static unsigned char b[1 << 20];
  const unsigned char *d = t->data;
#ifdef HOST_TEST
  if (fault("READBACK_FAIL")) { elog("read-back of the run at 0 differs"); return -1; }
#endif
  for (uint32_t i = 0; i < t->nr; i++) {
    uint64_t o = le64(t->rt + 16 * i), l = le64(t->rt + 16 * i + 8);
    for (uint64_t k = 0; k < l;) {
      size_t n = l - k < sizeof b ? (size_t)(l - k) : sizeof b;
      if (read_full(fd, b, n, (off_t)(o + k)) != (ssize_t)n || memcmp(b, d + k, n)) {
        elog("read-back of the run at %llu differs", (unsigned long long)o);
        return -1;
      }
      k += n;
    }
    d += l;
  }
  for (uint32_t i = 0; i < t->nz; i++) {
    uint64_t o = le64(t->zt + 16 * i), l = le64(t->zt + 16 * i + 8);
    for (uint64_t k = 0; k < l;) {
      size_t n = l - k < sizeof b ? (size_t)(l - k) : sizeof b;
      if (read_full(fd, b, n, (off_t)(o + k)) != (ssize_t)n) return -1;
      for (size_t j = 0; j < n; j++)
        if (b[j]) { elog("zeroed range at %llu is not zero", (unsigned long long)o); return -1; }
      k += n;
    }
  }
  return 0;
}

/* userdata mounted as ext4, only the template's root entries, /chroma/erase-done = nonce, unmounted */
static int mount_check(const struct tpl *t, const char *nonce) {
#ifdef HOST_TEST
  unsigned char sb[2];
  int fd = open(pth(DATA_DEV), O_RDONLY | O_CLOEXEC);
  int ok = fd >= 0 && read_full(fd, sb, 2, 1080) == 2 && sb[0] == 0x53 && sb[1] == 0xEF;
  if (fd >= 0) close(fd);
  (void)t;
  (void)name_allowed;     /* the root entries are checked by the test (debugfs), not here */
  static int calls;
  if (busy_mount()) { elog("new file system does not mount: errno %d", errno); return -1; }
  const char *mf = getenv("CHROMA_ERASE_MOUNT_FAIL");      /* "once" or "always" */
  calls++;
  if (!ok || (mf && (!strcmp(mf, "always") || (!strcmp(mf, "once") && calls == 1)))) return -1;
  char line[80];
  snprintf(line, sizeof line, "%s\n", nonce);
  fd = open(pth("/userdata-done"), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
  if (fd < 0 || write_all(fd, line, strlen(line), -1) || fsync(fd)) { if (fd >= 0) close(fd); return -1; }
  close(fd);
  return 0;
#else
  mkdir("/mnt", 0755);
  if (mount(DATA_DEV, "/mnt", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, NULL)) {
    elog("new file system does not mount: errno %d", errno);
    return -1;
  }
  int ok = 1;
  DIR *d = opendir("/mnt");
  struct dirent *e;
  if (!d) ok = 0;
  while (ok && (e = readdir(d)))
    if (strcmp(e->d_name, ".") && strcmp(e->d_name, "..") && !name_allowed(t, e->d_name)) {
      elog("new file system holds an unexpected entry");
      ok = 0;
    }
  if (d) closedir(d);
  if (ok) {
    char line[80];
    snprintf(line, sizeof line, "%s\n", nonce);
    ok = 0;
    if ((!mkdir("/mnt/chroma", 0711) || errno == EEXIST) && !chmod("/mnt/chroma", 0711)) {
      int fd = open("/mnt/chroma/erase-done", O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0600);
      if (fd >= 0) {
        ok = !write_all(fd, line, strlen(line), -1) && !fsync(fd);
        close(fd);
      }
      int dd = open("/mnt/chroma", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
      if (dd >= 0) { fsync(dd); close(dd); }
    }
    if (!ok) elog("erase-done not written on the new file system");
  }
  if (umount("/mnt")) { elog("new file system does not unmount: errno %d", errno); umount2("/mnt", MNT_DETACH); return -1; }
  return ok ? 0 : -1;
#endif
}

/* /chroma/erase-done on userdata holds this nonce (read-only mount, journal not replayed); 1 yes, 0 no */
static int done_marker(const char *nonce) {
  char b[80], want[80];
  snprintf(want, sizeof want, "%s\n", nonce);
#ifdef HOST_TEST
  if (busy_mount()) return 0;
  if (read_small("/userdata-done", b, sizeof b) < 0) return 0;
  return !strcmp(b, want);
#else
  mkdir("/mnt", 0755);
  if (mount(DATA_DEV, "/mnt", "ext4", MS_RDONLY | MS_NOATIME | MS_NOSUID | MS_NODEV, "noload")) return 0;
  int fd = open("/mnt/chroma/erase-done", O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
  ssize_t n = fd >= 0 ? read_full(fd, b, sizeof b - 1, 0) : -1;
  if (fd >= 0) close(fd);
  if (umount("/mnt")) umount2("/mnt", MNT_DETACH);
  if (n < 0) return 0;
  b[n] = 0;
  return !strcmp(b, want);
#endif
}

static const char *g_step = "write";      /* the step of the last WIPE_IO, for erase.result */

/* userdata for the wipe: read-write, O_EXCL (nobody can mount it meanwhile) */
static int data_open(int dry) {
#ifdef HOST_TEST
  int fd = open(pth(DATA_DEV), (dry ? O_RDONLY : O_RDWR) | O_CLOEXEC);
  g_excl = fd >= 0 && !dry;
#else
  int fd = open(DATA_DEV, (dry ? O_RDONLY : O_RDWR | O_EXCL) | O_CLOEXEC);
#endif
  return fd;
}

static void data_close(int *fd) {
  if (*fd >= 0) close(*fd);
  *fd = -1;
#ifdef HOST_TEST
  g_excl = 0;
#endif
}

/* one wipe of userdata: discard, zero the in-use ranges, write the runs, flush, read back, then (userdata closed:
 * while it is open O_EXCL the kernel refuses every mount of it with EBUSY, device 2026-12-19) the mount check.
 * *fd is opened again when closed. */
static int wipe(int *fd, const struct tpl *t, const char *nonce, int *method) {
  long long t0 = now_ms();
#ifdef HOST_TEST
  unlink(pth("/userdata-done"));                     /* on the projector it lives on userdata: discarded */
#endif
  if (*fd < 0 && (*fd = data_open(0)) < 0) { elog("userdata open: errno %d", errno); g_step = "open"; return WIPE_IO; }
  int r = discard_all(*fd, t->part, method);
  if (r) return r;
  elog("discarded (%s) in %lld ms", method_word(*method), now_ms() - t0);
  t0 = now_ms();
  if (zero_ranges(*fd, t)) { g_step = "zero"; return WIPE_IO; }
  kill_point("after_zero");
  if (write_runs(*fd, t)) { g_step = "write"; return WIPE_IO; }
  dev_flush(*fd);
  elog("template written (%llu bytes zeroed, %llu written) in %lld ms", (unsigned long long)t->zero_bytes,
       (unsigned long long)t->data_len, now_ms() - t0);
  if (read_back(*fd, t)) return WIPE_READBACK;
  kill_point("after_readback");
  data_close(fd);
  if (mount_check(t, nonce)) return WIPE_MOUNT;
  return WIPE_OK;
}

/* ------------------------------------------------------------------ cache clean-up */

static int rm_tree_at(int dfd, const char *name, int depth) {
  struct stat st;
  if (fstatat(dfd, name, &st, AT_SYMLINK_NOFOLLOW)) return errno == ENOENT ? 0 : -1;
  if (!S_ISDIR(st.st_mode)) return unlinkat(dfd, name, 0);
  if (depth > 32) return -1;
  int fd = openat(dfd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) return -1;
  DIR *d = fdopendir(fd);
  if (!d) { close(fd); return -1; }
  struct dirent *e;
  int bad = 0;
  while ((e = readdir(d)))
    if (strcmp(e->d_name, ".") && strcmp(e->d_name, "..") && rm_tree_at(dirfd(d), e->d_name, depth + 1)) bad = 1;
  closedir(d);
  return bad ? -1 : unlinkat(dfd, name, AT_REMOVEDIR);
}

/* every file and folder on cache except lost+found, chroma/erase.* and chroma/testkit */
static void clean_cache(void) {
  int bad = 0;
  DIR *d = opendir(pth("/cache"));
  struct dirent *e;
  if (!d) { elog("cache clean-up: cannot list /cache"); return; }
  while ((e = readdir(d))) {
    if (!strcmp(e->d_name, ".") || !strcmp(e->d_name, "..") || !strcmp(e->d_name, "lost+found") ||
        !strcmp(e->d_name, "chroma"))
      continue;
    if (rm_tree_at(dirfd(d), e->d_name, 0)) bad = 1;
  }
  closedir(d);
  kill_point("mid_cleanup");
  d = opendir(pth(DIR_C));
  if (d) {
    while ((e = readdir(d))) {
      if (!strcmp(e->d_name, ".") || !strcmp(e->d_name, "..") || !strncmp(e->d_name, "erase.", 6) ||
          !strcmp(e->d_name, "testkit"))
        continue;
#if CHROMA_ANDROID == 16
      if (!strncmp(e->d_name, ERASE_PFX, sizeof ERASE_PFX - 1)) continue;   /* erase.* (the guard) kept above */
#endif
      if (rm_tree_at(dirfd(d), e->d_name, 0)) bad = 1;
    }
    closedir(d);
  }
  if (bad) elog("cache clean-up: some entries could not be removed");
  sync();
}

/* FITRIM of /cache's free space; ms taken, -1 on failure */
static long long trim_cache(void) {
  long long t0 = now_ms();
#ifndef HOST_TEST
  int fd = open("/cache", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  if (fd < 0) return -1;
  struct fstrim_range r = { 0, (uint64_t)-1, 0 };
  int rc = ioctl(fd, FITRIM, &r);
  close(fd);
  if (rc) { elog("FITRIM of cache: errno %d", errno); return -1; }
#endif
  return now_ms() - t0;
}

/* ------------------------------------------------------------------ request and state */

struct req { int dry; char nonce[33]; };
struct state { int kind; long n; char nonce[33]; };   /* kind 0 none, 1 attempt, 2 data-done */

static int hex32(const char *s) {
  if (strlen(s) != 32) return 0;
  for (int i = 0; i < 32; i++)
    if (!((s[i] >= '0' && s[i] <= '9') || (s[i] >= 'a' && s[i] <= 'f'))) return 0;
  return 1;
}

/* 1 a request, 0 none, -1 a bad one */
static int read_req(struct req *r) {
  struct stat st;
  char b[256], mode[8], nonce[40], tail[4];
  if (lstat(pth(F_REQ), &st)) return errno == ENOENT ? 0 : -1;
  if (!S_ISREG(st.st_mode) || (st.st_mode & 07777) != 0600 || st.st_nlink != 1 || st.st_size >= 256) return -1;
#ifndef HOST_TEST
  if (st.st_uid != 0) return -1;
#endif
  ssize_t n = read_small(F_REQ, b, sizeof b);
  if (n <= 0 || b[n - 1] != '\n' || strchr(b, '\n') != b + n - 1) return -1;
  if (sscanf(b, "chroma-erase 1 %7s %39s%3s", mode, nonce, tail) != 2) return -1;
  if (strcmp(mode, "real") && strcmp(mode, "dry")) return -1;
  if (!hex32(nonce)) return -1;
  char canon[256];
  snprintf(canon, sizeof canon, "chroma-erase 1 %s %s\n", mode, nonce);
  if (strcmp(canon, b)) return -1;
  r->dry = !strcmp(mode, "dry");
  memcpy(r->nonce, nonce, 33);
  return 1;
}

static void read_state(struct state *s) {
  char b[128], w[16], nonce[40], tail[4];
  long n;
  memset(s, 0, sizeof *s);
  if (read_small(F_STATE, b, sizeof b) <= 0) return;
  if (sscanf(b, "attempt %ld %39s%3s", &n, nonce, tail) == 2 && n > 0 && n < 1000000 && hex32(nonce)) {
    s->kind = 1;
    s->n = n;
  } else if (sscanf(b, "%15s %39s%3s", w, nonce, tail) == 2 && !strcmp(w, "data-done") && hex32(nonce)) {
    s->kind = 2;
  } else {
    return;
  }
  memcpy(s->nonce, nonce, 33);
}

/* nothing changed: erase.req -> erase.failed, erase.result "refused <why>", erase.state removed */
static void refuse(const char *why) {
  char line[96];
  elog("erase refused: %s (nothing changed)", why);
  if (rename(pth(F_REQ), pth(F_FAILED)) && errno != ENOENT) unlink(pth(F_REQ));
  fsync_dir(DIR_C);
  snprintf(line, sizeof line, "refused %s\n", why);
  if (put_file(F_RESULT, line)) elog("erase.result not written");
  drop_file(F_STATE);
}

/* ------------------------------------------------------------------ dry run */

static void sys_word(const char *abs, char *out, size_t cap) {
  char b[64];
  snprintf(out, cap, "-");
  if (read_kfile(abs, b, sizeof b) <= 0) return;
  b[strcspn(b, " \n")] = 0;
  if (*b) snprintf(out, cap, "%s", b);
}

/* EXT_CSD byte 231 (SEC_FEATURE_SUPPORT) from debugfs, "-" when not available */
static void sec_feature(char *out, size_t cap) {
  snprintf(out, cap, "-");
#ifndef HOST_TEST
  mkdir("/sys/kernel/debug", 0700);
  int mounted = !mount("debugfs", "/sys/kernel/debug", "debugfs", 0, NULL);
  DIR *d = opendir("/sys/kernel/debug/mmc0");
  struct dirent *e;
  while (d && (e = readdir(d))) {
    if (strncmp(e->d_name, "mmc0:", 5)) continue;
    char p[128], b[1100];
    snprintf(p, sizeof p, "/sys/kernel/debug/mmc0/%s/ext_csd", e->d_name);
    if (read_kfile(p, b, sizeof b) >= 464) snprintf(out, cap, "0x%c%c", b[462], b[463]);
    break;
  }
  if (d) closedir(d);
  if (mounted) umount("/sys/kernel/debug");
#endif
}

static void dry_run(const struct tpl *t) {
  char mx[32], gr[32], zd[32], sec[16], line[300];
  sys_word("/sys/block/mmcblk0/queue/discard_max_bytes", mx, sizeof mx);
  sys_word("/sys/block/mmcblk0/queue/discard_granularity", gr, sizeof gr);
  sys_word("/sys/block/mmcblk0/queue/discard_zeroes_data", zd, sizeof zd);
  sec_feature(sec, sizeof sec);
  long long ms = trim_cache();
  snprintf(line, sizeof line,
           "dry ok tpl=%llu zero=%llu runs=%u ranges=%u discard_max=%s gran=%s zeroes=%s sec=%s fitrim_ms=%lld\n",
           (unsigned long long)t->data_len, (unsigned long long)t->zero_bytes, t->nr, t->nz, mx, gr, zd, sec, ms);
  elog("%.*s", (int)strlen(line) - 1, line);
  if (drop_file(F_REQ)) elog("dry run: erase.req not removed");
  if (put_file(F_RESULT, line)) elog("erase.result not written");
}

/* ------------------------------------------------------------------ main step */

/* data is done: cache emptied, request and state removed, result written. note: NULL, "unchecked" (read back
 * exactly, the mount check failed) or "unverified" (written and flushed without error, the read-back differed) */
static void finish(long attempts, long long secs, int method, const char *note) {
  char line[96];
  clean_cache();
  long long ms = trim_cache();
  elog("cache cleaned, FITRIM %lld ms", ms);
  snprintf(line, sizeof line, "done %ld %lld %s%s%s\n", attempts, secs, method ? method_word(method) : "-",
           note ? " " : "", note ? note : "");
  if (put_file(F_RESULT, line)) elog("erase.result not written");
  /* a power cut before this: the next start sees data-done (or erase-done) and only cleans up again */
  if (drop_file(F_REQ)) elog("erase.req not removed");
  kill_point("after_req_gone");
  drop_file(F_STATE);
  elog("erase done: %.*s", (int)strlen(line) - 1, line);
}

/* after the point of no return, nothing more can be done in this start: attempt n is on cache. Below the cap a
 * restart (back ON, see erase_restart); at the cap erase.result "failed <step> <n>" and a standby restart */
static void give_up_start(long n, const char *step) __attribute__((noreturn));
static void give_up_start(long n, const char *step) {
  char line[96];
  if (n < MAX_ATTEMPTS) restart();
  snprintf(line, sizeof line, "failed %s %ld\n", step, n);
  if (put_file(F_RESULT, line)) elog("erase.result not written");
  stop_standby("attempt cap reached");
}

/* the checks before anything changes; NULL when all pass, else the reason word. fd: userdata, open */
static const char *checks(struct tpl *t, int dry, int *fd) {
  const char *why;
  uint64_t size = 0;
  *fd = -1;
  if (!partname_is(DATA_SYS, "userdata")) return "partname-userdata";
  if (!partname_is(CACHE_SYS, "cache")) return "partname-cache";
  if (!data_unmounted()) return "userdata-mounted";
  if ((why = tpl_load(t))) return why;
  *fd = data_open(dry);
  if (*fd < 0) return "userdata-open";
  if (dev_size(*fd, &size) || size != t->part) {
    elog("userdata is %llu bytes, the template %llu", (unsigned long long)size, (unsigned long long)t->part);
    return "userdata-size";
  }
  if (put_file(DIR_C "/" ERASE_PFX "probe", "probe\n") || drop_file(DIR_C "/" ERASE_PFX "probe")) return "cache-write";
  return NULL;
}

/* 0: nothing asked (no request, no wipe started); 1: a request or a started wipe was handled (refused, dry run,
 * done). Restarts never return. */
static int handle(void) {
  struct req rq;
  struct state st;
  struct tpl t;
#ifdef ERASE_SECURE
  int fd = -1, method = M_SEC;
#else
  int fd = -1, method = M_PLAIN;        /* secure trim: untested on this eMMC and possibly very slow (review) */
#endif
  memset(&t, 0, sizeof t);
  int r = read_req(&rq);
  read_state(&st);
  if (r == 0 && st.kind != 1) {
    if (st.kind == 2) drop_file(F_STATE);      /* power cut after the request was removed */
    return 0;
  }
  if (r <= 0) {
    /* a request missing or no longer readable after a wipe had started: the state's nonce goes on with it
     * (userdata may be half erased: it is never handed over like that) */
    if (st.kind == 1) {
      elog("request missing or unreadable, but a wipe was started: going on");
      rq.dry = 0;
      memcpy(rq.nonce, st.nonce, 33);
    } else {
      refuse("request");
      return 1;
    }
  }
  int same = st.kind && !strcmp(st.nonce, rq.nonce);
  if (same && st.kind == 2) {
    elog("userdata already erased for this request: clean-up only");
    finish(0, 0, M_NONE, NULL);
    return 1;
  }
  int ponr = same && st.kind == 1;
  char line[96];
  const char *why = checks(&t, rq.dry, &fd);
  if (why) {
    data_close(&fd);
    if (ponr) {
      /* counted like a failed wipe: a check that keeps failing (e.g. the template) cannot loop forever */
      long n = st.n + 1;
      elog("check %s failed after a wipe started: userdata may be half erased, not handed over", why);
      snprintf(line, sizeof line, "attempt %ld %s\n", n, rq.nonce);
      if (put_file(F_STATE, line)) stop_standby("erase.state not written after a wipe started");
      snprintf(line, sizeof line, "check-%s", why);
      give_up_start(n, line);
    }
    refuse(why);
    free(t.buf);
    return 1;
  }
  if (rq.dry) {
    dry_run(&t);
    data_close(&fd);
    free(t.buf);
    return 1;
  }
  if (ponr) {
    /* a power cut between the check of the new file system and data-done (only after a wipe started: the
     * owner's own /data is never mounted here). userdata closed first: open O_EXCL it cannot be mounted */
    data_close(&fd);
    if (done_marker(rq.nonce)) {
      elog("userdata already holds this request's new file system: clean-up only");
      snprintf(line, sizeof line, "data-done %s\n", rq.nonce);
      if (put_file(F_STATE, line)) elog("data-done not written");
      finish(st.n, 0, M_NONE, NULL);
      free(t.buf);
      return 1;
    }
  }
  long n = ponr ? st.n + 1 : 1;
  snprintf(line, sizeof line, "attempt %ld %s\n", n, rq.nonce);
  if (put_file(F_STATE, line)) {
    data_close(&fd);
    if (ponr) stop_standby("erase.state not written after a wipe started");
    refuse("state");
    free(t.buf);
    return 1;
  }
  /* ---- point of no return: from here on userdata may be garbage until the wipe has finished ---- */
  kill_point("after_state");
  elog("erase attempt %ld: discarding userdata (%llu bytes)", n, (unsigned long long)t.part);
  long long t0 = now_ms();
  r = WIPE_IO;
  for (int k = 0; k < 2 && r != WIPE_OK; k++) {
    r = wipe(&fd, &t, rq.nonce, &method);
    if (r == WIPE_NODISCARD && n == 1 && k == 0) {
      /* the first discard of the first attempt was refused by the eMMC: nothing was written */
      data_close(&fd);
      refuse("no-discard");
      free(t.buf);
      return 1;
    }
    if (r == WIPE_NODISCARD) {           /* a later attempt: wipe without discard rather than restart forever */
      method = M_NONE;
      r = wipe(&fd, &t, rq.nonce, &method);
    }
    if (r != WIPE_OK) elog("wipe failed (try %d of 2)", k + 1);
  }
  data_close(&fd);
  /* A failure a restart cannot change must not restart (device 2026-12-19: a mount check failing at every start
   * kept the projector at the boot logo until a USB reinstall):
   *  - WIPE_MOUNT: every in-use block was read back equal to the template (the USB install's empty userdata, which
   *    Android 13 mounts): handed over now, "unchecked".
   *  - WIPE_READBACK: every write and the flush succeeded; a fault of the check is likelier than of the data after
   *    MAX_ATTEMPTS starts: then handed over, "unverified".
   *  - WIPE_IO: the eMMC refused to open, zero or write: restart, at the cap standby (give_up_start). */
  const char *note = NULL;
  if (r == WIPE_MOUNT) {
    elog("the template was read back exactly; the mount check failed: handed over unchecked");
    note = "unchecked";
  } else if (r == WIPE_READBACK) {
    if (n < MAX_ATTEMPTS) restart();
    elog("attempt %ld: the read-back still differs after writes without error: handed over unverified", n);
    note = "unverified";
  } else if (r != WIPE_OK) {
    give_up_start(n, g_step);
  }
  kill_point("before_data_done");
  snprintf(line, sizeof line, "data-done %s\n", rq.nonce);
  if (put_file(F_STATE, line)) elog("data-done not written (the new file system's erase-done stops a second wipe)");
  kill_point("after_data_done");
  finish(n, (now_ms() - t0) / 1000, method, note);
  free(t.buf);
  return 1;
}

#if CHROMA_ANDROID == 16
/* ------------------------------------------------------------------ rollback guard for 13 (Android 16 builds)
 *
 * 16 upgrades /data on its first start; 13 cannot read it and would loop at start. If MBOOT's boot fallback rolls
 * the projector back to 13's boot and system, 1.0's unchanged starter must wipe userdata first (user decision
 * 2026-12-20: data loss on such a rollback is accepted). So at every start, with cache mounted, 16 makes sure
 * /cache/chroma/erase.req is a request 1.0's starter accepts as a real erase: root's, 0600, one link, exactly
 * "chroma-erase 1 real <32 lowercase hex>\n". A valid one is left as it is (the nonce stays). 16 never acts on it
 * itself (its own erase is erase16.*). Any failure is logged and the start goes on: never a restart, never standby.
 * Nothing but /cache/chroma is touched; userdata is never opened. */

#define GUARD_HEAD "chroma-erase 1 real "
#define GUARD_LEN  (sizeof GUARD_HEAD - 1 + 32 + 1)

static int guard_valid(void) {
  struct stat st;
  char b[GUARD_LEN + 2];
  if (lstat(pth(F_GUARD), &st) || !S_ISREG(st.st_mode) || (st.st_mode & 07777) != 0600 || st.st_nlink != 1 ||
      st.st_size != (off_t)GUARD_LEN)
    return 0;
#ifndef HOST_TEST
  if (st.st_uid != 0) return 0;
#endif
  if (read_small(F_GUARD, b, sizeof b) != (ssize_t)GUARD_LEN) return 0;
  if (memcmp(b, GUARD_HEAD, sizeof GUARD_HEAD - 1) || b[GUARD_LEN - 1] != '\n') return 0;
  b[GUARD_LEN - 1] = 0;
  return hex32(b + sizeof GUARD_HEAD - 1);
}

void erase_guard_for_13(void) {
  unsigned char rnd[16];
  char line[GUARD_LEN + 1];
  struct stat st;
  if (guard_valid()) return;
  /* random nonce: /dev/urandom (devtmpfs on the projector; never blocks) */
  int ur = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
  ssize_t got = ur >= 0 ? read_full(ur, rnd, sizeof rnd, 0) : -1;
  if (ur >= 0) close(ur);
  if (got != (ssize_t)sizeof rnd) { elog("rollback guard not written: no random nonce"); return; }
  memcpy(line, GUARD_HEAD, sizeof GUARD_HEAD - 1);
  for (int i = 0; i < 16; i++) snprintf(line + sizeof GUARD_HEAD - 1 + 2 * i, 3, "%02x", rnd[i]);
  line[GUARD_LEN - 1] = '\n';
  line[GUARD_LEN] = 0;
  /* a folder there (rename cannot replace it) is removed; a link is replaced by the rename itself */
  if (!lstat(pth(F_GUARD), &st) && S_ISDIR(st.st_mode)) {
    int d = open(pth(DIR_C), O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (d >= 0) { rm_tree_at(d, "erase.req", 0); close(d); }
  }
  unlink(pth(F_GUARD_TMP));
  int fd = open(pth(F_GUARD_TMP), O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (fd < 0) { elog("rollback guard not written: errno %d", errno); return; }
  if (fchmod(fd, 0600) || write_all(fd, line, GUARD_LEN, -1) || fsync(fd)) {
    elog("rollback guard not written: errno %d", errno);
    close(fd);
    unlink(pth(F_GUARD_TMP));
    return;
  }
  close(fd);
  if (rename(pth(F_GUARD_TMP), pth(F_GUARD))) {
    elog("rollback guard not written: rename errno %d", errno);
    unlink(pth(F_GUARD_TMP));
    return;
  }
  if (fsync_dir(DIR_C)) elog("rollback guard: fsync of /cache/chroma failed");
  elog("rollback guard for 13 written (erase.req)");
}
#endif

/* the boot id of this start on cache: chroma-ota booted compares it (the running boot image can erase) */
static void mark_support(void) {
  char id[80], old[80];
  if (read_small(BOOT_ID, id, sizeof id) <= 0) return;
  if (read_small(F_SUPPORT, old, sizeof old) > 0 && !strcmp(id, old)) return;
  if (put_file(F_SUPPORT, id)) elog("erase.support not written");
}

/* userdata mounts as ext4 (read-only, journal not replayed, unmounted again): 1 yes, 0 no. Nothing holds userdata
 * open here (an O_EXCL open would make the kernel refuse the mount: EBUSY, device 2026-12-19) */
static int data_mounts(void) {
#ifdef HOST_TEST
  unsigned char sb[2];
  if (busy_mount()) return 0;
  int fd = open(pth(DATA_DEV), O_RDONLY | O_CLOEXEC);
  int ok = fd >= 0 && read_full(fd, sb, 2, 1080) == 2 && sb[0] == 0x53 && sb[1] == 0xEF;
  if (fd >= 0) close(fd);
  return ok;
#else
  mkdir("/mnt", 0755);
  if (mount(DATA_DEV, "/mnt", "ext4", MS_RDONLY | MS_NOATIME | MS_NOSUID | MS_NODEV, "noload")) {
    elog("userdata does not mount: errno %d", errno);
    return 0;
  }
  if (umount("/mnt")) umount2("/mnt", MNT_DETACH);
  return 1;
#endif
}

/* Cache is named cache but does not mount, or /cache/chroma is not usable (review I5): erase.req and erase.state
 * cannot be read, so a wipe cut halfway (power cut, then a cache that no longer mounts) cannot be told from a
 * normal start. userdata is never handed to Android's init unmountable: init would send it to VAVA's Android 9
 * recovery with --wipe_data (spec "Why a broken /data is the worst case"). So:
 *  - userdata not named userdata: not this layout, the erase never touched it: Android starts as before;
 *  - userdata mounts as ext4: the owner's data, or a finished erase: Android starts;
 *  - else: a standby restart (no misc link: MBOOT standby, wakes by remote or voice; never an ON loop at the boot
 *    logo without fan control). Each wake-up looks again; a USB reinstall is the way out if cache stays broken.
 * Nothing is written anywhere on this path. */
static void cache_unusable(void) {
  if (!partname_is(DATA_SYS, "userdata")) {
    elog("mmcblk0p29 is not named userdata: handed over unchecked");
    return;
  }
  if (!data_unmounted()) {
    elog("userdata already mounted: handed over");
    return;
  }
  if (data_mounts()) {
    elog("userdata mounts as ext4: handed over");
    return;
  }
  elog("cache not usable and userdata does not mount (perhaps an erase cut halfway): not handed over to Android");
  erase_restart_standby();
}

void erase_boot_step(void) {
#ifndef HOST_TEST
  mkdir("/sys", 0755);
  int sys_mounted = !mount("sysfs", "/sys", "sysfs", 0, NULL);
#endif
  if (!partname_is(CACHE_SYS, "cache")) {
    /* not this layout: the erase (which needs PARTNAME=cache) can never have started */
    elog("mmcblk0p24 is not named cache: no erase check this start");
  } else if (mount_cache()) {
    elog("cache not mounted (errno %d): no erase check this start", errno);
    cache_unusable();
  } else {
    if (ensure_dir()) {
      elog("/cache/chroma not usable: no erase check this start");
      umount_cache();
      cache_unusable();
    } else {
      mark_support();
#if CHROMA_ANDROID == 16
      erase_guard_for_13();               /* before the erase16 step: it may restart and never return */
#endif
      if (handle()) save_kmsg();
      umount_cache();
    }
  }
#ifndef HOST_TEST
  if (sys_mounted) umount2("/sys", MNT_DETACH);
#endif
}

#ifdef HOST_TEST
int main(void) {
  const char *r = getenv("CHROMA_ERASE_ROOT");
  if (!r || !*r || strlen(r) > 300) { fprintf(stderr, "CHROMA_ERASE_ROOT not set\n"); return 2; }
  snprintf(g_root, sizeof g_root, "%s", r);
  unlink(pth("/dev/kmsg"));                                  /* the kernel log starts empty at each start */
  const char *c = getenv("CHROMA_ERASE_CHUNK");
  if (c && atoll(c) >= BLK && atoll(c) % BLK == 0) g_chunk = (uint64_t)atoll(c);
  const char *call = getenv("CHROMA_ERASE_CALL");             /* starter.c's restarts, called directly */
  if (call && !strcmp(call, "restart_standby")) erase_restart_standby();
  if (call && !strcmp(call, "restart")) erase_restart();
  erase_boot_step();
  return 0;
}
#endif
