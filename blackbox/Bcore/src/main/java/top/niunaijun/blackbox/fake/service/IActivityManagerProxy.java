package top.niunaijun.blackbox.fake.service;

import android.Manifest;
import android.app.ActivityManager;
import android.app.DownloadManager;
import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.IIntentReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Objects;

import black.android.app.BRActivityManagerNative;
import black.android.app.ActivityManagerPendingIntentInfoContext;
import black.android.app.BRActivityManagerOreo;
import black.android.app.BRActivityManagerPendingIntentInfo;
import black.android.app.BRLoadedApkReceiverDispatcher;
import com.yassernull.robiangameturbo.overrides.MemoryOverrides;
import com.yassernull.robiangameturbo.overrides.OverrideHooks;

import black.android.app.BRLoadedApkReceiverDispatcherInnerReceiver;
import black.android.app.BRLoadedApkServiceDispatcher;
import black.android.app.BRLoadedApkServiceDispatcherInnerConnection;
import black.android.content.BRContentProviderNative;
import black.android.content.pm.BRUserInfo;
import black.android.util.BRSingleton;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.core.NativeCore;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.entity.AppConfig;
import top.niunaijun.blackbox.entity.am.RunningAppProcessInfo;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.fake.delegate.ContentProviderDelegate;
import top.niunaijun.blackbox.fake.delegate.InnerReceiverDelegate;
import top.niunaijun.blackbox.fake.delegate.ServiceConnectionDelegate;
import top.niunaijun.blackbox.fake.frameworks.BActivityManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.service.base.PkgMethodProxy;
import top.niunaijun.blackbox.fake.service.context.providers.ContentProviderStub;
import top.niunaijun.blackbox.fake.service.context.providers.DownloadProviderStub;
import top.niunaijun.blackbox.proxy.ProxyBroadcastReceiver;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;
import top.niunaijun.blackbox.utils.compat.TaskDescriptionCompat;
import top.niunaijun.blackbox.utils.Slog;

import static android.content.Context.RECEIVER_EXPORTED;
import static android.content.Context.RECEIVER_NOT_EXPORTED;
import static android.content.pm.PackageManager.GET_META_DATA;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;


