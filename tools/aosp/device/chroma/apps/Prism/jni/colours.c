/*
 * The display driver's colour conversion for normal (SDR) video: BT.709 to the projector's own primaries.
 * What libmi3's MI_DISP_SetAttr(0x36000000, LINEAR_RGB, bool) sends, and nothing else can be sent from here.
 */
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <stdint.h>
#include <sys/ioctl.h>
#include <unistd.h>

#define MAIN_WINDOW 0x36000000u
#define LINEAR_RGB 0x0cu
#define DISP_SET_ATTR 0xc010122eu

struct attr { uint32_t window, attr; uint64_t value; };
struct call { uint16_t size, zero[3]; uint64_t args; };        /* ioctl_wrapper: every call goes in this envelope */
_Static_assert(sizeof(struct attr) == 16 && sizeof(struct call) == 16, "the driver's layout");

/* 0 or the driver's refusal (12: could not read the value), -errno when there is no driver. */
JNIEXPORT jint JNICALL Java_org_prism_projector_TrueColours_set(JNIEnv *env, jclass c, jboolean on) {
    uint8_t value = on ? 1 : 0;
    struct attr a = {MAIN_WINDOW, LINEAR_RGB, (uintptr_t) &value};
    struct call w = {sizeof a, {0}, (uintptr_t) &a};
    int fd = open("/dev/mik!disp", O_RDWR | O_CLOEXEC);
    if (fd < 0) return -errno;
    int r = ioctl(fd, DISP_SET_ATTR, &w);
    if (r < 0) r = -errno;
    close(fd);
    return r;
}
