/* ota-env.c: MPOOL U-Boot environment with tools/mboot-env.py's rules. See ota-env.h. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "ota-env.h"

#ifdef HOST_TEST
int env_test_flip_readback;
#endif

/* UpgradeImage: only ever deleted (chroma-ota.c env_put), the OAD file name MBOOT's own end would have deleted */
static const char *const allowed_keys[] = {
  "upgrade_mode", "MstarUpgrade_complete", "OadUpgradeStatus", "chroma_armed", "chroma_fail", "UpgradeImage", NULL };

static int key_allowed(const char *key) {
  int i;
  for (i = 0; allowed_keys[i]; i++) if (!strcmp(key, allowed_keys[i])) return 1;
  return 0;
}

/* the boot-failure hook's three keys: only chroma-ota booted's hook install changes them, through env_set_hook and
 * env_save_hook (values checked by the caller: stock bootcmd hooked, the release chroma_check, chroma_fallback 1).
 * env_set_allowed and env_save never accept them. */
static const char *const hook_keys[] = { "bootcmd", "chroma_check", "chroma_fallback", NULL };

static int key_hook(const char *key) {
  int i;
  for (i = 0; hook_keys[i]; i++) if (!strcmp(key, hook_keys[i])) return 1;
  return 0;
}

/* zlib crc32 (same as Python's zlib.crc32) */
static uint32_t crc32_z(const unsigned char *p, size_t n) {
  static uint32_t t[256];
  static int ready;
  uint32_t c;
  size_t i;
  if (!ready) {
    for (i = 0; i < 256; i++) {
      int k;
      c = (uint32_t)i;
      for (k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
      t[i] = c;
    }
    ready = 1;
  }
  c = 0xFFFFFFFFu;
  for (i = 0; i < n; i++) c = t[(c ^ p[i]) & 0xFF] ^ (c >> 8);
  return c ^ 0xFFFFFFFFu;
}

static char *pool_dup(struct env *e, const char *s, size_t n) {
  if (e->used + n + 1 > sizeof e->pool) return NULL;
  char *d = e->pool + e->used;
  memcpy(d, s, n);
  d[n] = 0;
  e->used += n + 1;
  return d;
}

static int find(const struct env *e, const char *key) {
  int i;
  for (i = 0; i < e->n; i++) if (!strcmp(e->key[i], key)) return i;
  return -1;
}

/* like Python: env[k] = v keeps the first position of k */
static int put(struct env *e, const char *k, size_t kn, const char *v, size_t vn) {
  char *vv = pool_dup(e, v, vn);
  if (!vv) return -1;
  int i;
  for (i = 0; i < e->n; i++)
    if (strlen(e->key[i]) == kn && !memcmp(e->key[i], k, kn)) { e->val[i] = vv; return 0; }
  if (e->n >= ENV_MAX) return -1;
  char *kk = pool_dup(e, k, kn);
  if (!kk) return -1;
  e->key[e->n] = kk;
  e->val[e->n] = vv;
  e->n++;
  return 0;
}

int env_parse(const unsigned char blk[ENV_SIZE], struct env *e) {
  uint32_t crc = blk[0] | blk[1] << 8 | blk[2] << 16 | (uint32_t)blk[3] << 24;
  e->n = 0;
  e->used = 0;
  if (crc32_z(blk + 4, ENV_SIZE - 4) != crc) return ENV_BAD_CRC;
  const unsigned char *p = blk + 4, *end = blk + ENV_SIZE;
  while (p < end && *p) {
    const unsigned char *z = memchr(p, 0, (size_t)(end - p));
    if (!z) z = end;                       /* last item runs to the end (Python split does the same) */
    const unsigned char *eq = memchr(p, '=', (size_t)(z - p));
    size_t kn = eq ? (size_t)(eq - p) : (size_t)(z - p);
    const unsigned char *v = eq ? eq + 1 : z;
    if (put(e, (const char *)p, kn, (const char *)v, (size_t)(z - v))) { e->n = 0; return ENV_IO; }
    if (z == end) break;                   /* keep p inside the block */
    p = z + 1;
  }
  return 0;
}

int env_build(const struct env *e, unsigned char blk[ENV_SIZE]) {
  size_t o = 4;
  int i;
  memset(blk, 0, ENV_SIZE);
  for (i = 0; i < e->n; i++) {
    size_t kn = strlen(e->key[i]), vn = strlen(e->val[i]);
    if (o + kn + 1 + vn + 1 > ENV_SIZE - 1) return -1;   /* room for the final empty item */
    memcpy(blk + o, e->key[i], kn); o += kn;
    blk[o++] = '=';
    memcpy(blk + o, e->val[i], vn); o += vn;
    blk[o++] = 0;
  }
  uint32_t c = crc32_z(blk + 4, ENV_SIZE - 4);
  blk[0] = c; blk[1] = c >> 8; blk[2] = c >> 16; blk[3] = c >> 24;
  return 0;
}

int env_equal(const struct env *a, const struct env *b) {
  int i;
  if (a->n != b->n) return 0;
  for (i = 0; i < a->n; i++) {
    int j = find(b, a->key[i]);
    if (j < 0 || strcmp(a->val[i], b->val[j])) return 0;
  }
  return 1;
}

/* same keys and values in the same order */
static int env_same_order(const struct env *a, const struct env *b) {
  int i;
  if (a->n != b->n) return 0;
  for (i = 0; i < a->n; i++)
    if (strcmp(a->key[i], b->key[i]) || strcmp(a->val[i], b->val[i])) return 0;
  return 1;
}

static int read_at(int fd, unsigned char *buf, off_t off) {
  size_t got = 0;
  while (got < ENV_SIZE) {
    ssize_t r = pread(fd, buf + got, ENV_SIZE - got, off + (off_t)got);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) return -1;
    got += (size_t)r;
  }
  return 0;
}

