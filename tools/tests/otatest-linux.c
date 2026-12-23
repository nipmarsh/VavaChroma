/* Rehearsal of otatest.c on Linux, as PID 1 of a container: the starter's hand-over (new root moved over /, chroot),
 * then "Android" mounts userdata itself. Prints what is in Prism's download folder at the end. */
#define _GNU_SOURCE
#include <dirent.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <unistd.h>
void ota_test_start(void);
#define DO(x) do { if (x) { perror(#x); return 1; } } while (0)
static int copy(const char *a, const char *b, int mode)
{
    char t[65536]; size_t n;
    FILE *i = fopen(a, "r"), *o = fopen(b, "w");
    if (!i || !o) return 1;
    while ((n = fread(t, 1, sizeof t, i)) > 0) fwrite(t, 1, n, o);
    fclose(i);
    return fclose(o) || chmod(b, mode);
}
static void list(const char *when)
{
    struct stat s;
    char p[400];
    DIR *x = opendir("/data/chroma/ota/incoming");
    struct dirent *e;
    printf("-- %s\n", when);
    while (x && (e = readdir(x))) {
        snprintf(p, sizeof p, "/data/chroma/ota/incoming/%s", e->d_name);
        if (e->d_name[0] != '.' && !stat(p, &s))
            printf("%s %lld uid %d gid %d mode %o\n", e->d_name, (long long)s.st_size, s.st_uid, s.st_gid, s.st_mode & 07777);
    }
    if (x) closedir(x);
}
static int ready(void)
{
    for (int i = 0; i < 40; i++, sleep(1)) if (!access("/data/chroma/ota/incoming/READY", F_OK)) { sleep(1); return 1; }
    return 0;
}
int main(int c, char **v)
{
    size_t l = strlen(v[0]);
    if (l >= 2 && !strcmp(v[0] + l - 2, "sh")) {          /* stands in for Android's shell: says where it runs and with which key */
        FILE *f = fopen("/data/adb-ran", "w");
        if (f) { fprintf(f, "key %s, PATH %s\n", c > 4 ? v[4] : "none", getenv("PATH")); fclose(f); }
        return 0;
    }
    struct stat d;
    DO(stat("/dev/mmcblk0p29", &d));
    mkdir("/newroot", 0755);
    DO(mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL));
    DO(mount("tmpfs", "/newroot", "tmpfs", 0, NULL));
    mkdir("/newroot/data", 0755); mkdir("/newroot/dev", 0755);
    DO(mknod("/newroot/dev/ud", S_IFBLK | 0600, d.st_rdev));
    mkdir("/newroot/system", 0755); mkdir("/newroot/system/bin", 0755);
    DO(copy("/proc/self/exe", "/newroot/system/bin/sh", 0755));
    ota_test_start();
    umount2("/proc", MNT_DETACH); umount2("/dev", MNT_DETACH);
    DO(chdir("/newroot")); DO(mount(".", "/", NULL, MS_MOVE, NULL)); DO(chroot(".")); DO(chdir("/"));
    mkdir("/proc", 0555); DO(mount("proc", "/proc", "proc", 0, NULL));   /* as Android's init */
    sleep(6);
    DO(mount("/dev/ud", "/data", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, "errors=panic,noauto_da_alloc"));
    printf("Android mounted /data\n");
    if (!ready()) { printf("nothing came from the stick\n"); return 1; }
    list("from the stick");
    unlink("/data/chroma/ota/incoming/READY");
    DO(rename("/data/local/tmp/later", "/data/local/tmp/chroma-ota-test"));
    if (!ready()) { printf("nothing came from /data/local/tmp\n"); return 1; }
    list("from /data/local/tmp");
    DO(umount("/data"));
    printf("userdata unmounts cleanly\n");
    return 0;
}
