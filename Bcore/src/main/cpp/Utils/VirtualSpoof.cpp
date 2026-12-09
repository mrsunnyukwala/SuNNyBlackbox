#include <sys/system_properties.h>
#include <cstring>
#include <android/log.h>

#define LOG_TAG "VirtualSpoof"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

struct SpoofedProp {
    const char* key;
    const char* value;
};

// Hardcoded hardware/GPU/board spoofing (qcom/lahaina/adreno) breaks Gralloc/EGL
// on non-Qualcomm devices (Samsung Exynos, MediaTek, Tensor) and conflicts with
// per-card device profiles. Keep disabled for full multi-device compatibility.
SpoofedProp spoofed_props[] = {
    {nullptr, nullptr}
};

static int (*orig_system_property_get)(const char *name, char *value) = nullptr;

int my_system_property_get(const char *name, char *value) {
    if (orig_system_property_get && name && value) {
        return orig_system_property_get(name, value);
    }
    if (value) {
        value[0] = '\0';
    }
    return 0;
}

void install_property_get_hook() {
    LOGD("VirtualSpoof: hardcoded property hook disabled for multi-device compatibility");
}

__attribute__((constructor)) void init_virtual_spoof() {
    LOGD("VirtualSpoof: bypassed (safe mode)");
}
