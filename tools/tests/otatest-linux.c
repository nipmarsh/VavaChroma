/* Rehearsal of otatest.c on Linux, as PID 1 of a container: the starter's hand-over (new root moved over /, chroot),
 * then "Android" mounts userdata itself. Prints what is in Prism's download folder at the end. */
#define _GNU_SOURCE
#include <dirent.h>
#include <stdio.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <unistd.h>
void ota_test_start(void);
#define DO(x) do { if (x) { perror(#x); return 1; } } while (0)
int main(void)
{
    struct stat d;
    DO(stat("/dev/mmcblk0p29", &d));
    mkdir("/newroot", 0755);
    DO(mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL));
    DO(mount("tmpfs", "/newroot", "tmpfs", 0, NULL));
    mkdir("/newroot/data", 0755); mkdir("/newroot/dev", 0755);
    DO(mknod("/newroot/dev/ud", S_IFBLK | 0600, d.st_rdev));
    ota_test_start();
    umount2("/proc", MNT_DETACH); umount2("/dev", MNT_DETACH);
    DO(chdir("/newroot")); DO(mount(".", "/", NULL, MS_MOVE, NULL)); DO(chroot(".")); DO(chdir("/"));
    sleep(6);
    DO(mount("/dev/ud", "/data", "ext4", MS_NOATIME | MS_NOSUID | MS_NODEV, "errors=panic,noauto_da_alloc"));
    printf("Android mounted /data\n");
    for (int i = 0; i < 40 && access("/data/chroma/ota/incoming/READY", F_OK); i++) sleep(1);
    sleep(2);
    DIR *x = opendir("/data/chroma/ota/incoming");
    struct dirent *e;
    while (x && (e = readdir(x))) {
        char p[400]; struct stat s;
        snprintf(p, sizeof p, "/data/chroma/ota/incoming/%s", e->d_name);
        if (e->d_name[0] != '.' && !stat(p, &s))
            printf("%s %lld uid %d gid %d mode %o\n", e->d_name, (long long)s.st_size, s.st_uid, s.st_gid, s.st_mode & 07777);
    }
    if (x) closedir(x);
    DO(umount("/data"));
    printf("userdata unmounts cleanly\n");
    return 0;
}
