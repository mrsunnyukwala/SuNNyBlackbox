package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.app.ActivityManager;
import android.app.Application;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import black.android.app.BRActivityManagerNative;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRLoadedApkReceiverDispatcher;
import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;

@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

    private static final Object ISOLATED_NOT_HANDLED = new Object();
    private static final String EXTRA_ISO_PKG = "__sunny_iso_pkg";
    private static final String EXTRA_ISO_CLS = "__sunny_iso_cls";
    private static final String EXTRA_ISO_SOURCE_DIR = "__sunny_iso_source_dir";
    private static final String EXTRA_ISO_SPLIT_DIRS = "__sunny_iso_split_dirs";
    private static final String EXTRA_ISO_NATIVE_DIR = "__sunny_iso_native_dir";
    private static final String EXTRA_ISO_SHARED_LIBS = "__sunny_iso_shared_libs";
    private static final String EXTRA_ISO_INSTANCE = "__sunny_iso_instance";
    private static final Pattern ZIP_APK_PATTERN = Pattern.compile("\"([^\"]+\\.apk)\"");

    @Override
    protected Object getWho() {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        return BRSingleton.get(iActivityManager).get();
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Object iActivityManager = null;
        if (BuildCompat.isOreo()) {
            iActivityManager = BRActivityManagerOreo.get().IActivityManagerSingleton();
        } else if (BuildCompat.isL()) {
            iActivityManager = BRActivityManagerNative.get().gDefault();
        }
        BRSingleton.get(iActivityManager)._set_mInstance(proxy);
    }

    @Override
    public boolean isBadEnv() {
        return getProxyInvocation() != getWho();
    }

    @Override
    protected void onBindMethod() {
        super.onBindMethod();
        addMethodHook(new PkgMethodProxy("getAppStartMode"));
        addMethodHook(new PkgMethodProxy("setAppLockedVerifying"));
        addMethodHook(new PkgMethodProxy("reportJunkFromApp"));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, "ActivityManager invoke: SecurityException in " + method.getName() + ", returning safe default", e);
            return getSafeDefaultValue(method);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "ActivityManager invoke: Wrapped SecurityException in " + method.getName() + ", returning safe default", cause);
                return getSafeDefaultValue(method);
            }
            throw cause != null ? cause : e;
        }
    }

    private static Object getSafeDefaultValue(Method method) {
        Class<?> returnType = method.getReturnType();
        if (returnType == void.class || returnType == Void.class) {
            return null;
        }
        if (returnType == boolean.class || returnType == Boolean.class) {
            String name = method.getName();
            return name.startsWith("stop") || name.startsWith("unbind");
        }
        if (returnType == int.class || returnType == Integer.class) {
            return 0;
        }
        if (returnType == long.class || returnType == Long.class) {
            return 0L;
        }
        if (returnType == float.class || returnType == Float.class) {
            return 0f;
        }
        if (returnType == double.class || returnType == Double.class) {
            return 0d;
        }
        if (returnType == short.class || returnType == Short.class) {
            return (short) 0;
        }
        if (returnType == byte.class || returnType == Byte.class) {
            return (byte) 0;
        }
        return null;
    }

    private static void fixLastUserIdArg(Object[] args) {
        if (args != null && args.length > 0 && args[args.length - 1] instanceof Integer) {
            args[args.length - 1] = BlackBoxCore.getHostUserId();
        }
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            int userIndex = getUserIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                String authStr = (String) auth;
                if (ProxyManifest.isProxy(authStr)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                boolean isSystemHostProvider = authStr.equals("settings")
                        || authStr.equals("media")
                        || authStr.equals("telephony")
                        || authStr.equals("com.huawei.android.launcher.settings")
                        || authStr.equals("com.hihonor.android.launcher.settings");

                if (isSystemHostProvider) {
                    if (userIndex < args.length && args[userIndex] instanceof Integer) {
                        args[userIndex] = BlackBoxCore.getHostUserId();
                    }
                    content = method.invoke(who, args);
                    ContentProviderDelegate.update(content, authStr);
                    return content;
                }

                ProviderInfo providerInfo = BlackBoxCore.getBPackageManager()
                        .resolveContentProvider(
                                authStr, GET_META_DATA, BActivityThread.getUserId());

                if (providerInfo == null) {
                    if (authStr.contains("com.google.android.gms")
                            || authStr.contains("com.android.vending")
                            || authStr.contains("com.google.android.gsf")) {
                        if (userIndex < args.length && args[userIndex] instanceof Integer) {
                            args[userIndex] = BlackBoxCore.getHostUserId();
                        }
                        try {
                            content = method.invoke(who, args);
                            if (content != null) {
                                ContentProviderDelegate.update(content, authStr);
                            }
                            return content;
                        } catch (Throwable ignored) {
                            return null;
                        }
                    }
                    return null;
                }

                IBinder providerBinder = null;
                if (BActivityThread.getAppPid() != -1) {
                    AppConfig appConfig = BlackBoxCore.getBActivityManager()
                            .initProcess(
                                    providerInfo.packageName,
                                    providerInfo.processName,
                                    BActivityThread.getUserId());
                    if (appConfig == null) {
                        return null;
                    }
                    if (appConfig.bpid != BActivityThread.getAppPid()) {
                        providerBinder = BlackBoxCore.getBActivityManager()
                                .acquireContentProviderClient(providerInfo);
                    }
                    args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                    if (userIndex < args.length && args[userIndex] instanceof Integer) {
                        args[userIndex] = BlackBoxCore.getHostUserId();
                    }
                }
                if (providerBinder == null) {
                    return null;
                }

                content = method.invoke(who, args);
                if (content != null) {
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName));
                }
                return content;
            }
            if (userIndex < args.length && args[userIndex] instanceof Integer) {
                args[userIndex] = BlackBoxCore.getHostUserId();
            }
            return method.invoke(who, args);
        }

        protected int getAuthIndex() {
            if (BuildCompat.isQ()) {
                return 2;
            } else {
                return 1;
            }
        }

        protected int getUserIndex() {
            return getAuthIndex() + 1;
        }
    }

    @ProxyMethod("startService")
    public static class StartService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = (Intent) args[1];
            String resolvedType = (String) args[2];
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, BActivityThread.getUserId());
            if (resolveInfo == null) {
                MethodParameterUtils.replaceFirstAppPkg(args);
                fixLastUserIdArg(args);
                return method.invoke(who, args);
            }

            int requireForegroundIndex = getRequireForeground();
            boolean requireForeground = false;
            if (requireForegroundIndex != -1) {
                requireForeground = (boolean) args[requireForegroundIndex];
            }
            return BlackBoxCore.getBActivityManager().startService(intent, resolvedType, requireForeground, BActivityThread.getUserId());
        }

        public int getRequireForeground() {
            if (BuildCompat.isOreo()) {
                return 3;
            }
            return -1;
        }
    }

    @ProxyMethod("stopService")
    public static class StopService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Intent intent = (Intent) args[1];
                String resolvedType = (String) args[2];

                if (intent != null && intent.getComponent() != null) {
                    String servicePackage = intent.getComponent().getPackageName();
                    String currentPackage = BActivityThread.getAppPackageName();

                    if (currentPackage != null && !servicePackage.equals(currentPackage)) {
                        Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                servicePackage + " (current: " + currentPackage + "), returning 0");
                        return 0;
                    }
                }

                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught, returning 0", e);
                return 0;
            } catch (Exception e) {
                Slog.e(TAG, "StopService: Error stopping service", e);
                return 0;
            }
        }
    }

    @ProxyMethod("stopServiceToken")
    public static class StopServiceToken extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                ComponentName componentName = (ComponentName) args[0];
                IBinder token = (IBinder) args[1];

                if (componentName != null) {
                    String servicePackage = componentName.getPackageName();
                    String currentPackage = BActivityThread.getAppPackageName();

                    if (currentPackage != null && !servicePackage.equals(currentPackage)) {
                        Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                servicePackage + " (current: " + currentPackage + "), returning true");
                        return true;
                    }
                }

                BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, BActivityThread.getUserId());
                return true;
            } catch (SecurityException e) {
                Slog.w(TAG, "StopServiceToken: SecurityException caught, returning true", e);
                return true;
            } catch (Exception e) {
                Slog.e(TAG, "StopServiceToken: Error stopping service token", e);
                return true;
            }
        }
    }

    @ProxyMethod("setActivityLocusContext")
    public static class SetActivityLocusContext extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                if (args != null && args.length >= 2) {
                    String targetPackage = (String) args[1];
                    String currentPackage = BActivityThread.getAppPackageName();

                    if (targetPackage != null && !targetPackage.equals(currentPackage)) {
                        Slog.w(TAG, "SetActivityLocusContext: Attempting to set locus context for different package: " +
                                targetPackage + " (current: " + currentPackage + "), returning success");
                        return null;
                    }
                }

                return method.invoke(who, args);
            } catch (SecurityException e) {
                Slog.w(TAG, "SetActivityLocusContext: SecurityException caught, returning success", e);
                return null;
            } catch (Exception e) {
                Slog.e(TAG, "SetActivityLocusContext: Error setting locus context", e);
                return null;
            }
        }
    }

    private static void clearExternalServiceFlag(Object[] args, int flagsIndex) {
        if (flagsIndex < 0 || flagsIndex >= args.length) return;
        Object rawFlags = args[flagsIndex];
        if (rawFlags instanceof Integer) {
            args[flagsIndex] = ((Integer) rawFlags) & ~Context.BIND_EXTERNAL_SERVICE;
        } else if (rawFlags instanceof Long) {
            long extMask = 0x80000000L | 0x4000000000000000L;
            args[flagsIndex] = ((Long) rawFlags) & ~extMask;
        }
    }

    private static Object tryRouteIsolatedService(Object who, Method method, Object[] args) throws Throwable {
        if (!BuildCompat.isQ() || !BlackBoxCore.get().isBlackProcess()) {
            return ISOLATED_NOT_HANDLED;
        }
        if (args == null) {
            return ISOLATED_NOT_HANDLED;
        }

        Class<?>[] params = method.getParameterTypes();
        int intentIdx = -1;
        int connIdx = -1;
        for (int i = 0; i < params.length; i++) {
            if (intentIdx < 0 && params[i] == Intent.class) {
                intentIdx = i;
            } else if (connIdx < 0 && "android.app.IServiceConnection".equals(params[i].getName())) {
                connIdx = i;
            }
        }
        if (intentIdx < 0 || connIdx < 0) {
            return ISOLATED_NOT_HANDLED;
        }

        int instanceNameIdx = -1;
        int callingPkgIdx = -1;
        for (int i = connIdx + 1; i < params.length; i++) {
            if (params[i] == String.class) {
                if (instanceNameIdx < 0) {
                    instanceNameIdx = i;
                } else {
                    callingPkgIdx = i;
                    break;
                }
            }
        }
        if (instanceNameIdx < 0 || callingPkgIdx < 0 || args.length <= callingPkgIdx) {
            return ISOLATED_NOT_HANDLED;
        }

        String instanceName = (args[instanceNameIdx] instanceof String) ? (String) args[instanceNameIdx] : null;
        if (instanceName == null || instanceName.isEmpty()) {
            return ISOLATED_NOT_HANDLED;
        }

        Intent origIntent = (args[intentIdx] instanceof Intent) ? (Intent) args[intentIdx] : null;
        if (origIntent == null) {
            return ISOLATED_NOT_HANDLED;
        }

        String hostPkg = BlackBoxCore.getHostPkg();
        ComponentName targetComp = origIntent.getComponent();
        if (targetComp == null) {
            String resolvedType = (intentIdx + 1 < args.length && args[intentIdx + 1] instanceof String)
                    ? (String) args[intentIdx + 1] : null;
            ResolveInfo ri = BlackBoxCore.getBPackageManager().resolveService(
                    origIntent, 0, resolvedType, BActivityThread.getUserId());
            if (ri != null && ri.serviceInfo != null) {
                targetComp = new ComponentName(ri.serviceInfo.packageName, ri.serviceInfo.name);
            }
        }
        if (targetComp == null) {
            return ISOLATED_NOT_HANDLED;
        }

        String targetPkg = targetComp.getPackageName();
        String targetCls = targetComp.getClassName();
        if (targetPkg == null || targetCls == null || targetPkg.equals(hostPkg)) {
            return ISOLATED_NOT_HANDLED;
        }

        int flagsIdx = -1;
        for (int i = connIdx + 1; i < instanceNameIdx; i++) {
            if (params[i] == int.class || params[i] == long.class) {
                flagsIdx = i;
                break;
            }
        }

        String sourceDir = null;
        String nativeDir = null;
        Set<String> splitSet = new LinkedHashSet<>();
        Set<String> sharedLibSet = new LinkedHashSet<>();

        Application currentApp = BActivityThread.getApplication();
        if (currentApp != null && targetPkg.equals(currentApp.getPackageName())) {
            ApplicationInfo ai = currentApp.getApplicationInfo();
            if (ai != null) {
                sourceDir = ai.sourceDir;
                nativeDir = ai.nativeLibraryDir;
                addPaths(splitSet, ai.splitSourceDirs);
                addPaths(sharedLibSet, ai.sharedLibraryFiles);
            }
            extractTrichromeFromClassLoader(currentApp.getClassLoader(), sharedLibSet);
        }

        try {
            ApplicationInfo bpmInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(
                    targetPkg,
                    PackageManager.GET_SHARED_LIBRARY_FILES | GET_META_DATA,
                    BActivityThread.getUserId());
            if (bpmInfo != null) {
                if (sourceDir == null || sourceDir.isEmpty()) sourceDir = bpmInfo.sourceDir;
                if (nativeDir == null || nativeDir.isEmpty()) nativeDir = bpmInfo.nativeLibraryDir;
                addPaths(splitSet, bpmInfo.splitSourceDirs);
                addPaths(sharedLibSet, bpmInfo.sharedLibraryFiles);
            }
        } catch (Throwable ignored) {
        }

        try {
            ApplicationInfo hostPmInfo = BlackBoxCore.getContext().getPackageManager()
                    .getApplicationInfo(targetPkg, PackageManager.GET_SHARED_LIBRARY_FILES);
            if (hostPmInfo != null) {
                if (sourceDir == null || sourceDir.isEmpty()) sourceDir = hostPmInfo.sourceDir;
                if (nativeDir == null || nativeDir.isEmpty()) nativeDir = hostPmInfo.nativeLibraryDir;
                addPaths(splitSet, hostPmInfo.splitSourceDirs);
                addPaths(sharedLibSet, hostPmInfo.sharedLibraryFiles);
            }
        } catch (Throwable ignored) {
        }

        if (sourceDir == null || sourceDir.isEmpty()) {
            Slog.w(TAG, "IsolatedRoute skipped: no sourceDir for " + targetPkg);
            return ISOLATED_NOT_HANDLED;
        }

        Intent proxyIntent = new Intent(origIntent);
        proxyIntent.setComponent(new ComponentName(hostPkg, hostPkg + ".virtual.IsolatedChildProxyService"));
        proxyIntent.putExtra(EXTRA_ISO_PKG, targetPkg);
        proxyIntent.putExtra(EXTRA_ISO_CLS, targetCls);
        proxyIntent.putExtra(EXTRA_ISO_SOURCE_DIR, sourceDir);
        proxyIntent.putExtra(EXTRA_ISO_SPLIT_DIRS, splitSet.toArray(new String[0]));
        proxyIntent.putExtra(EXTRA_ISO_NATIVE_DIR, nativeDir != null ? nativeDir : "");
        proxyIntent.putExtra(EXTRA_ISO_SHARED_LIBS, sharedLibSet.toArray(new String[0]));
        proxyIntent.putExtra(EXTRA_ISO_INSTANCE, instanceName);

        Object[] patchedArgs = args.clone();
        patchedArgs[intentIdx] = proxyIntent;
        patchedArgs[callingPkgIdx] = hostPkg;
        clearExternalServiceFlag(patchedArgs, flagsIdx);
        fixLastUserIdArg(patchedArgs);

        Slog.i(TAG, "IsolatedRoute: " + targetPkg + "/" + targetCls
                + " inst=" + instanceName
                + " splits=" + splitSet.size()
                + " sharedLibs=" + sharedLibSet.size());
        return method.invoke(who, patchedArgs);
    }

    private static void addPaths(Set<String> target, String[] paths) {
        if (paths == null) return;
        for (String p : paths) {
            if (p != null && !p.isEmpty()) {
                target.add(p);
            }
        }
    }

    private static void extractTrichromeFromClassLoader(ClassLoader cl, Set<String> sharedLibSet) {
        if (cl == null) return;
        try {
            String desc = cl.toString();
            Matcher m = ZIP_APK_PATTERN.matcher(desc);
            while (m.find()) {
                String path = m.group(1);
                if (path != null && (path.contains("trichrome") || path.contains("webview"))) {
                    sharedLibSet.add(path);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args, int callingPackageIndex) throws Throwable {
        try {
            Intent intent = (Intent) args[2];
            String resolvedType = (String) args[3];
            IServiceConnection connection = (IServiceConnection) args[4];

            if (intent == null) {
                Slog.w(TAG, "BindServiceCommon: Intent is null, proceeding with original call");
                fixLastUserIdArg(args);
                return method.invoke(who, args);
            }

            int userId = intent.getIntExtra("_B_|_UserId", -1);
            userId = userId == -1 ? BActivityThread.getUserId() : userId;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, userId);
            if (resolveInfo != null || AppSystemEnv.isOpenPackage(intent.getComponent())) {
                Intent proxyIntent = BlackBoxCore.getBActivityManager().bindService(intent,
                        connection == null ? null : connection.asBinder(),
                        resolvedType,
                        userId);
                if (connection != null) {
                    if (intent.getComponent() == null && resolveInfo != null) {
                        intent.setComponent(new ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name));
                    }
                    IServiceConnection proxy = ServiceConnectionDelegate.createProxy(connection, intent);
                    args[4] = proxy;

                    WeakReference<?> weakReference = BRLoadedApkServiceDispatcherInnerConnection.get(connection).mDispatcher();
                    if (weakReference != null) {
                        BRLoadedApkServiceDispatcher.get(weakReference.get())._set_mConnection(proxy);
                    }
                }

                if (proxyIntent != null && proxyIntent.getComponent() != null &&
                        proxyIntent.getComponent().getPackageName().equals(BlackBoxCore.getHostPkg())) {
                    int flagsIndex = getFlagsIndex(args);
                    clearExternalServiceFlag(args, flagsIndex);
                }
                if (callingPackageIndex >= 0 && callingPackageIndex < args.length && args[callingPackageIndex] instanceof String) {
                    args[callingPackageIndex] = BlackBoxCore.getHostPkg();
                }
                fixLastUserIdArg(args);

                if (proxyIntent != null) {
                    args[2] = proxyIntent;
                    return method.invoke(who, args);
                }
            }
            if (callingPackageIndex >= 0 && callingPackageIndex < args.length && args[callingPackageIndex] instanceof String) {
                args[callingPackageIndex] = BlackBoxCore.getHostPkg();
            }
            fixLastUserIdArg(args);
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SecurityException) {
                Slog.w(TAG, "BindServiceCommon: SecurityException bypassed", cause);
                return 0;
            }
            throw cause != null ? cause : e;
        } catch (SecurityException e) {
            Slog.w(TAG, "BindServiceCommon: SecurityException bypassed", e);
            return 0;
        } catch (Exception e) {
            Slog.e(TAG, "BindServiceCommon: Unexpected error", e);
            fixLastUserIdArg(args);
            return method.invoke(who, args);
        }
    }

    private static int getFlagsIndex(Object[] args) {
        for (int i = 5; i < args.length; i++) {
            Object arg = args[i];
            if (arg instanceof Integer || arg instanceof Long) {
                return i;
            }
        }
        return -1;
    }

    @ProxyMethod("bindService")
    public static class BindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who, method, args, 6);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("bindServiceInstance")
    public static class bindServiceInstance extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object isoResult = tryRouteIsolatedService(who, method, args);
            if (isoResult != ISOLATED_NOT_HANDLED) {
                return isoResult;
            }
            return BindServiceCommon(who, method, args, 7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("bindIsolatedService")
    public static class BindIsolatedService extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object isoResult = tryRouteIsolatedService(who, method, args);
            if (isoResult != ISOLATED_NOT_HANDLED) {
                return isoResult;
            }
            if (args != null && args.length > 6) {
                args[6] = null;
            }
            return BindServiceCommon(who, method, args, 7);
        }

        @Override
        protected boolean isEnable() {
            return BlackBoxCore.get().isBlackProcess() || BlackBoxCore.get().isServerProcess();
        }
    }

    @ProxyMethod("unbindService")
    public static class UnbindService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IServiceConnection iServiceConnection = (IServiceConnection) args[0];
            if (iServiceConnection == null) {
                return method.invoke(who, args);
            }
            BlackBoxCore.getBActivityManager().unbindService(iServiceConnection.asBinder(), BActivityThread.getUserId());
            ServiceConnectionDelegate delegate = ServiceConnectionDelegate.getDelegate(iServiceConnection.asBinder());
            if (delegate != null) {
                args[0] = delegate;
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getRunningAppProcesses")
    public static class GetRunningAppProcesses extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningAppProcessInfo runningAppProcesses = BActivityManager.get().getRunningAppProcesses(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningAppProcesses == null) {
                return new ArrayList<>();
            }
            return runningAppProcesses.mAppProcessInfoList;
        }
    }

    @ProxyMethod("getServices")
    public static class GetServices extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            RunningServiceInfo runningServices = BActivityManager.get().getRunningServices(BActivityThread.getAppPackageName(), BActivityThread.getUserId());
            if (runningServices == null) {
                return new ArrayList<>();
            }
            return runningServices.mRunningServiceInfoList;
        }
    }

    @ProxyMethod("getIntentSender")
    public static class GetIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int type = (int) args[0];
            Intent[] intents = (Intent[]) args[getIntentsIndex(args)];
            MethodParameterUtils.replaceFirstAppPkg(args);
            fixLastUserIdArg(args);

            for (int i = 0; i < intents.length; i++) {
                Intent intent = intents[i];
                switch (type) {
                    case ActivityManagerCompat.INTENT_SENDER_ACTIVITY:
                        Intent shadow = new Intent();
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                        ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());
                        intents[i] = shadow;
                        break;
                }
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                String[] packagesForUid = BPackageManager.get().getPackagesForUid(BActivityThread.getCallingBUid());
                if (packagesForUid.length < 1) {
                    packagesForUid = new String[]{BlackBoxCore.getHostPkg()};
                }
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), packagesForUid[0], BActivityThread.getCallingBUid());
            }
            return invoke;
        }

        private int getIntentsIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent[]) {
                    return i;
                }
            }
            if (BuildCompat.isR()) {
                return 6;
            } else {
                return 5;
            }
        }
    }

    @ProxyMethod("getPackageForIntentSender")
    public static class getPackageForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getPackageForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getUidForIntentSender")
    public static class getUidForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            IInterface invoke = (IInterface) args[0];
            return BlackBoxCore.getBActivityManager().getUidForIntentSender(invoke.asBinder());
        }
    }

    @ProxyMethod("getIntentSenderWithSourceToken")
    public static class GetIntentSenderWithSourceToken extends GetIntentSender {
    }

    @ProxyMethod("getIntentSenderWithFeature")
    public static class GetIntentSenderWithFeature extends GetIntentSender {
    }

    @ProxyMethod("broadcastIntentWithFeature")
    public static class BroadcastIntentWithFeature extends BroadcastIntent {
    }

    @ProxyMethod("broadcastIntent")
    public static class BroadcastIntent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int intentIndex = getIntentIndex(args);
            Intent intent = (Intent) args[intentIndex];
            String resolvedType = (String) args[intentIndex + 1];
            Intent proxyIntent = BlackBoxCore.getBActivityManager().sendBroadcast(intent, resolvedType, BActivityThread.getUserId());
            if (proxyIntent != null) {
                Application app = BActivityThread.getApplication();
                if (app != null) {
                    proxyIntent.setExtrasClassLoader(app.getClassLoader());
                }
                ProxyBroadcastRecord.saveStub(proxyIntent, intent, BActivityThread.getUserId());
                args[intentIndex] = proxyIntent;
            }

            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }

            // Fix userId = -1 (UserHandle.ALL) or virtual userId so GMS broadcast doesn't throw SecurityException
            fixLastUserIdArg(args);

            try {
                return method.invoke(who, args);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof SecurityException) {
                    Slog.w(TAG, "BroadcastIntent: SecurityException bypassed for " + intent, cause);
                    return 0;
                }
                throw cause != null ? cause : e;
            } catch (SecurityException e) {
                Slog.w(TAG, "BroadcastIntent: SecurityException bypassed for " + intent, e);
                return 0;
            }
        }

        int getIntentIndex(Object[] args) {
            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof Intent) {
                    return i;
                }
            }
            return 1;
        }
    }

    @ProxyMethod("unregisterReceiver")
    public static class unregisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishReceiver")
    public static class finishReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("publishService")
    public static class PublishService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("peekService")
    public static class PeekService extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastAppPkg(args);
            Intent intent = (Intent) args[0];
            String resolvedType = (String) args[1];
            IBinder peek = BlackBoxCore.getBActivityManager().peekService(intent, resolvedType, BActivityThread.getUserId());
            return peek;
        }
    }

    @ProxyMethod("sendIntentSender")
    public static class SendIntentSender extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = getReceiverIndex();
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }

            if (args[getPermissionIndex()] != null) {
                args[getPermissionIndex()] = null;
            }

            // Fix userId = -1 (UserHandle.ALL) before flags argument
            if (args.length >= 2 && args[args.length - 2] instanceof Integer) {
                args[args.length - 2] = BlackBoxCore.getHostUserId();
            }

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int) args[flagsIndex];
                if ((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0) {
                    flags |= RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            return method.invoke(who, args);
        }

        public int getReceiverIndex() {
            if (BuildCompat.isS()) {
                return 4;
            }
            return 3;
        }

        public int getPermissionIndex() {
            if (BuildCompat.isS()) {
                return 6;
            }
            return 5;
        }
    }

    @ProxyMethod("registerReceiver")
    public static class RegisterReceiver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            int receiverIndex = 2;
            if (args[receiverIndex] != null) {
                IIntentReceiver intentReceiver = (IIntentReceiver) args[receiverIndex];
                IIntentReceiver proxy = InnerReceiverDelegate.createProxy(intentReceiver);

                WeakReference<?> weakReference = BRLoadedApkReceiverDispatcherInnerReceiver.get(intentReceiver).mDispatcher();
                if (weakReference != null) {
                    BRLoadedApkReceiverDispatcher.get(weakReference.get())._set_mIIntentReceiver(proxy);
                }

                args[receiverIndex] = proxy;
            }
            int permissionIndex = 4;

            if (args[permissionIndex] != null) {
                args[permissionIndex] = null;
            }
            if (args.length >= 2 && args[args.length - 2] instanceof Integer) {
                args[args.length - 2] = BlackBoxCore.getHostUserId();
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("grantUriPermission")
    public static class GrantUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setServiceForeground")
    public static class setServiceForeground extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            for (int i = args.length - 1; i >= 0; i--) {
                if (args[i] instanceof Integer) {
                    args[i] = 0;
                    break;
                }
            }
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getHistoricalProcessExitReasons")
    public static class getHistoricalProcessExitReasons extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return ParceledListSliceCompat.create(new ArrayList<>());
        }
    }

    @ProxyMethod("getCurrentUser")
    public static class getCurrentUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("checkPermission")
    public static class checkPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceLastUid(args);
            String permission = (String) args[0];
            if (permission.equals(Manifest.permission.ACCOUNT_MANAGER)
                    || permission.equals(Manifest.permission.SEND_SMS)) {
                return PackageManager.PERMISSION_GRANTED;
            }

            if (isAudioPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting audio permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            if (isStorageOrMediaPermission(permission)) {
                Slog.d(TAG, "ActivityManager checkPermission: Granting storage/media permission: " + permission);
                return PackageManager.PERMISSION_GRANTED;
            }

            return method.invoke(who, args);
        }
    }

    private static boolean isAudioPermission(String permission) {
        if (permission == null) return false;
        return permission.equals(Manifest.permission.RECORD_AUDIO)
                || permission.equals(Manifest.permission.CAPTURE_AUDIO_OUTPUT)
                || permission.equals(Manifest.permission.MODIFY_AUDIO_SETTINGS)
                || permission.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CAMERA")
                || permission.equals("android.permission.FOREGROUND_SERVICE_LOCATION")
                || permission.equals("android.permission.FOREGROUND_SERVICE_HEALTH")
                || permission.equals("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
                || permission.equals("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED")
                || permission.equals("android.permission.FOREGROUND_SERVICE_PHONE_CALL")
                || permission.equals("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE");
    }

    @ProxyMethod("checkUriPermission")
    public static class checkUriPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return PERMISSION_GRANTED;
        }
    }

    private static boolean isStorageOrMediaPermission(String permission) {
        if (permission == null) return false;
        if (permission.equals(Manifest.permission.READ_EXTERNAL_STORAGE)
                || permission.equals(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            return true;
        }
        if (permission.equals(Manifest.permission.READ_MEDIA_AUDIO)
                || permission.equals(Manifest.permission.READ_MEDIA_VIDEO)
                || permission.equals(Manifest.permission.READ_MEDIA_IMAGES)
                || permission.equals("android.permission.READ_MEDIA_VISUAL")
                || permission.equals("android.permission.READ_MEDIA_AURAL")
                || permission.equals(Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            return true;
        }
        if (permission.equals("android.permission.READ_MEDIA_AUDIO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VIDEO_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_IMAGES_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
                || permission.equals("android.permission.READ_MEDIA_AURAL_USER_SELECTED")) {
            return true;
        }
        return false;
    }

    @ProxyMethod("setTaskDescription")
    public static class SetTaskDescription extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            ActivityManager.TaskDescription td = (ActivityManager.TaskDescription) args[1];
            args[1] = TaskDescriptionCompat.fix(td);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("setRequestedOrientation")
    public static class setRequestedOrientation extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(who, args);
            } catch (Throwable e) {
                e.printStackTrace();
            }
            return 0;
        }
    }

    @ProxyMethod("registerUidObserver")
    public static class registerUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("unregisterUidObserver")
    public static class unregisterUidObserver extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }

    @ProxyMethod("updateConfiguration")
    public static class updateConfiguration extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return 0;
        }
    }
}
