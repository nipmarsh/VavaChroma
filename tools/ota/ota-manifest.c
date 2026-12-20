/* ota-manifest.c: canonical ota.json parser, SHA-256, strict signature check. See ota-manifest.h. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include "ota-manifest.h"
#include "ota-strict.h"

/* TweetNaCl references randombytes() from its key-generation code. The helper only verifies,
 * so it never generates a key: reaching this is a bug. (ota-sign.c has its own, real one.) */
void randombytes(unsigned char *x, unsigned long long n) { (void)x; (void)n; abort(); }

/* ---------------------------------------------------------------- manifest */

enum { T_INT, T_LONG, T_STR, T_HEX, T_NAME };   /* T_NAME: a plain file name */
struct field { const char *key; int type; size_t off; size_t cap; };
#define F(k, t, mem) { k, t, offsetof(struct manifest, mem), sizeof(((struct manifest *)0)->mem) }
#define IMAGE_FIELDS(pfx, mem) \
  F(pfx "_file", T_NAME, mem.file), F(pfx "_gz_size", T_LONG, mem.gz_size), \
  F(pfx "_gz_sha256", T_HEX, mem.gz_sha256), F(pfx "_size", T_LONG, mem.size), \
  F(pfx "_sha256", T_HEX, mem.sha256)

/* The canonical key order. */
static const struct field fields[] = {
  F("format", T_INT, format),
  F("version", T_STR, version),
  F("serial", T_INT, serial),
  F("min_serial", T_INT, min_serial),
  F("notes_url", T_STR, notes_url),
  IMAGE_FIELDS("system", system),
  /* ---- BOOT ENTRY (the only place the manifest's boot image is described) ----
   * Kept separate on purpose: the public release may later carry no boot image or only a
   * ramdisk; change this line (and struct manifest.boot) when that design is decided. */
  IMAGE_FIELDS("boot", boot),
  /* ---- end of BOOT ENTRY ---- */
  F("apply_file", T_NAME, apply_file),
  F("apply_size", T_LONG, apply_size),
  F("apply_sha256", T_HEX, apply_sha256),
};
#define NFIELDS (sizeof fields / sizeof fields[0])

/* parses a non-negative decimal at p..end (no sign, no leading zero), into *out <= max */
static int parse_uint(const char *p, const char *end, long long max, long long *out) {
  long long v = 0;
  if (p == end || (*p == '0' && end - p > 1)) return -1;
  for (; p < end; p++) {
    if (*p < '0' || *p > '9') return -1;
    int d = *p - '0';
    if (v > (max - d) / 10) return -1;
    v = v * 10 + d;
  }
  *out = v;
  return 0;
}

static int parse_value(const struct field *f, const char *p, const char *end, struct manifest *m) {
  char *dst = (char *)m + f->off;
  long long v;
  size_t n, i;
  switch (f->type) {
  case T_INT:
    if (parse_uint(p, end, 0x7FFFFFFFLL, &v)) return -1;
    *(int *)dst = (int)v;
    return 0;
  case T_LONG:
    if (parse_uint(p, end, 0x7FFFFFFFFFFFFFFFLL, &v)) return -1;
    *(long long *)dst = v;
    return 0;
  case T_STR:
  case T_NAME:
  case T_HEX:
    if (end - p < 2 || p[0] != '"' || end[-1] != '"') return -1;
    p++; end--;
    n = (size_t)(end - p);
    if (f->type == T_HEX) {
      if (n != 64) return -1;
      for (i = 0; i < n; i++)
        if (!((p[i] >= '0' && p[i] <= '9') || (p[i] >= 'a' && p[i] <= 'f'))) return -1;
    } else {
      if (n == 0 || n >= f->cap) return -1;
      for (i = 0; i < n; i++)
        if (p[i] < 0x20 || p[i] > 0x7e || p[i] == '"' || p[i] == '\\') return -1;
      /* file names: no '/', no "..", no leading '.' (never a path, never hidden) */
      if (f->type == T_NAME && (p[0] == '.' || memchr(p, '/', n) || memmem(p, n, "..", 2))) return -1;
    }
    memcpy(dst, p, n);
    dst[n] = 0;
    return 0;
  }
  return -1;
}

int manifest_parse(const char *buf, size_t n, struct manifest *m) {
  const char *p = buf, *end = buf + n;
  size_t i;
  memset(m, 0, sizeof *m);
  if (!buf || n > OTA_JSON_MAX || n < 4) goto bad;
  if (memcmp(p, "{\n", 2)) goto bad;
  p += 2;
  for (i = 0; i < NFIELDS; i++) {
    const char *nl = memchr(p, '\n', (size_t)(end - p));
    if (!nl) goto bad;
    size_t kn = strlen(fields[i].key);
    /* "key": */
    if ((size_t)(nl - p) < kn + 4 || p[0] != '"' || memcmp(p + 1, fields[i].key, kn) ||
        memcmp(p + 1 + kn, "\": ", 3)) goto bad;
    const char *v = p + kn + 4, *ve = nl;
    if (i + 1 < NFIELDS) {
      if (ve == v || ve[-1] != ',') goto bad;
      ve--;
    }
    if (parse_value(&fields[i], v, ve, m)) goto bad;
    p = nl + 1;
  }
  if (end - p != 2 || memcmp(p, "}\n", 2)) goto bad;
  if (m->format != 1) goto bad;
  return 0;
bad:
  memset(m, 0, sizeof *m);
  return -1;
}

