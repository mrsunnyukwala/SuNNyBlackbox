#include <sys/system_properties.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdio>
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
using PropFindFn = const prop_info* (*)(const char*);
using PropReadFn = int (*)(const prop_info*, char*, char*);
using PropReadCallback = void (*)(void*, const char*, const char*, uint32_t);
using PropReadCallbackFn = void (*)(const prop_info*, PropReadCallback, void*);

static PropGetFn orig_system_property_get = nullptr;
static PropFindFn orig_system_property_find = nullptr;
static PropReadFn orig_system_property_read = nullptr;
static PropReadCallbackFn orig_system_property_read_callback = nullptr;

// Safe identity + SIM/Carrier + Samsung CSC/RIL properties ONLY.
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

static constexpr int K_ALLOWED_COUNT =
    static_cast<int>(sizeof(kAllowed) / sizeof(kAllowed[0]));

struct FakePropSlot {
    uint32_t serial;
    char value[92];
    char name[64];
};

static FakePropSlot g_fake_slots[K_ALLOWED_COUNT];
static char g_cfg_path[256] = {0};
static std::atomic<bool> g_cfg_loaded{false};
static std::mutex g_props_mutex;
static std::unordered_map<std::string, std::string> g_dynamic_props;
static thread_local bool g_in_hook = false;

static int find_allowlisted_index(const char* name) {
    if (!name || name[0] == '\0') return -1;
    for (int i = 0; i < K_ALLOWED_COUNT; ++i) {
        if (strcmp(name, kAllowed[i]) == 0) {
            return i;
        }
    }
    return -1;
}

static int fake_slot_index_from_ptr(const prop_info* pi) {
    if (!pi) return -1;
    uintptr_t addr = reinterpret_cast<uintptr_t>(pi);
    uintptr_t base = reinterpret_cast<uintptr_t>(&g_fake_slots[0]);
    uintptr_t end = reinterpret_cast<uintptr_t>(&g_fake_slots[K_ALLOWED_COUNT]);
    if (addr >= base && addr < end && ((addr - base) % sizeof(FakePropSlot) == 0)) {
        return static_cast<int>((addr - base) / sizeof(FakePropSlot));
    }
    return -1;
}

static bool is_guest_virtual_process(char* out_host_pkg, size_t pkg_cap) {
    unsigned int app_id = static_cast<unsigned int>(getuid()) % 100000U;
    if (app_id >= 99000U) {
        return false;
    }

    FILE* f = fopen("/proc/self/cmdline", "r");
    if (!f) return false;

    char cmdline[256] = {0};
    size_t n = fread(cmdline, 1, sizeof(cmdline) - 1, f);
    fclose(f);
    if (n == 0) return false;
    cmdline[n] = '\0';

    const char* colon = strchr(cmdline, ':');
    if (!colon) return false;

    const char* suffix = colon + 1;
    if (suffix[0] == '\0' ||
        strcmp(suffix, "black") == 0 ||
        strcmp(suffix, "isolated_child") == 0) {
        return false;
    }

    size_t pkg_len = static_cast<size_t>(colon - cmdline);
    if (pkg_len == 0 || pkg_len >= pkg_cap) {
        return false;
    }
    memcpy(out_host_pkg, cmdline, pkg_len);
    out_host_pkg[pkg_len] = '\0';
    return true;
}

static void ensure_dynamic_props_loaded() {
    if (g_cfg_loaded.load(std::memory_order_acquire)) {
        return;
    }
    if (g_cfg_path[0] == '\0') {
        return;
    }

    struct stat st{};
    if (stat(g_cfg_path, &st) != 0 || st.st_size <= 0) {
        return;
    }

    std::lock_guard<std::mutex> lock(g_props_mutex);
    if (g_cfg_loaded.load(std::memory_order_relaxed)) {
        return;
    }

    FILE* f = fopen(g_cfg_path, "r");
    if (!f) return;

    char line[512];
    while (fgets(line, sizeof(line), f)) {
        size_t len = strlen(line);
        while (len > 0 && (line[len - 1] == '\n' || line[len - 1] == '\r')) {
            line[--len] = '\0';
        }
        char* eq = strchr(line, '=');
        if (!eq) continue;
        *eq = '\0';
        const char* key = line;
        const char* val = eq + 1;
        if (val[0] == '\0') continue;
        if (find_allowlisted_index(key) >= 0) {
            g_dynamic_props[std::string(key)] = std::string(val);
        }
    }
    fclose(f);

    g_cfg_loaded.store(true, std::memory_order_release);
    LOGD("Loaded %zu dynamic safe props from %s", g_dynamic_props.size(), g_cfg_path);
}

static bool lookup_dynamic_prop(const char* name, std::string& out_value) {
    if (g_in_hook || find_allowlisted_index(name) < 0) {
        return false;
    }
    g_in_hook = true;
    ensure_dynamic_props_loaded();
    bool found = false;
    if (g_cfg_loaded.load(std::memory_order_acquire)) {
        std::lock_guard<std::mutex> lock(g_props_mutex);
        auto it = g_dynamic_props.find(name);
        if (it != g_dynamic_props.end() && !it->second.empty()) {
            out_value = it->second;
            found = true;
        }
    }
    g_in_hook = false;
    return found;
}

