#include <jni.h>
#include <sys/system_properties.h>
#include <pthread.h>
#include <dlfcn.h>
#include <string.h>
#include <stdint.h>
#include "./xdl.h"
#include <android/log.h>
#include "Dobby/dobby.h"

#define LOG_TAG "VirtualSpoof"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

typedef int (*PropGetFn)(const char*, char*);
typedef void (*PropReadCallback)(void*, const char*, const char*, uint32_t);
typedef void (*PropReadCallbackFn)(const prop_info*, PropReadCallback, void*);

static PropGetFn orig_system_property_get = nullptr;
static PropReadCallbackFn orig_system_property_read_callback = nullptr;

// Strict allowlist of safe identity + SIM/Carrier + Samsung CSC/RIL props ONLY.
// Hardware/GPU/Board/SDK/ABI props (ro.hardware, ro.boot.hardware, ro.product.board,
// ro.hardware.egl, ro.build.version.sdk) are strictly excluded so Exynos/MediaTek
// devices (like Samsung M31) never crash.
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
    "ril.rfcal_date"
};

#define K_ALLOWED_COUNT ((int)(sizeof(kAllowed) / sizeof(kAllowed[0])))
#define MAX_PROP_VAL_LEN 256

static char g_prop_values[K_ALLOWED_COUNT][MAX_PROP_VAL_LEN];
static pthread_mutex_t g_props_mutex = PTHREAD_MUTEX_INITIALIZER;
static volatile int g_spoof_active = 0;
static volatile int g_libc_hooked = 0;
static volatile int g_jni_hooked = 0;

static int find_allowlisted_index(const char* name) {
    if (!name || name[0] == '\0') return -1;
    for (int i = 0; i < K_ALLOWED_COUNT; ++i) {
        if (strcmp(name, kAllowed[i]) == 0) {
            return i;
        }
    }
    return -1;
}

static int lookup_dynamic_prop(const char* name, char* out, size_t out_cap) {
    if (!g_spoof_active || !name || !out || out_cap == 0) return 0;
    int idx = find_allowlisted_index(name);
    if (idx < 0) return 0;

    int found = 0;
    pthread_mutex_lock(&g_props_mutex);
    const char* val = g_prop_values[idx];
    if (val[0] != '\0') {
        size_t len = strlen(val);
        if (len >= out_cap) len = out_cap - 1;
        memcpy(out, val, len);
        out[len] = '\0';
        found = 1;
    }
    pthread_mutex_unlock(&g_props_mutex);
    return found;
}

struct RealPropBuf {
    char buf[512];
    int found;
};

static void real_prop_cb(void* cookie, const char* /*name*/, const char* value, uint32_t /*serial*/) {
    RealPropBuf* out = (RealPropBuf*)cookie;
    if (!out || !value) return;
    size_t len = strlen(value);
    if (len >= sizeof(out->buf)) len = sizeof(out->buf) - 1;
    memcpy(out->buf, value, len);
    out->buf[len] = '\0';
    out->found = 1;
}

static int read_real_system_property(const char* name, char* out, size_t out_cap) {
    if (!name || !out || out_cap == 0) return 0;
    out[0] = '\0';

    PropReadCallbackFn read_cb = orig_system_property_read_callback;
    if (!read_cb && !g_libc_hooked) {
        read_cb = (PropReadCallbackFn)dlsym(RTLD_DEFAULT, "__system_property_read_callback");
    }

    if (read_cb) {
        const prop_info* pi = __system_property_find(name);
        if (pi) {
            RealPropBuf rb;
            rb.buf[0] = '\0';
            rb.found = 0;
            read_cb(pi, real_prop_cb, &rb);
            if (rb.found && rb.buf[0] != '\0') {
                size_t len = strlen(rb.buf);
                if (len >= out_cap) len = out_cap - 1;
                memcpy(out, rb.buf, len);
                out[len] = '\0';
                return 1;
            }
        }
        return 0;
    }

    char tmp[128];
    tmp[0] = '\0';
    int len = orig_system_property_get
        ? orig_system_property_get(name, tmp)
        : __system_property_get(name, tmp);
    if (len <= 0) return 0;

    size_t copy_len = (size_t)len;
    if (copy_len >= sizeof(tmp)) copy_len = sizeof(tmp) - 1;
    if (copy_len >= out_cap) copy_len = out_cap - 1;
    memcpy(out, tmp, copy_len);
    out[copy_len] = '\0';
    return 1;
}

static jstring jni_native_get_2(JNIEnv* env, jclass /*clazz*/, jstring keyJ, jstring defJ) {
    if (!keyJ) {
        return defJ ? defJ : env->NewStringUTF("");
    }
    const char* key_chars = env->GetStringUTFChars(keyJ, nullptr);
    if (!key_chars) {
        return defJ ? defJ : env->NewStringUTF("");
    }

    char key_copy[128];
    size_t klen = strlen(key_chars);
    if (klen >= sizeof(key_copy)) klen = sizeof(key_copy) - 1;
    memcpy(key_copy, key_chars, klen);
    key_copy[klen] = '\0';
    env->ReleaseStringUTFChars(keyJ, key_chars);

    char spoofed[MAX_PROP_VAL_LEN];
    if (lookup_dynamic_prop(key_copy, spoofed, sizeof(spoofed))) {
        return env->NewStringUTF(spoofed);
    }

    char real_val[512];
    if (read_real_system_property(key_copy, real_val, sizeof(real_val))) {
        return env->NewStringUTF(real_val);
    }

    return defJ ? defJ : env->NewStringUTF("");
}

