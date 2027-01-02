package top.niunaijun.blackbox.core.system.am;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.IEmpty;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.DeathNotices;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.entity.UnbindRecord;
import top.niunaijun.blackbox.entity.am.RunningServiceInfo;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.proxy.record.ProxyServiceRecord;


/**
 * The services of one virtual user. As on Android, a service is one instance whatever intents it is
 * started and bound with, and lives until it is neither started nor bound.
 * Callers hold the lock of this object, except for the two methods that can start a process. Those take
 * it once the process runs: a starting process asks the server too, and would wait for itself.
 */
@SuppressLint("NewApi")
public class ActiveServices {
    public static final String TAG = "ActiveServices";

    private final Map<ComponentName, RunningServiceRecord> mRunningServiceRecords = new HashMap<>();
    private final Map<IBinder, IBinder.DeathRecipient> mConnections = new HashMap<>();
    /** One thread: a service gets its start commands in the order they were given. */
    private final ExecutorService mStarter = Executors.newSingleThreadExecutor();

    /** The service being started, or null when the virtual user has none for the intent. */
    public ComponentName startService(Intent intent, String resolvedType, boolean requireForeground, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return null;

        ServiceInfo serviceInfo = resolveInfo.serviceInfo;
        ProcessRecord process = startProcess(serviceInfo, userId);
        synchronized (this) {
            RunningServiceRecord record = getOrCreateRunningServiceRecord(serviceInfo, process);
            int startId = record.start();
            final Intent stubServiceIntent = createStubServiceIntent(intent, record);
            mStarter.execute(() -> {
                try {
                    BlackBoxCore.getContext().startService(stubServiceIntent);
                } catch (Throwable e) {
                    Log.i("BindTrace", "Android refused to start " + serviceInfo.name + ": " + e);
                    e.printStackTrace();
                    synchronized (this) {
                        record.stop(startId);
                    }
                }
            });
            return record.mComponent;
        }
    }

    /** 1 when the service was there to stop, as Android answers. */
    public int stopService(Intent intent, String resolvedType, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        RunningServiceRecord record = resolveInfo == null ? null
                : mRunningServiceRecords.get(componentOf(resolveInfo.serviceInfo));
        if (record == null) {
            return 0;
        }
        record.stop(-1);
        destroyIfIdle(record);
        return 1;
    }

    /** Whether the service stops: not when it was started again after [startId]. */
    public boolean stopServiceToken(IBinder token, int startId) {
        for (RunningServiceRecord record : mRunningServiceRecords.values()) {
            if (record != token) continue;
            if (!record.stop(startId)) return false;
            destroyIfIdle(record);
            return true;
        }
        return true;
    }

    public Intent bindService(Intent intent, final IBinder binder, String resolvedType, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return intent;
        ProcessRecord process = startProcess(resolveInfo.serviceInfo, userId);
        synchronized (this) {
            RunningServiceRecord record = getOrCreateRunningServiceRecord(resolveInfo.serviceInfo, process);
            if (binder != null) {
                record.mConnections.add(binder);
                if (!mConnections.containsKey(binder)) {
                    IBinder.DeathRecipient recipient = () -> DeathNotices.handle(() -> {
                        synchronized (this) {
                            forgetConnection(binder);
                        }
                    });
                    mConnections.put(binder, recipient);
                    try {
                        binder.linkToDeath(recipient, 0);
                    } catch (RemoteException e) {
                        forgetConnection(binder);
                    }
                }
            }
            return createStubServiceIntent(intent, record);
        }
    }

    /** One connection can hold several services: all of them are let go. */
    public void unbindService(IBinder binder) {
        IBinder.DeathRecipient recipient = forgetConnection(binder);
        if (recipient != null) {
            binder.unlinkToDeath(recipient, 0);
        }
    }

    private IBinder.DeathRecipient forgetConnection(IBinder binder) {
        for (RunningServiceRecord record : mRunningServiceRecords.values()) {
            record.mConnections.remove(binder);
        }
        return mConnections.remove(binder);
    }

    public void onServiceDestroy(Intent intent) {
        RunningServiceRecord record = mRunningServiceRecords.get(intent.getComponent());
        // Started or bound again meanwhile: the next instance goes on with this record.
        if (record != null && record.isIdle()) {
            mRunningServiceRecords.remove(record.mComponent);
        }
    }

    public UnbindRecord onServiceUnbind(Intent proxyIntent) {
        ServiceInfo serviceInfo = ProxyServiceRecord.create(proxyIntent).mServiceInfo;
        RunningServiceRecord runningServiceRecord = serviceInfo == null ? null
                : mRunningServiceRecords.get(componentOf(serviceInfo));
        if (runningServiceRecord == null)
            return null;
        UnbindRecord record = new UnbindRecord();
        record.setComponentName(runningServiceRecord.mComponent);
        record.setBindCount(runningServiceRecord.mConnections.size());
        record.setStartId(runningServiceRecord.mStarted ? runningServiceRecord.mStartId : 0);
        return record;
    }

