// Sound for Bluetooth headphones and speakers (V43 in docs/porting-kernel-4.9.md).
//
// Android 16 hands Bluetooth sound to an audio HAL through a "provider" service. VAVA's audio HAL (Android 9) has none:
// it speaks a socket the Bluetooth stack no longer opens. So this small process of ours has both ends of AOSP's own
// software path, which must share one process:
//   - the provider the Bluetooth stack looks for (IBluetoothAudioProviderFactory/default),
//   - a second audio HAL ("chroma_bt") next to VAVA's, with one module: audio.bluetooth.default.
// VAVA's HAL is asked first for every module and does not know "bluetooth"; it keeps the speakers, HDMI and the rest.
#define LOG_TAG "chroma_btaudio"

#include <android/binder_manager.h>
#include <android/binder_process.h>
#include <hidl/HidlTransportSupport.h>
#include <log/log.h>
#include <signal.h>

#include "core/default/DevicesFactory.h"

extern "C" binder_status_t createIBluetoothAudioProviderFactory();

using android::sp;
using android::hardware::hidl_string;
using android::hardware::Return;
using android::hardware::Void;
using android::hardware::audio::V4_0::IDevicesFactory;
using android::hardware::audio::V4_0::Result;

namespace {

/** AOSP's factory, for the module "bluetooth" only: any other name must stay with VAVA's HAL. */
struct BluetoothOnly : public IDevicesFactory {
    sp<IDevicesFactory> aosp = new android::hardware::audio::V4_0::implementation::DevicesFactory();

    Return<void> openDevice(const hidl_string& name, openDevice_cb cb) override {
        if (name == "bluetooth") return aosp->openDevice(name, cb);
        cb(Result::INVALID_ARGUMENTS, nullptr);
        return Void();
    }
    Return<void> openPrimaryDevice(openPrimaryDevice_cb cb) override {
        cb(Result::INVALID_ARGUMENTS, nullptr);
        return Void();
    }
};

}  // namespace

int main() {
    signal(SIGPIPE, SIG_IGN);
    ABinderProcess_setThreadPoolMaxThreadCount(1);
    ABinderProcess_startThreadPool();
    android::hardware::configureRpcThreadpool(4, true /* callerWillJoin */);
    if (createIBluetoothAudioProviderFactory() != STATUS_OK) {
        ALOGE("no provider");
        return 1;
    }
    sp<IDevicesFactory> factory = new BluetoothOnly();
    if (factory->registerAsService("chroma_bt") != android::OK) {
        ALOGE("no audio HAL");
        return 1;
    }
    ALOGI("ready");
    android::hardware::joinRpcThreadpool();
    return 1;
}