int manifest_sizes_ok(const struct manifest *m) {
  if (!m) return 0;
  if (m->system.size != OTA_SYSTEM_SIZE) return 0;
  if (m->boot.size <= 0 || m->boot.size > OTA_BOOT_MAX || m->boot.size % 512) return 0;
  if (m->system.gz_size <= 0 || m->system.gz_size > OTA_SYSTEM_GZ_MAX) return 0;
  if (m->boot.gz_size <= 0 || m->boot.gz_size > OTA_BOOT_GZ_MAX) return 0;
  if (m->apply_size <= 0 || m->apply_size > OTA_APPLY_MAX) return 0;
  return 1;
}

/* ---------------------------------------------------------------- safe open */

int ota_open_regular(const char *path, int flags) {
  struct stat st;
  int fd = open(path, flags | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);   /* O_NONBLOCK: a FIFO cannot block us */
  if (fd < 0) return -1;
  if (fstat(fd, &st) || !S_ISREG(st.st_mode)) { close(fd); return -1; }
  int fl = fcntl(fd, F_GETFL);
  if (fl < 0 || fcntl(fd, F_SETFL, fl & ~O_NONBLOCK)) { close(fd); return -1; }
  return fd;
}

/* ---------------------------------------------------------------- SHA-256 (FIPS 180-4) */

struct sha256 { uint32_t h[8]; uint64_t len; unsigned char buf[64]; size_t nbuf; };

static const uint32_t K256[64] = {
  0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
  0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
  0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
  0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
  0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
  0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
  0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
  0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2 };

#define ROR(x, n) (((x) >> (n)) | ((x) << (32 - (n))))

