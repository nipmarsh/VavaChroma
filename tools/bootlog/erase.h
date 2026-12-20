/* The wipe step of Prism's "Restore Factory Settings" (erase.c), called by starter.c before Android's init. */
#ifndef CHROMA_ERASE_H
#define CHROMA_ERASE_H

/* The Android the boot image starts: -DCHROMA_ANDROID=16 for Android 16 builds; absent (or 13) = Android 13, built
 * exactly as the 1.0 release. 16 builds use /cache/chroma/erase16.* for their own erase and keep a valid real
 * erase.req there as the rollback guard for 13 (see erase_guard_for_13 in erase.c). */
#ifndef CHROMA_ANDROID
#define CHROMA_ANDROID 13
#endif
#if CHROMA_ANDROID != 13 && CHROMA_ANDROID != 16
#error "CHROMA_ANDROID must be 13 or 16"
#endif

/* Needs /dev (devtmpfs), /proc and the system partition read-only on /newroot. Mounts sysfs on /sys and the cache
 * partition on /cache itself and unmounts both before it returns. Returns only when Android may start: either
 * nothing was asked, the request was refused (nothing changed), a dry run ended, or userdata holds a new empty file
 * system (checked, or read back exactly). It never returns with a half-erased userdata: then it restarts the
 * projector (back on), or, when restarting cannot help (attempt cap, erase.state not writable), restarts it into
 * MBOOT standby. When cache (named cache) does not mount or /cache/chroma is not usable, the erase state cannot be
 * read: it returns only if userdata mounts as ext4 (or is not named userdata), else a standby restart (review I5).
 * Test builds save this start's kernel log to /cache/chroma/erase.kmsg whenever a request was handled. */
void erase_boot_step(void);

#if CHROMA_ANDROID == 16
/* Android 16 builds only, called by erase_boot_step with cache mounted and /cache/chroma usable, before 16's own
 * erase step: makes sure /cache/chroma/erase.req is a valid real request for 1.0's starter (written atomically via
 * .erase.req.tmp, root 0600, random nonce; a valid one is kept), so an MBOOT rollback to 13 wipes the 16-upgraded
 * userdata instead of looping. Failures are logged and ignored. Never acts on erase.req, never opens userdata. */
void erase_guard_for_13(void);
#endif

/* Restart the way Android's plain "reboot" does (reboot(2) RESTART2 with ""), after giving the kernel the misc
 * by-name link its reboot notifier writes "boot-poweron" through, so MBOOT starts powered on, not in standby.
 * Mounts devtmpfs on /dev and sysfs on /sys when missing. Never returns. */
void erase_restart(void) __attribute__((noreturn));

/* The old restart (RB_AUTOBOOT) with no misc link: MBOOT starts in standby and wakes by remote or voice. For
 * failures a restart cannot change (starter.c fail_and_restart, the erase's stops), so they never loop ON at the
 * boot logo without fan control. Never returns. */
void erase_restart_standby(void) __attribute__((noreturn));

#endif
