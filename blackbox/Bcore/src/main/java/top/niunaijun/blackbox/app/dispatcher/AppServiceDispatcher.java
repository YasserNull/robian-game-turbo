package top.niunaijun.blackbox.app.dispatcher;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.GuestDiagnostics;
import top.niunaijun.blackbox.entity.ServiceRecord;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;

import static android.app.Service.START_NOT_STICKY;



public class AppServiceDispatcher {
    public static final String TAG = "AppServiceDispatcher";

    private static final AppServiceDispatcher sServiceDispatcher = new AppServiceDispatcher();

    /** One instance of each service, as on Android, whatever its intents. Changed on the main thread only. */
    private final Map<ComponentName, ServiceRecord> mService = new ConcurrentHashMap<>();

    public static AppServiceDispatcher get() {
        return sServiceDispatcher;
    }

    private final Handler mHandler = BlackBoxCore.get().getHandler();

    public IBinder onBind(Intent proxyIntent) {
        ProxyServiceRecord serviceRecord = ProxyServiceRecord.create(proxyIntent);
        Intent intent = serviceRecord.mServiceIntent;
        ServiceInfo serviceInfo = serviceRecord.mServiceInfo;

        if (intent == null || serviceInfo == null)
            return null;



        ServiceRecord record = getOrCreateService(serviceRecord);
        if (record == null) {
            GuestDiagnostics.event("SERVICE_ONBIND", serviceInfo.name + " | could not be created", null);
            return null;
        }
        Service service = record.getService();
        intent.setExtrasClassLoader(service.getClassLoader());

        // The sign-in screen waits ten seconds for the device to check in, and the check-in
        // was seen to log nothing: record where the threads stand part way through.
        if (String.valueOf(intent.getAction()).contains("checkin")) {
            GuestDiagnostics.recordThreadsLater("checkin", null, 6000);
        }

        record.addConnection(intent);
        if (record.getBinder(intent) != null) {
            if (record.takeRebind(intent)) {
                service.onRebind(intent);
            }
            GuestDiagnostics.event("SERVICE_ONBIND", serviceInfo.name + " | already bound", null);
            return record.getBinder(intent);
        }

        try {
            IBinder iBinder = service.onBind(intent);
            record.addBinder(intent, iBinder);
            GuestDiagnostics.event("SERVICE_ONBIND", serviceInfo.name
                    + (iBinder == null ? " | returned no binder" : " | returned a binder"), null);
            return iBinder;
        } catch (Throwable e) {
            GuestDiagnostics.event("SERVICE_ONBIND", serviceInfo.name + " | threw", e);
            e.printStackTrace();
        }
        return null;
    }

    public int onStartCommand(Intent proxyIntent, int flags, int startId) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return START_NOT_STICKY;
        }


        ServiceRecord record = getOrCreateService(stubRecord);
        String started = stubRecord.mServiceInfo.name;
        boolean google = String.valueOf(stubRecord.mServiceInfo.packageName).startsWith("com.google.")
                || "com.android.vending".equals(stubRecord.mServiceInfo.packageName);
        if (record == null) {
            if (google) GuestDiagnostics.event("SERVICE_ONSTART", started + " | could not be created", null);
            return START_NOT_STICKY;
        }
        if (google) {
            GuestDiagnostics.event("SERVICE_ONSTART", started + " | " + stubRecord.mServiceIntent, null);
        }
        Service service = record.getService();
        stubRecord.mServiceIntent.setExtrasClassLoader(service.getClassLoader());
        try {
            return service.onStartCommand(stubRecord.mServiceIntent, flags, stubRecord.mStartId);
        } catch (Throwable e) {
            if (google) GuestDiagnostics.event("SERVICE_ONSTART", started + " | threw", e);
            e.printStackTrace();
        }
        return START_NOT_STICKY;
    }

    public void onDestroy() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onDestroy();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        mService.clear();

    }

    public void onConfigurationChanged(Configuration newConfig) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onConfigurationChanged(newConfig);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onLowMemory() {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onLowMemory();
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }

    }

    public void onTrimMemory(int level) {
        if (mService.size() > 0) {
            for (ServiceRecord record : mService.values()) {
                try {
                    record.getService().onTrimMemory(level);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        }
        
    }

    public boolean onUnbind(Intent proxyIntent) {
        ProxyServiceRecord stubRecord = ProxyServiceRecord.create(proxyIntent);
        if (stubRecord.mServiceIntent == null || stubRecord.mServiceInfo == null) {
            return false;
        }
        Intent intent = stubRecord.mServiceIntent;
        ComponentName component = componentOf(stubRecord.mServiceInfo);
        ServiceRecord record = mService.get(component);
        if (record == null || !record.removeConnection(intent)) {
            return false;
        }

        try {
            intent.setExtrasClassLoader(record.getService().getClassLoader());
            record.setRebind(intent, record.getService().onUnbind(intent));
        } catch (Throwable e) {
            e.printStackTrace();
        }
        if (!record.isBound()) {
            UnbindRecord unbindRecord = BlackBoxCore.getBActivityManager().onServiceUnbind(proxyIntent, BlackBoxCore.getUserId());
            if (unbindRecord == null || unbindRecord.getStartId() == 0) {
                destroy(component, record);
            }
        }
        return false;
    }

    public IBinder peekService(Intent intent) {
        for (ServiceRecord record : mService.values()) {
            IBinder binder = record.getBinder(intent);
            if (binder != null) return binder;
        }
        return null;
    }

    /** The virtual system no longer needs the service [intent] names. */
    public void stopService(Intent intent) {
        mHandler.post(() -> {
            ServiceRecord record = mService.get(intent.getComponent());
            if (record != null && !record.isBound()) {
                destroy(intent.getComponent(), record);
            }
        });
    }

    private void destroy(ComponentName component, ServiceRecord record) {
        mService.remove(component);
        try {
            record.getService().onDestroy();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        BlackBoxCore.getBActivityManager().onServiceDestroy(new Intent().setComponent(component), BlackBoxCore.getUserId());
    }

    private static ComponentName componentOf(ServiceInfo serviceInfo) {
        return new ComponentName(serviceInfo.packageName, serviceInfo.name);
    }

    private ServiceRecord getOrCreateService(ProxyServiceRecord proxyServiceRecord) {
        ServiceInfo serviceInfo = proxyServiceRecord.mServiceInfo;
        ComponentName component = componentOf(serviceInfo);
        ServiceRecord record = mService.get(component);
        if (record != null) {
            return record;
        }
        Service service = BlackBoxCore.currentActivityThread().createService(serviceInfo, proxyServiceRecord.mToken);
        if (service == null)
            return null;
        // onCreate() can bind or start the service itself, but only through the main thread's queue.
        record = new ServiceRecord(service);
        mService.put(component, record);
        return record;
    }
}