static int write_at(int fd, const unsigned char *buf, off_t off) {
  size_t put_n = 0;
  while (put_n < ENV_SIZE) {
    ssize_t r = pwrite(fd, buf + put_n, ENV_SIZE - put_n, off + (off_t)put_n);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) return -1;
    put_n += (size_t)r;
  }
  return 0;
}

/* static: struct env is ~200 KiB, too big for a small stack in some callers */
static struct env tmp_b, disk_e;
static unsigned char blk_a[ENV_SIZE], blk_b[ENV_SIZE];

int env_load(const char *mpool, struct env *e) {
  int fd = open(mpool, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return ENV_IO;
  int r = read_at(fd, blk_a, ENV_OFF1) || read_at(fd, blk_b, ENV_OFF2) ? ENV_IO : ENV_OK;
  close(fd);
  if (r) return r;
  if ((r = env_parse(blk_a, e)) || (r = env_parse(blk_b, &tmp_b))) { e->n = 0; return r; }
  if (!env_equal(e, &tmp_b)) { e->n = 0; return ENV_DIFFER; }
  return ENV_OK;
}

int env_set_allowed(struct env *e, const char *key, const char *value) {
  int i;
  if (!key || !value || !key_allowed(key)) return -1;
  i = find(e, key);
  if (!*value) {                          /* empty value deletes (mboot-env.py: env.pop) */
    if (i >= 0) {
      memmove(e->key + i, e->key + i + 1, (size_t)(e->n - i - 1) * sizeof *e->key);
      memmove(e->val + i, e->val + i + 1, (size_t)(e->n - i - 1) * sizeof *e->val);
      e->n--;
    }
    return 0;
  }
  return put(e, key, strlen(key), value, strlen(value));
}

int env_set_hook(struct env *e, const char *key, const char *value) {
  if (!key || !value || !*value || !key_hook(key)) return -1;   /* never deletes */
  return put(e, key, strlen(key), value, strlen(value));
}

const char *env_get(const struct env *e, const char *key) {
  int i = find(e, key);
  return i < 0 ? NULL : e->val[i];
}

static int write_copy(int fd, const unsigned char *blk, off_t off) {
  if (write_at(fd, blk, off) || fsync(fd)) return -1;
#ifdef POSIX_FADV_DONTNEED
  posix_fadvise(fd, off, ENV_SIZE, POSIX_FADV_DONTNEED);   /* read back from the device, not the cache */
#endif
  if (read_at(fd, blk_b, off)) return -1;
#ifdef HOST_TEST
  if (env_test_flip_readback == (off == ENV_OFF1 ? 1 : 2)) blk_b[100] ^= 0x01;
#endif
  return memcmp(blk_b, blk, ENV_SIZE) ? -1 : 0;
}

/* 1 when every key that differs (added, removed or changed) between a and b is one of the six, or (hook) one of
 * the hook's three */
static int only_allowed_differ(const struct env *a, const struct env *b, int hook) {
  int i, j;
  for (i = 0; i < a->n; i++) {
    j = find(b, a->key[i]);
    if ((j < 0 || strcmp(a->val[i], b->val[j])) && !key_allowed(a->key[i]) && !(hook && key_hook(a->key[i]))) return 0;
  }
  for (i = 0; i < b->n; i++)
    if (find(a, b->key[i]) < 0 && !key_allowed(b->key[i]) && !(hook && key_hook(b->key[i]))) return 0;
  return 1;
}

static int save(const char *mpool, const struct env *e, int hook);
int env_save(const char *mpool, const struct env *e) { return save(mpool, e, 0); }
int env_save_hook(const char *mpool, const struct env *e) { return save(mpool, e, 1); }

static int save(const char *mpool, const struct env *e, int hook) {
  int r;
  /* Guard at the write point: re-read MPOOL now (both copies, CRC, equal) and refuse unless the
   * new environment differs from it only in the five allowed keys. An empty env is never written. */
  if (!e || e->n <= 0 || e->n > ENV_MAX) return ENV_REFUSED;
  if ((r = env_load(mpool, &disk_e))) return r;
  if (!only_allowed_differ(&disk_e, e, hook)) return ENV_REFUSED;
  if (env_build(e, blk_a)) return ENV_IO;
  if (env_parse(blk_a, &tmp_b) || !env_same_order(&tmp_b, e)) return ENV_IO;  /* internal check */
  int fd = open(mpool, O_RDWR | O_CLOEXEC);     /* never O_CREAT / O_TRUNC */
  if (fd < 0) return ENV_IO;
  r = ENV_OK;
  if (write_copy(fd, blk_a, ENV_OFF1)) r = ENV_WRITE;          /* copy 2 not written */
#ifdef HOST_TEST
  else if (getenv("CHROMA_OTA_KILL_AT") && !strcmp(getenv("CHROMA_OTA_KILL_AT"), "env_copy1")) _exit(137);
#endif
  else if (write_copy(fd, blk_a, ENV_OFF2)) r = ENV_WRITE;
  close(fd);
  return r;
}