    private void destroyIfIdle(RunningServiceRecord record) {
        IBActivityThread thread = record.mProcess.bActivityThread;
        if (thread == null || !record.isIdle()) {
            return;
        }
        try {
            thread.stopService(new Intent().setComponent(record.mComponent));
        } catch (RemoteException e) {
            // Its process is gone, and the service with it.
            mRunningServiceRecords.remove(record.mComponent);
        }
    }

    private Intent createStubServiceIntent(Intent targetIntent, RunningServiceRecord record) {
        Intent stub = new Intent();
        ComponentName stubComp = new ComponentName(BlackBoxCore.getHostPkg(), ProxyManifest.getProxyService(record.mProcess.bpid));
        stub.setComponent(stubComp);
        stub.setAction(UUID.randomUUID().toString());
        ProxyServiceRecord.saveStub(stub, targetIntent, record.mServiceInfo, record, record.mProcess.userId, record.mStartId);
        return stub;
    }

    private static ProcessRecord startProcess(ServiceInfo serviceInfo, int userId) {
        ProcessRecord process = BProcessManagerService.get().startProcessLocked(serviceInfo.packageName, serviceInfo.processName, userId, -1, Binder.getCallingPid());
        if (process == null) {
            throw new RuntimeException("Unable to create " + serviceInfo.name);
        }
        return process;
    }

    private RunningServiceRecord getOrCreateRunningServiceRecord(ServiceInfo serviceInfo, ProcessRecord process) {
        ComponentName component = componentOf(serviceInfo);
        RunningServiceRecord record = mRunningServiceRecords.get(component);
        // A service ends with its process.
        if (record == null || record.mProcess != process) {
            record = new RunningServiceRecord(component, serviceInfo, process);
            mRunningServiceRecords.put(component, record);
        }
        return record;
    }

    private static ComponentName componentOf(ServiceInfo serviceInfo) {
        return new ComponentName(serviceInfo.packageName, serviceInfo.name);
    }

    public RunningServiceInfo getRunningServiceInfo(String callerPackage, int userId) {
        ActivityManager manager = (ActivityManager)
                BlackBoxCore.getContext().getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningServiceInfo> runningServices = manager.getRunningServices(Integer.MAX_VALUE);
        Map<Integer, ActivityManager.RunningServiceInfo> serviceInfoMap = new HashMap<>();
        for (ActivityManager.RunningServiceInfo runningService : runningServices) {
            serviceInfoMap.put(runningService.pid, runningService);
        }

        RunningServiceInfo info = new RunningServiceInfo();
        for (RunningServiceRecord value : mRunningServiceRecords.values()) {
            ServiceInfo serviceInfo = value.mServiceInfo;
            ProcessRecord processRecord = BProcessManagerService.get().findProcessRecord(callerPackage, serviceInfo.processName, userId);
            if (processRecord == null)
                continue;
            ActivityManager.RunningServiceInfo runningServiceInfo = serviceInfoMap.get(processRecord.pid);
            if (runningServiceInfo != null) {
                runningServiceInfo.process = processRecord.processName;
                runningServiceInfo.service = new ComponentName(serviceInfo.packageName, serviceInfo.name);
                info.mRunningServiceInfoList.add(runningServiceInfo);
            }
        }
        return info;
    }

    public IBinder peekService(Intent intent, String resolvedType, int userId) {
        ResolveInfo resolveInfo = resolveService(intent, resolvedType, userId);
        if (resolveInfo == null)
            return null;
        ProcessRecord processRecord =
                BProcessManagerService.get().findProcessRecord(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.processName, userId);
        IBActivityThread thread = processRecord == null ? null : processRecord.bActivityThread;
        if (thread == null)
            return null;
        try {
            return thread.peekService(intent);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
        return null;
    }

    private ResolveInfo resolveService(Intent intent, String resolvedType, int userId) {
        return BPackageManagerService.get().resolveService(intent, 0, resolvedType, userId);
    }

    /** Also the service's token, by which it asks to stop itself. */
    static class RunningServiceRecord extends IEmpty.Stub {
        final ComponentName mComponent;
        final ServiceInfo mServiceInfo;
        final ProcessRecord mProcess;
        final Set<IBinder> mConnections = new HashSet<>();
        boolean mStarted;
        int mStartId;

        RunningServiceRecord(ComponentName component, ServiceInfo serviceInfo, ProcessRecord process) {
            mComponent = component;
            mServiceInfo = serviceInfo;
            mProcess = process;
        }

        int start() {
            mStarted = true;
            return ++mStartId;
        }

        /** [startId] is the last start the caller knows of, or -1 to stop whatever came after it. */
        boolean stop(int startId) {
            if (startId >= 0 && startId != mStartId) return false;
            mStarted = false;
            return true;
        }

        boolean isIdle() {
            return !mStarted && mConnections.isEmpty();
        }
    }
}
