package top.niunaijun.blackbox.fake.service;

import android.os.Build;

import androidx.annotation.RequiresApi;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import black.android.safetycenter.BRISafetyCenterManagerStub;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;

/**
 * Says that the Safety Center is off. Android refuses the question to an app without a system
 * permission, and Play services asks it as it starts: it crashed each time, and every game that used
 * it lost its connection.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
public class ISafetyCenterManagerProxy extends BinderInvocationStub {
    private static final String SERVICE = "safety_center"; // Context.SAFETY_CENTER_SERVICE, hidden

    public ISafetyCenterManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRISafetyCenterManagerStub.get().asInterface(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("isSafetyCenterEnabled")
    public static class IsSafetyCenterEnabled extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return false;
        }
    }
}