static jstring jni_native_get_1(JNIEnv* env, jclass clazz, jstring keyJ) {
    return jni_native_get_2(env, clazz, keyJ, nullptr);
}

static int hook_java_system_properties(JNIEnv* env) {
    if (g_jni_hooked) return 1;
    if (!env) return 0;

    jclass sysPropsCls = env->FindClass("android/os/SystemProperties");
    if (!sysPropsCls) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return 0;
    }

    int any_registered = 0;

    jmethodID mid2 = env->GetStaticMethodID(
        sysPropsCls,
        "native_get",
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"
    );
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (mid2) {
        JNINativeMethod m2 = {
            const_cast<char*>("native_get"),
            const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"),
            (void*)jni_native_get_2
        };
        if (env->RegisterNatives(sysPropsCls, &m2, 1) == JNI_OK) {
            any_registered = 1;
            LOGD("Registered SystemProperties.native_get(String, String)");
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
        JNINativeMethod m1 = {
            const_cast<char*>("native_get"),
            const_cast<char*>("(Ljava/lang/String;)Ljava/lang/String;"),
            (void*)jni_native_get_1
        };
        if (env->RegisterNatives(sysPropsCls, &m1, 1) == JNI_OK) {
            any_registered = 1;
            LOGD("Registered SystemProperties.native_get(String)");
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    }

    env->DeleteLocalRef(sysPropsCls);
    if (any_registered) {
        g_jni_hooked = 1;
    }
    return any_registered;
}

static int my_system_property_get(const char* name, char* value) {
    if (name && value) {
        char spoofed[MAX_PROP_VAL_LEN];
        if (lookup_dynamic_prop(name, spoofed, sizeof(spoofed))) {
            size_t len = strlen(spoofed);
            if (len > 91) len = 91;
            memcpy(value, spoofed, len);
            value[len] = '\0';
            return (int)len;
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
    WrappedPropCookie* ctx = (WrappedPropCookie*)cookie;
    if (!ctx || !ctx->orig_cb) return;

    char spoofed[MAX_PROP_VAL_LEN];
    if (name && lookup_dynamic_prop(name, spoofed, sizeof(spoofed))) {
        ctx->orig_cb(ctx->orig_cookie, name, spoofed, serial);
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
    if (!pi || !callback) {
        orig_system_property_read_callback(pi, callback, cookie);
        return;
    }
    WrappedPropCookie wrapped;
    wrapped.orig_cb = callback;
    wrapped.orig_cookie = cookie;
    orig_system_property_read_callback(pi, wrapped_prop_callback, &wrapped);
}

static int install_libc_hooks_once() {
    if (g_libc_hooked) return 1;

    void* handle = xdl_open("libc.so", XDL_DEFAULT);
    int hooked = 0;

    void* sym_get = handle ? xdl_dsym(handle, "__system_property_get", nullptr) : nullptr;
    if (!sym_get) sym_get = dlsym(RTLD_DEFAULT, "__system_property_get");
    if (sym_get && DobbyHook(sym_get, (void*)my_system_property_get, (void**)&orig_system_property_get) == 0) {
        hooked = 1;
    }

    void* sym_cb = handle ? xdl_dsym(handle, "__system_property_read_callback", nullptr) : nullptr;
    if (!sym_cb) sym_cb = dlsym(RTLD_DEFAULT, "__system_property_read_callback");
    if (sym_cb && DobbyHook(sym_cb, (void*)my_system_property_read_callback, (void**)&orig_system_property_read_callback) == 0) {
        hooked = 1;
    }

    if (handle) {
        xdl_close(handle);
    }
    if (hooked) {
        g_libc_hooked = 1;
    }
    return hooked;
}

void install_property_get_hook() {
    // Triggered dynamically from NativeSpoofBridge inside guest processes only.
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

    pthread_mutex_lock(&g_props_mutex);
    memset(g_prop_values, 0, sizeof(g_prop_values));
    for (jsize i = 0; i < count; ++i) {
        jstring kObj = (jstring)env->GetObjectArrayElement(keys, i);
        jstring vObj = (jstring)env->GetObjectArrayElement(values, i);
        if (kObj && vObj) {
            const char* kChars = env->GetStringUTFChars(kObj, nullptr);
            const char* vChars = env->GetStringUTFChars(vObj, nullptr);
            if (kChars && vChars && vChars[0] != '\0') {
                int idx = find_allowlisted_index(kChars);
                if (idx >= 0) {
                    size_t vlen = strlen(vChars);
                    if (vlen >= MAX_PROP_VAL_LEN) vlen = MAX_PROP_VAL_LEN - 1;
                    memcpy(g_prop_values[idx], vChars, vlen);
                    g_prop_values[idx][vlen] = '\0';
                    applied++;
                }
            }
            if (kChars) env->ReleaseStringUTFChars(kObj, kChars);
            if (vChars) env->ReleaseStringUTFChars(vObj, vChars);
        }
        if (kObj) env->DeleteLocalRef(kObj);
        if (vObj) env->DeleteLocalRef(vObj);
    }
    if (applied > 0) {
        g_spoof_active = 1;
    }
    pthread_mutex_unlock(&g_props_mutex);

    int jni_ok = hook_java_system_properties(env);
    int libc_ok = install_libc_hooks_once();

    LOGD("applyNativeProps: count=%d jni=%d libc=%d", applied, jni_ok, libc_ok);
    return (jni_ok ? 1000 : 0) + (libc_ok ? 100 : 0) + applied;
}
