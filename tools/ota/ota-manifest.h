/* ota-manifest.h: canonical ota.json parser, SHA-256 of files, strict Ed25519 check.
 *
 * Canonical ota.json (Prism's OtaManifest.parse applies exactly the same rules):
 *   - at most OTA_JSON_MAX (64 KiB) bytes; ASCII only; LF line ends, no CR, no tabs, no trailing spaces
 *   - line 1 is "{", the last line is "}", the file ends with "}\n" and nothing after it
 *   - in between, one line per key, keys in the fixed order of the table in ota-manifest.c,
 *     each line exactly  "key": value  followed by "," except on the last key line
 *   - no missing, extra or repeated keys
 *   - strings: "..." of 1..max printable ASCII (0x20..0x7e) except '"' and '\' (no escapes)
 *   - integers: decimal digits only (no sign, so no negative value), no leading zero except "0" itself;
 *     format/serial/min_serial fit in an int32, sizes fit in an int64
 *   - *_file (system_file, boot_file, apply_file): no '/', no "..", no leading '.'
 *     (still: the helper never uses these names as paths; it uses fixed names in incoming/ and staged/)
 *   - *_sha256: exactly 64 lowercase hex digits
 *   - format must be 1
 * Value checks that are policy (names, serial order) belong to the caller (OtaPolicy / chroma-ota);
 * the size limits are shared below (manifest_sizes_ok), the same as the size part of Prism's OtaPolicy.
 */
#ifndef OTA_MANIFEST_H
#define OTA_MANIFEST_H
#include <stddef.h>
#include <sys/types.h>

#define OTA_JSON_MAX (64 * 1024)

struct ota_image {
  char file[128];
  long long gz_size;
  char gz_sha256[65];
  long long size;
  char sha256[65];
};

struct manifest {
  int format;
  char version[32];
  int serial;
  int min_serial;
  char notes_url[256];
  struct ota_image system;
  struct ota_image boot;        /* the boot entry: see the BOOT ENTRY block in ota-manifest.c */
  char apply_file[128];
  long long apply_size;
  char apply_sha256[65];
};

/* 0 when buf[0..n) is a canonical manifest, -1 otherwise (m is then zeroed) */
int manifest_parse(const char *buf, size_t n, struct manifest *m);

/* Size limits, the same numbers as Prism's OtaPolicy (SYSTEM_SIZE, BOOT_MAX, SYSTEM_GZ_MAX, BOOT_GZ_MAX,
 * APPLY_MAX). gzip never grows data by more than ~0.03%, so the gz caps are generous safety nets. */
#if defined(HOST_TEST) && defined(OTA_TEST_SYSTEM_SIZE)
#define OTA_SYSTEM_SIZE   ((long long)(OTA_TEST_SYSTEM_SIZE)) /* host tests of chroma-ota only (small fake system) */
#else
#define OTA_SYSTEM_SIZE   1887436800LL                    /* exactly the system partition */
#endif
#define OTA_BOOT_MAX      33554432LL                      /* boot: 32 MiB at most */
#define OTA_SYSTEM_GZ_MAX (OTA_SYSTEM_SIZE + 1048576LL)
#define OTA_BOOT_GZ_MAX   (OTA_BOOT_MAX + 65536LL)
#define OTA_APPLY_MAX     1048576LL                       /* ota-apply-*.bin, about 20 KiB */

/* 1 when: system_size == OTA_SYSTEM_SIZE; 0 < boot_size <= OTA_BOOT_MAX and a multiple of 512;
 * 0 < system_gz_size <= OTA_SYSTEM_GZ_MAX; 0 < boot_gz_size <= OTA_BOOT_GZ_MAX; 0 < apply_size <= OTA_APPLY_MAX.
 * 0 otherwise (or m == NULL). */
int manifest_sizes_ok(const struct manifest *m);

/* SHA-256 of a file or block device.
 * limit < 0: the whole file. limit >= 0: exactly the first `limit` bytes (-1 when the file is shorter).
 * Follows symlinks (by-name partition links); refuses anything but a regular file or block device.
 * returns 0 or -1 */
int sha256_file(const char *path, unsigned char out[32], off_t limit);
/* same on an open fd (e.g. from ota_open_regular), from its current offset; does not close it */
int sha256_fd(int fd, unsigned char out[32], off_t limit);
/* as sha256_fd, and in the same pass the SHA-256 of each `piece` bytes (the last one may be shorter) into
 * pieces[0..*n_pieces), at most max_pieces (-1 when there are more). piece 0: no pieces (sha256_fd). 0 or -1 */
int sha256_fd_pieces(int fd, unsigned char out[32], off_t limit, off_t piece, unsigned char (*pieces)[32],
                     int max_pieces, int *n_pieces);
void sha256_buf(const unsigned char *p, size_t n, unsigned char out[32]);
/* called by sha256_fd with the bytes of each chunk read, when set (chroma-ota's progress file); NULL by default */
extern void (*ota_progress)(long long n);

/* open(path, flags | O_NOFOLLOW | O_CLOEXEC) that only returns a regular file (no symlink, FIFO,
 * device or directory; a FIFO never blocks). fd >= 0, or -1. Use it for every file in incoming/ and staged/. */
int ota_open_regular(const char *path, int flags);

/* strict Ed25519 (ota_verify_strict from ota-strict.h). 0 good, -1 bad or n > OTA_JSON_MAX */
int ota_verify(const unsigned char pub[32], const unsigned char *msg, size_t n, const unsigned char sig[64]);

/* Reads pub (exactly 32 bytes), sig (exactly 64) and json (<= OTA_JSON_MAX), checks the signature
 * BEFORE parsing, then parses. All three are opened with ota_open_regular. 0 ok, -1 I/O or size, -2 bad signature, -3 not canonical. */
int manifest_load_verified(const char *json_path, const char *sig_path, const char *pub_path,
                           struct manifest *m);
#endif
