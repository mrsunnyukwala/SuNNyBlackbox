#include <jni.h>
#include <sys/system_properties.h>
#include <cstring>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <mutex>
#include <atomic>
#include "./xdl.h"
#include <android/log.h>
#include "Dobby/dobby.h"

#define LOG_TAG "VirtualSpoof"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

using PropGetFn = int (*)(const char*, char*);
using PropReadCallback = void (*)(void*, const char*, const char*, uint32_t);
using PropReadCallbackFn = void (*)(const prop_info*, PropReadCallback, void*);

static PropGetFn orig_system_property_get = nullptr;
static PropReadCallbackFn orig_system_property_read_callback = nullptr;

static std::mutex g_props_mutex;
static std::unordered_map<std::string, std::string> g_dynamic_props;
static std::atomic<bool> g_spoof_active{false};
static std::atomic<bool> g_libc_hooked{false};
static std::atomic<bool> g_jni_hooked{false};
static thread_local bool g_in_hook = false;

// Strict allowlist of safe identity + SIM/Carrier + Samsung CSC/RIL props ONLY.
// Hardware/GPU/Board/SDK/ABI props (ro.hardware, ro.boot.hardware, ro.product.board,
// ro.hardware.egl, ro.build.version.sdk) are strictly excluded so Exynos/MediaTek
// devices (like Samsung M31) never crash.
static bool is_allowlisted_prop(const char* name) {
    if (!name || name[0] == '\0') return false;
    static const char* const kAllowed[] = {
        "ro.product.model",
        "ro.product.system.model",
        "ro.product.vendor.model",
        "ro.product.odm.model",
        "ro.product.brand",
        "ro.product.system.brand",
        "ro.product.vendor.brand",
        "ro.product.manufacturer",
        "ro.product.system.manufacturer",
        "ro.product.vendor.manufacturer",
        "ro.product.device",
        "ro.product.system.device",
        "ro.product.vendor.device",
        "ro.product.name",
        "ro.product.system.name",
        "ro.product.vendor.name",
        "ro.build.display.id",
        "ro.build.id",
        "ro.build.version.incremental",
        "ro.build.fingerprint",
        "ro.system.build.fingerprint",
        "ro.vendor.build.fingerprint",
        "ro.build.version.security_patch",
        "ro.bootloader",
        "ro.boot.bootloader",
        "gsm.version.baseband",
        "ro.baseband",
        "ro.serialno",
        "ro.boot.serialno",
        "gsm.sim.operator.alpha",
        "gsm.operator.alpha",
        "gsm.sim.operator.numeric",
        "gsm.operator.numeric",
        "gsm.sim.operator.iso-country",
        "gsm.operator.iso-country",
        "gsm.sim.state",
        "gsm.network.type",
        "gsm.operator.isroaming",
        "ril.operator.numeric",
        "ril.product_code",
        "ro.csc.sales_code",
        "ril.sales_code",
        "persist.omc.sales_code",
        "ro.csc.country_code",
        "ro.csc.countryiso_code",
        "ril.rfcal_date",
        nullptr
    };
    for (int i = 0; kAllowed[i] != nullptr; ++i) {
        if (strcmp(name, kAllowed[i]) == 0) {
            return true;
        }
    }
    return false;
}

static bool lookup_dynamic_prop(const char* name, std::string& out_value) {
    if (!g_spoof_active.load(std::memory_order_acquire)) return false;
    if (!name || !is_allowlisted_prop(name)) return false;
    std::lock_guard<std::mutex> lock(g_props_mutex);
    auto it = g_dynamic_props.find(name);
    if (it != g_dynamic_props.end() && !it->second.empty()) {
        out_value = it->second;
        return true;
    }
    return false;
}

static void real_prop_cb(void* cookie, const char* /*name*/, const char* value, uint32_t /*serial*/) {
    auto* out = static_cast<std::string*>(cookie);
    if (out && value) {
        *out = value;
    }
}

