package top.niunaijun.blackbox.fake.delegate;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;

import android.os.Parcel;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.core.GuestDiagnostics;
import top.niunaijun.blackbox.utils.Slog;


public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private static final String TAG = "ServiceConnectionDelegate";
    private static boolean sSystemSendsSession = takesSession(IServiceConnection.class);
    private static final Map<IBinder, ServiceConnectionDelegate> sServiceConnectDelegate = new HashMap<>();
    private final IServiceConnection mConn;
    private final ComponentName mComponentName;

    private ServiceConnectionDelegate(IServiceConnection mConn, ComponentName targetComponent) {
        this.mConn = mConn;
        this.mComponentName = targetComponent;
    }

    public static ServiceConnectionDelegate getDelegate(IBinder iBinder) {
        return sServiceConnectDelegate.get(iBinder);
    }

    public static IServiceConnection createProxy(IServiceConnection base, Intent intent) {
        final IBinder iBinder = base.asBinder();
        ServiceConnectionDelegate delegate = sServiceConnectDelegate.get(iBinder);
        if (delegate == null) {
            try {
                iBinder.linkToDeath(new IBinder.DeathRecipient() {
                    @Override
                    public void binderDied() {
                        sServiceConnectDelegate.remove(iBinder);
                        iBinder.unlinkToDeath(this, 0);
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
            delegate = new ServiceConnectionDelegate(base, intent.getComponent());
            sServiceConnectDelegate.put(iBinder, delegate);
        }
        return delegate;
    }

    @Override
    public void connected(ComponentName name, IBinder service) throws RemoteException {
        connected(name, service, false);
    }

    /**
     * Since Android 16 QPR1 the system's IServiceConnection is
     * {@code connected(name, service, IBinderSession, dead)}. That type is hidden, so this class
     * cannot declare the method: the transaction is read here instead. The release number does
     * not tell the two forms apart (QPR1 still reports 36), so the system's interface is asked.
     */
    @Override
    public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == IBinder.FIRST_CALL_TRANSACTION && sSystemSendsSession) {
            data.enforceInterface(DESCRIPTOR);
            ComponentName name = data.readInt() != 0 ? ComponentName.CREATOR.createFromParcel(data) : null;
            IBinder service = data.readStrongBinder();
            IBinder session = data.readStrongBinder();
            boolean dead = data.readInt() != 0;
            deliver(service, session, dead);
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    public void connected(ComponentName name, IBinder service, boolean dead) throws RemoteException {
        deliver(service, null, dead);
    }

    private void deliver(IBinder service, IBinder session, boolean dead) {
        String target = mComponentName == null ? "?" : mComponentName.flattenToShortString();
        if (target.startsWith("com.google.android.") || target.startsWith("com.android.vending")) {
            GuestDiagnostics.event("SERVICE_CONNECTED", target
                    + (service == null ? " | no binder" : " | binder") + (dead ? " dead" : ""), null);
        }
        try {
            forward(IServiceConnection.class, mConn, mComponentName, service, session, dead);
        } catch (Throwable error) {
            // The caller would otherwise wait for this connection for ever without a trace.
            Slog.e(TAG, "Could not deliver the connection of " + target, error);
            GuestDiagnostics.event("SERVICE_CONNECT_FAILED", target, error);
        }
    }

    private static boolean takesSession(Class<?> type) {
        Method method = connectedMethod(type);
        return method != null && method.getParameterTypes().length == 4;
    }

    /** The {@code connected} of the given interface with the most arguments, or null. */
    static Method connectedMethod(Class<?> type) {
        Method best = null;
        for (Method method : type.getMethods()) {
            Class<?>[] taken = method.getParameterTypes();
            if (method.getName().equals("connected") && taken.length >= 2 && taken.length <= 4
                    && taken[0] == ComponentName.class && taken[1] == IBinder.class
                    && (best == null || taken.length > best.getParameterTypes().length)) {
                best = method;
            }
        }
        return best;
    }

    /** Calls the app's own connection in whichever form this system's interface has. */
    static void forward(Class<?> type, Object connection, ComponentName name, IBinder service,
                        IBinder session, boolean dead) throws Exception {
        Method method = connectedMethod(type);
        if (method == null) throw new NoSuchMethodException(type.getName() + ".connected");
        Class<?>[] taken = method.getParameterTypes();
        method.setAccessible(true);
        if (taken.length == 4) {
            method.invoke(connection, name, service, asSession(taken[2], session), dead);
        } else if (taken.length == 3) {
            method.invoke(connection, name, service, dead);
        } else {
            method.invoke(connection, name, service);
        }
    }

    private static Object asSession(Class<?> type, IBinder session) throws Exception {
        if (session == null) return null;
        return Class.forName(type.getName() + "$Stub", false, type.getClassLoader())
                .getMethod("asInterface", IBinder.class).invoke(null, session);
    }
}
