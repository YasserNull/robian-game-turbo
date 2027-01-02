package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.WorkSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import black.android.app.BRIAlarmManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;


public class IAlarmManagerProxy extends BinderInvocationStub {
    private static final String TAG = "IAlarmManagerProxy";

    public IAlarmManagerProxy() {
        super(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIAlarmManagerStub.get().asInterface(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.ALARM_SERVICE);
    }

    /** Android keeps the alarms of an app under its name: here, the host's. */
    @ProxyMethod("set")
    public static class Set extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceAllAppPkg(args);
            for (int i = 0; i < args.length; i++) {
                // Setting an alarm on behalf of others is for system apps.
                if (args[i] instanceof WorkSource) args[i] = null;
            }
            try {
                return method.invoke(who, args);
            } catch (InvocationTargetException e) {
                // An app may have 500 alarms. All guests share those of the host, so one may run
                // into the limit because of another: it loses the alarm, but does not crash.
                if (!(e.getCause() instanceof IllegalStateException)) throw e;
                Slog.w(TAG, "Alarm not set: " + e.getCause().getMessage());
                return null;
            }
        }
    }

    /** Would take away the alarms of all guests, as they are all the host's. */
    @ProxyMethod("removeAll")
    public static class RemoveAll extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.w(TAG, "Kept the alarms: they cannot be told apart from those of other guests");
            return null;
        }
    }

    @ProxyMethod("canScheduleExactAlarms")
    public static class CanScheduleExactAlarms extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceAllAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("hasScheduleExactAlarm")
    public static class HasScheduleExactAlarm extends CanScheduleExactAlarms {
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
