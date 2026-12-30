package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import black.android.content.pm.BRUserInfo;
import black.android.os.BRIUserManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;


public class IUserManagerProxy extends BinderInvocationStub {
    private static final String TAG = "IUserManagerProxy";

    public IUserManagerProxy() {
        super(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIUserManagerStub.get().asInterface(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.USER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // Android keeps much of this service for system apps, and a guest written as one does
    // not expect a refusal. Whatever has no hook of its own gets an empty answer.
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, "Android refused " + method.getName() + ", answering with nothing", e);
            return nothing(method.getReturnType());
        }
    }

    private static Object nothing(Class<?> type) {
        if (List.class.isAssignableFrom(type)) return new ArrayList<>();
        if (type.isArray()) return Array.newInstance(type.getComponentType(), 0);
        // The zero of a primitive, read from an array of one; null for every other type.
        return type.isPrimitive() && type != void.class
                ? Array.get(Array.newInstance(type, 1), 0) : null;
    }

    @ProxyMethod("getApplicationRestrictions")
    public static class GetApplicationRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            args[0] = BlackBoxCore.getHostPkg();
            return method.invoke(who, args);
        }
    }

    // What UserManager.getApplicationRestrictions really calls. Android answers it only
    // for the caller's own package, and for the guest that is the host's: Play services
    // asks before it opens the sign-in screen, and gave up on the refusal.
    @ProxyMethod("getApplicationRestrictionsForUser")
    public static class GetApplicationRestrictionsForUser extends GetApplicationRestrictions {
    }

    // Android answers this only to system apps, and throws at anyone else. Play services
    // asks as it opens the sign-in screen. The first virtual user is the main one.
    @ProxyMethod("isMainUser")
    public static class IsMainUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BActivityThread.getUserId() == 0;
        }
    }

    // Also for system apps only; Play services crashed on the refusal while the device was
    // checking in. A virtual user is a full user, the first one being the system one.
    @ProxyMethod("isUserOfType")
    public static class IsUserOfType extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String type = BActivityThread.getUserId() == 0
                    ? "android.os.usertype.full.SYSTEM" : "android.os.usertype.full.SECONDARY";
            return type.equals(args[1]);
        }
    }

    // A seed account is one a user was created with. A virtual user has none, and Android
    // lets only system apps ask: Play services does while the sign-in screen is up.
    @ProxyMethod("getSeedAccountName")
    public static class GetSeedAccountName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }

    @ProxyMethod("getSeedAccountType")
    public static class GetSeedAccountType extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }

    @ProxyMethod("getSeedAccountOptions")
    public static class GetSeedAccountOptions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }

    @ProxyMethod("clearSeedAccountData")
    public static class ClearSeedAccountData extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return null;
        }
    }

    @ProxyMethod("someUserHasSeedAccount")
    public static class SomeUserHasSeedAccount extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return false;
        }
    }

    @ProxyMethod("getProfileParent")
    public static class GetProfileParent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("getUsers")
    public static class getUsers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new ArrayList<>();
        }
    }
}