static bool read_real_system_property(const char* name, std::string& out) {
    if (!name || name[0] == '\0') return false;
    const prop_info* pi = __system_property_find(name);
    if (!pi) return false;
    out.clear();
    bool prev = g_in_hook;
    g_in_hook = true;
    if (orig_system_property_read_callback) {
        orig_system_property_read_callback(pi, real_prop_cb, &out);
    } else {
        __system_property_read_callback(pi, real_prop_cb, &out);
    }
    g_in_hook = prev;
    return !out.empty();
}

static jstring jni_native_get_2(JNIEnv* env, jclass /*clazz*/, jstring keyJ, jstring defJ) {
    if (!keyJ) {
        return defJ ? defJ : env->NewStringUTF("");
    }
    const char* key_chars = env->GetStringUTFChars(keyJ, nullptr);
    if (!key_chars) {
        return defJ ? defJ : env->NewStringUTF("");
    }
    std::string key_str(key_chars);
    env->ReleaseStringUTFChars(keyJ, key_chars);

    std::string spoofed;
    if (lookup_dynamic_prop(key_str.c_str(), spoofed)) {
        return env->NewStringUTF(spoofed.c_str());
    }

    std::string real_val;
    if (read_real_system_property(key_str.c_str(), real_val)) {
        return env->NewStringUTF(real_val.c_str());
    }

    return defJ ? defJ : env->NewStringUTF("");
}

static jstring jni_native_get_1(JNIEnv* env, jclass clazz, jstring keyJ) {
    return jni_native_get_2(env, clazz, keyJ, nullptr);
}

