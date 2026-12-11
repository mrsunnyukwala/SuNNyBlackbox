package top.niunaijun.blackbox.fake.service;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.IBinder;
import android.os.LocaleList;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

@SuppressLint("NewApi")
public class ILocaleManagerProxy extends BinderInvocationStub {
    public static final String TAG = "ILocaleManagerProxy";
    private static final String SERVICE_NAME = "locale";
    private static final Map<String, LocaleList> sAppLocales = new ConcurrentHashMap<>();

    public ILocaleManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
        if (binder == null) {
            return null;
        }
        try {
            Class<?> stubClass = Class.forName("android.app.ILocaleManager$Stub");
            Method asInterfaceMethod = stubClass.getMethod("asInterface", IBinder.class);
            return asInterfaceMethod.invoke(null, binder);
        } catch (Throwable e) {
            Slog.w(TAG, "Failed to get ILocaleManager interface: " + e.getMessage());
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, "SecurityException bypassed in " + method.getName() + ": " + e.getMessage());
            return getSafeDefault(method);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "Wrapped SecurityException bypassed in " + method.getName() + ": " + cause.getMessage());
                return getSafeDefault(method);
            }
            throw cause != null ? cause : e;
        }
    }

    private static Object getSafeDefault(Method method) {
        Class<?> rt = method.getReturnType();
        if (rt == LocaleList.class && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return LocaleList.getEmptyLocaleList();
        }
        if (rt == boolean.class || rt == Boolean.class) {
            return false;
        }
        if (rt == int.class || rt == Integer.class) {
            return 0;
        }
        if (rt == long.class || rt == Long.class) {
            return 0L;
        }
        return null;
    }

    @ProxyMethod("setApplicationLocales")
    public static class SetApplicationLocales extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                String pkg = (args != null && args.length > 0 && args[0] instanceof String)
                        ? (String) args[0] : null;
                LocaleList locales = null;
                if (args != null) {
                    for (Object arg : args) {
                        if (arg instanceof LocaleList) {
                            locales = (LocaleList) arg;
                            break;
                        }
                    }
                }
                if (pkg != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    if (locales != null) {
                        sAppLocales.put(pkg, locales);
                    } else {
                        sAppLocales.remove(pkg);
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    @ProxyMethod("getApplicationLocales")
    public static class GetApplicationLocales extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String pkg = (args != null && args.length > 0 && args[0] instanceof String)
                    ? (String) args[0] : null;
            if (pkg != null && sAppLocales.containsKey(pkg)) {
                return sAppLocales.get(pkg);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                return LocaleList.getEmptyLocaleList();
            }
            return null;
        }
    }

    @ProxyMethod("setOverrideLocaleConfig")
    public static class SetOverrideLocaleConfig extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }

    @ProxyMethod("getOverrideLocaleConfig")
    public static class GetOverrideLocaleConfig extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }
}
