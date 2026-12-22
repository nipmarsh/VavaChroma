package com.mediatek.twoworlds.tv;

/**
 * Our own door to the projector's MediaTek TV library (vendor/lib/libcom_mediatek_twoworlds_tv_jni.so, the
 * library VAVA's GFSettings loads through MediaTek's TVNative). The library exports its JNI functions by name
 * ({@code Java_com_mediatek_twoworlds_tv_TVNative_getConfigValue_1native} and {@code ..._setConfigValue_1native},
 * checked with nm on the vendor image), so this class keeps MediaTek's package and class name and declares only
 * those two functions, and the video info pair VAVA's HDMI menu uses for 3D (MtkTvAVMode.get/setVideoInfoValue). No MediaTek code is copied; VAVA's call shape is {@code getConfigValue_native(-1, key)}
 * and {@code setConfigValue_native(-1, key, value, 3)}.
 *
 * <p>Only HardwareGuard may use this class (tools/tests/test_smc_interface.py). The library is loaded on the
 * first call, never in a static initializer, and any failure leaves the door closed ({@link #load} returns the
 * reason). The library's JNI_OnLoad looks up about 80 MediaTek classes that are not in Prism; it logs
 * "can not found class define" for each and goes on, so loadLibrary may end with a pending NoClassDefFoundError
 * even though the library is in: {@link #load} then asks once more (an already-loaded library returns at once)
 * and the guard probes one read before it trusts the door.
 */
public final class TVNative {
    private TVNative() {}

    private static boolean tried;
    private static String error;        // null = loaded

    /** Loads the library once. Null when loaded, else why not (then every call is refused by the guard). */
    public static synchronized String load() {
        if (tried) return error;
        tried = true;
        try {
            System.loadLibrary("com_mediatek_twoworlds_tv_jni");
            error = null;
        } catch (UnsatisfiedLinkError e) {
            error = "library not loaded: " + e.getMessage();
        } catch (Throwable first) {
            // JNI_OnLoad left an exception (a MediaTek class it looks for is not in our app): the library is
            // registered all the same; a second call returns without running JNI_OnLoad again
            try {
                System.loadLibrary("com_mediatek_twoworlds_tv_jni");
                error = null;
            } catch (Throwable second) {
                error = "library not loaded: " + first + " / " + second;
            }
        }
        return error;
    }

    /** MtkTvConfig.getConfigValue: VAVA passes -1 as the first argument. */
    public static native int getConfigValue_native(int which, String key);

    /** MtkTvConfig.setConfigValue: VAVA passes -1 and flags 3. */
    public static native int setConfigValue_native(int which, String key, int value, int flags);

    /** MtkTvAVMode.getVideoInfoValue: only 6 (3D mode) and 8 (3D left/right switch) are used. */
    public static native int getVideoInfoValue_native(int type);

    /** MtkTvAVMode.setVideoInfoValue, VAVA's 3D call: only 6 and 8 are used. */
    public static native int setVideoInfoValue_native(int type, int value);
}
