package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import black.com.android.internal.telephony.BRISubStub;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;


/** What SubscriptionManager asks: which SIM cards the phone has. */
public class ISubProxy extends BinderInvocationStub {
    private static final String TAG = "ISubProxy";
    private static final String SERVICE = "isub";

    public ISubProxy() {
        super(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRISubStub.get().asInterface(BRServiceManager.get().getService(SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // Android checks the caller's package, which it knows as the host's, and tells the SIM cards only
    // to an app that may read the phone's state, some of it only to system apps. A guest it refuses
    // sees a phone without a SIM: Play services crashed on the refusal before it registered the device.
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        MethodParameterUtils.replaceAllAppPkg(args);
        try {
            return super.invoke(proxy, method, args);
        } catch (SecurityException e) {
            Slog.w(TAG, "Android refused " + method.getName() + ", answering with nothing", e);
            return IUserManagerProxy.nothing(method.getReturnType());
        }
    }
}
