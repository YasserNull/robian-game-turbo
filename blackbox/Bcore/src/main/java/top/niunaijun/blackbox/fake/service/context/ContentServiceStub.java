package top.niunaijun.blackbox.fake.service.context;

import android.database.IContentObserver;
import android.net.Uri;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import black.android.content.BRIContentServiceStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.delegate.ContentObserverDelegate;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.service.IActivityManagerProxy;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;


public class ContentServiceStub extends BinderInvocationStub {
    private static final String TAG = "ContentServiceStub";

    public ContentServiceStub() {
        super(BRServiceManager.get().getService("content"));
    }

    @Override
    protected Object getWho() {
        return BRIContentServiceStub.get().asInterface(BRServiceManager.get().getService("content"));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("content");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    /** The URI Android watches for a guest's: one of its own, or the stand-in of a provider of the virtual user. */
    private static Uri toHost(Uri uri) {
        String authority = uri == null ? null : uri.getAuthority();
        return authority == null || IActivityManagerProxy.resolveGuestProvider(authority) == null
                ? uri : ContentObserverDelegate.toHost(uri, BActivityThread.getUserId());
    }

    private static Object invoke(Object who, Method method, Object[] args, int userIndex) throws Throwable {
        // Guests share the host's Android user, and "all users" is for system apps only.
        args[userIndex] = BlackBoxCore.getHostUserId();
        try {
            return method.invoke(who, args);
        } catch (InvocationTargetException e) {
            String refusal = e.getCause() instanceof SecurityException ? e.getCause().getMessage() : null;
            // A provider that does not exist is refused to the guest as well. One the host may not
            // use is refused because of the host, whose permissions are not the guest's.
            if (refusal == null || refusal.startsWith("Failed to find provider")) throw e;
            Slog.w(TAG, "Android refused " + method.getName() + ": " + refusal);
            return null;
        }
    }

    @ProxyMethod("registerContentObserver")
    public static class RegisterContentObserver extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            args[0] = toHost((Uri) args[0]);
            args[2] = ContentObserverDelegate.register((IContentObserver) args[2]);
            return invoke(who, method, args, 3);
        }
    }

    @ProxyMethod("unregisterContentObserver")
    public static class UnregisterContentObserver extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            args[0] = ContentObserverDelegate.unregister((IContentObserver) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("notifyChange")
    public static class NotifyChange extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args[0] instanceof Uri[]) {
                // The guest's own array: it stays as it is.
                Uri[] uris = ((Uri[]) args[0]).clone();
                for (int i = 0; i < uris.length; i++) {
                    uris[i] = toHost(uris[i]);
                }
                args[0] = uris;
            } else {
                args[0] = toHost((Uri) args[0]);
            }
            if (args[1] != null) {
                args[1] = ContentObserverDelegate.find((IContentObserver) args[1]);
            }
            MethodParameterUtils.replaceLastAppPkg(args);
            return invoke(who, method, args, 4);
        }
    }
}
