package top.niunaijun.blackbox.fake.service;

import android.content.Context;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.content.pm.BRICrossProfileAppsStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;

/** Work and personal profiles. Android checks that the package asking is the caller's, which is the host's. */
public class ICrossProfileAppsProxy extends BinderInvocationStub {

    public ICrossProfileAppsProxy() {
        super(BRServiceManager.get().getService(Context.CROSS_PROFILE_APPS_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRICrossProfileAppsStub.get().asInterface(BRServiceManager.get().getService(Context.CROSS_PROFILE_APPS_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.CROSS_PROFILE_APPS_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        MethodParameterUtils.replaceFirstAppPkg(args);
        return super.invoke(proxy, method, args);
    }

    /** The host may be in another profile of the phone. A guest is not: its virtual user has none. */
    @ProxyMethod("getTargetUserProfiles")
    public static class GetTargetUserProfiles extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            return new ArrayList<>();
        }
    }
}