static void sha256_block(struct sha256 *s, const unsigned char *p) {
  uint32_t w[64], a, b, c, d, e, f, g, h, t1, t2;
  int i;
  for (i = 0; i < 16; i++)
    w[i] = (uint32_t)p[4 * i] << 24 | (uint32_t)p[4 * i + 1] << 16 | (uint32_t)p[4 * i + 2] << 8 | p[4 * i + 3];
  for (i = 16; i < 64; i++) {
    uint32_t s0 = ROR(w[i - 15], 7) ^ ROR(w[i - 15], 18) ^ (w[i - 15] >> 3);
    uint32_t s1 = ROR(w[i - 2], 17) ^ ROR(w[i - 2], 19) ^ (w[i - 2] >> 10);
    w[i] = w[i - 16] + s0 + w[i - 7] + s1;
  }
  a = s->h[0]; b = s->h[1]; c = s->h[2]; d = s->h[3];
  e = s->h[4]; f = s->h[5]; g = s->h[6]; h = s->h[7];
  for (i = 0; i < 64; i++) {
    t1 = h + (ROR(e, 6) ^ ROR(e, 11) ^ ROR(e, 25)) + ((e & f) ^ (~e & g)) + K256[i] + w[i];
    t2 = (ROR(a, 2) ^ ROR(a, 13) ^ ROR(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
    h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
  }
  s->h[0] += a; s->h[1] += b; s->h[2] += c; s->h[3] += d;
  s->h[4] += e; s->h[5] += f; s->h[6] += g; s->h[7] += h;
}

static void sha256_init(struct sha256 *s) {
  static const uint32_t iv[8] = { 0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
                                  0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19 };
  memcpy(s->h, iv, sizeof iv);
  s->len = 0;
  s->nbuf = 0;
}

static void sha256_update(struct sha256 *s, const unsigned char *p, size_t n) {
  s->len += n;
  if (s->nbuf) {
    size_t k = 64 - s->nbuf < n ? 64 - s->nbuf : n;
    memcpy(s->buf + s->nbuf, p, k);
    s->nbuf += k; p += k; n -= k;
    if (s->nbuf < 64) return;
    sha256_block(s, s->buf);
    s->nbuf = 0;
  }
  for (; n >= 64; p += 64, n -= 64) sha256_block(s, p);
  memcpy(s->buf, p, n);
  s->nbuf = n;
}

static void sha256_final(struct sha256 *s, unsigned char out[32]) {
  uint64_t bits = s->len * 8;
  unsigned char pad[72] = { 0x80 };
  size_t padn = (s->nbuf < 56 ? 56 : 120) - s->nbuf;
  int i;
  for (i = 0; i < 8; i++) pad[padn + i] = (unsigned char)(bits >> (56 - 8 * i));
  sha256_update(s, pad, padn + 8);
  for (i = 0; i < 8; i++) {
    out[4 * i] = s->h[i] >> 24; out[4 * i + 1] = s->h[i] >> 16;
    out[4 * i + 2] = s->h[i] >> 8; out[4 * i + 3] = s->h[i];
  }
}

void sha256_buf(const unsigned char *p, size_t n, unsigned char out[32]) {
  struct sha256 s;
  sha256_init(&s);
  sha256_update(&s, p, n);
  sha256_final(&s, out);
}

int sha256_file(const char *path, unsigned char out[32], off_t limit) {
  /* follows symlinks on purpose (/dev/block/by-name/x); only regular files and block devices */
  struct stat st;
  int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC), rc, fl;
  if (fd < 0) return -1;
  if (fstat(fd, &st) || !(S_ISREG(st.st_mode) || S_ISBLK(st.st_mode)) ||
      (fl = fcntl(fd, F_GETFL)) < 0 || fcntl(fd, F_SETFL, fl & ~O_NONBLOCK)) { close(fd); return -1; }
  rc = sha256_fd(fd, out, limit);
  close(fd);
  return rc;
}

void (*ota_progress)(long long n) = NULL;

int sha256_fd(int fd, unsigned char out[32], off_t limit) {
  return sha256_fd_pieces(fd, out, limit, 0, NULL, 0, NULL);
}

int sha256_fd_pieces(int fd, unsigned char out[32], off_t limit, off_t piece, unsigned char (*pieces)[32],
                     int max_pieces, int *n_pieces) {
  enum { CHUNK = 1 << 20 };
  struct sha256 s, ps;
  unsigned char *buf;
  off_t done = 0, pdone = 0;
  int rc = -1, np = 0;
  if (piece < 0 || (piece > 0 && (!pieces || max_pieces <= 0))) return -1;
  buf = malloc(CHUNK);
  if (!buf) return -1;
  sha256_init(&s);
  sha256_init(&ps);
  for (;;) {
    size_t want = CHUNK;
    if (limit >= 0) {
      if (done == limit) { rc = 0; break; }
      if ((off_t)want > limit - done) want = (size_t)(limit - done);
    }
    if (piece > 0 && (off_t)want > piece - pdone) want = (size_t)(piece - pdone);   /* reads end on piece ends */
    ssize_t r = read(fd, buf, want);
    if (r < 0 && errno == EINTR) continue;
    if (r < 0) break;
    if (r == 0) { if (limit < 0) rc = 0; break; }   /* short file with a limit: error */
    sha256_update(&s, buf, (size_t)r);
    if (piece > 0) {
      sha256_update(&ps, buf, (size_t)r);
      pdone += r;
      if (pdone == piece) {
        if (np == max_pieces) break;                 /* more pieces than the caller holds: error */
        sha256_final(&ps, pieces[np++]);
        sha256_init(&ps);
        pdone = 0;
      }
    }
    done += r;
    if (ota_progress) ota_progress((long long)r);
  }
  if (!rc && piece > 0 && pdone > 0) {               /* the last, shorter piece */
    if (np == max_pieces) rc = -1;
    else sha256_final(&ps, pieces[np++]);
  }
  free(buf);
  if (!rc) sha256_final(&s, out);
  if (!rc && n_pieces) *n_pieces = np;
  return rc;
}

/* ---------------------------------------------------------------- signature */

int ota_verify(const unsigned char pub[32], const unsigned char *msg, size_t n, const unsigned char sig[64]) {
  if (n > OTA_JSON_MAX) return -1;
  return ota_verify_strict(pub, msg, n, sig) == 0 ? 0 : -1;
}

/* reads the whole file when its size is within [min, max]; returns its size or -1 */
static ssize_t read_small(const char *path, unsigned char *buf, size_t min, size_t max) {
  int fd = ota_open_regular(path, O_RDONLY);
  size_t got = 0;
  if (fd < 0) return -1;
  for (;;) {
    ssize_t r = read(fd, buf + got, max + 1 - got);   /* one byte more than allowed: detects too big */
    if (r < 0 && errno == EINTR) continue;
    if (r < 0) { close(fd); return -1; }
    if (r == 0) break;
    got += (size_t)r;
    if (got > max) { close(fd); return -1; }
  }
  close(fd);
  return got < min ? -1 : (ssize_t)got;
}

int manifest_load_verified(const char *json_path, const char *sig_path, const char *pub_path,
                           struct manifest *m) {
  static unsigned char json[OTA_JSON_MAX + 1];
  unsigned char sig[65], pub[33];
  ssize_t n;
  memset(m, 0, sizeof *m);
  if (read_small(pub_path, pub, 32, 32) < 0 || read_small(sig_path, sig, 64, 64) < 0) return -1;
  n = read_small(json_path, json, 0, OTA_JSON_MAX);
  if (n < 0) return -1;
  if (ota_verify(pub, json, (size_t)n, sig)) return -2;
  return manifest_parse((const char *)json, (size_t)n, m) ? -3 : 0;
}