static int copy_prop_string(char* dst, size_t max_len, const std::string& src) {
    if (!dst || max_len == 0) return 0;
    size_t copy_len = src.size() < max_len ? src.size() : max_len;
    memcpy(dst, src.data(), copy_len);
    dst[copy_len] = '\0';
    return static_cast<int>(copy_len);
}

static int my_system_property_get(const char* name, char* value) {
    if (name && value) {
        std::string spoofed;
        if (lookup_dynamic_prop(name, spoofed)) {
            return copy_prop_string(value, 91, spoofed);
        }
    }
    if (orig_system_property_get) {
        return orig_system_property_get(name, value);
    }
    if (value) {
        value[0] = '\0';
    }
    return 0;
}

static const prop_info* my_system_property_find(const char* name) {
    const prop_info* orig = orig_system_property_find ? orig_system_property_find(name) : nullptr;
    if (orig != nullptr) {
        return orig;
    }
    if (!name || g_in_hook) {
        return nullptr;
    }
    int idx = find_allowlisted_index(name);
    if (idx < 0) {
        return nullptr;
    }
    std::string spoofed;
    if (!lookup_dynamic_prop(name, spoofed)) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_props_mutex);
    g_fake_slots[idx].serial = 1;
    copy_prop_string(g_fake_slots[idx].value, sizeof(g_fake_slots[idx].value) - 1, spoofed);
    copy_prop_string(g_fake_slots[idx].name, sizeof(g_fake_slots[idx].name) - 1, std::string(kAllowed[idx]));
    return reinterpret_cast<const prop_info*>(&g_fake_slots[idx]);
}

static int my_system_property_read(const prop_info* pi, char* name_out, char* value_out) {
    int fake_idx = fake_slot_index_from_ptr(pi);
    if (fake_idx >= 0) {
        std::string spoofed;
        if (lookup_dynamic_prop(kAllowed[fake_idx], spoofed)) {
            if (name_out) {
                copy_prop_string(name_out, 31, std::string(kAllowed[fake_idx]));
            }
            return copy_prop_string(value_out, 91, spoofed);
        }
        if (value_out) value_out[0] = '\0';
        return 0;
    }
    int len = orig_system_property_read ? orig_system_property_read(pi, name_out, value_out) : 0;
    if (name_out && value_out) {
        std::string spoofed;
        if (lookup_dynamic_prop(name_out, spoofed)) {
            return copy_prop_string(value_out, 91, spoofed);
        }
    }
    return len;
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
    if (!pi || !callback) {
        if (orig_system_property_read_callback) {
            orig_system_property_read_callback(pi, callback, cookie);
        }
        return;
    }

    int fake_idx = fake_slot_index_from_ptr(pi);
    if (fake_idx >= 0) {
        std::string spoofed;
        if (lookup_dynamic_prop(kAllowed[fake_idx], spoofed)) {
            callback(cookie, kAllowed[fake_idx], spoofed.c_str(), 1);
        } else {
            callback(cookie, kAllowed[fake_idx], "", 1);
        }
        return;
    }

    if (!orig_system_property_read_callback) return;
    if (g_in_hook) {
        orig_system_property_read_callback(pi, callback, cookie);
        return;
    }
    WrappedPropCookie wrapped{callback, cookie};
    orig_system_property_read_callback(pi, wrapped_prop_callback, &wrapped);
}

static void* resolve_libc_symbol(void* handle, const char* name) {
    void* sym = xdl_sym(handle, name, nullptr);
    if (!sym) {
        sym = xdl_dsym(handle, name, nullptr);
    }
    return sym;
}

static void install_property_hooks_for_guest() {
    void* handle = xdl_open("libc.so", XDL_DEFAULT);
    if (!handle) {
        LOGD("xdl_open libc.so failed");
        return;
    }

    void* sym_get = resolve_libc_symbol(handle, "__system_property_get");
    if (sym_get) {
        DobbyHook(sym_get, (void*)my_system_property_get, (void**)&orig_system_property_get);
    }

    void* sym_find = resolve_libc_symbol(handle, "__system_property_find");
    if (sym_find) {
        DobbyHook(sym_find, (void*)my_system_property_find, (void**)&orig_system_property_find);
    }

    void* sym_read = resolve_libc_symbol(handle, "__system_property_read");
    if (sym_read) {
        DobbyHook(sym_read, (void*)my_system_property_read, (void**)&orig_system_property_read);
    }

    void* sym_cb = resolve_libc_symbol(handle, "__system_property_read_callback");
    if (sym_cb) {
        DobbyHook(sym_cb, (void*)my_system_property_read_callback, (void**)&orig_system_property_read_callback);
    }

    xdl_close(handle);
}

__attribute__((constructor)) void init_virtual_spoof() {
    char host_pkg[128] = {0};
    if (!is_guest_virtual_process(host_pkg, sizeof(host_pkg))) {
        return;
    }

    int android_user = static_cast<int>(getuid() / 100000);
    snprintf(
        g_cfg_path,
        sizeof(g_cfg_path),
        "/data/user/%d/%s/files/sunny_native_props_%d.cfg",
        android_user,
        host_pkg,
        static_cast<int>(getpid())
    );

    install_property_hooks_for_guest();
    LOGD("Dynamic safe native spoof (device + SIM + CSC) armed for guest pid=%d", static_cast<int>(getpid()));
}
