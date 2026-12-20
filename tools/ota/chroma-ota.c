/* chroma-ota: the root helper of the over-the-air update (plan 2026-12-17-ota-github, Task 8).
 *
 *   chroma-ota stage    incoming/ (Prism's verified download, with READY) -> staged/, checked again here,
 *                       then the rollback copy of the running boot and system partitions -> rollback/
 *   chroma-ota apply    checks everything again, puts the apply script in 3rd_rw/upgrade/MTKUpgrade.bin
 *                       (its own sector filled in; only the system pieces that differ from the running system,
 *                       see "system pieces" below), arms MBOOT's internal update (5 env keys), restarts
 *   chroma-ota booted   after each start (boot token written): result of an install, clean-up, incoming/
 *   chroma-ota clear    forgets the download (never the rollback copy while an install is pending)
 *   chroma-ota erase    Prism's "Restore Factory Settings" (spec 2026-12-17-prism-erase-user-data-design.md):
 *                       refuses while any update is armed or pending, else writes /cache/chroma/erase.req and
 *                       restarts; the boot image's starter (tools/bootlog/erase.c) wipes userdata before Android
 *
 * Runs as root, started by init (chroma-ota.rc) on sys.chroma.ota=stage|apply|clear|erase; `booted` from
 * chroma-probe.sh. Safety rules:
 *   - writes nothing outside /data/chroma/ota/, except: the two MPOOL env copies through ota-env.c
 *     (mboot-env.py's rules, the six allowed keys only, values checked here) and
 *     /data/vendor/3rd_rw/upgrade/MTKUpgrade.bin, and (erase only) /cache/chroma/. Partitions are only ever
 *     read (boot, system); erase does not even load MPOOL for writing.
 *   - every file under /data/chroma/ota is reached with openat() from directory fds opened without
 *     following any link, /data/chroma and /data/chroma/ota must be root's and not group/other writable.
 *   - every refusal logs one line and changes nothing in MPOOL or 3rd_rw.
 *   - one run at a time (flock on /data/chroma/ota/.lock): a second run exits at once.
 *   - uses no other update path of the system and accepts no file it did not check against the
 *     manifest signed with our key (/system/etc/chroma/ota-pub.bin).
 *   - sys.chroma.ota is only a doorbell (any app could set it while SELinux is permissive): stage, apply
 *     and clear run only when Prism's request file incoming/REQUEST (a regular file owned by Prism's uid,
 *     like incoming/ itself) holds that same command; it is deleted when taken. The property is set back
 *     to idle when the request is taken and again at the end.
 *
 * Host tests (tools/tests/test_chroma_ota.py) build it with -DHOST_TEST: every path is under
 * $CHROMA_OTA_ROOT, and props, free space, FIEMAP, the 3rd_rw partition and setprop are files there
 * (props, free, fiemap, 3rd_rw-sectors, setprops, powerctl, cache-ro, cache-free). */
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifndef HOST_TEST
#include <sys/ioctl.h>
#include <sys/sysmacros.h>
#include <linux/fs.h>
#include <linux/fiemap.h>
#endif
#include "ota-env.h"
#include "ota-manifest.h"

/* ------------------------------------------------------------------ fixed values */

#define MARGIN        524288000LL      /* 500 MiB left free for Android */
#define TPL_SIZE      0x5020           /* ota-apply / ota-rollback file: header, one 0xFF chunk, footer */
#define TPL_HDR       0x4000
#define TPL_DATA_END  0x5000
#define SWAP_SIZE     0x5200           /* bytes the apply script writes over its own blocks */
#define ALLOC_SIZE    (24 * 1024)
#define SECTOR        512
#define LOG_HALF      (32 * 1024)      /* log + log.1: 64 KiB at most */
#define PROP_TRIGGER  "sys.chroma.ota"

static const char PLACEHOLDER[] = "0xSSSSSSSS";
static const char SWAP_LINE[] = "mmc write.p.continue 0x25000000 3rd_rw 0xSSSSSSSS 0x5200 0";
static const char END_MARK[] = "% <- this is end of file symbol\n";

/* tools/fallback/chroma_check.txt without its final line feed: the env value the release USB install
 * sets up (Task 11). The tests build the fake MPOOL from that file, so a drift fails them. */
static const char CHECK_TEXT[] =
  "if ext4load mmc 0:29 0x26000000 /chroma/bootok 1 && mw.b 0x26000100 ${chroma_cid} 1 && "
  "cmp.b 0x26000000 0x26000100 1; then setenv chroma_fail; else setenv chroma_fail ${chroma_fail}x; fi; "
  "if test \"${chroma_cid}\" = 61; then setenv chroma_cid 62; "
  "elif test \"${chroma_cid}\" = 62; then setenv chroma_cid 63; "
  "elif test \"${chroma_cid}\" = 63; then setenv chroma_cid 64; "
  "elif test \"${chroma_cid}\" = 64; then setenv chroma_cid 65; "
  "else setenv chroma_cid 61; fi; "
  "if test \"${chroma_fail}a${chroma_armed}\" = xxxa1; then setenv chroma_armed 0; "
  "setenv chroma_fail; setenv upgrade_mode oad; setenv MstarUpgrade_complete 0; setenv OadUpgradeStatus; "
  "saveenv; reset; fi; saveenv";

/* tools/fallback/bootcmd-stock.txt without its final line feed: the stock bootcmd recorded from the projector.
 * booted installs the fallback hook from Android when bootcmd is exactly this text (hook_install). The tests compare
 * it with the file, so a drift fails them. */
static const char STOCK_BOOTCMD[] =
  "mmc read.p 0x23000000 dtb 0x00100000; mmc read.p 0x25000000 boot 0x02000000; bootm 0x25000000";
#define HOOK_PREFIX "run chroma_check; "
static char g_hooked[sizeof HOOK_PREFIX + sizeof STOCK_BOOTCMD];   /* HOOK_PREFIX + STOCK_BOOTCMD */
static const char *hooked_bootcmd(void) {
  if (!g_hooked[0]) snprintf(g_hooked, sizeof g_hooked, "%s%s", HOOK_PREFIX, STOCK_BOOTCMD);
  return g_hooked;
}

/* paths, relative to the root ("/" on the device) */
#define P_MPOOL   "dev/block/platform/mstar_mci.0/by-name/MPOOL"
#define P_SYSTEM  "dev/block/platform/mstar_mci.0/by-name/system"
#define P_BOOT    "dev/block/platform/mstar_mci.0/by-name/boot"
#define P_PUB     "system/etc/chroma/ota-pub.bin"
#define P_RB      "system/etc/chroma/ota-rollback.bin"
static const char *const D_PRISM[] = { "data", "data", "org.prism.projector", NULL };
static const char *const D_UPGRADE[] = { "data", "vendor", "3rd_rw", "upgrade", NULL };
static const char *const STAGED_FILES[] = { "ota.json", "ota.json.sig", "system.img", "boot.img",
                                            "ota-apply.bin", NULL };

/* ------------------------------------------------------------------ state */

static char g_root[512];
static int g_rootfd = -1, g_otafd = -1, g_chromafd = -1;
static const char *g_cmd = "";
static uid_t g_root_uid;
static gid_t g_root_gid;
static struct env g_env;
static unsigned char g_tpl[TPL_SIZE], g_rb[TPL_SIZE];
static char g_status[300];       /* the status line as read at start */

/* ------------------------------------------------------------------ small helpers */

#ifdef HOST_TEST
/* host tests stop the helper here as SIGKILL would (no clean-up): CHROMA_OTA_KILL_AT=<name> */
static void kill_point(const char *name) {
  const char *k = getenv("CHROMA_OTA_KILL_AT");
  if (k && !strcmp(k, name)) _exit(137);
}
#else
#define kill_point(name) ((void)0)
#endif

static void logf_(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void logf_(const char *fmt, ...) {
  char line[600];
  va_list ap;
  int n = snprintf(line, sizeof line, "%lld %s: ", (long long)time(NULL), g_cmd);
  va_start(ap, fmt);
  if (n > 0 && (size_t)n < sizeof line) vsnprintf(line + n, sizeof line - (size_t)n - 1, fmt, ap);
  va_end(ap);
  size_t len = strnlen(line, sizeof line - 2);
  line[len++] = '\n';
  fwrite(line, 1, len, stderr);
  if (g_otafd < 0) return;
  struct stat st;
  if (!fstatat(g_otafd, "log", &st, AT_SYMLINK_NOFOLLOW) && st.st_size + (off_t)len > LOG_HALF)
    renameat(g_otafd, "log", g_otafd, "log.1");
  int fd = openat(g_otafd, "log", O_WRONLY | O_APPEND | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (fd < 0) return;
  if (write(fd, line, len) < 0) { /* nothing more to do */ }
  close(fd);
}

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
    ssize_t r = off < 0 ? read(fd, b + got, n - got) : pread(fd, b + got, n - got, off + (off_t)got);
    if (r < 0 && errno == EINTR) continue;
    if (r < 0) return -1;
    if (r == 0) break;
    got += (size_t)r;
  }
  return (ssize_t)got;
}

static void hexstr(const unsigned char h[32], char out[65]) {
  static const char d[] = "0123456789abcdef";
  int i;
  for (i = 0; i < 32; i++) { out[2 * i] = d[h[i] >> 4]; out[2 * i + 1] = d[h[i] & 15]; }
  out[64] = 0;
}

/* zlib crc32 */
static uint32_t crc32_z(uint32_t c, const unsigned char *p, size_t n) {
  static uint32_t t[256];
  static int ready;
  size_t i;
  if (!ready) {
    for (i = 0; i < 256; i++) {
      uint32_t v = (uint32_t)i;
      int k;
      for (k = 0; k < 8; k++) v = v & 1 ? 0xEDB88320u ^ (v >> 1) : v >> 1;
      t[i] = v;
    }
    ready = 1;
  }
  c ^= 0xFFFFFFFFu;
  for (i = 0; i < n; i++) c = t[(c ^ p[i]) & 0xFF] ^ (c >> 8);
  return c ^ 0xFFFFFFFFu;
}

static uint32_t le32(const unsigned char *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }
static void put_le32(unsigned char *p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }

/* version text used in pending and the status line: [0-9A-Za-z._+-]{1,31} */
static int version_ok(const char *v) {
  size_t i, n = strlen(v);
  if (!n || n > 31) return 0;
  for (i = 0; i < n; i++) {
    char c = v[i];
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
          c == '.' || c == '_' || c == '+' || c == '-')) return 0;
  }
  return 1;
}

static int parse_int(const char *s, long long max, long long *out) {
  long long v = 0;
  if (!*s) return -1;
  for (; *s; s++) {
    if (*s < '0' || *s > '9') return -1;
    v = v * 10 + (*s - '0');
    if (v > max) return -1;
  }
  *out = v;
  return 0;
}

/* ------------------------------------------------------------------ programs and props */

#ifndef HOST_TEST
static int run(const char *const argv[], char *out, size_t cap) {
  int p[2] = { -1, -1 }, st;
  if (out && pipe(p)) return -1;
  pid_t pid = fork();
  if (pid < 0) { if (out) { close(p[0]); close(p[1]); } return -1; }
  if (!pid) {
    static char *const envp[] = { "PATH=/system/bin", NULL };
    int nul = open("/dev/null", O_RDWR);
    if (nul >= 0) { dup2(nul, 0); if (!out) dup2(nul, 1); }
    if (out) { dup2(p[1], 1); close(p[0]); close(p[1]); }
    execve(argv[0], (char *const *)argv, envp);
    _exit(127);
  }
  if (out) {
    close(p[1]);
    ssize_t n = read_full(p[0], out, cap - 1, -1);
    close(p[0]);
    out[n > 0 ? n : 0] = 0;
  }
  while (waitpid(pid, &st, 0) < 0) if (errno != EINTR) return -1;
  return WIFEXITED(st) && !WEXITSTATUS(st) ? 0 : -1;
}
#endif

/* value of a system property ("" when unset) */
static void prop_get(const char *key, char *val, size_t cap) {
  val[0] = 0;
#ifdef HOST_TEST
  char buf[4096];
  int fd = openat(g_rootfd, "props", O_RDONLY | O_CLOEXEC);
  if (fd < 0) return;
  ssize_t n = read_full(fd, buf, sizeof buf - 1, -1);
  close(fd);
  if (n <= 0) return;
  buf[n] = 0;
  size_t kn = strlen(key);
  char *line;
  for (line = buf; line && *line; line = strchr(line, '\n') ? strchr(line, '\n') + 1 : NULL) {
    if (!strncmp(line, key, kn) && line[kn] == '=') {
      char *e = strchr(line + kn + 1, '\n');
      size_t vn = e ? (size_t)(e - line - kn - 1) : strlen(line + kn + 1);
      if (vn >= cap) vn = cap - 1;
      memcpy(val, line + kn + 1, vn);
      val[vn] = 0;
      return;
    }
  }
#else
  const char *const argv[] = { "/system/bin/getprop", key, NULL };
  if (run(argv, val, cap)) { val[0] = 0; return; }
  val[strcspn(val, "\r\n")] = 0;
#endif
}

static void prop_set(const char *key, const char *val) {
#ifdef HOST_TEST
  char line[256];
  int n = snprintf(line, sizeof line, "%s=%s\n", key, val);
  int fd = openat(g_rootfd, "setprops", O_WRONLY | O_APPEND | O_CREAT | O_CLOEXEC, 0644);
  if (fd >= 0) { if (write_all(fd, line, (size_t)n, -1)) {} close(fd); }
  if (!strcmp(key, "sys.powerctl")) {
    fd = openat(g_rootfd, "powerctl", O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd >= 0) { if (write_all(fd, val, strlen(val), -1)) {} close(fd); }
  }
#else
  const char *const argv[] = { "/system/bin/setprop", key, val, NULL };
  if (run(argv, NULL, 0)) logf_("setprop %s failed", key);
#endif
}

/* ------------------------------------------------------------------ directories */

/* openat a directory without following a link; create it (mode) when asked; when owner_check, it must
 * be root's and not writable by group or others */
static int dir_at(int dfd, const char *name, int create, mode_t mode, int owner_check) {
  int fd = openat(dfd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0 && errno == ENOENT && create) {
    if (mkdirat(dfd, name, mode) && errno != EEXIST) return -1;
    fd = openat(dfd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd >= 0 && fchmod(fd, mode)) { close(fd); return -1; }
  }
  if (fd < 0) return -1;
  if (owner_check) {
    struct stat st;
    if (fstat(fd, &st) || st.st_uid != g_root_uid || (st.st_mode & 022)) { close(fd); errno = EPERM; return -1; }
  }
  return fd;
}

/* walks comps[] from the root without following any link; components from index `checked` on must be
 * root's (dir_at owner_check); the last one is created when create */
static int walk(const char *const comps[], int checked, int create, mode_t mode) {
  int fd = dup(g_rootfd), i;
  for (i = 0; fd >= 0 && comps[i]; i++) {
    int last = !comps[i + 1];
    int nfd = dir_at(fd, comps[i], last && create, last ? mode : 0755, i >= checked);
    close(fd);
    fd = nfd;
  }
  return fd;
}

/* 3rd_rw and its upgrade folder: root's or system's, not writable by others (apps), group-writable only
 * for root or system */
static int dir_safe(int fd) {
  struct stat st;
  if (fstat(fd, &st)) return 0;
  if (st.st_uid != g_root_uid && st.st_uid != 1000) return 0;
  if (st.st_mode & 002) return 0;
  if ((st.st_mode & 020) && st.st_gid != g_root_gid && st.st_gid != 1000) return 0;
  return 1;
}

static int upgrade_dir(int create) {
  int fd = dup(g_rootfd), i;
  for (i = 0; fd >= 0 && D_UPGRADE[i]; i++) {
    int last = !D_UPGRADE[i + 1];
    int nfd = dir_at(fd, D_UPGRADE[i], last && create, 0755, 0);
    close(fd);
    fd = nfd;
    if (fd >= 0 && i >= 2 && !dir_safe(fd)) { close(fd); errno = EPERM; return -1; }
  }
  return fd;
}

static int empty_dir(int fd, int depth);

/* removes name (file, link or directory tree) in dfd; never follows a link */
static int rm_tree(int dfd, const char *name, int depth) {
  struct stat st;
  if (fstatat(dfd, name, &st, AT_SYMLINK_NOFOLLOW)) return errno == ENOENT ? 0 : -1;
  if (!S_ISDIR(st.st_mode)) return unlinkat(dfd, name, 0);
  if (depth > 4) return -1;
  int fd = openat(dfd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0) return -1;
  int rc = empty_dir(fd, depth + 1);
  close(fd);
  return rc ? -1 : unlinkat(dfd, name, AT_REMOVEDIR);
}

static int empty_dir(int fd, int depth) {
  int pass;
  for (pass = 0; pass < 8; pass++) {
    int d = dup(fd), removed = 0, bad = 0;
    DIR *dir = d >= 0 ? fdopendir(d) : NULL;
    struct dirent *de;
    if (!dir) { if (d >= 0) close(d); return -1; }
    rewinddir(dir);
    while ((de = readdir(dir))) {
      if (!strcmp(de->d_name, ".") || !strcmp(de->d_name, "..")) continue;
      if (rm_tree(fd, de->d_name, depth)) bad = 1; else removed = 1;
    }
    closedir(dir);
    if (bad) return -1;
    if (!removed) return 0;
  }
  return -1;
}

