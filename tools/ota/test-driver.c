/* test-driver.c: host-only driver for tools/tests/test_chroma_ota.py (build with -DHOST_TEST).
 *   test-driver [--flip-readback=1|2] env-set MPOOL KEY=VALUE...   load, set (allowed keys only), save
 *   test-driver env-save-raw MPOOL [KEY=VALUE | -KEY]...   load, change the struct directly (no allow-list), save
 *   test-driver env-save-empty MPOOL     save a zeroed env
 *   test-driver open-regular PATH        ota_open_regular(PATH, O_RDONLY)
 *   test-driver env-get MPOOL KEY
 *   test-driver manifest FILE            prints every field as key=value
 *   test-driver verify PUB FILE SIG      ota_verify on the file's bytes
 *   test-driver load-verified JSON SIG PUB
 *   test-driver sha256 FILE LIMIT        LIMIT -1 = whole file
 *   test-driver sha256-pieces FILE LIMIT PIECE   whole sha256 and one per PIECE bytes (64 at most)
 * Prints "rc=<n>" (the library's return code) last; exits with that code & 0xff. */
#include <fcntl.h>
#include <stdio.h>
#include <unistd.h>
#include <stdlib.h>
#include <string.h>
#include "ota-env.h"
#include "ota-manifest.h"

#ifndef HOST_TEST
#error "test-driver is for host tests only (-DHOST_TEST)"
#endif

static struct env g_env;

static int finish(int rc) { printf("rc=%d\n", rc); return rc & 0xff; }

static int read_file(const char *path, unsigned char *buf, size_t cap, size_t *n) {
  FILE *f = fopen(path, "rb");
  if (!f) return -1;
  *n = fread(buf, 1, cap, f);
  int bad = ferror(f);
  fclose(f);
  return bad ? -1 : 0;
}

static void hex(const char *name, const unsigned char *p, size_t n) {
  printf("%s=", name);
  while (n--) printf("%02x", *p++);
  printf("\n");
}

static void print_image(const char *pfx, const struct ota_image *im) {
  printf("%s_file=%s\n%s_gz_size=%lld\n%s_gz_sha256=%s\n%s_size=%lld\n%s_sha256=%s\n",
         pfx, im->file, pfx, im->gz_size, pfx, im->gz_sha256, pfx, im->size, pfx, im->sha256);
}

static void print_manifest(const struct manifest *m) {
  printf("format=%d\nversion=%s\nserial=%d\nmin_serial=%d\nnotes_url=%s\n",
         m->format, m->version, m->serial, m->min_serial, m->notes_url);
  print_image("system", &m->system);
  print_image("boot", &m->boot);
  printf("apply_file=%s\napply_size=%lld\napply_sha256=%s\n", m->apply_file, m->apply_size, m->apply_sha256);
}

int main(int argc, char **argv) {
  int a = 1, rc, i;
  if (a < argc && !strncmp(argv[a], "--flip-readback=", 16)) env_test_flip_readback = atoi(argv[a++] + 16);
  if (a >= argc) return 2;
  const char *cmd = argv[a++];
  int left = argc - a;

  if (!strcmp(cmd, "env-set") && left >= 2) {
    if ((rc = env_load(argv[a], &g_env))) return finish(rc);
    for (i = a + 1; i < argc; i++) {
      char *eq = strchr(argv[i], '=');
      if (!eq) return finish(-9);
      *eq = 0;
      if ((rc = env_set_allowed(&g_env, argv[i], eq + 1))) return finish(rc);
    }
    return finish(env_save(argv[a], &g_env));
  }
  if (!strcmp(cmd, "env-save-raw") && left >= 2) {
    if ((rc = env_load(argv[a], &g_env))) return finish(rc);
    for (i = a + 1; i < argc; i++) {
      int j, k;
      char *eq = strchr(argv[i], '=');
      const char *key = argv[i][0] == '-' ? argv[i] + 1 : argv[i];
      if (eq) *eq = 0;
      for (j = 0; j < g_env.n && strcmp(g_env.key[j], key); j++) {}
      if (argv[i][0] == '-') {
        if (j == g_env.n) return finish(-9);
        for (k = j; k + 1 < g_env.n; k++) { g_env.key[k] = g_env.key[k + 1]; g_env.val[k] = g_env.val[k + 1]; }
        g_env.n--;
      } else {
        if (!eq) return finish(-9);
        if (j == g_env.n) g_env.key[g_env.n++] = (char *)key;
        g_env.val[j] = eq + 1;
      }
    }
    return finish(env_save(argv[a], &g_env));
  }
  if (!strcmp(cmd, "env-save-empty") && left == 1) {
    memset(&g_env, 0, sizeof g_env);
    return finish(env_save(argv[a], &g_env));
  }
  if (!strcmp(cmd, "open-regular") && left == 1) {
    int fd = ota_open_regular(argv[a], O_RDONLY);
    if (fd >= 0) close(fd);
    return finish(fd >= 0 ? 0 : -1);
  }
  if (!strcmp(cmd, "env-get") && left == 2) {
    if ((rc = env_load(argv[a], &g_env))) return finish(rc);
    const char *v = env_get(&g_env, argv[a + 1]);
    if (v) printf("value=%s\n", v);
    return finish(v ? 0 : 1);
  }
  if (!strcmp(cmd, "manifest") && left == 1) {
    static unsigned char buf[4 * OTA_JSON_MAX];
    size_t n;
    struct manifest m;
    if (read_file(argv[a], buf, sizeof buf, &n)) return finish(-9);
    rc = manifest_parse((const char *)buf, n, &m);
    if (!rc) print_manifest(&m);
    return finish(rc);
  }
  if (!strcmp(cmd, "verify") && left == 3) {
    static unsigned char msg[4 * OTA_JSON_MAX];
    unsigned char pub[32], sig[64];
    size_t np, nm, ns;
    if (read_file(argv[a], pub, 32, &np) || np != 32 || read_file(argv[a + 1], msg, sizeof msg, &nm) ||
        read_file(argv[a + 2], sig, 64, &ns) || ns != 64) return finish(-9);
    return finish(ota_verify(pub, msg, nm, sig));
  }
  if (!strcmp(cmd, "load-verified") && left == 3) {
    struct manifest m;
    rc = manifest_load_verified(argv[a], argv[a + 1], argv[a + 2], &m);
    if (!rc) print_manifest(&m);
    return finish(rc);
  }
  if (!strcmp(cmd, "sha256") && left == 2) {
    unsigned char out[32];
    rc = sha256_file(argv[a], out, (off_t)atoll(argv[a + 1]));
    if (!rc) hex("sha256", out, 32);
    return finish(rc);
  }
  if (!strcmp(cmd, "sha256-pieces") && left == 3) {
    unsigned char out[32], pieces[64][32];
    char name[16];
    int np = 0, fd = open(argv[a], O_RDONLY);
    if (fd < 0) return finish(-9);
    rc = sha256_fd_pieces(fd, out, (off_t)atoll(argv[a + 1]), (off_t)atoll(argv[a + 2]), pieces, 64, &np);
    close(fd);
    if (!rc) {
      hex("sha256", out, 32);
      for (i = 0; i < np; i++) { snprintf(name, sizeof name, "piece%d", i); hex(name, pieces[i], 32); }
    }
    return finish(rc);
  }
  fprintf(stderr, "bad usage\n");
  return 2;
}