@ScanClass(ActivityManagerCommonProxy.class)
public class IActivityManagerProxy extends ClassInvocationStub {
    public static final String TAG = "ActivityManagerStub";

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
        } catch (SecurityException refused) {
            return answerRefusal(method, refused);
        }
    }

    /**
     * Android refuses some calls only because it knows the host and not the guest. The guest goes
     * on where an empty answer is one the method can give. Elsewhere it gets Android's exception,
     * which apps expect, and not the ClassCastException or NullPointerException that an answer of
     * the wrong type turns into.
     */
    static Object answerRefusal(Method method, SecurityException refused) {
        String name = method.getName();
        Class<?> type = method.getReturnType();
        boolean starts = name.startsWith("start") || name.startsWith("bind");
        boolean stops = name.startsWith("stop") || name.startsWith("unbind");
        Object answer;
        if (type == void.class || (!type.isPrimitive() && !starts && !stops)) {
            answer = null;
        } else if (type == boolean.class && (starts || stops)) {
            answer = stops;
        } else {
            throw refused;
        }
        Slog.w(TAG, "Android refused " + name + ", answered " + answer, refused);
        return answer;
    }

    // The RAM the game is told it has (the profile's ram> overrides).
    @ProxyMethod("getMemoryInfo")
    public static class GetMemoryInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object result = method.invoke(who, args);
            byte[] payload = NativeCore.virtualDeviceOverrides();
            if (payload != null && payload.length > 0) {
                MemoryOverrides.apply((ActivityManager.MemoryInfo) args[0], OverrideHooks.decode(payload)[4]);
            }
            return result;
        }
    }

    @ProxyMethod("getContentProvider")
    public static class GetContentProvider extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int authIndex = getAuthIndex();
            Object auth = args[authIndex];
            Object content = null;

            if (auth instanceof String) {
                if (ProxyManifest.isProxy((String) auth)) {
                    return method.invoke(who, args);
                }

                if (BuildCompat.isQ()) {
                    args[1] = BlackBoxCore.getHostPkg();
                }

                String authority = (String) auth;
                ProviderInfo providerInfo = resolveGuestProvider(authority);
                if (providerInfo == null) {
                    if (!PHONE_PROVIDERS.contains(authority) && !GmsCore.isGoogleProvider(authority)) {
                        return null;
                    }
                    content = method.invoke(who, args);
                    ContentProviderDelegate.update(content, authority);
                    return content;
                } else {
                    IBinder providerBinder = null;
                    if (BActivityThread.getAppPid() != -1) {
                        AppConfig appConfig = BlackBoxCore.getBActivityManager()
                                .initProcess(
                                        providerInfo.packageName,
                                        providerInfo.processName,
                                        BActivityThread.getUserId());
                        if (appConfig.bpid != BActivityThread.getAppPid()) {
                            providerBinder = BlackBoxCore.getBActivityManager()
                                    .acquireContentProviderClient(providerInfo);
                        }
                        args[authIndex] = ProxyManifest.getProxyAuthorities(appConfig.bpid);
                        args[getUserIndex()] = BlackBoxCore.getHostUserId();
                    }
                    if (providerBinder == null)
                        return null;

                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    BActivityThread.getAppPackageName()));
                }

                return content;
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
            if (BindService.isGoogle(intent)) {
                top.niunaijun.blackbox.core.GuestDiagnostics.event("SERVICE_START", intent + (resolveInfo == null
                        ? " | not found in the virtual user"
                        : " | " + resolveInfo.serviceInfo.name + " in " + resolveInfo.serviceInfo.processName), null);
            }
            if (resolveInfo == null) {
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

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopService: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + ")");
                                return 0;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopService(intent, resolvedType, BActivityThread.getUserId());
            } catch (SecurityException e) {
                Slog.w(TAG, "StopService: SecurityException caught", e);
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

                            
                            if (!servicePackage.equals(currentPackage)) {
                                Slog.w(TAG, "StopServiceToken: Attempting to stop service from different package: " +
                                        servicePackage + " (current: " + currentPackage + "), returning true");
                                return true;
                            }
                        }
                
                return BlackBoxCore.getBActivityManager().stopServiceToken(componentName, token, (int) args[2], BActivityThread.getUserId());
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

    private static final java.util.Set<String> UNANSWERED_GOOGLE_SERVICES = new java.util.HashSet<>(java.util.Arrays.asList(
            "com.google.android.gms.ads.identifier.service.START",
            "com.android.vending.licensing.ILicensingService",
            "com.google.android.c2dm.intent.REGISTER",
            "com.google.android.gms.games.internal.connect.service.START",
            "com.android.vending.billing.InAppBillingService.BIND"));

    // Whether someone signed in to Google inside the virtual user. The phone's own
    // accounts are not visible there and do not count.
    private static boolean hasVirtualGoogleAccount() {
        try {
            android.accounts.Account[] accounts =
                    top.niunaijun.blackbox.fake.frameworks.BAccountManager.get().getAccountsAsUser("com.google");
            return accounts != null && accounts.length > 0;
        } catch (RuntimeException e) {
            Slog.w(TAG, "Virtual accounts unavailable; Google services stay blocked", e);
            return false;
        }
    }

    /** Providers a guest always gets from the phone. */
    private static final java.util.Set<String> PHONE_PROVIDERS = new java.util.HashSet<>(java.util.Arrays.asList(
            "settings",
            "media",
            "telephony",
            DownloadProviderStub.AUTHORITY,
            "com.huawei.android.launcher.settings",
            "com.hihonor.android.launcher.settings"));

    /** The provider of the virtual user that answers a guest for [authority]; null when none does, or the phone's. */
    public static ProviderInfo resolveGuestProvider(String authority) {
        if (PHONE_PROVIDERS.contains(authority)
                || (GmsCore.isGoogleProvider(authority) && !usesGuestGoogleProvider(authority))) {
            return null;
        }
        return BlackBoxCore.getBPackageManager().resolveContentProvider(
                authority, GET_META_DATA, BActivityThread.getUserId());
    }

    /**
     * Whether a provider of a Google package is the virtual user's, when it has one, or the phone's.
     * Google's own packages need theirs: the phone's refuse what Play services stores as it
     * registers the device, and most are closed to other apps. A game gets it once someone signed
     * in: before that, it would wait for services that do not answer yet.
     */
    private static boolean usesGuestGoogleProvider(String authority) {
        if (GmsCore.isGoogleAppOrService(BActivityThread.getAppPackageName())) return true;
        return !GmsCore.isPublicModuleProvider(authority) && hasVirtualGoogleAccount();
    }

    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {
        try {
            Intent intent = (Intent) args[2];
            String resolvedType = (String) args[3];
            IServiceConnection connection = (IServiceConnection) args[4];

            // Without an account the virtual Play services and Play Store were seen never
            // to check in (Android ID 0): these services accept a bind and then never
            // answer. Apps wait on them: Drift Max 2 froze on the advertising ID, Minecraft
            // at its loading screen on licensing, Firebase tokens, Play Games sign-in and
            // billing.
            // Unavailable instead, as on a device without them: bindService returns
            // false and the app goes on at once, or, when it must check its license,
            // asks for Google Play. Only the Play Store can answer that, for the
            // account that owns the app: with one signed in, the bind goes through.
            if (intent != null && UNANSWERED_GOOGLE_SERVICES.contains(intent.getAction())
                    && !hasVirtualGoogleAccount()) {
                top.niunaijun.blackbox.core.GuestDiagnostics.event("GOOGLE_BIND_BLOCKED",
                        intent + " (no Google account in the virtual Play Store)", null);
                return 0;
            }
            if (intent != null) {
                String targetPackage = intent.getComponent() != null
                        ? intent.getComponent().getPackageName() : intent.getPackage();
                if ("com.google.android.gms".equals(targetPackage)
                        || "com.android.vending".equals(targetPackage)
                        || "com.google.android.gsf".equals(targetPackage)) {
                    top.niunaijun.blackbox.core.GuestDiagnostics.event("GOOGLE_BIND", intent.toString(), null);
                    top.niunaijun.blackbox.core.system.pm.IBPackageManagerService service =
                            BlackBoxCore.getBPackageManager().getService();
                    if (service == null || !service.isInstalled(targetPackage, BActivityThread.getUserId())) {
                        return 0; // Service unavailable; never connect the guest to the host runtime.
                    }
                }
            }

            // The WhatsApp-specific bridge wraps its Play Integrity service connection.
            if (intent != null) {
                ComponentName comp = intent.getComponent();
                String action  = intent.getAction();
                boolean isIntegrity =
                    (comp != null && (
                        "com.google.android.finsky.expressintegrityservice.ExpressIntegrityService"
                            .equals(comp.getClassName()) ||
                        comp.getClassName().contains("IntegrityService") ||
                        comp.getClassName().contains("expressintegrity"))) ||
                    (action != null && (
                        action.contains("expressintegrityservice") ||
                        action.contains("IntegrityService")));
                // IntegrityProxy bridges tokens only for virtual WhatsApp. Wrapping
                // other apps' Play Integrity binders changes their IPC contract.
                if (isIntegrity && connection != null
                        && "com.whatsapp".equals(BActivityThread.getAppPackageName())) {
                    Slog.d(TAG, "Phase 2: Wrapping integrity service connection for bridge");
                    IServiceConnection proxy =
                        top.niunaijun.blackbox.hooks.IntegrityProxy.createConnectionProxy(
                            connection, intent);
                    args[4] = proxy;
                    args[callingPackageIndex] = BlackBoxCore.getHostPkg();
                    return method.invoke(who, args);
                }
            }

            
            if (intent == null) {
                Slog.w(TAG, "BindServiceCommon: Intent is null, proceeding with original call");
                return method.invoke(who, args);
            }

            

            int userId = intent.getIntExtra("_B_|_UserId", -1);
            userId = userId == -1 ? BActivityThread.getUserId() : userId;
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveService(intent, 0, resolvedType, userId);
            // A bind that never connects leaves its caller waiting without an error.
            // Record where each Google bind goes; SERVICE_ONBIND and SERVICE_CONNECTED
            // are the two later steps.
            boolean google = BindService.isGoogle(intent);
            if (google) {
                top.niunaijun.blackbox.core.GuestDiagnostics.event("SERVICE_BIND", intent + (resolveInfo == null
                        ? " | not found in the virtual user"
                        : " | " + resolveInfo.serviceInfo.name + " in " + resolveInfo.serviceInfo.processName), null);
            }
            // Play services binds this while asked to add an account, then was seen never to
            // answer: record where the asking thread ends up.
            if (intent.getComponent() != null
                    && intent.getComponent().getClassName().endsWith(".DefaultAuthDelegateService")) {
                top.niunaijun.blackbox.core.GuestDiagnostics.recordThreadsLater("account", Thread.currentThread(), 8000);
            }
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
                    proxyIntent.getComponent().getPackageName().equals(BlackBoxCore.getHostPkg())){
                    int flagsIndex = getFlagsIndex(args);
                    if (flagsIndex >= 0) {
                        int flags = MethodParameterUtils.toInt(args[flagsIndex]);
                        flags &= ~Context.BIND_EXTERNAL_SERVICE;
                        args[flagsIndex] = flags;
                    }
                }
                args[callingPackageIndex] = BlackBoxCore.getHostPkg();

                if (proxyIntent != null) {
                    args[2] = proxyIntent;
                    Object result = method.invoke(who, args);
                    if (google) {
                        top.niunaijun.blackbox.core.GuestDiagnostics.event("SERVICE_BIND_RESULT",
                                result + " for " + intent.getAction() + " " + intent.getComponent()
                                        + " through " + proxyIntent.getComponent(), null);
                    }
                    return result;
                }
            }
            return method.invoke(who, args);
        } catch (Exception e) {
            Slog.e(TAG, "BindServiceCommon: Unexpected error", e);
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

        static boolean isGoogle(Intent intent) {
            String target = intent.getComponent() != null
                    ? intent.getComponent().getPackageName() : intent.getPackage();
            return "com.google.android.gms".equals(target) || "com.android.vending".equals(target)
                    || "com.google.android.gsf".equals(target);
        }

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BindServiceCommon(who,method,args,6);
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
            return BindServiceCommon(who,method,args,7);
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
            
            args[6] = null;
            return BindServiceCommon(who,method,args,7);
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

            for (int i = 0; i < intents.length; i++) {
                Intent intent = intents[i];
                // Android takes two pending intents for one when action, data, type, package,
                // component and categories match. The action carries the target's, or every
                // pending intent with the same request code would do the same.
                String target = intent.cloneFilter().toUri(Intent.URI_INTENT_SCHEME);
                Intent shadow;
                switch (type) {
                    case ActivityManagerCompat.INTENT_SENDER_ACTIVITY:
                        shadow = new Intent(target);
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyPendingActivity(BActivityThread.getAppPid())));
                        break;
                    case ActivityManagerCompat.INTENT_SENDER_BROADCAST:
                    case ActivityManagerCompat.INTENT_SENDER_SERVICE:
                    case ActivityManagerCompat.INTENT_SENDER_FOREGROUND_SERVICE:
                        // Android knows neither the receivers nor the services of a guest: all of
                        // these reach the host's receiver, which starts the guest when it has to.
                        shadow = new Intent(type + "/" + BActivityThread.getUserId() + "/" + BActivityThread.getAppPackageName() + "/" + target);
                        shadow.setComponent(new ComponentName(BlackBoxCore.getHostPkg(), ProxyBroadcastReceiver.class.getName()));
                        // What starts a service does not wait for other broadcasts.
                        shadow.setFlags(type == ActivityManagerCompat.INTENT_SENDER_BROADCAST
                                ? intent.getFlags() & Intent.FLAG_RECEIVER_FOREGROUND : Intent.FLAG_RECEIVER_FOREGROUND);
                        args[0] = ActivityManagerCompat.INTENT_SENDER_BROADCAST;
                        break;
                    default:
                        continue;
                }
                ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId(), type);
                intents[i] = shadow;
            }
            IInterface invoke = (IInterface) method.invoke(who, args);
            if (invoke != null) {
                BlackBoxCore.getBActivityManager().getIntentSender(invoke.asBinder(), BActivityThread.getAppPackageName(), BActivityThread.getBUid());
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

    /** Since Android 12, in place of the two around it. */
    @ProxyMethod("getInfoForIntentSender")
    public static class getInfoForIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object info = method.invoke(who, args);
            IBinder sender = ((IInterface) args[0]).asBinder();
            String creator = BlackBoxCore.getBActivityManager().getPackageForIntentSender(sender);
            if (info != null && creator != null) {
                ActivityManagerPendingIntentInfoContext context = BRActivityManagerPendingIntentInfo.get(info);
                context._set_mCreatorPackage(creator);
                context._set_mCreatorUid(BlackBoxCore.getBActivityManager().getUidForIntentSender(sender));
            }
            return info;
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
                args[intentIndex] = proxyIntent;
            }
            
            for (int i = 0; i < args.length; i++) {
                Object o = args[i];
                if (o instanceof String[]) {
                    args[i] = null;
                }
            }
            // Guests share the host Android user. A guest's USER_ALL broadcast cannot
            // be forwarded as user -1 because the host app has no cross-user privilege.
            int userIndex = args.length - 1;
            if (userIndex > intentIndex
                    && method.getParameterTypes()[userIndex] == int.class
                    && args[userIndex] instanceof Integer
                    && (Integer) args[userIndex] == -1) {
                args[userIndex] = BlackBoxCore.getHostUserId();
            }
            return method.invoke(who, args);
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
            if (BActivityThread.finishReceiver((IBinder) args[0], (int) args[1], (String) args[2], (Bundle) args[3], (boolean) args[4])) {
                return null;
            }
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

    
    @ProxyMethod("registerReceiverWithFeature")
    public static class RegisterReceiverWithFeature extends MethodHook{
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

            if (BuildCompat.isU()) {
                int flagsIndex = args.length - 1;
                int flags = (int)args[flagsIndex];
                if((flags & RECEIVER_NOT_EXPORTED) == 0 && (flags & RECEIVER_EXPORTED) == 0){
                    // The end of a download is told by the download provider, an ordinary app
                    // whose broadcasts a receiver that is not exported never gets.
                    flags |= listensForDownloads(args) ? RECEIVER_EXPORTED : RECEIVER_NOT_EXPORTED;
                }
                args[flagsIndex] = flags;
            }

            return method.invoke(who, args);
        }

        static boolean listensForDownloads(Object[] args) {
            for (Object arg : args) {
                if (arg instanceof IntentFilter) {
                    return ((IntentFilter) arg).hasAction(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
                }
            }
            return false;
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
            if (isAccountServiceCheck(args)) {
                return PERMISSION_GRANTED;
            }
            MethodParameterUtils.replaceLastUid(args);
            // The system checks the host UID after the replacement above.
            return method.invoke(who, args);
        }
    }

    // Newer Android asks this in place of checkPermission, with the device ID as a fourth argument.
    @ProxyMethod("checkPermissionForDevice")
    public static class checkPermissionForDevice extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (isAccountServiceCheck(args)) {
                return PERMISSION_GRANTED;
            }
            return method.invoke(who, args);
        }
    }

    // Google Play services lets only the holder of ACCOUNT_MANAGER, Android's account service, ask it
    // to add an account. Here that is BAccountManagerService, which runs under the host's UID, and an
    // app cannot hold that permission. The PID is not compared: Android keeps the answer per UID, so
    // a refusal to another process would be repeated to the service.
    private static boolean isAccountServiceCheck(Object[] args) {
        return Manifest.permission.ACCOUNT_MANAGER.equals(args[0])
                && (int) args[2] == BlackBoxCore.getHostUid()
                && GmsCore.GMS_PKG.equals(BlackBoxCore.getAppPackageName());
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