static int exists_at(int dfd, const char *name) {
  struct stat st;
  return !fstatat(dfd, name, &st, AT_SYMLINK_NOFOLLOW);
}

/* small regular file in dfd, size within [min, max]; returns its size or -1 */
static ssize_t read_small_at(int dfd, const char *name, void *buf, size_t min, size_t max) {
  struct stat st;
  int fd = openat(dfd, name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  if (fd < 0) return -1;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size < (off_t)min || st.st_size > (off_t)max) {
    close(fd);
    return -1;
  }
  ssize_t n = read_full(fd, buf, max, 0);
  close(fd);
  return n < (ssize_t)min || n != st.st_size ? -1 : n;
}

/* temp file + rename in dfd */
static int write_file_at(int dfd, const char *name, const void *data, size_t n, mode_t mode) {
  char tmp[64];
  snprintf(tmp, sizeof tmp, ".%s.tmp", name);
  unlinkat(dfd, tmp, 0);
  int fd = openat(dfd, tmp, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, mode);
  if (fd < 0) return -1;
  if (fchmod(fd, mode) || write_all(fd, data, n, -1) || fsync(fd)) { close(fd); unlinkat(dfd, tmp, 0); return -1; }
  close(fd);
  if (renameat(dfd, tmp, dfd, name)) { unlinkat(dfd, tmp, 0); return -1; }
  fsync(dfd);
  return 0;
}

/* ------------------------------------------------------------------ status, pending */

static void vstatus(const char *fmt, va_list ap) {
  char line[260];
  int n = vsnprintf(line, sizeof line - 1, fmt, ap);
  if (n < 0 || n > 255) return;
  line[n++] = '\n';
  if (write_file_at(g_otafd, "status", line, (size_t)n, 0644)) {
    sync();                                           /* once more, after the page cache is written out */
    if (write_file_at(g_otafd, "status", line, (size_t)n, 0644)) logf_("STATUS WRITE FAILED: the screen shows the old line");
  }
  line[n - 1] = 0;
  logf_("status %s", line);
}