static bool hook_java_system_properties(JNIEnv* env) {
    if (g_jni_hooked.load(std::memory_order_acquire)) {
        return true;
    }
    if (!env) return false;

    jclass sysPropsCls = env->FindClass("android/os/SystemProperties");
    if (!sysPropsCls) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }

    bool any_registered = false;

    jmethodID mid2 = env->GetStaticMethodID(
        sysPropsCls,
        "native_get",
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"
    );
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (mid2) {
        JNINativeMethod m2{
            "native_get",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
            reinterpret_cast<void*>(jni_native_get_2)
        };
        if (env->RegisterNatives(sysPropsCls, &m2, 1) == JNI_OK) {
            any_registered = true;
            LOGD("Registered android.os.SystemProperties.native_get(String, String)");
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    jmethodID mid1 = env->GetStaticMethodID(
        sysPropsCls,
        "native_get",
        "(Ljava/lang/String;)Ljava/lang/String;"
    );
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (mid1) {
        JNINativeMethod m1{
            "native_get",
            "(Ljava/lang/String;)Ljava/lang/String;",
            reinterpret_cast<void*>(jni_native_get_1)
        };
        if (env->RegisterNatives(sysPropsCls, &m1, 1) == JNI_OK) {
            any_registered = true;
            LOGD("Registered android.os.SystemProperties.native_get(String)");
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    env->DeleteLocalRef(sysPropsCls);
    if (any_registered) {
        g_jni_hooked.store(true, std::memory_order_release);
    }
    return any_registered;
}

static int my_system_property_get(const char* name, char* value) {
    if (!g_in_hook && name && value) {
        std::string spoofed;
        if (lookup_dynamic_prop(name, spoofed)) {
            size_t copy_len = spoofed.size() < 91 ? spoofed.size() : 91;
            memcpy(value, spoofed.data(), copy_len);
            value[copy_len] = '\0';
            return static_cast<int>(copy_len);
        }
    }
    if (orig_system_property_get) {
        return orig_system_property_get(name, value);
    }
    if (value) value[0] = '\0';
    return 0;
}

struct WrappedPropCookie {
    PropReadCallback orig_cb;
    void* orig_cookie;
};

static void wrapped_prop_callback(void* cookie, const char* name, const char* value, uint32_t serial) {
    auto* ctx = static_cast<WrappedPropCookie*>(cookie);
    if (!ctx || !ctx->orig_cb) return;

    std::string spoofed;
    if (name && lookup_dynamic_prop(name, spoofed)) {
        ctx->orig_cb(ctx->orig_cookie, name, spoofed.c_str(), serial);
    } else {
        ctx->orig_cb(ctx->orig_cookie, name, value, serial);
    }
}

static void my_system_property_read_callback(
    const prop_info* pi,
    PropReadCallback callback,
    void* cookie
) {
    if (!orig_system_property_read_callback) return;
    if (!pi || !callback || g_in_hook) {
        orig_system_property_read_callback(pi, callback, cookie);
        return;
    }
    WrappedPropCookie wrapped{callback, cookie};
    orig_system_property_read_callback(pi, wrapped_prop_callback, &wrapped);
}

static bool install_libc_hooks_once() {
    if (g_libc_hooked.load(std::memory_order_acquire)) {
        return true;
    }

    void* handle = xdl_open("libc.so", XDL_DEFAULT);
    if (!handle) return false;

    bool hooked = false;
    void* sym_get = xdl_dsym(handle, "__system_property_get", nullptr);
    if (!sym_get) sym_get = xdl_sym(handle, "__system_property_get", nullptr);
    if (sym_get && DobbyHook(sym_get, (void*)my_system_property_get, (void**)&orig_system_property_get) == 0) {
        hooked = true;
    }

    void* sym_cb = xdl_dsym(handle, "__system_property_read_callback", nullptr);
    if (!sym_cb) sym_cb = xdl_sym(handle, "__system_property_read_callback", nullptr);
    if (sym_cb && DobbyHook(sym_cb, (void*)my_system_property_read_callback, (void**)&orig_system_property_read_callback) == 0) {
        hooked = true;
    }

    xdl_close(handle);
    if (hooked) {
        g_libc_hooked.store(true, std::memory_order_release);
    }
    return hooked;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_sunny_dualspace_virtual_NativeSpoofBridge_applyNativeProps(
    JNIEnv* env,
    jclass /*clazz*/,
    jobjectArray keys,
    jobjectArray values
) {
    if (!env || !keys || !values) return 0;

    jsize key_count = env->GetArrayLength(keys);
    jsize val_count = env->GetArrayLength(values);
    jsize count = key_count < val_count ? key_count : val_count;
    int applied = 0;

    {
        std::lock_guard<std::mutex> lock(g_props_mutex);
        g_dynamic_props.clear();
        for (jsize i = 0; i < count; ++i) {
            auto kObj = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
            auto vObj = static_cast<jstring>(env->GetObjectArrayElement(values, i));
            if (kObj && vObj) {
                const char* kChars = env->GetStringUTFChars(kObj, nullptr);
                const char* vChars = env->GetStringUTFChars(vObj, nullptr);
                if (kChars && vChars && vChars[0] != '\0' && is_allowlisted_prop(kChars)) {
                    g_dynamic_props[std::string(kChars)] = std::string(vChars);
                    applied++;
                }
                if (kChars) env->ReleaseStringUTFChars(kObj, kChars);
                if (vChars) env->ReleaseStringUTFChars(vObj, vChars);
            }
            if (kObj) env->DeleteLocalRef(kObj);
            if (vObj) env->DeleteLocalRef(vObj);
        }
    }

    if (applied > 0) {
        g_spoof_active.store(true, std::memory_order_release);
    }

    bool jni_ok = hook_java_system_properties(env);
    bool libc_ok = install_libc_hooks_once();

    LOGD("applyNativeProps: count=%d jni=%d libc=%d", applied, jni_ok ? 1 : 0, libc_ok ? 1 : 0);
    return (jni_ok ? 1000 : 0) + (libc_ok ? 100 : 0) + applied;
}
