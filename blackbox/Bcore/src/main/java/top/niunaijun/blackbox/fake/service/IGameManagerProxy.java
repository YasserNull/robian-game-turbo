package top.niunaijun.blackbox.fake.service;

import android.app.GameManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;

import androidx.annotation.RequiresApi;

import java.lang.reflect.Method;

import black.android.app.BRIGameManagerServiceStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;

/**
 * Tells a guest its own game mode. Android answers only the app that owns the package name, and
 * the guest's name belongs to the app installed on the phone, so a game that asked got a
 * SecurityException.
 */
@RequiresApi(Build.VERSION_CODES.S)
public class IGameManagerProxy extends BinderInvocationStub {
    public IGameManagerProxy() {
        super(BRServiceManager.get().getService(Context.GAME_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIGameManagerServiceStub.get().asInterface(BRServiceManager.get().getService(Context.GAME_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.GAME_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getGameMode")
    public static class GetGameMode extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String guest = BActivityThread.getAppPackageName();
            if (guest == null || !guest.equals(args[0])) return method.invoke(who, args);
            ApplicationInfo info = BlackBoxCore.getBPackageManager().getApplicationInfo(guest, 0, BActivityThread.getUserId());
            // Android's answers for an app that is not a game, and for a game whose mode was never changed.
            return info == null || info.category != ApplicationInfo.CATEGORY_GAME
                    ? GameManager.GAME_MODE_UNSUPPORTED : GameManager.GAME_MODE_STANDARD;
        }
    }
}