static void status(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void status(const char *fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  vstatus(fmt, ap);
  va_end(ap);
}

/* /data/chroma/ota/progress (root 0644, read by Prism's update screen while stage or apply runs):
 * "<stage|apply> <bytes checked> <bytes in all>", rewritten at each whole percent; removed at the end of every
 * run and at each start (a stale file from a killed run is also ignored by the screen while no service runs). */
static long long g_pdone, g_ptotal;
static int g_ppct = -1;
static const char *g_pphase = "";

static void progress_write(void) {
  char l[96];
  int n = snprintf(l, sizeof l, "%s %lld %lld\n", g_pphase, g_pdone, g_ptotal);
  if (n > 0 && n < (int)sizeof l) (void)write_file_at(g_otafd, "progress", l, (size_t)n, 0644);
}

static void progress_add(long long n) {
  int pct;
  if (g_ptotal <= 0) return;
  g_pdone += n;
  if (g_pdone > g_ptotal) g_pdone = g_ptotal;
  pct = (int)(g_pdone * 100 / g_ptotal);
  if (pct != g_ppct) { g_ppct = pct; progress_write(); }
}

static void progress_begin(const char *phase, long long total) {
  g_pphase = phase;
  g_pdone = 0;
  g_ptotal = total > 0 ? total : 0;
  g_ppct = 0;
  ota_progress = g_ptotal ? progress_add : NULL;
  if (g_ptotal) progress_write();
}

static void progress_end(void) {
  ota_progress = NULL;
  g_ptotal = 0;
  if (g_otafd < 0) return;
  unlinkat(g_otafd, "progress", 0);
  unlinkat(g_otafd, ".progress.tmp", 0);
}

static void refuse_final(void);
/* a final refusal of this release (REFUSED / VERIFY_FAILED): staged/ and rollback/ go first when nothing is
 * pending and MBOOT is not armed, so a new download has its space back */
static void refused(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void refused(const char *fmt, ...) {
  va_list ap;
  refuse_final();
  va_start(ap, fmt);
  vstatus(fmt, ap);
  va_end(ap);
}

static void read_status(void) {
  ssize_t n = read_small_at(g_otafd, "status", g_status, 0, 256);
  g_status[n > 0 ? n : 0] = 0;
  g_status[strcspn(g_status, "\n")] = 0;
}

/* "STATE " prefix of the status line */
static int status_is(const char *state) {
  size_t n = strlen(state);
  return !strncmp(g_status, state, n) && (g_status[n] == ' ' || !g_status[n]);
}

struct pending { int serial; char version[32]; int good; };

/* 1 present and well formed, 0 absent, -1 malformed */
static int read_pending(struct pending *p) {
  char buf[128];
  long long s, g;
  ssize_t n = read_small_at(g_otafd, "pending", buf, 1, sizeof buf - 1);
  if (n < 0) return exists_at(g_otafd, "pending") ? -1 : 0;
  buf[n] = 0;
  char *a = strtok(buf, " \n"), *b = strtok(NULL, " \n"), *c = strtok(NULL, " \n");
  if (!a || !b || !c || strtok(NULL, " \n") || parse_int(a, 0x7FFFFFFF, &s) || parse_int(c, 1000, &g) ||
      strlen(b) >= sizeof p->version || !version_ok(b)) return -1;
  p->serial = (int)s;
  snprintf(p->version, sizeof p->version, "%s", b);
  p->good = (int)g;
  return 1;
}

static int write_pending(const struct pending *p) {
  char buf[96];
  int n = snprintf(buf, sizeof buf, "%d %s %d\n", p->serial, p->version, p->good);
  return write_file_at(g_otafd, "pending", buf, (size_t)n, 0644);
}

/* ------------------------------------------------------------------ MPOOL env */

static int g_mpool_lock = -1;

static void mpool_path(char *out, size_t cap) { snprintf(out, cap, "%s%s", g_root, P_MPOOL); }

/* flock on the MPOOL node around load ... save (Task 7 review) */
static int oad_files_ok(void);
static int oad_files_ok_any(void);
static int load_rb(long long *boot);

static const char *const ENV_KEYS5[] = { "upgrade_mode", "MstarUpgrade_complete", "OadUpgradeStatus",
                                         "chroma_armed", "chroma_fail", NULL };
static int key5(const char *k) {
  int i;
  for (i = 0; ENV_KEYS5[i]; i++) if (!strcmp(k, ENV_KEYS5[i])) return 1;
  return 0;
}
/* a hook key holding the value hook_install writes (an env save of the hook stopped between its copies) */
static int hook_target(const char *k, const char *v) {
  return (!strcmp(k, "bootcmd") && !strcmp(v, hooked_bootcmd())) || (!strcmp(k, "chroma_check") && !strcmp(v, CHECK_TEXT)) ||
         (!strcmp(k, "chroma_fallback") && !strcmp(v, "1"));
}
static int only5_differ(const struct env *a, const struct env *b) {
  int i;
  for (i = 0; i < a->n; i++) {
    const char *v = env_get(b, a->key[i]);
    if ((!v || strcmp(v, a->val[i])) && !key5(a->key[i]) && !hook_target(a->key[i], a->val[i])) return 0;
  }
  for (i = 0; i < b->n; i++) if (!env_get(a, b->key[i]) && !key5(b->key[i])) return 0;
  return 1;
}
/* armed: chroma_armed=1, or upgrade_mode=oad whatever MstarUpgrade_complete says (2026-12-18: oad with complete 1
 * left by a script, MBOOT ran MTKUpgrade.bin again at the next power-on; review I2) */
static int armed_in(const struct env *e) {
  const char *um = env_get(e, "upgrade_mode"), *ca = env_get(e, "chroma_armed");
  return (ca && !strcmp(ca, "1")) || (um && !strcmp(um, "oad"));
}

/* An env save stopped between its two copies (the helper killed): copy 1 holds the new environment, copy 2
 * the old one, both with a good CRC, different only in the six keys. The save is finished by writing one
 * copy's exact bytes over the other: copy 1 over copy 2 (the save that was meant), except when copy 1 arms
 * MBOOT's update while the apply files (pending, oad-allow, MTKUpgrade.bin) are not all there; then the
 * unarmed copy 2 goes back over copy 1. Anything else (bad CRC, other keys differ): untouched, refused. */
static struct env g_env2;
static unsigned char g_blk1[ENV_SIZE], g_blk2[ENV_SIZE], g_blkr[ENV_SIZE];
static int env_repair(const char *path) {
  struct env *a = &g_env, *b = &g_env2;
  long long rbb;
  int fd = open(path, O_RDWR | O_CLOEXEC), from2 = 0, ok = 0;
  if (fd < 0) return -1;
  if (read_full(fd, g_blk1, ENV_SIZE, ENV_OFF1) != ENV_SIZE || read_full(fd, g_blk2, ENV_SIZE, ENV_OFF2) != ENV_SIZE ||
      env_parse(g_blk1, a) || env_parse(g_blk2, b) || env_equal(a, b) || !only5_differ(a, b)) {
    close(fd);
    logf_("env copies differ and cannot be repaired: nothing written");
    return -1;
  }
  if (armed_in(a)) {
    struct pending p;
    int files = read_pending(&p) > 0 && !load_rb(&rbb) && oad_files_ok_any();
    if (!files) {
      if (armed_in(b)) { close(fd); logf_("env copies both arm without apply files: nothing written"); return -1; }
      from2 = 1;
    }
  }
  {
    const unsigned char *src = from2 ? g_blk2 : g_blk1;
    off_t dst = from2 ? ENV_OFF1 : ENV_OFF2;
    ok = !write_all(fd, src, ENV_SIZE, dst) && !fsync(fd);
#ifdef POSIX_FADV_DONTNEED
    if (ok) posix_fadvise(fd, dst, ENV_SIZE, POSIX_FADV_DONTNEED);   /* read back from the device, not the cache */
#endif
    ok = ok && read_full(fd, g_blkr, ENV_SIZE, dst) == ENV_SIZE && !memcmp(g_blkr, src, ENV_SIZE);
  }
  close(fd);
  logf_("env copies differed: copy %d written over copy %d%s", from2 ? 2 : 1, from2 ? 1 : 2, ok ? "" : " FAILED");
  return ok ? 0 : -1;
}

static int env_begin(void) {
  char path[600];
  int i;
  mpool_path(path, sizeof path);
  g_mpool_lock = open(path, O_RDONLY | O_CLOEXEC);
  if (g_mpool_lock < 0) return ENV_IO;
  for (i = 0; flock(g_mpool_lock, LOCK_EX | LOCK_NB); i++) {
    if (i >= 50) { close(g_mpool_lock); g_mpool_lock = -1; return ENV_IO; }
    usleep(100000);
  }
  int rc = env_load(path, &g_env);
  if (rc == ENV_DIFFER && !env_repair(path)) rc = env_load(path, &g_env);
  if (rc) { close(g_mpool_lock); g_mpool_lock = -1; }
  return rc;
}

static void env_end(void) {
  if (g_mpool_lock >= 0) { flock(g_mpool_lock, LOCK_UN); close(g_mpool_lock); }
  g_mpool_lock = -1;
}

/* the keys and the only values this helper ever gives them ("" deletes; UpgradeImage is only deleted) */
static int env_put(const char *key, const char *val) {
  static const char *const ok[][4] = {
    { "upgrade_mode", "oad", NULL, NULL },
    { "MstarUpgrade_complete", "0", "1", NULL },
    { "OadUpgradeStatus", NULL, NULL, NULL },
    { "chroma_armed", "0", "1", NULL },
    { "chroma_fail", NULL, NULL, NULL },
    { "UpgradeImage", NULL, NULL, NULL },
  };
  size_t i;
  int j;
  for (i = 0; i < sizeof ok / sizeof ok[0]; i++) {
    if (strcmp(key, ok[i][0])) continue;
    if (!*val) return env_set_allowed(&g_env, key, val);
    for (j = 1; j < 4 && ok[i][j]; j++) if (!strcmp(val, ok[i][j])) return env_set_allowed(&g_env, key, val);
    return -1;
  }
  return -1;
}

/* MBOOT's own OAD end deletes UpgradeImage; the OTA scripts end in reset before it (2026-12-18 probe,
 * mboot-probe-analysis.md), so the OAD file name stays in the env and may change the file a USB stick install looks
 * for. 1 when it is there with exactly that value: removed in the save of a finished OTA */
#define OAD_UPGRADE_IMAGE "/upgrade/MTKUpgrade.bin"
static int stale_upgrade_image(void) {
  const char *v = env_get(&g_env, "UpgradeImage");
  return v && !strcmp(v, OAD_UPGRADE_IMAGE);
}

static int env_commit(void) {
  char path[600];
  mpool_path(path, sizeof path);
  return env_save(path, &g_env);
}

/* sets chroma_armed=0 unless it is already 0 or absent; 0 done (or nothing to do), -1 failed */
/* chroma_armed=0, and MstarUpgrade_complete=1 when MBOOT's update is still asked for (it never ran, or was
 * stopped): MBOOT does not look for an update file again */
static int disarm(void) {
  int rc = env_begin();
  if (rc) { logf_("env load failed (%d): left as it is", rc); return -1; }
  const char *a = env_get(&g_env, "chroma_armed"), *um = env_get(&g_env, "upgrade_mode");
  const char *uc = env_get(&g_env, "MstarUpgrade_complete");
  int arm = a && strcmp(a, "0"), oad = um && !strcmp(um, "oad") && uc && !strcmp(uc, "0");
  /* upgrade_mode=oad is ours (apply, or the fallback's rollback): removed once the update is over, as MBOOT
   * itself clears it after a failed update; any other value (usb, ...) is left alone (fix wave M3) */
  int mode = um && !strcmp(um, "oad");
  int ui = stale_upgrade_image();
  if (!arm && !oad && !mode && !ui) { env_end(); return 0; }
  if ((arm && env_put("chroma_armed", "0")) || (oad && env_put("MstarUpgrade_complete", "1")) ||
      (mode && env_put("upgrade_mode", "")) || (ui && env_put("UpgradeImage", "")) || (rc = env_commit())) {
    env_end();
    logf_("env save failed (%d): left as it is", rc);
    return -1;
  }
  env_end();
  logf_("disarmed:%s%s%s%s", arm ? " chroma_armed=0" : "", oad ? " MstarUpgrade_complete=1" : "",
        mode ? " upgrade_mode removed" : "", ui ? " UpgradeImage removed" : "");
  return 0;
}

/* ------------------------------------------------------------------ the apply / rollback scripts */

struct script_info { long long boot, system; int swap_line; };

/* Checks an ota-apply (apply=1) or ota-rollback (apply=0) file from mstar-pack.py: size, footer CRCs,
 * title, not --dry, only boot/system written (and the one swap line in 3rd_rw for apply, holding the
 * placeholder exactly once), contiguous chunks, and the end: done marker, MBOOT's request cleared
 * (upgrade_mode null, MstarUpgrade_complete 1, OadUpgradeStatus finish), saveenv, reset; returns the sizes
 * its preflight lines read. 0 or -1. */
static int script_check(const unsigned char *t, size_t n, int apply, struct script_info *si) {
  char hdr[TPL_HDR + 1], *line, *save = NULL;
  const char *src = apply ? "/chroma/ota/staged/" : "/chroma/ota/rollback/";
  long long next[2] = { 0, 0 };    /* next sector offset of boot, system */
  long long seen[2] = { 0, 0 };
  int writes_started = 0, swap = 0, i;
  size_t end;
  memset(si, 0, sizeof *si);
  si->boot = si->system = -1;
  if (n != TPL_SIZE) return -1;
  if (memcmp(t + TPL_DATA_END, "12345678", 8) || le32(t + TPL_DATA_END + 8) != crc32_z(0, t, TPL_HDR) ||
      le32(t + TPL_DATA_END + 12) != crc32_z(0, t + TPL_HDR, TPL_DATA_END - TPL_HDR) ||
      memcmp(t + TPL_DATA_END + 16, t, 16)) return -1;
  for (i = TPL_HDR; i < TPL_DATA_END; i++) if (t[i] != 0xFF) return -1;
  void *em = memmem(t, TPL_HDR, END_MARK, sizeof END_MARK - 1);
  if (!em) return -1;
  end = (size_t)((const unsigned char *)em - t);
  for (i = (int)(end + sizeof END_MARK - 1); i < TPL_HDR; i++) if (t[i] != 0xFF) return -1;
  for (i = 0; i < (int)end; i++) if (t[i] != '\n' && (t[i] < 0x20 || t[i] > 0x7e)) return -1;
  memcpy(hdr, t, end);
  hdr[end] = 0;
  /* the end (2026-12-18 device run): the done marker and MBOOT's request cleared in one save, then reset, as the
   * very last lines; each of these lines exactly once (so reset never comes early and nothing follows it) */
  {
    static const char *const once[] = { "setenv upgrade_mode null", "setenv MstarUpgrade_complete 1",
                                        "setenv OadUpgradeStatus finish", "setenv force_onetime_direct 1",
                                        "reset", NULL };
    char tail[256], pat[64];
    size_t tl;
    snprintf(tail, sizeof tail, "\n%s\nsetenv upgrade_mode null\nsetenv MstarUpgrade_complete 1\n"
             "setenv OadUpgradeStatus finish\nsetenv force_onetime_direct 1\nsaveenv\nreset\n",
             apply ? "setenv chroma_ota done" : "setenv chroma_restore ota-rb-done");
    tl = strlen(tail);
    if (end < tl || strcmp(hdr + end - tl, tail)) return -1;
    for (i = 0; once[i]; i++) {
      const char *q = hdr;
      int k = 0;
      snprintf(pat, sizeof pat, "\n%s\n", once[i]);
      while ((q = strstr(q, pat))) { k++; q++; }
      if (k != 1) return -1;
    }
  }
  /* the placeholder: exactly once in apply, never in rollback; no --dry file */
  const char *ph = strstr(hdr, PLACEHOLDER);
  if (apply ? !ph || strstr(ph + 1, PLACEHOLDER) : ph != NULL) return -1;
  if (strstr(hdr, "chroma_dry")) return -1;
  if (strncmp(hdr, apply ? "# VAVA Chroma OTA apply\n" : "# VAVA Chroma OTA rollback\n",
              apply ? 24 : 27)) return -1;
  for (line = strtok_r(hdr, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
    if (!strncmp(line, "mmc ", 4)) {
      char part[16];
      unsigned long long off, len;
      int k, pos = 0;
      writes_started = 1;
      if (!strcmp(line, SWAP_LINE)) {
        if (!apply || swap++) return -1;
        continue;
      }
      if (sscanf(line, "mmc write.p.continue 0x25000000 %15s 0x%llx 0x%llx 0%n", part, &off, &len, &pos) != 3 ||
          line[pos]) return -1;
      if (!strcmp(part, "boot")) k = 0; else if (!strcmp(part, "system")) k = 1; else return -1;
      if (swap || (long long)off != next[k] || !len || len % SECTOR) return -1;   /* contiguous */
      next[k] += (long long)(len / SECTOR);
      seen[k] += (long long)len;
      continue;
    }
    if (!strncmp(line, "ext4partload ", 13)) {
      /* only the two images under src (and, for apply, the rollback script); the first read of each image,
       * before any write, is its preflight: the last 512 bytes */
      char path[128];
      unsigned long long off, len;
      int pos = 0, k;
      if (sscanf(line, "ext4partload mmc 0:29 25000000 %127s %llx %llx%n", path, &off, &len, &pos) != 3 ||
          line[pos]) return -1;
      if (apply && !strcmp(path, "/chroma/ota/rollback/ota-rb.bin")) {
        if (off || len != TPL_SIZE) return -1;
        continue;
      }
      if (strncmp(path, src, strlen(src))) return -1;
      if (!strcmp(path + strlen(src), "boot.img")) k = 0;
      else if (!strcmp(path + strlen(src), "system.img")) k = 1;
      else return -1;
      long long *sz = k ? &si->system : &si->boot;
      if (*sz < 0) {
        if (writes_started || len != SECTOR) return -1;
        *sz = (long long)off + SECTOR;
      }
      continue;
    }
    /* nothing else than the markers mstar-pack.py writes */
    if (line == hdr || !strcmp(line, "saveenv") || !strcmp(line, "setenv MstarUpgrade_complete 1") ||
        !strcmp(line, "setenv upgrade_mode null") || !strcmp(line, "setenv OadUpgradeStatus finish") ||
        !strcmp(line, "setenv force_onetime_direct 1") || !strcmp(line, "reset") ||
        (apply && !strncmp(line, "setenv chroma_ota ", 18) && !strchr(line + 18, ' ')) ||
        (!apply && !strncmp(line, "setenv chroma_restore ", 22) && !strchr(line + 22, ' ')) ||
        (apply && !strcmp(line, "mw.b 0x25000000 0 0x5200"))) continue;
    return -1;
  }
  if (si->boot <= 0 || si->system <= 0 || seen[0] != si->boot || seen[1] != si->system) return -1;
  if (apply && swap != 1) return -1;
  si->swap_line = swap;
  return 0;
}

/* /system/etc/chroma/ota-rollback.bin into g_rb; its boot size in *boot */
static int load_rb(long long *boot) {
  char path[600];
  struct script_info si;
  snprintf(path, sizeof path, "%s%s", g_root, P_RB);
  int fd = ota_open_regular(path, O_RDONLY);
  if (fd < 0) return -1;
  struct stat st;
  ssize_t n = fstat(fd, &st) || st.st_size != TPL_SIZE ? -1 : read_full(fd, g_rb, TPL_SIZE, 0);
  close(fd);
  if (n != TPL_SIZE || script_check(g_rb, TPL_SIZE, 0, &si) || si.system != OTA_SYSTEM_SIZE ||
      si.boot > OTA_BOOT_MAX) return -1;
  *boot = si.boot;
  return 0;
}

/* ------------------------------------------------------------------ preflight: fallback, boot image */

static int open_partition(const char *rel, long long *size);

/* Size of the Android boot image at the start of the boot partition, from its header (versions 0-2, as
 * mkbootimg writes them): the header page, then kernel, ramdisk, second (and recovery dtbo from v1, dtb in
 * v2), each padded to the page size. -1 for anything else (no magic, odd page size, unknown version, no
 * kernel): the rollback copy could not be shown to hold the whole image (fix wave I1). */
static int boot_image_size(int fd, long long *out) {
  unsigned char h[1664];
  if (read_full(fd, h, sizeof h, 0) != (ssize_t)sizeof h || memcmp(h, "ANDROID!", 8)) return -1;
  long long ps = le32(h + 36), hv = le32(h + 40), ks = le32(h + 8), t;
  if ((ps != 2048 && ps != 4096 && ps != 8192 && ps != 16384) || hv > 2 || !ks) return -1;
#define PAGES(n) ((((long long)(n)) + ps - 1) / ps * ps)
  t = ps + PAGES(ks) + PAGES(le32(h + 16)) + PAGES(le32(h + 24));
  if (hv >= 1) t += PAGES(le32(h + 1632));
  if (hv == 2) t += PAGES(le32(h + 1648));
#undef PAGES
  *out = t;
  return 0;
}

/* NULL when the boot image on the partition fits the rollback copy (rb_boot bytes of the partition), else
 * a reason word: rollback_script (this image's ota-rollback.bin refused) or boot_size */
static const char *boot_fit_word(void) {
  long long rb, part, img;
  if (load_rb(&rb)) return "rollback_script";
  int fd = open_partition(P_BOOT, &part);
  if (fd < 0) { logf_("boot partition unreadable"); return "boot_size"; }
  int rc = boot_image_size(fd, &img);
  close(fd);
  if (rc) { logf_("boot image header not understood: its size is unknown"); return "boot_size"; }
  if (img > rb || part < rb) {
    logf_("boot image %lld bytes, the rollback copy holds %lld (partition %lld)", img, rb, part);
    return "boot_size";
  }
  return NULL;
}

/* the boot-failure fallback in g_env (loaded) and /data/chroma/bootok: NULL when installed, else the word
 * check (chroma_check is not the release text), bootcmd (it does not run chroma_check first) or bootok */
static const char *fallback_word(void) {
  const char *cc = env_get(&g_env, "chroma_check"), *bc = env_get(&g_env, "bootcmd");
  struct stat st;
  if (!cc || strcmp(cc, CHECK_TEXT)) { logf_("fallback: chroma_check is not the release text"); return "check"; }
  if (!bc || strncmp(bc, "run chroma_check; ", 18)) { logf_("fallback: bootcmd does not run chroma_check first"); return "bootcmd"; }
  if (fstatat(g_chromafd, "bootok", &st, AT_SYMLINK_NOFOLLOW) || !S_ISREG(st.st_mode)) { logf_("fallback: no bootok"); return "bootok"; }
  return NULL;
}

/* /data/chroma/bootok holds this session's boot token: the letter of chroma_cid (61..65 = a..e) as MBOOT's
 * chroma_check left it for this start, written by chroma-probe.sh boot_token. MBOOT will then clear
 * chroma_fail at the next start. */
static int token_ok(void) {
  const char *cid = env_get(&g_env, "chroma_cid");
  char b[64];
  if (!cid || strlen(cid) != 2 || cid[0] != '6' || cid[1] < '1' || cid[1] > '5') return 0;
  ssize_t n = read_small_at(g_chromafd, "bootok", b, 1, sizeof b);
  return n >= 1 && b[0] == 'a' + (cid[1] - '1');
}

/* The boot-failure hook installed from Android (the release way since 2026-12-20; the release USB stick no longer
 * carries mstar-pack.py's --fallback-install lines), run by booted before the fallback flag is written:
 *   bootcmd exactly STOCK_BOOTCMD: chroma_check = CHECK_TEXT, bootcmd = "run chroma_check; " STOCK_BOOTCMD,
 *     chroma_fallback 1, chroma_armed 0 when absent; one save.
 *   bootcmd already hooked, chroma_check another text (an older release's): chroma_check replaced; one save.
 *   hooked and current: nothing. Any other bootcmd (other firmware, a user's own edit): nothing (OTAs stay refused).
 * Never when the env cannot be loaded (bad CRC, copies that cannot be repaired), nor while MBOOT's update is asked
 * for (chroma_armed 1 or upgrade_mode oad): the next start tries again. */
static void hook_install(void) {
  int rc = env_begin(), old;
  if (rc) { logf_("fallback: env load failed (%d): hook left as it is", rc); return; }
  const char *bc = env_get(&g_env, "bootcmd"), *cc = env_get(&g_env, "chroma_check");
  int stock = bc && !strcmp(bc, STOCK_BOOTCMD), hooked = bc && !strcmp(bc, hooked_bootcmd());
  int current = cc && !strcmp(cc, CHECK_TEXT);
  if (hooked && current) { env_end(); return; }
  if (!stock && !hooked) { env_end(); logf_("fallback: bootcmd is not the stock one, hook not installed"); return; }
  if (armed_in(&g_env)) { env_end(); logf_("fallback: MBOOT's update is asked for: hook left for a later start"); return; }
  old = hooked;
  if (env_set_hook(&g_env, "chroma_check", CHECK_TEXT) ||
      (!old && (env_set_hook(&g_env, "bootcmd", hooked_bootcmd()) || env_set_hook(&g_env, "chroma_fallback", "1") ||
                (!env_get(&g_env, "chroma_armed") && env_put("chroma_armed", "0"))))) {
    env_end();
    logf_("fallback: hook not set in memory: nothing written");
    return;
  }
  {
    char path[600];
    mpool_path(path, sizeof path);
    rc = env_save_hook(path, &g_env);
  }
  env_end();
  if (rc) logf_("fallback: env save failed (%d): hook left for the next start", rc);
  else logf_(old ? "fallback: chroma_check replaced with the release text" : "fallback: hook installed");
}

/* /data/chroma/ota/fallback (0644, read by Prism before it offers Download): "ok" or the reason word that
 * would refuse a stage: check, bootcmd, bootok, boot_size, rollback_script, env (fix wave I4) */
static void write_fallback_flag(void) {
  const char *w;
  char line[32];
  if (env_begin()) w = "env";
  else {
    w = fallback_word();
    env_end();
    if (!w) w = boot_fit_word();
  }
  if (!w) w = "ok";
  int n = snprintf(line, sizeof line, "%s\n", w);
  if (write_file_at(g_otafd, "fallback", line, (size_t)n, 0644)) logf_("fallback flag not written");
}

/* chroma_ota, the apply script's progress marker (start, boot, system, done; mstar-pack.py ota_script) in
 * g_env (loaded); NULL when absent or another value */
static const char *marker_word(void) {
  static const char *const w[] = { "start", "boot", "system", "done", NULL };
  const char *v = env_get(&g_env, "chroma_ota");
  int i;
  for (i = 0; v && w[i]; i++) if (!strcmp(v, w[i])) return w[i];
  return NULL;
}

/* chroma_restore, the rollback script's marker, without its "ota-rb-" prefix (start, boot, system, done), when
 * it belongs to a rollback of this install: chroma_check sets chroma_armed 0 when it starts the rollback and apply
 * sets it to 1, so a value next to chroma_armed=1 is left from an earlier rollback (review I-1). NULL otherwise. */
static const char *rollback_word(void) {
  static const char *const w[] = { "start", "boot", "system", "done", NULL };
  const char *v = env_get(&g_env, "chroma_restore"), *a = env_get(&g_env, "chroma_armed"), *mk = marker_word();
  int i;
  if (!v || strncmp(v, "ota-rb-", 7)) return NULL;
  /* chroma_armed=1 too when MBOOT re-ran MTKUpgrade.bin itself, the apply cut after its swap (chroma_ota system
   * or done): the file is the rollback script from there on, and the apply script never writes chroma_restore,
   * so the value is this rollback's (re-review m-a). Before the swap the file is still the apply script. */
  if (a && !strcmp(a, "1") && (!mk || (strcmp(mk, "system") && strcmp(mk, "done")))) return NULL;
  for (i = 0; w[i]; i++) if (!strcmp(v + 7, w[i])) return w[i];
  return NULL;
}

/* chroma_restore holds a rollback script's partial marker (ota-rb-start, boot or system), whatever chroma_armed
 * says (g_env loaded) */
static int restore_partial(void) {
  const char *v = env_get(&g_env, "chroma_restore");
  return v && (!strcmp(v, "ota-rb-start") || !strcmp(v, "ota-rb-boot") || !strcmp(v, "ota-rb-system"));
}

/* ------------------------------------------------------------------ staged release */

/* outcome of checking staged/: what to write in the status file */
enum { OK = 0, V_FAILED, V_NOT_NEWER, V_TOO_OLD, V_NO_SERIAL, V_TEMPLATE, V_IO };

/* signature and parse (signature first). 0, -1 I/O or size, -2 bad signature, -3 not canonical */
static int load_manifest(int sdir, struct manifest *m) {
  static unsigned char json[OTA_JSON_MAX + 1];
  unsigned char sig[64], pub[32];
  char path[600];
  memset(m, 0, sizeof *m);
  snprintf(path, sizeof path, "%s%s", g_root, P_PUB);
  int fd = ota_open_regular(path, O_RDONLY);
  struct stat st;
  if (fd < 0) return -1;
  ssize_t n = fstat(fd, &st) || st.st_size != 32 ? -1 : read_full(fd, pub, 32, 0);
  close(fd);
  if (n != 32) return -1;
  if (read_small_at(sdir, "ota.json.sig", sig, 64, 64) != 64) return -1;
  n = read_small_at(sdir, "ota.json", json, 1, OTA_JSON_MAX);
  if (n < 0) return -1;
  if (ota_verify(pub, json, (size_t)n, sig)) return -2;
  return manifest_parse((const char *)json, (size_t)n, m) ? -3 : 0;
}

/* sha256 and exact size of a regular file in dfd */
static int file_matches(int dfd, const char *name, long long size, const char *hex) {
  unsigned char h[32];
  char x[65];
  struct stat st;
  int fd = openat(dfd, name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  if (fd < 0) return 0;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size != size || sha256_fd(fd, h, size)) { close(fd); return 0; }
  close(fd);
  hexstr(h, x);
  return !strcmp(x, hex);
}

/* ------------------------------------------------------------------ system pieces (write only what changed)
 *
 * The signed apply script writes system in pieces of PIECE bytes (mstar-pack.py ota_chunks: one ext4partload of
 * staged/system.img and one mmc write per piece, in order). Before arming, the helper hashes each piece of the
 * running system partition (read only) and of the staged image (in the same pass whose whole sha256 must equal
 * the signed manifest's: no other read of those bytes is trusted), and MTKUpgrade.bin is the signed script minus
 * the load + write pairs of the pieces that are already equal. subset_check accepts exactly that and nothing
 * else. Anything odd (a read fails, the running system is not the rollback copy any more, the script is not on
 * the piece grid): the whole signed script, as before. Boot is always written; the rollback script stays whole. */
#define PIECE       0x2000000LL                     /* mstar-pack.py CHUNK */
#define MAX_PIECES  64
#define N_PIECES    ((int)((OTA_SYSTEM_SIZE + PIECE - 1) / PIECE))
#define MAX_LINES   600
static const char SYS_LOAD[] = "ext4partload mmc 0:29 25000000 /chroma/ota/staged/system.img ";
static const char SYS_WRITE[] = "mmc write.p.continue 0x25000000 system ";
static unsigned char g_new_pieces[MAX_PIECES][32];   /* of staged/system.img, set by system_matches */
static int g_new_pieces_ok;

/* staged/system.img: exact size and the signed sha256; its piece hashes from the same read into g_new_pieces */
static int system_matches(int dfd, long long size, const char *hex) {
  unsigned char h[32];
  char x[65];
  struct stat st;
  int np = 0, rc;
  g_new_pieces_ok = 0;
  int fd = openat(dfd, "system.img", O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  if (fd < 0) return 0;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size != size) { close(fd); return 0; }
  if (N_PIECES <= MAX_PIECES) rc = sha256_fd_pieces(fd, h, size, PIECE, g_new_pieces, MAX_PIECES, &np);
  else rc = sha256_fd(fd, h, size);
  close(fd);
  if (rc) return 0;
  hexstr(h, x);
  if (strcmp(x, hex)) return 0;
  g_new_pieces_ok = size == OTA_SYSTEM_SIZE && np == N_PIECES;
  return 1;
}

/* the script's lines (up to the end mark): starts and lengths without the line feed. Count, or -1 */
static int script_lines(const unsigned char *t, const char *st[], int len[]) {
  const unsigned char *em = memmem(t, TPL_HDR, END_MARK, sizeof END_MARK - 1), *p = t;
  int n = 0;
  if (!em) return -1;
  while (p < em) {
    const unsigned char *nl = memchr(p, '\n', (size_t)(em - p));
    if (!nl || n == MAX_LINES) return -1;
    st[n] = (const char *)p;
    len[n++] = (int)(nl - p);
    p = nl + 1;
  }
  return n;
}

static int line_is(const char *l, int n, const char *prefix) {
  size_t k = strlen(prefix);
  return (size_t)n > k && !memcmp(l, prefix, k);
}

/* first[k] = the line index of piece k's load line, for k < N_PIECES. 0 when every system write of the script
 * is one "load piece k; write piece k" pair, the pairs in order, piece k at k * PIECE with its whole length (the
 * last one shorter), and no other line loads a whole piece of staged/system.img. -1 otherwise. */
static int system_pairs(const char *st[], const int len[], int n, int first[]) {
  int i, k = 0;
  for (i = 0; i < n; i++) {
    char l1[160], l2[160];
    unsigned long long off, ln, sec, ln2;
    int pos = 0;
    if (line_is(st[i], len[i], SYS_WRITE)) return -1;            /* a write not right after its load */
    if (!line_is(st[i], len[i], SYS_LOAD)) continue;
    if (len[i] >= (int)sizeof l1) return -1;
    memcpy(l1, st[i], (size_t)len[i]);
    l1[len[i]] = 0;
    if (sscanf(l1 + sizeof SYS_LOAD - 1, "%llx %llx%n", &off, &ln, &pos) != 2 || l1[sizeof SYS_LOAD - 1 + pos]) return -1;
    if (i + 1 >= n || !line_is(st[i + 1], len[i + 1], SYS_WRITE)) {
      if (ln == SECTOR) continue;                                /* the preflight read of the last sector */
      return -1;
    }
    if (len[i + 1] >= (int)sizeof l2) return -1;
    memcpy(l2, st[i + 1], (size_t)len[i + 1]);
    l2[len[i + 1]] = 0;
    pos = 0;
    if (sscanf(l2 + sizeof SYS_WRITE - 1, "0x%llx 0x%llx 0%n", &sec, &ln2, &pos) != 2 || l2[sizeof SYS_WRITE - 1 + pos]) return -1;
    if (k >= N_PIECES || k >= MAX_PIECES) return -1;
    long long want = OTA_SYSTEM_SIZE - k * PIECE < PIECE ? OTA_SYSTEM_SIZE - k * PIECE : PIECE;
    if ((long long)off != k * PIECE || (long long)sec * SECTOR != k * PIECE || (long long)ln != want ||
        (long long)ln2 != want) return -1;
    first[k++] = i;
    i++;
  }
  return k == N_PIECES ? 0 : -1;
}

/* the file around a script: the 0xFF fill up to TPL_HDR, the data area (0xFF), the footer (magic, CRCs, copy) */
static int file_frame_ok(const unsigned char *t) {
  const unsigned char *em = memmem(t, TPL_HDR, END_MARK, sizeof END_MARK - 1);
  size_t i;
  if (!em) return 0;
  for (i = (size_t)(em - t) + sizeof END_MARK - 1; i < TPL_HDR; i++) if (t[i] != 0xFF) return 0;
  for (i = TPL_HDR; i < TPL_DATA_END; i++) if (t[i] != 0xFF) return 0;
  return !memcmp(t + TPL_DATA_END, "12345678", 8) && le32(t + TPL_DATA_END + 8) == crc32_z(0, t, TPL_HDR) &&
         le32(t + TPL_DATA_END + 12) == crc32_z(0, t + TPL_HDR, TPL_DATA_END - TPL_HDR) &&
         !memcmp(t + TPL_DATA_END + 16, t, 16);
}

/* out (TPL_SIZE bytes) is exactly the signed script tpl minus the load + write pairs of the pieces with skip[k]
 * set, every other line kept, same order, same bytes; and a whole file around it. 0 or -1. */
static int subset_check(const unsigned char *tpl, const unsigned char *out, const unsigned char skip[]) {
  static const char *ts[MAX_LINES], *os[MAX_LINES];
  static int tl[MAX_LINES], ol[MAX_LINES];
  int first[MAX_PIECES], nt, no, i, j = 0, k = 0;
  if (!file_frame_ok(tpl) || !file_frame_ok(out)) return -1;
  if ((nt = script_lines(tpl, ts, tl)) < 0 || (no = script_lines(out, os, ol)) < 0) return -1;
  if (system_pairs(ts, tl, nt, first)) return -1;
  for (i = 0; i < nt; i++) {
    if (k < N_PIECES && i == first[k]) {
      if (skip[k++]) { i++; continue; }                         /* both lines of the pair left out */
    }
    if (j >= no || ol[j] != tl[i] || memcmp(os[j], ts[i], (size_t)tl[i])) return -1;
    j++;
  }
  return j == no ? 0 : -1;
}

/* builds out from the signed script tpl without the pairs of the pieces in skip[]; 0 or -1 */
static int subset_build(const unsigned char *tpl, const unsigned char skip[], unsigned char *out) {
  static const char *ts[MAX_LINES];
  static int tl[MAX_LINES];
  int first[MAX_PIECES], nt, i, k = 0;
  size_t o = 0;
  if ((nt = script_lines(tpl, ts, tl)) < 0 || system_pairs(ts, tl, nt, first)) return -1;
  memset(out, 0xFF, TPL_SIZE);
  for (i = 0; i < nt; i++) {
    if (k < N_PIECES && i == first[k] && skip[k++]) { i++; continue; }
    memcpy(out + o, ts[i], (size_t)tl[i]);
    o += (size_t)tl[i];
    out[o++] = '\n';
  }
  memcpy(out + o, END_MARK, sizeof END_MARK - 1);
  memcpy(out + TPL_HDR, tpl + TPL_HDR, TPL_DATA_END - TPL_HDR);
  memcpy(out + TPL_DATA_END, "12345678", 8);
  put_le32(out + TPL_DATA_END + 8, crc32_z(0, out, TPL_HDR));
  put_le32(out + TPL_DATA_END + 12, crc32_z(0, out + TPL_HDR, TPL_DATA_END - TPL_HDR));
  memcpy(out + TPL_DATA_END + 16, out, 16);
  return 0;
}

/* skip[k] = 1 for each piece of the running system partition equal to the staged one. The number of pieces to
 * write, or -1 (write all): staged pieces unknown, partition unreadable, or the running system is not the rollback
 * copy recorded at stage any more (the copy must hold what the update replaces). */
static int system_skip(unsigned char skip[]) {
  static unsigned char cur[MAX_PIECES][32];
  unsigned char h[32];
  char x[65], buf[400], hs[65];
  long long size;
  int np = 0, k, rc, todo = 0, rdir;
  if (!g_new_pieces_ok || N_PIECES > MAX_PIECES) { logf_("staged system pieces unknown"); return -1; }
#ifdef HOST_TEST
  if (getenv("CHROMA_OTA_TEST_PIECE_READ_FAIL")) { logf_("system partition read failed (test)"); return -1; }
#endif
  int fd = open_partition(P_SYSTEM, &size);
  if (fd < 0 || size < OTA_SYSTEM_SIZE) { if (fd >= 0) close(fd); logf_("system partition unreadable"); return -1; }
  rc = sha256_fd_pieces(fd, h, OTA_SYSTEM_SIZE, PIECE, cur, MAX_PIECES, &np);
  close(fd);
  if (rc || np != N_PIECES) { logf_("system partition read failed"); return -1; }
  hexstr(h, x);
  rdir = dir_at(g_otafd, "rollback", 0, 0700, 1);
  ssize_t n = rdir < 0 ? -1 : read_small_at(rdir, "SHA256", buf, 1, sizeof buf - 1);
  if (rdir >= 0) close(rdir);
  if (n < 0) { logf_("rollback SHA256 unreadable"); return -1; }
  buf[n] = 0;
  if (sscanf(buf, "%64[0-9a-f]  system.img\n", hs) != 1 || strcmp(hs, x)) {
    logf_("the running system is not the rollback copy");
    return -1;
  }
  for (k = 0; k < N_PIECES; k++) {
    skip[k] = !memcmp(cur[k], g_new_pieces[k], 32);
    if (!skip[k]) todo++;
  }
  return todo;
}

/* g_tpl (the signed apply script, checked) becomes the subset for this projector's system when that checks out;
 * else it stays the whole signed script. Before the placeholder is filled in. */
static void apply_subset(void) {
  static unsigned char out[TPL_SIZE];
  unsigned char skip[MAX_PIECES];
  memset(skip, 0, sizeof skip);
  int todo = system_skip(skip);
  if (todo < 0) { logf_("whole system written"); return; }
  if (subset_build(g_tpl, skip, out) || subset_check(g_tpl, out, skip)) {
    logf_("subset script refused: whole system written");
    return;
  }
  memcpy(g_tpl, out, TPL_SIZE);
  logf_("system pieces written: %d of %d", todo, N_PIECES);
}

static int ro_serial(long long *out) {
  char v[100];
  prop_get("ro.chroma.ota.serial", v, sizeof v);
  return parse_int(v, 0x7FFFFFFF, out);
}

/* every check of the staged release; the template is left in g_tpl */
static int check_staged(int sdir, struct manifest *m) {
  long long cur;
  struct script_info si;
  int rc = load_manifest(sdir, m);
  if (rc) { logf_("manifest refused (%d)", rc); return V_FAILED; }
  if (!version_ok(m->version)) { logf_("version text refused"); return V_FAILED; }
  if (!manifest_sizes_ok(m)) { logf_("manifest sizes refused"); return V_FAILED; }
  if (m->serial < 1 || m->serial > 999999999) { logf_("serial outside 1..999999999 (the screen reads 9 digits)"); return V_FAILED; }
  if (ro_serial(&cur)) { logf_("ro.chroma.ota.serial missing"); return V_NO_SERIAL; }
  if (m->serial <= cur) { logf_("serial %d not newer than %lld", m->serial, cur); return V_NOT_NEWER; }
  if (cur < m->min_serial) { logf_("installed serial %lld below min_serial %d", cur, m->min_serial); return V_TOO_OLD; }
  if (!file_matches(sdir, "ota-apply.bin", m->apply_size, m->apply_sha256)) { logf_("ota-apply.bin differs"); return V_FAILED; }
  if (!file_matches(sdir, "boot.img", m->boot.size, m->boot.sha256)) { logf_("boot.img differs"); return V_FAILED; }
  if (!system_matches(sdir, m->system.size, m->system.sha256)) { logf_("system.img differs"); return V_FAILED; }
#ifdef HOST_TEST
  if (getenv("CHROMA_OTA_TEST_TAMPER")) {           /* a writer changes the file between its check and its read */
    int t = openat(sdir, "ota-apply.bin", O_WRONLY | O_NOFOLLOW | O_CLOEXEC);
    if (t >= 0) { write_all(t, "X", 1, 2); close(t); }
  }
#endif
  if (read_small_at(sdir, "ota-apply.bin", g_tpl, TPL_SIZE, TPL_SIZE) != TPL_SIZE) { logf_("ota-apply.bin unreadable"); return V_FAILED; }
  {
    /* the signed hash, on the very bytes that become MTKUpgrade.bin */
    unsigned char h[32];
    char x[65];
    sha256_buf(g_tpl, TPL_SIZE, h);
    hexstr(h, x);
    if (m->apply_size != TPL_SIZE || strcmp(x, m->apply_sha256)) { logf_("ota-apply.bin changed after its check"); return V_FAILED; }
  }
  if (script_check(g_tpl, TPL_SIZE, 1, &si) || si.boot != m->boot.size || si.system != m->system.size) {
    logf_("apply script refused");
    return V_TEMPLATE;
  }
  return OK;
}

/* status line for a failed check; deletes staged/ */
static void staged_refused(int code, const struct manifest *m) {
  int serial = m->serial;
  rm_tree(g_otafd, "staged", 0);
  switch (code) {
  case V_NOT_NEWER: refused("NOT_NEWER %d", serial); break;
  case V_TOO_OLD: refused("REFUSED %d too_old", serial); break;
  case V_NO_SERIAL: refused("REFUSED %d no_serial", serial); break;
  case V_TEMPLATE: refused("REFUSED %d template", serial); break;
  default: refused("VERIFY_FAILED %d", serial); break;
  }
}

/* the five files just moved in: regular, one link, root's 0600, nobody still writing them */
static int own_staged(int sdir) {
  int i;
  for (i = 0; STAGED_FILES[i]; i++) {
    struct stat st;
    int fd = openat(sdir, STAGED_FILES[i], O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) { logf_("%s missing", STAGED_FILES[i]); return -1; }
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1 ||
        fchown(fd, g_root_uid, g_root_gid) || fchmod(fd, 0600)) {
      logf_("%s: not a plain file", STAGED_FILES[i]);
      close(fd);
      return -1;
    }
    /* holes: MBOOT's ext4 reader is not trusted with them */
    if ((!strcmp(STAGED_FILES[i], "system.img") || !strcmp(STAGED_FILES[i], "boot.img") ||
         !strcmp(STAGED_FILES[i], "ota-apply.bin")) && (long long)st.st_blocks * 512 < (long long)st.st_size) { logf_("%s has holes", STAGED_FILES[i]); close(fd); return -1; }
#ifndef HOST_TEST
#ifndef F_SETLEASE
#error "F_SETLEASE is needed: the staged files must have no writer left"
#endif
    /* a read lease is refused while any process still has the file open for writing; no lease, no stage */
    if (fcntl(fd, F_SETLEASE, F_RDLCK)) {
      if (errno == EAGAIN) logf_("%s still open for writing", STAGED_FILES[i]);
      else logf_("%s: lease check failed (%d): refused", STAGED_FILES[i], errno);
      close(fd);
      return -1;
    }
    fcntl(fd, F_SETLEASE, F_UNLCK);
#endif
    close(fd);
  }
  return 0;
}

/* ------------------------------------------------------------------ partitions, space */

/* size of a partition (block device on the device, regular file in host tests) opened at path */
static int open_partition(const char *rel, long long *size) {
  char path[600];
  struct stat st;
  snprintf(path, sizeof path, "%s%s", g_root, rel);
  int fd = open(path, O_RDONLY | O_CLOEXEC);      /* by-name entries are links: followed on purpose */
  if (fd < 0) return -1;
#ifdef HOST_TEST
  if (fstat(fd, &st) || !S_ISREG(st.st_mode)) { close(fd); return -1; }
  *size = st.st_size;
#else
  unsigned long long b = 0;
  if (fstat(fd, &st) || !S_ISBLK(st.st_mode) || ioctl(fd, BLKGETSIZE64, &b)) { close(fd); return -1; }
  *size = (long long)b;
#endif
  return fd;
}

static long long free_bytes(void) {
#ifdef HOST_TEST
  char buf[64];
  long long v;
  ssize_t n = read_small_at(g_rootfd, "free", buf, 1, sizeof buf - 1);
  if (n < 0) return -1;
  buf[n] = 0;
  buf[strcspn(buf, "\n")] = 0;
  return parse_int(buf, 0x7FFFFFFFFFFFFFFFLL, &v) ? -1 : v;
#else
  struct statvfs s;
  if (fstatvfs(g_otafd, &s)) return -1;
  return (long long)s.f_bavail * (long long)s.f_frsize;
#endif
}

/* copies exactly size bytes of the partition to name in dir; out = sha256 of what was read; then reads
 * the copy back and compares. 0, -1 error, -2 no space */
static int copy_partition(int pfd, long long size, int dir, const char *name, char hex[65]) {
  enum { CH = 1 << 20 };
  unsigned char *buf = malloc(CH), h[32], h2[32];
  long long done = 0;
  int rc = -1;
  int out = openat(dir, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (!buf || out < 0) goto end;
  if (lseek(pfd, 0, SEEK_SET)) goto end;
  {
    /* two passes keep the code on the tested sha256_fd: hash the source, copy, hash the copy */
    if (sha256_fd(pfd, h, size)) goto end;
    if (lseek(pfd, 0, SEEK_SET)) goto end;
    while (done < size) {
      size_t want = size - done < CH ? (size_t)(size - done) : CH;
      ssize_t r = read_full(pfd, buf, want, -1);
      if (r != (ssize_t)want) goto end;
#ifdef HOST_TEST
      if (getenv("CHROMA_OTA_TEST_ENOSPC") && done >= (1 << 20)) { rc = -2; goto end; }
#endif
      errno = 0;
      if (write_all(out, buf, want, -1)) { rc = errno == ENOSPC ? -2 : -1; goto end; }
      done += (long long)want;
      progress_add((long long)want);
    }
    if (fsync(out)) { rc = errno == ENOSPC ? -2 : -1; goto end; }
    close(out);
    out = openat(dir, name, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (out < 0 || sha256_fd(out, h2, size) || memcmp(h, h2, 32)) goto end;
    struct stat st;
    if (fstat(out, &st) || st.st_size != size) goto end;
    hexstr(h, hex);
    rc = 0;
  }
end:
  if (out >= 0) close(out);
  free(buf);
  return rc;
}

/* ------------------------------------------------------------------ stage */

static int env_armed(void);
/* removes staged/ and rollback/ unless an install is pending or MBOOT is (or may be) armed; 0 when removed */
/* 0 when staged/ and rollback/ may go: no install pending, MBOOT not (and not maybe) armed */
static int may_free(void) {
  struct pending p;
  int armed;
  if (read_pending(&p)) { logf_("install pending: staged/ and rollback/ kept"); return -1; }
  if (exists_at(g_otafd, "armed") || env_begin()) { logf_("MBOOT may be armed: staged/ and rollback/ kept"); return -1; }
  armed = env_armed();
  env_end();
  if (armed) { logf_("MBOOT is armed: staged/ and rollback/ kept"); return -1; }
  return 0;
}

static int free_release(void) {
  if (may_free()) return -1;
  rm_tree(g_otafd, "staged", 0);
  rm_tree(g_otafd, "rollback", 0);
  fsync(g_otafd);
  return 0;
}

static void refuse_final(void) { (void)free_release(); }

/* "REFUSED <serial> pending" */
static int pending_line(void) {
  const char *t = strrchr(g_status, ' ');
  return status_is("REFUSED") && t && !strcmp(t, " pending");
}

/* "REFUSED <serial> interrupted": a stage stopped by a restart; staged/ kept, stage accepted again */
static int interrupted_status(void) {
  const char *t = strrchr(g_status, ' ');
  return status_is("REFUSED") && t && !strcmp(t, " interrupted");
}

/* "REFUSED <serial> fallback|boot_size" written by stage's preflight: the download was kept in incoming/ */
static int preflight_line(void) {
  const char *t = strrchr(g_status, ' ');
  return status_is("REFUSED") && t && (!strcmp(t, " fallback") || !strcmp(t, " boot_size"));
}

static int cmd_stage(void) {
  struct manifest m;
  struct pending p;
  long long rb_boot, part_size, free_b, need;
  int sdir = -1, rdir = -1, inc, i, rc, from_ready = 0;
  char hs[65], hb[65], hr[65], buf[300];
  memset(&m, 0, sizeof m);

  inc = openat(g_otafd, "incoming", O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (inc >= 0 && exists_at(inc, "READY")) from_ready = 1;
  else if (inc >= 0 && preflight_line()) {
    /* a download kept by a stage-time refusal (fallback, boot_size): staged again from incoming/ when asked, no
     * new download; every check is made again (review m2) */
    for (i = 0; STAGED_FILES[i] && exists_at(inc, STAGED_FILES[i]); i++) {}
    if (!STAGED_FILES[i]) { from_ready = 1; logf_("the download kept by the last refusal is staged again"); }
  }
  if (read_pending(&p)) {
    /* an install is not finished (rollback copy still needed): nothing is moved or copied */
    if (status_is("INSTALLED") || status_is("INSTALL_INCOMPLETE") || status_is("ROLLBACK_INCOMPLETE")) { if (inc >= 0) close(inc); return 0; }   /* READY waits; quiet (rung every 10 s) */
    if (from_ready) { unlinkat(inc, "READY", 0); status("REFUSED 0 pending"); }
    else if (interrupted_status()) status("REFUSED 0 pending");   /* a retry always gets a new line */
    logf_("refused: an install is pending");
    if (inc >= 0) close(inc);
    return 0;
  }
  if ((from_ready || status_is("NO_SPACE") || status_is("STAGING") || interrupted_status()) && may_free()) {
    /* env unreadable for now, or MBOOT armed with no pending: nothing moved or deleted, READY left in place
     * and no line written; the screen rings again and the stage goes through once this passes */
    logf_("stage waits: staged/ and rollback/ may not be touched now");
    if (inc >= 0) close(inc);
    return 0;
  }
  if (from_ready || ((status_is("NO_SPACE") || status_is("STAGING") || interrupted_status()) &&
                     exists_at(g_otafd, "staged"))) {
    /* preflight before anything is moved or copied (fix wave I1, I4): a projector whose fallback is not
     * installed, or whose boot image would not fit the rollback copy, refuses here; the download is kept
     * (incoming/ files, or staged/) and READY is taken. chroma_fail is left to apply (a restart clears it). */
    const char *why = NULL;
    if (env_begin()) { logf_("stage waits: env unreadable"); if (inc >= 0) close(inc); return 0; }
    why = fallback_word();
    env_end();
    if (!why && (why = boot_fit_word()) && !strcmp(why, "rollback_script")) why = NULL;   /* refused below */
    if (why) {
      struct manifest mm;
      int dfd = from_ready ? inc : dir_at(g_otafd, "staged", 0, 0700, 1), serial = 0;
      memset(&mm, 0, sizeof mm);
      if (dfd >= 0 && !load_manifest(dfd, &mm) && mm.serial >= 1 && mm.serial <= 999999999) serial = mm.serial;
      if (!from_ready && dfd >= 0) close(dfd);
      /* the line first, READY after: a kill in between leaves READY, and the next ring answers again (m2) */
      status("REFUSED %d %s", serial, strcmp(why, "boot_size") ? "fallback" : "boot_size");
      kill_point("preflight_status");
      if (from_ready) unlinkat(inc, "READY", 0);
      if (inc >= 0) close(inc);
      return 0;
    }
  }
  if (from_ready) {
    status("STAGING 0");                /* first: a run stopped during the moves is staged again, then refused */
    unlinkat(inc, "READY", 0);          /* taken: the screen does not ask again */
    rm_tree(g_otafd, "staged", 0);
    sdir = dir_at(g_otafd, "staged", 1, 0700, 1);
    if (sdir < 0) { logf_("staged/: %s", strerror(errno)); refused("VERIFY_FAILED 0"); close(inc); return 0; }
    for (i = 0; STAGED_FILES[i]; i++)
      if (renameat(inc, STAGED_FILES[i], sdir, STAGED_FILES[i]) && errno != ENOENT)
        logf_("move %s: %s", STAGED_FILES[i], strerror(errno));
      else if (i == 1) kill_point("moved_two");
    fsync(sdir);
    fsync(inc);
  } else if ((status_is("NO_SPACE") || status_is("STAGING") || interrupted_status()) && exists_at(g_otafd, "staged")) {
    /* again from staged/ after NO_SPACE (or a stage cut short): every check is made again */
    sdir = dir_at(g_otafd, "staged", 0, 0700, 1);
    if (sdir < 0) { logf_("staged/ refused"); refused("VERIFY_FAILED 0"); if (inc >= 0) close(inc); return 0; }
    logf_("staging again from staged/");
  } else if (status_is("STAGING") || interrupted_status()) {
    logf_("stage cut short before staged/ was made");
    refused("VERIFY_FAILED 0");
    if (inc >= 0) close(inc);
    return 0;
  } else {
    logf_("nothing to stage (no incoming/READY)");
    if (inc >= 0) close(inc);
    return 0;
  }
  if (inc >= 0) close(inc);

  if (own_staged(sdir)) { status("STAGING 0"); staged_refused(V_FAILED, &m); close(sdir); return 0; }
  rc = load_manifest(sdir, &m);
  status("STAGING %d", rc ? 0 : m.serial);
  if (!rc && manifest_sizes_ok(&m)) {
    /* the staged files once, then the rollback copy three times (source hashed, copied, copy hashed) */
    long long rbb = 0;
    if (load_rb(&rbb)) rbb = 0;
    progress_begin("stage", m.apply_size + m.boot.size + m.system.size + 3 * (rbb + OTA_SYSTEM_SIZE));
  }
  rc = check_staged(sdir, &m);
  if (rc) { staged_refused(rc, &m); close(sdir); return 0; }
  close(sdir);

  if (load_rb(&rb_boot)) { logf_("ota-rollback.bin refused"); refused("REFUSED %d rollback_script", m.serial); return 0; }
  int bfd = open_partition(P_BOOT, &part_size);
  if (bfd < 0 || part_size < rb_boot || m.boot.size > part_size) { logf_("boot partition refused"); refused("REFUSED %d partition", m.serial); if (bfd >= 0) close(bfd); return 0; }
  int sfd = open_partition(P_SYSTEM, &part_size);
  if (sfd < 0 || part_size < OTA_SYSTEM_SIZE) {
    logf_("system partition refused");
    refused("REFUSED %d partition", m.serial);
    close(bfd); if (sfd >= 0) close(sfd);
    return 0;
  }

  /* room for the rollback copy plus the margin; a stale copy (no install pending) goes first */
  rm_tree(g_otafd, "rollback", 0);
  free_b = free_bytes();
  need = OTA_SYSTEM_SIZE + rb_boot + TPL_SIZE + MARGIN;
  if (free_b < 0) { logf_("free space unknown"); refused("REFUSED %d space", m.serial); close(bfd); close(sfd); return 0; }
  if (free_b < need) {
    logf_("no space: %lld free, %lld needed", free_b, need);
    status("NO_SPACE %d %lld", m.serial, need - free_b);       /* staged/ kept */
    close(bfd); close(sfd);
    return 0;
  }

  rdir = dir_at(g_otafd, "rollback", 1, 0700, 1);
  rc = rdir < 0 ? -1 : copy_partition(bfd, rb_boot, rdir, "boot.img", hb);
  kill_point("rb_boot");
  if (!rc) rc = copy_partition(sfd, OTA_SYSTEM_SIZE, rdir, "system.img", hs);
  close(bfd); close(sfd);
  if (!rc) {
    unsigned char h[32];
    sha256_buf(g_rb, TPL_SIZE, h);
    hexstr(h, hr);
    int fd = openat(rdir, "ota-rb.bin", O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0 || write_all(fd, g_rb, TPL_SIZE, -1) || fsync(fd)) rc = errno == ENOSPC ? -2 : -1;
    if (fd >= 0) close(fd);
  }
  if (!rc) {
    int n = snprintf(buf, sizeof buf, "%s  system.img\n%s  boot.img\n%s  ota-rb.bin\n", hs, hb, hr);
    if (write_file_at(rdir, "SHA256", buf, (size_t)n, 0600)) rc = -1;
  }
  if (rc) {
    logf_("rollback copy failed (%d)", rc);
    if (rdir >= 0) close(rdir);
    rm_tree(g_otafd, "rollback", 0);
    free_b = free_bytes();
    if (rc == -2) status("NO_SPACE %d %lld", m.serial, free_b >= 0 && need - free_b > OTA_SYSTEM_SIZE ? need - free_b : OTA_SYSTEM_SIZE);
    else refused("REFUSED %d copy", m.serial);
    return 0;
  }
  fsync(rdir);
  close(rdir);
  status("STAGED %d %s", m.serial, m.version);
  return 0;
}

/* ------------------------------------------------------------------ apply */

struct extent { unsigned long long logical, phys, len; unsigned flags; };

#define X_LAST 0x1u
#define X_UNKNOWN 0x2u
#define X_DELALLOC 0x4u
#define X_ENCODED 0x8u
#define X_ENCRYPTED 0x80u
#define X_NOT_ALIGNED 0x100u
#define X_INLINE 0x200u
#define X_TAIL 0x400u
#define X_UNWRITTEN 0x800u
#define X_MERGED 0x1000u
#define X_SHARED 0x2000u

/* extents of the first SWAP_SIZE bytes (FIEMAP_FLAG_SYNC); count or -1 */
static int extents(int fd, struct extent *ex, int max) {
#ifdef HOST_TEST
  char buf[512], *line, *save = NULL;
  int n = 0;
  unsigned long long logical = 0;
  (void)fd;
  ssize_t r = read_small_at(g_rootfd, "fiemap", buf, 1, sizeof buf - 1);
  if (r < 0) return -1;
  buf[r] = 0;
  for (line = strtok_r(buf, "\n", &save); line && n < max; line = strtok_r(NULL, "\n", &save)) {
    unsigned long long ph, len;
    unsigned fl;
    if (sscanf(line, "%llu %llu %i", &ph, &len, (int *)&fl) != 3) return -1;
    ex[n].logical = logical; ex[n].phys = ph; ex[n].len = len; ex[n].flags = fl;
    logical += len;
    n++;
  }
  return n;
#else
  union { struct fiemap f; char b[sizeof(struct fiemap) + 8 * sizeof(struct fiemap_extent)]; } u;
  int i;
  memset(&u, 0, sizeof u);
  u.f.fm_start = 0;
  u.f.fm_length = SWAP_SIZE;
  u.f.fm_flags = FIEMAP_FLAG_SYNC;
  u.f.fm_extent_count = 8;
  if (ioctl(fd, FS_IOC_FIEMAP, &u.f)) return -1;
  for (i = 0; i < (int)u.f.fm_mapped_extents && i < max && i < 8; i++) {
    ex[i].logical = u.f.fm_extents[i].fe_logical;
    ex[i].phys = u.f.fm_extents[i].fe_physical;
    ex[i].len = u.f.fm_extents[i].fe_length;
    ex[i].flags = u.f.fm_extents[i].fe_flags;
  }
  return (int)u.f.fm_mapped_extents;
#endif
}

/* sectors of the partition the file lives on; on the device it must be the one named 3rd_rw */
static long long part_sectors(int fd) {
  char buf[2048];
  long long v;
  ssize_t n;
#ifdef HOST_TEST
  (void)fd;
  n = read_small_at(g_rootfd, "3rd_rw-sectors", buf, 1, 63);
#else
  struct stat st;
  char path[96];
  if (fstat(fd, &st)) return -1;
  snprintf(path, sizeof path, "sys/dev/block/%u:%u/uevent", major(st.st_dev), minor(st.st_dev));
  int u = openat(g_rootfd, path, O_RDONLY | O_CLOEXEC);
  if (u < 0) return -1;
  n = read_full(u, buf, sizeof buf - 1, 0);
  close(u);
  if (n <= 0) return -1;
  buf[n] = 0;
  if (!strstr(buf, "\nPARTNAME=3rd_rw\n") && strncmp(buf, "PARTNAME=3rd_rw\n", 16)) return -1;
  snprintf(path, sizeof path, "sys/dev/block/%u:%u/size", major(st.st_dev), minor(st.st_dev));
  u = openat(g_rootfd, path, O_RDONLY | O_CLOEXEC);
  if (u < 0) return -1;
  n = read_full(u, buf, 63, 0);
  close(u);
#endif
  if (n <= 0) return -1;
  buf[n] = 0;
  buf[strcspn(buf, "\n")] = 0;
  return parse_int(buf, 0x7FFFFFFFFFFFFFFFLL, &v) ? -1 : v;
}

/* the one extent holding the file's first SWAP_SIZE bytes; its sector or -1 */
static long long one_extent(int fd) {
  struct extent ex[8];
  int n = extents(fd, ex, 8);
  const unsigned bad = X_UNKNOWN | X_DELALLOC | X_ENCODED | X_ENCRYPTED | X_NOT_ALIGNED | X_INLINE | X_TAIL |
                       X_UNWRITTEN | X_SHARED;
  if (n != 1) { logf_("fiemap: %d extents", n); return -1; }
  if (ex[0].logical || ex[0].len < SWAP_SIZE || ex[0].phys % SECTOR || (ex[0].flags & bad)) {
    logf_("fiemap: extent refused (flags %#x)", ex[0].flags);
    return -1;
  }
  return (long long)(ex[0].phys / SECTOR);
}

/* rollback/ as recorded at stage: SHA256 lines, sizes, hashes, ota-rb.bin = this image's script */
static int check_rollback(void) {
  char buf[400], want[400], hs[65], hb[65], hr[65];
  long long rb_boot;
  int rdir = dir_at(g_otafd, "rollback", 0, 0700, 1), ok = 0;
  if (rdir < 0 || load_rb(&rb_boot)) goto end;
  ssize_t n = read_small_at(rdir, "SHA256", buf, 1, sizeof buf - 1);
  if (n < 0) goto end;
  buf[n] = 0;
  if (sscanf(buf, "%64[0-9a-f]  system.img\n%64[0-9a-f]  boot.img\n%64[0-9a-f]  ota-rb.bin\n", hs, hb, hr) != 3)
    goto end;
  snprintf(want, sizeof want, "%s  system.img\n%s  boot.img\n%s  ota-rb.bin\n", hs, hb, hr);
  if (strcmp(buf, want) || strlen(hs) != 64 || strlen(hb) != 64 || strlen(hr) != 64) goto end;
  {
    unsigned char h[32];
    char x[65];
    sha256_buf(g_rb, TPL_SIZE, h);
    hexstr(h, x);
    if (strcmp(x, hr)) goto end;
  }
  ok = file_matches(rdir, "system.img", OTA_SYSTEM_SIZE, hs) && file_matches(rdir, "boot.img", rb_boot, hb) &&
       file_matches(rdir, "ota-rb.bin", TPL_SIZE, hr);
end:
  if (rdir >= 0) close(rdir);
  return ok ? 0 : -1;
}

static void undo_upgrade(int udir) {
  unlinkat(udir, "MTKUpgrade.bin", 0);
  fsync(udir);
}

static void empty_upgrade(void) {
  int udir = upgrade_dir(0);
  if (udir < 0) { if (errno == EPERM) logf_("upgrade folder writable by apps: not used"); return; }
  if (empty_dir(udir, 1)) logf_("upgrade folder not emptied");
  fsync(udir);
  close(udir);
}

/* MBOOT's internal update armed in g_env (fully or in part): chroma_armed=1, or upgrade_mode=oad whatever
 * MstarUpgrade_complete says (review I2) */
static int env_armed(void) { return armed_in(&g_env); }

static int env_fully_armed(void) {
  const char *um = env_get(&g_env, "upgrade_mode"), *uc = env_get(&g_env, "MstarUpgrade_complete");
  const char *ca = env_get(&g_env, "chroma_armed");
  return um && !strcmp(um, "oad") && uc && !strcmp(uc, "0") && ca && !strcmp(ca, "1");
}

/* removes what an apply made, pending last (a stopped clean-up is done again from pending) */
static void drop_apply_files(int keep_pending) {
  empty_upgrade();
  unlinkat(g_otafd, "oad-allow", 0);
  unlinkat(g_otafd, "armed", 0);
  unlinkat(g_otafd, "rb-asks", 0);
  fsync(g_otafd);
  if (!keep_pending) { unlinkat(g_otafd, "pending", 0); fsync(g_otafd); }
}

/* MTKUpgrade.bin is the file listed first in oad-allow, and the second line is this image's rollback script */
static int oad_files_ok(void) {
  char buf[200], want[200], xf[65], xr[65];
  unsigned char h[32];
  int udir, fd, ok = 0;
  ssize_t n = read_small_at(g_otafd, "oad-allow", buf, 1, sizeof buf - 1);
  if (n < 0) return 0;
  buf[n] = 0;
  udir = upgrade_dir(0);
  if (udir < 0) return 0;
  fd = openat(udir, "MTKUpgrade.bin", O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  struct stat st;
  if (fd >= 0 && !fstat(fd, &st) && S_ISREG(st.st_mode) && st.st_size == TPL_SIZE && !sha256_fd(fd, h, TPL_SIZE)) {
    hexstr(h, xf);
    sha256_buf(g_rb, TPL_SIZE, h);
    hexstr(h, xr);
    snprintf(want, sizeof want, "%s  MTKUpgrade.bin\n%s  ota-rb.bin\n", xf, xr);
    ok = !strcmp(buf, want);
  }
  if (fd >= 0) close(fd);
  close(udir);
  return ok;
}

/* MTKUpgrade.bin is the rollback script the apply script swapped in, listed second in oad-allow and equal to
 * this image's (g_rb loaded) */
static int rb_script_in_place(void) {
  char buf[200], xf[65], xr[65];
  unsigned char h[32];
  int udir, fd, ok = 0;
  ssize_t n = read_small_at(g_otafd, "oad-allow", buf, 1, sizeof buf - 1);
  if (n < 0) return 0;
  buf[n] = 0;
  if (sscanf(buf, "%64[0-9a-f]  MTKUpgrade.bin\n%64[0-9a-f]  ota-rb.bin\n", xf, xr) != 2) return 0;
  sha256_buf(g_rb, TPL_SIZE, h);
  hexstr(h, xf);
  if (strcmp(xf, xr)) return 0;                       /* line 2 is this image's rollback script */
  udir = upgrade_dir(0);
  if (udir < 0) return 0;
  fd = openat(udir, "MTKUpgrade.bin", O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  struct stat st;
  if (fd >= 0 && !fstat(fd, &st) && S_ISREG(st.st_mode) && st.st_size == TPL_SIZE && !sha256_fd(fd, h, TPL_SIZE)) {
    hexstr(h, xf);
    ok = !strcmp(xf, xr);
  }
  if (fd >= 0) close(fd);
  close(udir);
  return ok;
}

/* as oad_files_ok, but MTKUpgrade.bin may also be the rollback script the apply script swapped in (the
 * second line): the fallback stays armed after that until the second good start (I3) */
static int oad_files_ok_any(void) {
  return oad_files_ok() || rb_script_in_place();
}

/* ROLLBACK_INCOMPLETE (re-review Important 1): MBOOT stopped a rollback part way and started Android. Its
 * script is the only way back to a whole system, so MBOOT is asked to run it again at the next start, as
 * chroma_check asked the first time (upgrade_mode=oad, MstarUpgrade_complete=0, OadUpgradeStatus cleared;
 * chroma_armed stays 0: no new fallback). Only when MTKUpgrade.bin is this install's rollback script
 * (clean_oad keeps it then, chroma-probe.sh), and only when the env does not already ask for it (all three keys,
 * tidy round). At most RB_ASKS times (counted in rb-asks before each env write, so a kill never asks one time
 * too many; removed with the apply files): after that the line stays ROLLBACK_INCOMPLETE and nothing more is
 * asked of MBOOT. */
#define RB_ASKS 3
static void rollback_ask_again(void) {
  long long rbb, n = 0;
  const char *um, *uc, *os;
  char buf[16];
  int rc, k;
  if (load_rb(&rbb) || !rb_script_in_place()) { logf_("rollback script not in place: MBOOT not asked again"); return; }
  if ((rc = env_begin())) { logf_("env load failed (%d): MBOOT not asked again", rc); return; }
  um = env_get(&g_env, "upgrade_mode");
  uc = env_get(&g_env, "MstarUpgrade_complete");
  os = env_get(&g_env, "OadUpgradeStatus");
  if (um && !strcmp(um, "oad") && uc && !strcmp(uc, "0") && (!os || !*os)) { env_end(); return; }
  ssize_t got = read_small_at(g_otafd, "rb-asks", buf, 1, sizeof buf - 1);
  if (got > 0) {
    buf[got] = 0;
    buf[strcspn(buf, "\n")] = 0;
    if (parse_int(buf, 1000, &n)) n = RB_ASKS;      /* unreadable count: treat as used up */
  }
  if (n >= RB_ASKS) {
    env_end();
    logf_("MBOOT already asked %lld times to finish the rollback: not asked again (a USB install is needed)", n);
    return;
  }
  k = snprintf(buf, sizeof buf, "%lld\n", n + 1);
  if (write_file_at(g_otafd, "rb-asks", buf, (size_t)k, 0600)) { env_end(); logf_("rb-asks not written: MBOOT not asked again"); return; }
  if (env_put("upgrade_mode", "oad") || env_put("MstarUpgrade_complete", "0") ||
      env_put("OadUpgradeStatus", "") || (rc = env_commit())) {
    env_end();
    logf_("env save failed (%d): MBOOT not asked again", rc);
    return;
  }
  env_end();
  logf_("MBOOT asked to run the rollback script again at the next start (%lld of %d)", n + 1, RB_ASKS);
}

/* Install pressed again while the update is armed but the projector did not restart (the helper was stopped,
 * or the restart request was lost): everything is checked again and the restart asked again; anything wrong
 * disarms MBOOT (MstarUpgrade_complete=1, chroma_armed=0) and drops the apply files. */
static int rearm_or_abort(const struct pending *p) {
  struct manifest m;
  int sdir = dir_at(g_otafd, "staged", 0, 0700, 1), code = V_IO, ok, rc;
  memset(&m, 0, sizeof m);
  if (sdir >= 0) { code = check_staged(sdir, &m); close(sdir); }
  ok = code == OK && m.serial == p->serial && !strcmp(m.version, p->version) && !check_rollback() && oad_files_ok();
  if (ok && !(rc = env_begin())) {
    ok = env_fully_armed();
    env_end();
  } else if (ok) {
    ok = 0;
  }
  if (ok) {
    char a[16];
    int n = snprintf(a, sizeof a, "%d\n", p->serial);
    if (!exists_at(g_otafd, "armed")) write_file_at(g_otafd, "armed", a, (size_t)n, 0600);
    logf_("armed update checked again: restart asked again");
    progress_end();
    status("APPLYING %d %s", p->serial, p->version);
    sync();
    prop_set("sys.powerctl", "reboot,ota");
    return 0;
  }
  if (!env_begin()) {
    /* MBOOT ran the apply script part way (fix wave I2): boot or system may be written, the rollback copy and
     * the arming are what can still put this projector right. Nothing is disarmed or removed. */
    const char *mk = marker_word(), *rw = rollback_word();
    env_end();
    if (rw && strcmp(rw, "done")) {
      logf_("armed update does not check out, the rollback stopped at %s: everything kept", rw);
      status("ROLLBACK_INCOMPLETE %d %s", p->serial, rw);
      return 0;
    }
    if (mk && strcmp(mk, "done")) {
      logf_("armed update does not check out, but the apply script stopped at %s: everything kept", mk);
      status("INSTALL_INCOMPLETE %d %s", p->serial, mk);
      return 0;
    }
  }
  logf_("armed update does not check out: disarming");
  if (disarm()) { status("REFUSED %d env", p->serial); return 0; }
  kill_point("abort_disarmed");
  drop_apply_files(1);
  if (code != OK) {                                   /* disarmed: final, the space goes back */
    rm_tree(g_otafd, "staged", 0);
    rm_tree(g_otafd, "rollback", 0);
    status("VERIFY_FAILED %d", p->serial);
  }
  else status("REFUSED %d rearm", p->serial);
  unlinkat(g_otafd, "pending", 0);
  return 0;
}

/* the apply checks read staged/ (manifest, boot, system) and the rollback copy (system, boot, ota-rb.bin) */
static void apply_progress_begin(void) {
  struct manifest mm;
  long long rbb = 0;
  int sdir = dir_at(g_otafd, "staged", 0, 0700, 1);
  memset(&mm, 0, sizeof mm);
  if (sdir < 0) return;
  int rc = load_manifest(sdir, &mm);
  close(sdir);
  if (rc || !manifest_sizes_ok(&mm)) return;
  if (load_rb(&rbb)) rbb = 0;
  /* and the running system, for the pieces to write (apply_subset) */
  progress_begin("apply", mm.apply_size + mm.boot.size + mm.system.size + OTA_SYSTEM_SIZE + rbb + TPL_SIZE +
                 OTA_SYSTEM_SIZE);
}

static int cmd_apply(void) {
  struct manifest m;
  struct pending p;
  int sdir, udir = -1, fd = -1, rc, r;
  long long sector, sectors;
  char line[96];
  memset(&m, 0, sizeof m);

  /* a retry from "REFUSED <s> rearm", "REFUSED <s> armed" or "REFUSED <s> restart" always ends with a new
   * status line */
  const char *word = strrchr(g_status, ' ');
  int retry = status_is("REFUSED") && word &&
              (!strcmp(word, " rearm") || !strcmp(word, " armed") || !strcmp(word, " restart"));
  r = read_pending(&p);
  if (r < 0) { logf_("refused: pending file malformed"); if (retry) status("REFUSED 0 pending"); return 0; }
  if (r > 0) {
    if (p.good) { logf_("refused: the last install waits for its second good start"); if (retry) status("REFUSED %d pending", p.serial); return 0; }
    if ((rc = env_begin())) { logf_("env load failed (%d)", rc); refused("REFUSED %d env", p.serial); return 0; }
    int armed = env_armed() || exists_at(g_otafd, "armed");
    env_end();
    /* an install or rollback that stopped part way: boot/system may be half written, the rollback copy is what
     * can still put them right. A rollback is never re-armed over; an unarmed incomplete install is not dropped
     * either (review m1). The same line is written again (new time) so the screen sees an answer. */
    if (status_is("ROLLBACK_INCOMPLETE") || (status_is("INSTALL_INCOMPLETE") && !armed)) {
      char again[260];
      logf_("refused: %s: everything kept", g_status);
      snprintf(again, sizeof again, "%s", g_status);
      status("%s", again);
      return 0;
    }
    if (armed) { apply_progress_begin(); return rearm_or_abort(&p); }
    /* an apply stopped before it armed MBOOT: nothing of it can run, start again */
    logf_("files of an apply stopped before arming: removed");
    drop_apply_files(0);
  }
  if (!status_is("STAGED") && !retry) { logf_("refused: nothing staged (status \"%s\")", g_status); return 0; }
  apply_progress_begin();
  sdir = dir_at(g_otafd, "staged", 0, 0700, 1);
  if (sdir < 0) { logf_("refused: no staged/"); refused("VERIFY_FAILED 0"); return 0; }
  rc = check_staged(sdir, &m);
  close(sdir);
  if (rc) { staged_refused(rc, &m); return 0; }
  snprintf(line, sizeof line, "STAGED %d %s", m.serial, m.version);
  if (retry) snprintf(line, sizeof line, "REFUSED %d %s", m.serial, word + 1);
  if (strcmp(g_status, line)) { logf_("refused: status \"%s\" is not this release", g_status); refused("REFUSED %d not_staged", m.serial); return 0; }
  if (check_rollback()) { logf_("rollback copy does not match"); refused("REFUSED %d rollback", m.serial); return 0; }
  {
    long long bsz;
    int bfd = open_partition(P_BOOT, &bsz);
    if (bfd >= 0) close(bfd);
    if (bfd < 0 || m.boot.size > bsz) { logf_("new boot image does not fit the boot partition"); refused("REFUSED %d partition", m.serial); return 0; }
  }
  apply_subset();                                   /* only the system pieces that differ (or all) */

  /* fallback preflight: the boot-failure fallback must be installed and quiet, and nothing armed yet */
  rc = env_begin();
  if (rc) { logf_("env load failed (%d)", rc); refused("REFUSED %d env", m.serial); return 0; }
  {
    const char *cf = env_get(&g_env, "chroma_fail");
    const char *why = fallback_word();
    if (why) { env_end(); logf_("refused fallback: %s", why); refused("REFUSED %d fallback", m.serial); return 0; }
    /* a rollback's partial marker with no install pending (tidy round): never armed next to it, or the next
     * install's first start would read it as its own rollback stopped part way */
    if (restore_partial()) {
      logf_("refused fallback: chroma_restore=%s from a rollback that never finished", env_get(&g_env, "chroma_restore"));
      env_end();
      refused("REFUSED %d fallback", m.serial);
      return 0;
    }
    /* chroma_fail counts starts that did not reach Android; "x" alone while bootok holds this session's token
     * (a first session after a USB install, or after one start cut short) is cleared by the arming below.
     * Anything else: not final, staged/ and rollback/ kept, a restart is asked (fix wave I4). */
    if (cf && *cf && !(!strcmp(cf, "x") && token_ok())) {
      env_end();
      logf_("refused: chroma_fail is \"%.8s\" (token %s): a restart is needed", cf, token_ok() ? "ok" : "not this session's");
      status("REFUSED %d restart", m.serial);
      return 0;
    }
    if (env_armed()) { env_end(); logf_("refused: MBOOT's internal update is already armed"); refused("REFUSED %d armed", m.serial); return 0; }
  }

  /* 3rd_rw/upgrade/MTKUpgrade.bin: one extent, the template written, then its own sector filled in.
   * Nothing of it can run before the env save below arms MBOOT (and chroma_armed was not 1). */
  udir = upgrade_dir(1);
  if (udir < 0) { env_end(); logf_("upgrade folder refused: %s", strerror(errno)); refused("REFUSED %d upgrade_dir", m.serial); return 0; }
  {
    int d = dup(udir), other = 0;
    DIR *dir = d >= 0 ? fdopendir(d) : NULL;
    struct dirent *de;
    while (dir && (de = readdir(dir)))
      if (strcmp(de->d_name, ".") && strcmp(de->d_name, "..") && strcmp(de->d_name, "MTKUpgrade.bin")) other = 1;
    if (dir) closedir(dir); else if (d >= 0) close(d);
    if (!dir || other) { env_end(); close(udir); logf_("refused: upgrade folder holds other files"); refused("REFUSED %d oad_busy", m.serial); return 0; }
  }
  unlinkat(udir, "MTKUpgrade.bin", 0);
  fd = openat(udir, "MTKUpgrade.bin", O_RDWR | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0644);
  if (fd < 0) { env_end(); close(udir); logf_("MTKUpgrade.bin: %s", strerror(errno)); refused("REFUSED %d oad_write", m.serial); return 0; }
#ifndef HOST_TEST
  /* blocks for the whole swap, size kept at the file's own 20,512 bytes (MBOOT reads the footer at the end) */
  if (fallocate(fd, FALLOC_FL_KEEP_SIZE, 0, ALLOC_SIZE)) logf_("fallocate: %s", strerror(errno));
#endif
  if (write_all(fd, g_tpl, TPL_SIZE, 0) || fsync(fd)) {
    close(fd); undo_upgrade(udir); close(udir); env_end();
    logf_("MTKUpgrade.bin write failed"); refused("REFUSED %d oad_write", m.serial); return 0;
  }
  kill_point("tpl_written");
  sector = one_extent(fd);
  sectors = part_sectors(fd);
  if (sector < 0 || sector > 0xFFFFFFFFLL) {
    close(fd); undo_upgrade(udir); close(udir); env_end();
    refused("REFUSED %d fragmented", m.serial); return 0;
  }
  if (sectors < 0 || sector + SWAP_SIZE / SECTOR > sectors) {
    close(fd); undo_upgrade(udir); close(udir); env_end();
    logf_("sector %lld outside the 3rd_rw partition (%lld sectors)", sector, sectors);
    refused("REFUSED %d partition", m.serial); return 0;
  }
  {
    unsigned char *ph = memmem(g_tpl, TPL_HDR, PLACEHOLDER, sizeof PLACEHOLDER - 1);
    char digits[9];
    unsigned char back[TPL_SIZE], hf[32], hr[32];
    char xf[65], xr[65], allow[200];
    snprintf(digits, sizeof digits, "%08llx", sector);
    memcpy(ph + 2, digits, 8);                                 /* the 8 placeholder digits only */
    put_le32(g_tpl + TPL_DATA_END + 8, crc32_z(0, g_tpl, TPL_HDR));
    memcpy(g_tpl + TPL_DATA_END + 16, g_tpl, 16);
    if (write_all(fd, g_tpl, TPL_SIZE, 0) || fsync(fd) || one_extent(fd) != sector ||
        read_full(fd, back, TPL_SIZE, 0) != TPL_SIZE || memcmp(back, g_tpl, TPL_SIZE)) {
      close(fd); undo_upgrade(udir); close(udir); env_end();
      logf_("MTKUpgrade.bin rewrite failed"); refused("REFUSED %d oad_write", m.serial); return 0;
    }
    close(fd);
    fd = -1;
    fsync(udir);
    kill_point("final_written");
    sha256_buf(g_tpl, TPL_SIZE, hf);
    sha256_buf(g_rb, TPL_SIZE, hr);
    hexstr(hf, xf);
    hexstr(hr, xr);
    int n = snprintf(allow, sizeof allow, "%s  MTKUpgrade.bin\n%s  ota-rb.bin\n", xf, xr);
    p.serial = m.serial;
    snprintf(p.version, sizeof p.version, "%s", m.version);
    p.good = 0;
    rc = write_file_at(g_otafd, "oad-allow", allow, (size_t)n, 0600);
    kill_point("oad_allow");
    /* pending before the env: a start after the env save always finds it */
    if (rc || write_pending(&p)) {
      unlinkat(g_otafd, "oad-allow", 0); unlinkat(g_otafd, "pending", 0);
      undo_upgrade(udir); close(udir); env_end();
      logf_("oad-allow / pending write failed"); refused("REFUSED %d data_write", m.serial); return 0;
    }
    kill_point("pending");
  }
  /* arm MBOOT's internal update: one save, the five keys only (copy 1, then copy 2). Everything MBOOT's ext4
   * reader needs (MTKUpgrade.bin, pending, oad-allow, staged/, rollback/) reaches the disk first (M1). */
  sync();
  if (env_put("upgrade_mode", "oad") || env_put("MstarUpgrade_complete", "0") || env_put("OadUpgradeStatus", "") ||
      env_put("chroma_armed", "1") || env_put("chroma_fail", "")) rc = ENV_REFUSED;
  else rc = env_commit();
  env_end();
  if (rc == ENV_WRITE) {
    /* a copy may hold the new values: keep everything MBOOT may need, do not restart */
    logf_("env write failed after a partial write: files kept, no restart");
    refused("REFUSED %d env_write", m.serial);
    close(udir);
    return 0;
  }
  if (rc) {
    unlinkat(g_otafd, "oad-allow", 0); unlinkat(g_otafd, "pending", 0);
    undo_upgrade(udir); close(udir);
    logf_("env save refused (%d): nothing armed", rc);
    refused("REFUSED %d env", m.serial);
    return 0;
  }
  close(udir);
  kill_point("env_saved");
  {
    char a[16];
    int n = snprintf(a, sizeof a, "%d\n", m.serial);
    if (write_file_at(g_otafd, "armed", a, (size_t)n, 0600)) logf_("armed marker not written");
  }
  kill_point("armed_file");
  progress_end();                                   /* the screen now says the projector restarts */
  status("APPLYING %d %s", m.serial, m.version);
  kill_point("status_applying");
  sync();
  prop_set("sys.powerctl", "reboot,ota");
  return 0;
}

/* ------------------------------------------------------------------ booted, clear */

static void ensure_incoming(void) {
  struct stat st;
  int prism = walk(D_PRISM, 99, 0, 0);
  if (prism < 0 || fstat(prism, &st)) { logf_("Prism's data folder not found: incoming/ not made"); if (prism >= 0) close(prism); return; }
  close(prism);
  if (!fstatat(g_otafd, "incoming", &st, AT_SYMLINK_NOFOLLOW) && !S_ISDIR(st.st_mode)) unlinkat(g_otafd, "incoming", 0);
  if (mkdirat(g_otafd, "incoming", 0700) && errno != EEXIST) { logf_("incoming/: %s", strerror(errno)); return; }
  int fd = openat(g_otafd, "incoming", O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (fd < 0 || fchown(fd, st.st_uid, st.st_gid) || fchmod(fd, 0700)) logf_("incoming/: owner or mode not set");
  if (fd >= 0) close(fd);
}

/* "REFUSED <serial> restart" (apply: chroma_fail not empty) */
static int restart_line(void) {
  const char *t = strrchr(g_status, ' ');
  return status_is("REFUSED") && t && !strcmp(t, " restart");
}

/* MBOOT's update still asked for (upgrade_mode oad, whatever MstarUpgrade_complete says: complete 1 does not stop
 * MBOOT, 2026-12-18): upgrade_mode removed and MstarUpgrade_complete=1, as disarm does, but the first good start of
 * an install keeps chroma_armed=1 (I3; chroma_check sets oad itself when it rolls back). 0 done or nothing to do,
 * -1 failed */
static int settle(void) {
  int rc = env_begin();
  if (rc) { logf_("env load failed (%d): left as it is", rc); return -1; }
  const char *um = env_get(&g_env, "upgrade_mode"), *uc = env_get(&g_env, "MstarUpgrade_complete");
  int mode = um && !strcmp(um, "oad"), ui = stale_upgrade_image();
  if (!mode && !ui) { env_end(); return 0; }
  int c1 = mode && !(uc && !strcmp(uc, "1"));
  if ((c1 && env_put("MstarUpgrade_complete", "1")) || (mode && env_put("upgrade_mode", "")) ||
      (ui && env_put("UpgradeImage", "")) || (rc = env_commit())) {
    env_end();
    logf_("env save failed (%d): left as it is", rc);
    return -1;
  }
  env_end();
  logf_("%s%s%s (the fallback stays armed)", mode ? "upgrade_mode removed" : "", c1 ? ", MstarUpgrade_complete=1" : "",
        ui ? (mode ? ", UpgradeImage removed" : "UpgradeImage removed") : "");
  return 0;
}

static int cmd_booted(void) {
  struct pending p;
  long long cur;
  int r = read_pending(&p);
  if (r < 0) {
    const char *rw = NULL;
    if (!env_begin()) { rw = rollback_word(); if (rw && !strcmp(rw, "done")) rw = NULL; env_end(); }
    if (rw) {
      /* a rollback stopped part way (tidy round): the rollback copy may be all that can put boot/system right,
       * so nothing is disarmed or removed, as with a readable pending */
      long long sn = 0;
      if (status_is("ROLLBACK_INCOMPLETE")) {
        char num[12];
        const char *t = g_status + 20;
        size_t k = strspn(t, "0123456789");
        if (k > 0 && k < sizeof num) { memcpy(num, t, k); num[k] = 0; parse_int(num, 999999999, &sn); }
      }
      logf_("pending file malformed while a rollback stopped at %s: everything kept", rw);
      rollback_ask_again();
      status("ROLLBACK_INCOMPLETE %lld %s", sn, rw);
      goto done;
    }
    /* MBOOT disarmed first; a failed disarm keeps the file, so the next start tries again */
    if (!disarm()) {
      logf_("pending file malformed: disarmed, apply files removed");
      drop_apply_files(0);
      (void)free_release();                  /* disarmed, no pending: the copies go */
      if (status_is("APPLYING")) {
        long long sn = 0;
        char num[12];
        const char *t = g_status + 9;
        size_t k = strspn(t, "0123456789");
        if (k > 0 && k < sizeof num) { memcpy(num, t, k); num[k] = 0; parse_int(num, 999999999, &sn); }
        status("INSTALL_FAILED %lld", sn);
      } else {
        status("IDLE");
      }
      read_status();
    }
    else logf_("pending file malformed: disarm failed, kept");
  }
  if (r > 0 && ro_serial(&cur)) {
    logf_("ro.chroma.ota.serial missing: install result left for the next start");
  } else if (r > 0) {
    const char *mk, *rw;
    int armed, rc = env_begin();
    if (rc) { logf_("env load failed (%d): install result left for the next start", rc); goto done; }
    mk = marker_word();                       /* the apply script's progress (I2) */
    rw = rollback_word();                     /* the rollback script's, of this install only (review I-1) */
    armed = env_armed() || exists_at(g_otafd, "armed") || rw;   /* rolled back by the fallback: it was armed */
    env_end();
    if (rw && strcmp(rw, "done")) {
      /* the fallback's rollback stopped part way (review I-2): boot/system may be half restored. Nothing is
       * disarmed or removed: MBOOT may run the rollback script again (upgrade_mode oad, complete 0) */
      logf_("rollback of %d stopped at %s: rollback copy and arming kept", p.serial, rw);
      rollback_ask_again();
      status("ROLLBACK_INCOMPLETE %d %s", p.serial, rw);
    } else if (rw && cur != p.serial) {
      if (!disarm()) {
        status("ROLLED_BACK %d", p.serial);
        kill_point("failed_status");
        rm_tree(g_otafd, "staged", 0);
        rm_tree(g_otafd, "rollback", 0);        /* disarmed: the fallback can no longer ask for it */
        drop_apply_files(0);                    /* pending last */
      }
    } else if (cur == p.serial && p.good == 0) {
      /* first good start of the new release. Counted only when the apply script finished (chroma_ota done,
       * I2). The fallback stays armed until the second good start (I3, user decision 2026-12-17): chroma_check
       * still counts starts that do not reach Android and rolls back after three. An upgrade_mode=oad still there is
       * removed (settle), so MBOOT does not run MTKUpgrade.bin (the rollback script by now) without the fallback
       * asking. */
      if (!mk || strcmp(mk, "done")) {
        logf_("release %d runs, but the apply script stopped at %s: rollback copy and arming kept", p.serial, mk ? mk : "none");
        status("INSTALL_INCOMPLETE %d %s", p.serial, mk ? mk : "none");
      } else if (!settle()) {
        kill_point("installed_settled");
        rm_tree(g_otafd, "staged", 0);
        status("INSTALLED %d %s", p.serial, p.version);
        kill_point("installed_status");
        p.good = 1;
        write_pending(&p);
      }
    } else if (cur == p.serial) {
      /* second good start: disarm first; a failed save keeps everything and the next start tries again */
      if (disarm()) logf_("second good start of %d: disarm failed, rollback copy kept for the next start", p.serial);
      else {
        kill_point("second_disarmed");
        rm_tree(g_otafd, "rollback", 0);
        drop_apply_files(0);                    /* pending last */
        kill_point("second_pending_gone");
        logf_("second good start of %d: disarmed, rollback copy removed", p.serial);
        status("IDLE");                         /* the screen stages the next release again */
      }
    } else if (armed && mk && strcmp(mk, "done")) {
      /* the apply script stopped part way (a power cut, MBOOT gave up): the old system may run on the new boot.
       * The rollback copy and the arming stay: MBOOT may run the script again, the fallback may roll back,
       * Install may be pressed again (fix wave I2) */
      logf_("apply of %d stopped at %s: rollback copy and arming kept", p.serial, mk);
      status("INSTALL_INCOMPLETE %d %s", p.serial, mk);
    } else if (!armed) {
      /* the apply was stopped before MBOOT was armed: nothing ran, the release stays staged */
      logf_("apply of %d never armed: back to staged", p.serial);
      drop_apply_files(1);
      if (exists_at(g_otafd, "staged")) status("STAGED %d %s", p.serial, p.version);
      else status("IDLE");
      kill_point("unarmed_status");
      unlinkat(g_otafd, "pending", 0);
    } else if (!disarm()) {
      status("INSTALL_FAILED %d", p.serial);
      kill_point("failed_status");
      rm_tree(g_otafd, "staged", 0);
      rm_tree(g_otafd, "rollback", 0);          /* disarmed: the fallback can no longer ask for it */
      drop_apply_files(0);                      /* pending last */
    }
  } else if (r == 0 && (status_is("INSTALLED") || pending_line())) {
    /* no pending left: the second good start is past (pending goes only there), or a stopped one: IDLE */
    logf_("install finished: status back to IDLE");
    status("IDLE");
  } else if (r == 0 && (exists_at(g_otafd, "oad-allow") || exists_at(g_otafd, "armed"))) {
    /* an apply stopped before it wrote pending: MBOOT was never armed by it */
    if (!env_begin()) {
      int armed = env_armed();
      env_end();
      if (!armed) { logf_("apply files without pending: removed"); drop_apply_files(0); }
      else logf_("apply files without pending while MBOOT is armed: left as they are");
    }
  } else if (r == 0 && restart_line()) {
    /* "REFUSED <s> restart" from apply: after this restart chroma_fail is normally clear, so the release is
     * offered again as STAGED (a new line: the screen forgets an earlier press), if staged/'s signed manifest
     * is still the same release (I-3). Not the image hashes: init waits for this exec, and apply checks every
     * file again before it arms anything (re-review m-b) */
    struct manifest m;
    long long sn = -1;
    int sdir = dir_at(g_otafd, "staged", 0, 0700, 1);
    const char *t = g_status + 8;
    char num[12];
    size_t k = strspn(t, "0123456789");
    if (k > 0 && k < sizeof num) { memcpy(num, t, k); num[k] = 0; parse_int(num, 999999999, &sn); }
    memset(&m, 0, sizeof m);
    long long cur = -1;
    if (sdir >= 0 && !load_manifest(sdir, &m) && version_ok(m.version) && m.serial == sn &&
        !ro_serial(&cur) && m.serial > cur && cur >= m.min_serial)
      status("STAGED %d %s", m.serial, m.version);
    else logf_("REFUSED restart left: staged/ manifest does not check");
    if (sdir >= 0) close(sdir);
  }
done:
  hook_install();
  write_fallback_flag();
  read_status();
  if (status_is("STAGING")) {
    /* the start cut a stage short: the screen may send stage again (staged/ is checked again from the start) */
    long long sn = 0;
    const char *t = g_status + 8;
    char num[12];
    size_t k = strspn(t, "0123456789");
    if (k > 0 && k < sizeof num) { memcpy(num, t, k); num[k] = 0; parse_int(num, 999999999, &sn); }
    status("REFUSED %lld interrupted", sn);
  }
  ensure_incoming();
  return 0;
}

static int cmd_clear(void) {
  struct pending p;
  int inc = openat(g_otafd, "incoming", O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (inc >= 0) { if (empty_dir(inc, 1)) logf_("incoming/ not emptied"); close(inc); }
  (void)p;
  /* pending or MBOOT armed: both folders and the status line are kept (MBOOT or the next start needs them) */
  if (free_release()) return 0;
  status("IDLE");
  return 0;
}

/* Prism's request file: incoming/REQUEST, a regular file (no link) owned by Prism's uid, in incoming/
 * owned by the same uid, mode 0600, holding exactly the command and "\n". Deleted when taken. 0 taken, -1 not a request. */
static int take_request_any(const char *const cmds[]);
static int take_request(const char *cmd) {
  const char *const one[] = { cmd, NULL };
  return take_request_any(one) < 0 ? -1 : 0;
}

/* as take_request, for any of cmds[]: the index of the one found, -1 none */
static int take_request_any(const char *const cmds[]) {
  struct stat ps, is, rs;
  char buf[16];
  int prism = walk(D_PRISM, 99, 0, 0), rc = -1;
  if (prism < 0 || fstat(prism, &ps)) { if (prism >= 0) close(prism); logf_("doorbell ignored: no Prism data folder"); return -1; }
  close(prism);
  int inc = openat(g_otafd, "incoming", O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
  if (inc < 0 || fstat(inc, &is) || is.st_uid != ps.st_uid) {
    if (inc >= 0) close(inc);
    logf_("doorbell ignored: no incoming/ of Prism's");
    return -1;
  }
  int fd = openat(inc, "REQUEST", O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  ssize_t n = -1;
  if (fd >= 0 && !fstat(fd, &rs) && S_ISREG(rs.st_mode) &&
      (rs.st_mtime < time(NULL) - 300 || rs.st_mtime > time(NULL) + 60)) {
    /* left by a doorbell that never rang: never fired later */
    close(fd);
    unlinkat(inc, "REQUEST", 0);
    close(inc);
    logf_("doorbell ignored: incoming/REQUEST older than 5 minutes (or dated ahead), removed");
    return -1;
  }
  if (fd >= 0 && !fstat(fd, &rs) && S_ISREG(rs.st_mode) && rs.st_uid == ps.st_uid &&
      (rs.st_mode & 07777) == 0600 && rs.st_nlink == 1 && rs.st_size <= 16)
    n = read_full(fd, buf, 16, 0);
  if (fd >= 0) close(fd);
  /* exactly the command and one line feed (Prism writes REQUEST.tmp, then renames it) */
  for (int k = 0; rc < 0 && n > 1 && buf[n - 1] == '\n' && cmds[k]; k++)
    if ((size_t)(n - 1) == strlen(cmds[k]) && !memcmp(buf, cmds[k], (size_t)(n - 1))) rc = k;
  if (rc >= 0) {
    unlinkat(inc, "REQUEST", 0);
    fsync(inc);
  } else {
    logf_("doorbell ignored: no matching incoming/REQUEST");
  }
  close(inc);
  return rc;
}


/* ------------------------------------------------------------------ erase (Prism's Restore Factory Settings) */

/* The restart that takes the request to the starter: a plain one, like adb reboot. "reboot,ota" with no update for
 * MBOOT to write left the projector in standby until a power-on (device test 2026-12-18, dry run); the starter does
 * not read the reason. */
#define ERASE_REBOOT "reboot"
#define ERASE_REQ_MAX 256

/* The erase files' names in /cache/chroma. Android 16 builds (-DCHROMA_ANDROID=16) use erase16.* and never name
 * erase.req: there 16's starter keeps a valid real erase.req as the rollback guard for 13 (1.0's starter wipes the
 * 16-upgraded userdata if MBOOT rolls back), and this helper must never delete it. Absent or 13: 1.0's names. */
#ifndef CHROMA_ANDROID
#define CHROMA_ANDROID 13
#endif
#if CHROMA_ANDROID == 16
#define ERASE_F(x) "erase16." x
#elif CHROMA_ANDROID == 13
#define ERASE_F(x) "erase." x
#else
#error "CHROMA_ANDROID must be 13 or 16"
#endif

static const char *const D_CACHE[] = { "cache", "chroma", NULL };

/* /data/chroma/ota/erase-status (0644, read by Prism): "<WORD> <time>[ <reason>]". Its own file: the OTA status
 * line (and the update screen's state) is never touched by an erase. */
static void erase_status(const char *word, const char *why) {
  char line[128];
  int n = snprintf(line, sizeof line, "%s %lld%s%s\n", word, (long long)time(NULL), why ? " " : "", why ? why : "");
  if (n <= 0 || n >= (int)sizeof line) return;
  if (write_file_at(g_otafd, "erase-status", line, (size_t)n, 0644)) logf_("erase-status not written");
  line[n - 1] = 0;
  logf_("erase status %s", line);
}

/* this start's boot id ("" when unreadable) */
static void boot_id(char *out, size_t cap) {
  /* procfs reports st_size 0: read_small_at's size test refused it on the projector (2026-12-18), so read directly */
  ssize_t n = -1;
  int fd = openat(g_rootfd, "proc/sys/kernel/random/boot_id", O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
  if (fd >= 0) {
    n = read_full(fd, out, cap - 1, 0);
    close(fd);
  }
  out[n > 0 ? n : 0] = 0;
  out[strcspn(out, "\n")] = 0;
}

/* /cache/chroma: cache must be a real folder (no link), chroma root's and 0700 (made so when missing); -1 when
 * not usable */
static int cache_dir(int create) {
  int fd = walk(D_CACHE, 1, create, 0700);
  struct stat st;
  if (fd < 0) return -1;
  if (fstat(fd, &st) || ((st.st_mode & 07777) != 0700 && fchmod(fd, 0700))) { close(fd); return -1; }
  return fd;
}

/* the running boot image wrote this start's boot id to /cache/chroma/erase.support (spec R9) */
static int boot_supports_erase(void) {
  char id[64], sup[64];
  int c = cache_dir(0);
  if (c < 0) return 0;
  ssize_t n = read_small_at(c, ERASE_F("support"), sup, 1, sizeof sup - 1);
  close(c);
  if (n <= 0) return 0;
  sup[n] = 0;
  sup[strcspn(sup, "\n")] = 0;
  boot_id(id, sizeof id);
  return *id && !strcmp(id, sup);
}

/* cache writable with room (1 MiB at least) */
static int cache_ok(int c) {
#ifdef HOST_TEST
  (void)c;
  char buf[32];
  long long v;
  if (exists_at(g_rootfd, "cache-ro")) return 0;
  ssize_t n = read_small_at(g_rootfd, "cache-free", buf, 1, sizeof buf - 1);
  if (n > 0) {
    buf[n] = 0;
    buf[strcspn(buf, "\n")] = 0;
    if (parse_int(buf, 0x7FFFFFFFFFFFFFFFLL, &v) || v < (1 << 20)) return 0;
  }
  return 1;
#else
  struct statvfs s;
  if (fstatvfs(c, &s) || (s.f_flag & ST_RDONLY)) return 0;
  return (long long)s.f_bavail * (long long)s.f_frsize >= (1 << 20);
#endif
}

/* a regular file (no link, at most 1 MiB) copied from sdir to ddir, root 0600; 1 copied, 0 missing, -1 failed */
static int copy_small(int sdir, const char *name, int ddir) {
  static unsigned char buf[1 << 20];
  struct stat st;
  int fd = openat(sdir, name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
  if (fd < 0) return errno == ENOENT ? 0 : -1;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size > (off_t)sizeof buf) { close(fd); return -1; }
  ssize_t n = read_full(fd, buf, (size_t)st.st_size, 0);
  close(fd);
  if (n != st.st_size) return -1;
  return write_file_at(ddir, name, buf, (size_t)n, 0600) ? -1 : 1;
}

/* test builds: adb_keys and the Wi-Fi config to /cache/chroma/testkit (chroma-probe.sh early puts them back) */
static int write_testkit(int c) {
  const char *const probe[] = { "data", "chroma", "probe", NULL };
  rm_tree(c, "testkit", 0);
  int sdir = walk(probe, 1, 0, 0);
  if (sdir < 0) { logf_("no /data/chroma/probe: no testkit"); return 0; }
  if (mkdirat(c, "testkit", 0700) && errno != EEXIST) { close(sdir); return -1; }
  int t = dir_at(c, "testkit", 0, 0700, 1), a, w;
  if (t < 0) { close(sdir); return -1; }
  a = copy_small(sdir, "adb_keys", t);
  w = copy_small(sdir, "WifiConfigStore.xml", t);
  fsync(t);
  close(t);
  close(sdir);
  if (a < 0 || w < 0) return -1;
  logf_("testkit: adb_keys %s, Wi-Fi config %s", a ? "copied" : "missing", w ? "copied" : "missing");
  return 0;
}

/* everything this run wrote to cache is removed again */
static void erase_undo(int c) {
  unlinkat(c, ERASE_F("req"), 0);
  unlinkat(c, "." ERASE_F("req") ".tmp", 0);
  rm_tree(c, "testkit", 0);
  fsync(c);
}

static int cmd_erase(int word) {   /* word: 0 erase, 1 erase-dry, 2 erase-bare */
  char dbg[8], req[96], back[ERASE_REQ_MAX], hex[33];
  unsigned char rnd[16];
  struct pending p;
  int c = -1, i, n;

  prop_get("ro.debuggable", dbg, sizeof dbg);
  int debuggable = !strcmp(dbg, "1");
  if (word && !debuggable) { logf_("refused: %s only on test builds", word == 1 ? "erase-dry" : "erase-bare"); erase_status("ERASE_REFUSED_REQUEST", NULL); return 0; }
  if (!boot_supports_erase()) {
    logf_("refused: the running boot image has no erase step (no " ERASE_F("support") " for this start)");
    erase_status("ERASE_REFUSED_BOOT", NULL);
    return 0;
  }
  /* hard rule 4: nothing armed or pending */
  if (read_pending(&p) || exists_at(g_otafd, "pending") || exists_at(g_otafd, "armed") ||
      exists_at(g_otafd, "oad-allow") || status_is("STAGING") || status_is("APPLYING") || status_is("INSTALLED") ||
      status_is("INSTALL_INCOMPLETE") || status_is("ROLLBACK_INCOMPLETE")) {
    logf_("refused: an update is pending (status: %s)", g_status);
    erase_status("ERASE_REFUSED_UPDATE", NULL);
    return 0;
  }
  int rc = env_begin();
  if (rc) { logf_("refused: env load failed (%d)", rc); erase_status("ERASE_REFUSED_ENV", NULL); return 0; }
  int armed = env_armed() || restore_partial() || (marker_word() && strcmp(marker_word(), "done"));
  env_end();
  if (armed) {
    logf_("refused: MBOOT is armed, or a rollback or apply script stopped part way");
    erase_status("ERASE_REFUSED_UPDATE", NULL);
    return 0;
  }
  c = cache_dir(1);
  if (c < 0 || !cache_ok(c)) {
    logf_("refused: /cache/chroma not usable (read-only, full, a link or not root's)");
    if (c >= 0) close(c);
    erase_status("ERASE_REFUSED_CACHE", NULL);
    return 0;
  }
  /* leftovers of an earlier request: never acted on now */
  unlinkat(c, ERASE_F("state"), 0);
  unlinkat(c, ERASE_F("result"), 0);
  unlinkat(c, ERASE_F("failed"), 0);
  unlinkat(c, ERASE_F("kmsg"), 0);            /* test builds' starter log of an earlier request */
  if (word == 0 && debuggable) {
    if (write_testkit(c)) {
      erase_undo(c);
      close(c);
      logf_("refused: testkit not written");
      erase_status("ERASE_REFUSED_TESTKIT", NULL);
      return 0;
    }
  } else {
    rm_tree(c, "testkit", 0);
  }
  int ur = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
  if (ur < 0 || read_full(ur, rnd, sizeof rnd, -1) != (ssize_t)sizeof rnd) {
    if (ur >= 0) close(ur);
    erase_undo(c);
    close(c);
    erase_status("ERASE_REFUSED_RANDOM", NULL);
    return 0;
  }
  close(ur);
  for (i = 0; i < 16; i++) snprintf(hex + 2 * i, 3, "%02x", rnd[i]);
  n = snprintf(req, sizeof req, "chroma-erase 1 %s %s\n", word == 1 ? "dry" : "real", hex);
  kill_point("erase_before_req");
  if (write_file_at(c, ERASE_F("req"), req, (size_t)n, 0600) ||
      read_small_at(c, ERASE_F("req"), back, 1, sizeof back - 1) != n || memcmp(back, req, (size_t)n)) {
    erase_undo(c);
    close(c);
    logf_("refused: " ERASE_F("req") " not written or does not read back");
    erase_status("ERASE_REFUSED_CACHE", NULL);
    return 0;
  }
  fsync(c);
  close(c);
  kill_point("erase_req_written");
  logf_("erase requested (%s%s): restarting", word == 1 ? "dry run" : "real",
        word == 0 && debuggable ? ", testkit" : "");
  erase_status("ERASE_ARMED", NULL);
  sync();
  prop_set("sys.powerctl", ERASE_REBOOT);
  return 0;
}

/* an erase request waits for the restart: stage and apply do nothing (the lock keeps them out while erase runs) */
static int erase_waiting(void) {
  int c = cache_dir(0), r;
  if (c < 0) return 0;
  r = exists_at(c, ERASE_F("req"));
  close(c);
  return r;
}

/* erase-status is still the ERASE_ARMED written before the restart */
static int erase_armed_status(void) {
  char b[32];
  ssize_t n = read_small_at(g_otafd, "erase-status", b, 1, sizeof b - 1);
  if (n <= 0) return 0;
  b[n] = 0;
  return !strncmp(b, "ERASE_ARMED ", 12);
}

/* booted: the starter's result (erase.result) to erase-status, and erase-ok (Prism enables the row). Every start
 * after a request ends an ERASE_ARMED (device 2026-12-19: it stayed after a dry run, Prism's notice job kept
 * waiting): refused -> ERASE_FAILED <why> (Prism's failed notice), dry ok -> ERASE_DRY_OK, failed <step> <n> ->
 * ERASE_STOPPED <step> <n>, done -> ERASE_DONE only over ERASE_ARMED (a real erase leaves no erase-status: first
 * setup is the result), no result and no request waiting -> ERASE_NO_RESULT. erase.result is deleted (its line is in
 * this log); erase.kmsg (test builds' starter log) is kept until the next request. */
static void erase_booted(void) {
  char res[128];
  int armed = erase_armed_status();
  int c = cache_dir(0);
  if (c < 0) {
    unlinkat(g_otafd, "erase-ok", 0);
    if (armed) erase_status("ERASE_NO_RESULT", NULL);
    return;
  }
  ssize_t n = read_small_at(c, ERASE_F("result"), res, 1, sizeof res - 1);
  if (n > 0) {
    res[n] = 0;
    res[strcspn(res, "\n")] = 0;
    for (char *q = res; *q; q++) if ((unsigned char)*q < 0x20 || (unsigned char)*q > 0x7e) *q = '?';
    logf_("erase result: %s", res);
    res[64] = 0;                             /* the status line stays under Prism's 128 characters */
    if (!strncmp(res, "refused ", 8)) erase_status("ERASE_FAILED", res + 8);
    else if (!strncmp(res, "dry ok", 6)) erase_status("ERASE_DRY_OK", NULL);
    else if (!strncmp(res, "failed ", 7)) erase_status("ERASE_STOPPED", res + 7);
    else if (armed) erase_status(!strncmp(res, "done ", 5) ? "ERASE_DONE" : "ERASE_NO_RESULT", NULL);
    unlinkat(c, ERASE_F("result"), 0);
    fsync(c);
  } else {
    if (exists_at(c, ERASE_F("result"))) unlinkat(c, ERASE_F("result"), 0);
    if (armed && !exists_at(c, ERASE_F("req"))) erase_status("ERASE_NO_RESULT", NULL);
  }
  close(c);
  if (boot_supports_erase()) {
    if (!exists_at(g_otafd, "erase-ok") && write_file_at(g_otafd, "erase-ok", "1\n", 2, 0644)) logf_("erase-ok not written");
  } else {
    unlinkat(g_otafd, "erase-ok", 0);
  }
}

/* ------------------------------------------------------------------ main */

#ifdef HOST_TEST
/* chroma-ota test-subset-check TPL OUT MASK (host tests only): subset_check of OUT against the signed script TPL,
 * MASK one '0'/'1' per piece ('1' = left out). Exit 0 accepted, 1 refused. */
static int test_subset_check(char **argv) {
  static unsigned char t[TPL_SIZE + 1], o[TPL_SIZE + 1];
  unsigned char skip[MAX_PIECES];
  struct script_info si;
  int k;
  FILE *f;
  size_t nt = 0, no = 0;
  if ((f = fopen(argv[2], "rb"))) { nt = fread(t, 1, sizeof t, f); fclose(f); }
  if ((f = fopen(argv[3], "rb"))) { no = fread(o, 1, sizeof o, f); fclose(f); }
  if (nt != TPL_SIZE || no != TPL_SIZE || (int)strlen(argv[4]) != N_PIECES || N_PIECES > MAX_PIECES) return 1;
  for (k = 0; k < N_PIECES; k++) skip[k] = argv[4][k] == '1';
  if (script_check(t, TPL_SIZE, 1, &si)) return 1;
  return subset_check(t, o, skip) ? 1 : 0;
}
#endif

int main(int argc, char **argv) {
  int lock, trig;
#ifdef HOST_TEST
  if (argc == 5 && !strcmp(argv[1], "test-subset-check")) return test_subset_check(argv);
#endif
  if (argc != 2) goto usage;
  g_cmd = argv[1];
  trig = !strcmp(g_cmd, "stage") || !strcmp(g_cmd, "apply") || !strcmp(g_cmd, "clear") || !strcmp(g_cmd, "erase");
  if (!trig && strcmp(g_cmd, "booted")) goto usage;
  umask(022);
#ifdef HOST_TEST
  const char *r = getenv("CHROMA_OTA_ROOT");
  if (!r || !*r || strlen(r) > 400) { fprintf(stderr, "CHROMA_OTA_ROOT not set\n"); return 2; }
  snprintf(g_root, sizeof g_root, "%s/", r);
  g_root_uid = getuid();
  g_root_gid = getgid();
#else
  snprintf(g_root, sizeof g_root, "/");
  g_root_uid = 0;
  g_root_gid = 0;
#endif
  g_rootfd = open(g_root, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  if (g_rootfd < 0) { fprintf(stderr, "no root\n"); return 1; }
  {
    const char *const chroma[] = { "data", "chroma", NULL };
    g_chromafd = walk(chroma, 1, 1, 0711);
    g_otafd = g_chromafd < 0 ? -1 : dir_at(g_chromafd, "ota", 1, 0711, 1);
  }
  if (g_otafd < 0) {
    logf_("/data/chroma/ota refused (missing, a link, or not root's)");
    if (trig) prop_set(PROP_TRIGGER, "idle");
    return 1;
  }
  lock = openat(g_otafd, ".lock", O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (lock < 0) { logf_("lock file: %s", strerror(errno)); if (trig) prop_set(PROP_TRIGGER, "idle"); return 1; }
  if (flock(lock, LOCK_EX | LOCK_NB)) {
    logf_("another run is busy: ignored");
    if (trig) prop_set(PROP_TRIGGER, "idle");          /* Prism may ring again once the other run is done */
    return 0;
  }
  if (!trig) { progress_end(); read_status(); cmd_booted(); erase_booted(); return 0; }
  if (!strcmp(g_cmd, "erase")) {
    static const char *const words[] = { "erase", "erase-dry", "erase-bare", NULL };
    int w = take_request_any(words);
    prop_set(PROP_TRIGGER, "idle");
    if (w < 0) return 0;
    read_status();
    return cmd_erase(w);
  }
  if (take_request(g_cmd)) { prop_set(PROP_TRIGGER, "idle"); return 0; }
  prop_set(PROP_TRIGGER, "idle");              /* taken: Prism may ring again */
  read_status();
  if (strcmp(g_cmd, "clear") && erase_waiting()) {
    logf_("an erase request waits for the restart: %s ignored", g_cmd);
    prop_set(PROP_TRIGGER, "idle");
    return 0;
  }
  if (!strcmp(g_cmd, "stage")) cmd_stage();
  else if (!strcmp(g_cmd, "apply")) cmd_apply();
  else cmd_clear();
  progress_end();
  prop_set(PROP_TRIGGER, "idle");
  return 0;
usage:
  fprintf(stderr, "usage: chroma-ota stage|apply|booted|clear|erase\n");
  return 2;
}
