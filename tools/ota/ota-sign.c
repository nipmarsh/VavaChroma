/* ota-sign: host tool for the OTA signing key (Ed25519 via TweetNaCl).
 *   ota-sign keygen PRIV PUB     new key pair; refuses a PRIV inside a git work tree or an existing file
 *   ota-sign pub PRIV PUB        write the 32-byte public key of PRIV
 *   ota-sign sign PRIV FILE SIG  64-byte detached signature of FILE
 *   ota-sign verify PUB FILE SIG exit 0 good, 1 bad
 * The private key file is the 64-byte TweetNaCl secret key. */
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include "tweetnacl.h"
#include "ota-strict.h"

#define OTA_MAX_INPUT (64u << 20) /* manifests are tiny; refuse anything bigger */

static const unsigned char *g_seed; /* when set, randombytes returns it (derive a public key from a seed) */

void randombytes(unsigned char *x, unsigned long long n) {
  if (g_seed && n == 32) { memcpy(x, g_seed, 32); return; }
  FILE *f = fopen("/dev/urandom", "rb");
  if (!f || fread(x, 1, n, f) != n) { fprintf(stderr, "ota-sign: no randomness\n"); exit(2); }
  fclose(f);
}

static void wipe(void *p, size_t n) { volatile unsigned char *v = p; while (n--) *v++ = 0; }

static void derive_pub(const unsigned char seed[32], unsigned char pk[32]) {
  unsigned char sk[64];
  g_seed = seed;
  crypto_sign_keypair(pk, sk);
  g_seed = NULL;
  wipe(sk, sizeof sk);
}

static int read_all(const char *path, unsigned char **buf, size_t *n) {
  FILE *f = fopen(path, "rb");
  if (!f) return -1;
  size_t cap = 65536, len = 0;
  unsigned char *b = malloc(cap);
  size_t r;
  while (b && (r = fread(b + len, 1, cap - len, f)) > 0) {
    len += r;
    if (len > OTA_MAX_INPUT) { free(b); fclose(f); return -1; }
    if (len == cap) {
      unsigned char *nb = realloc(b, cap * 2);
      if (!nb) { free(b); b = NULL; break; }
      b = nb; cap *= 2;
    }
  }
  int err = ferror(f);
  fclose(f);
  if (!b || err) { free(b); return -1; }
  *buf = b; *n = len;
  return 0;
}

static int read_exact(const char *path, unsigned char *out, size_t want) {
  unsigned char *b; size_t n;
  if (read_all(path, &b, &n)) return -1;
  int ok = (n == want);
  if (ok) memcpy(out, b, want);
  free(b);
  return ok ? 0 : -1;
}

static int write_new(const char *path, const unsigned char *d, size_t n, mode_t mode) {
  int fd = open(path, O_WRONLY | O_CREAT | O_EXCL, mode);
  if (fd < 0) return -1;
  fchmod(fd, mode);
  if (write(fd, d, n) != (ssize_t)n) { close(fd); unlink(path); return -1; }
  return close(fd);
}

/* true when the directory of path (resolved) or any parent holds a .git entry */
static int inside_repo(const char *path) {
  char tmp[PATH_MAX], real[PATH_MAX];
  strncpy(tmp, path, sizeof tmp - 1); tmp[sizeof tmp - 1] = 0;
  char *slash = strrchr(tmp, '/');
  if (slash) { if (slash == tmp) slash[1] = 0; else *slash = 0; } else strcpy(tmp, ".");
  if (!realpath(tmp, real)) return 1; /* cannot resolve: refuse */
  for (;;) {
    char g[PATH_MAX + 8];
    struct stat st;
    snprintf(g, sizeof g, "%s/.git", real);
    if (stat(g, &st) == 0) return 1;
    char *s = strrchr(real, '/');
    if (!s || s == real) return 0;
    *s = 0;
  }
}

static int exists(const char *p) { struct stat st; return lstat(p, &st) == 0; }

/* exit codes: 0 ok / good signature, 1 bad signature (verify only), 2 usage or I/O error */
int main(int argc, char **argv) {
  unsigned char sk[64], pk[32];
  int rc = 2;
  unsigned char *msg = NULL, *sm = NULL;
  size_t n = 0;
  wipe(sk, sizeof sk);

  if (argc == 4 && !strcmp(argv[1], "keygen")) {
    if (inside_repo(argv[2])) { fprintf(stderr, "ota-sign: refusing: private key path is inside a git work tree\n"); goto done; }
    if (exists(argv[2]) || exists(argv[3])) { fprintf(stderr, "ota-sign: refusing: output exists already\n"); goto done; }
    crypto_sign_keypair(pk, sk);
    if (write_new(argv[2], sk, 64, 0600)) { perror("ota-sign: private key"); goto done; }
    if (write_new(argv[3], pk, 32, 0644)) { perror("ota-sign: public key"); unlink(argv[2]); goto done; }
    rc = 0;
  } else if (argc == 4 && !strcmp(argv[1], "pub")) {
    if (read_exact(argv[2], sk, 64)) { fprintf(stderr, "ota-sign: bad private key file\n"); goto done; }
    if (exists(argv[3])) { fprintf(stderr, "ota-sign: refusing: output exists already\n"); goto done; }
    derive_pub(sk, pk);
    if (memcmp(pk, sk + 32, 32)) { fprintf(stderr, "ota-sign: private key file is damaged (public half does not match the seed)\n"); goto done; }
    rc = write_new(argv[3], pk, 32, 0644) ? 2 : 0;
  } else if (argc == 5 && !strcmp(argv[1], "sign")) {
    unsigned long long smlen;
    if (read_exact(argv[2], sk, 64)) { fprintf(stderr, "ota-sign: bad private key file\n"); goto done; }
    derive_pub(sk, pk);
    if (memcmp(pk, sk + 32, 32)) { fprintf(stderr, "ota-sign: private key file is damaged (public half does not match the seed)\n"); goto done; }
    if (read_all(argv[3], &msg, &n)) { fprintf(stderr, "ota-sign: cannot read file (or larger than 64 MiB)\n"); goto done; }
    if (exists(argv[4])) { fprintf(stderr, "ota-sign: refusing: output exists already\n"); goto done; }
    sm = malloc(n + 64);
    if (!sm) goto done;
    crypto_sign(sm, &smlen, msg, n, sk);
    if (ota_verify_strict(pk, msg, n, sm)) { fprintf(stderr, "ota-sign: fresh signature failed strict verification\n"); goto done; }
    rc = write_new(argv[4], sm, 64, 0644) ? 2 : 0; /* detached: first 64 bytes */
  } else if (argc == 5 && !strcmp(argv[1], "verify")) {
    unsigned char sig[64];
    rc = 1;
    if (read_exact(argv[2], pk, 32) || read_exact(argv[4], sig, 64) || read_all(argv[3], &msg, &n)) goto done;
    rc = ota_verify_strict(pk, msg, n, sig) == 0 ? 0 : 1;
  } else {
    fprintf(stderr, "usage: ota-sign keygen PRIV PUB | pub PRIV PUB | sign PRIV FILE SIG | verify PUB FILE SIG\n");
  }
done:
  wipe(sk, sizeof sk);
  free(msg);
  free(sm);
  return rc;
}
