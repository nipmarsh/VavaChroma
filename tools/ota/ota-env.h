/* ota-env.h: the MBOOT (U-Boot) environment in MPOOL, with tools/mboot-env.py's rules.
 *
 * MPOOL holds two copies of the environment, 64 KiB each, at 0x2E0000 and 0x2F0000:
 * 4-byte CRC32 (little endian) of the next 65532 bytes, then "key=value\0" items,
 * an empty item ends the list, zero padding to the end.
 *
 * Rules (port of mboot-env.py load/set/save):
 *   - load reads both copies; a bad CRC in either -> refuse; copies whose environments differ -> refuse.
 *   - only six keys may be changed from Android: upgrade_mode, MstarUpgrade_complete,
 *     OadUpgradeStatus, chroma_armed, chroma_fail, UpgradeImage (chroma-ota only deletes it). An empty value
 *     deletes the key.
 *   - save builds the block (order kept, new keys appended), checks parse(build(env)) == env,
 *     re-reads MPOOL first (same checks as load) and refuses unless the new environment differs from it
 *     only in the six allowed keys (an empty environment is never written),
 *     writes copy 1, fsync, reads it back, then copy 2, fsync, reads it back.
 *     Any mismatch stops at once: copy 2 is never written when copy 1 failed.
 */
#ifndef OTA_ENV_H
#define OTA_ENV_H
#include <stddef.h>

#define ENV_OFF1 0x2E0000L
#define ENV_OFF2 0x2F0000L
#define ENV_SIZE 0x10000
#define ENV_MAX  2048            /* items; the stock environment has about 100 */

struct env {
  int n;
  char *key[ENV_MAX];
  char *val[ENV_MAX];
  size_t used;                 /* bytes used in pool */
  char pool[3 * ENV_SIZE];     /* key and value strings */
};

/* return codes */
#define ENV_OK        0
#define ENV_BAD_CRC  -1          /* a copy has a bad CRC: nothing touched */
#define ENV_DIFFER   -2          /* the two copies hold different environments: nothing touched */
#define ENV_WRITE    -3          /* write, fsync or read-back mismatch: stopped at that copy */
#define ENV_IO       -4          /* open/read failed, more than ENV_MAX keys, or the environment does not fit:
                                    nothing written */
#define ENV_REFUSED  -5          /* env_save: empty env, or a key outside the six would be added, removed
                                    or changed compared with MPOOL as re-read now: nothing written */

int env_load(const char *mpool, struct env *e);
/* -1 for a key outside the six allowed ones or a value that cannot be stored; empty value deletes */
int env_set_allowed(struct env *e, const char *key, const char *value);
int env_save(const char *mpool, const struct env *e);
/* the boot-failure hook install only (chroma-ota booted): bootcmd, chroma_check, chroma_fallback may be set (never
 * deleted), and env_save_hook accepts a change to them on top of the six; same checks and writer as env_save */
int env_set_hook(struct env *e, const char *key, const char *value);
int env_save_hook(const char *mpool, const struct env *e);
const char *env_get(const struct env *e, const char *key);   /* NULL when absent */

/* lower level, exposed for tests and the helper's preflight */
int env_parse(const unsigned char blk[ENV_SIZE], struct env *e);  /* 0, -1 bad CRC, -4 more than ENV_MAX keys */
int env_build(const struct env *e, unsigned char blk[ENV_SIZE]);           /* 0, or -1 when too large */
int env_equal(const struct env *a, const struct env *b);                   /* 1 when same keys and values */

#ifdef HOST_TEST
extern int env_test_flip_readback;   /* 1 or 2: flip one byte of that copy's read-back buffer */
#endif
#endif
