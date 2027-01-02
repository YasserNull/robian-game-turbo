package top.niunaijun.blackbox.core.system.am;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Process;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.GmsCore;
import top.niunaijun.blackbox.core.IBActivityThread;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.pm.BPackage;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.core.system.pm.BPackageSettings;
import top.niunaijun.blackbox.core.system.pm.PackageMonitor;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.entity.am.ReceiverData;
import top.niunaijun.blackbox.proxy.ProxyBroadcastReceiver;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ActivityManagerCompat;

import static android.content.pm.PackageManager.GET_META_DATA;


public class BroadcastManager implements PackageMonitor {
    public static final String TAG = "BroadcastManager";

    public static final int TIMEOUT = 9000;

    public static final int MSG_TIME_OUT = 1;

    private static BroadcastManager sBroadcastManager;

    private final BActivityManagerService mAms;
    private final BPackageManagerService mPms;
    private final Map<String, List<BroadcastReceiver>> mReceivers = new HashMap<>();
    /** The broadcasts Android waits for. */
    private final Map<String, PendingResultData> mReceiversData = new HashMap<>();
    private final Map<String, ThreadPoolExecutor> mLanes = new HashMap<>();

    private final Handler mHandler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            super.handleMessage(msg);
            switch (msg.what) {
                case MSG_TIME_OUT:
                    Slog.d(TAG, "Timeout Receiver: " + msg.obj);
                    finishBroadcast((PendingResultData) msg.obj);
                    break;
            }
        }
    };

    public static BroadcastManager get() {
        return sBroadcastManager;
    }

    public static BroadcastManager startSystem(BActivityManagerService ams, BPackageManagerService pms) {
        if (sBroadcastManager == null) {
            synchronized (BroadcastManager.class) {
                if (sBroadcastManager == null) {
                    sBroadcastManager = new BroadcastManager(ams, pms);
                }
            }
        }
        return sBroadcastManager;
    }

    public BroadcastManager(BActivityManagerService ams, BPackageManagerService pms) {
        mAms = ams;
        mPms = pms;
    }

    public void startup() {
        mPms.addPackageMonitor(this);
        List<BPackageSettings> bPackageSettings = mPms.getBPackageSettings();
        for (BPackageSettings bPackageSetting : bPackageSettings) {
            BPackage bPackage = bPackageSetting.pkg;
            registerPackage(bPackage);
        }
    }

    private void registerPackage(BPackage bPackage) {
        synchronized (mReceivers) {
            Slog.d(TAG, "register: " + bPackage.packageName + ", size: " + bPackage.receivers.size());
            for (BPackage.Activity receiver : bPackage.receivers) {
                if (receiver.intents.isEmpty()) continue;
                // One for all the filters of a receiver: Android delivers a broadcast once to each
                // receiver, however many of its filters match.
                ProxyBroadcastReceiver proxyBroadcastReceiver = new ProxyBroadcastReceiver(receiver.getComponentName());
                for (BPackage.ActivityIntentInfo intent : receiver.intents) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        BlackBoxCore.getContext().registerReceiver(proxyBroadcastReceiver, intent.intentFilter, Context.RECEIVER_EXPORTED);
                    }else{
                        BlackBoxCore.getContext().registerReceiver(proxyBroadcastReceiver, intent.intentFilter);
                    }
                }
                addReceiver(bPackage.packageName, proxyBroadcastReceiver);
            }
        }
    }

    private void addReceiver(String packageName, BroadcastReceiver receiver) {
        List<BroadcastReceiver> broadcastReceivers = mReceivers.get(packageName);
        if (broadcastReceivers == null) {
            broadcastReceivers = new ArrayList<>();
            mReceivers.put(packageName, broadcastReceivers);
        }
        broadcastReceivers.add(receiver);
    }

    /** What Android is given to send in place of a guest's [intent]: it reaches the host, with the intent inside. */
    public static Intent standIn(Intent intent, int userId) {
        // Android picks the receivers by the action, the data and the categories.
        Intent standIn = intent.cloneFilter();
        standIn.setPackage(BlackBoxCore.getHostPkg());
        // A receiver named by the intent is found by the host's own, see ProxyBroadcastReceiver.
        standIn.setComponent(intent.getComponent() == null ? null
                : new ComponentName(BlackBoxCore.getHostPkg(), ProxyBroadcastReceiver.class.getName()));
        standIn.setFlags(intent.getFlags() & Intent.FLAG_RECEIVER_FOREGROUND);
        ProxyBroadcastRecord.saveStub(standIn, intent, userId);
        return standIn;
    }

    /**
     * Has [receiver] of the user's guest receive [intent], and finishes [result] with its answer.
     * With [start], its process is started when it does not run.
     */
    public void deliver(ComponentName receiver, Intent intent, int userId, boolean start, BroadcastReceiver.PendingResult result) {
        ActivityInfo info = mPms.getReceiverInfo(receiver, GET_META_DATA, userId);
        if (info == null) {
            Slog.d(TAG, "No such receiver: " + receiver);
            result.finish();
            return;
        }
        ReceiverData data = new ReceiverData();
        data.intent = new Intent(intent).setComponent(receiver);
        data.activityInfo = info;
        data.data = new PendingResultData(result);
        synchronized (mReceiversData) {
            mReceiversData.put(data.data.mBToken, data.data);
            mHandler.sendMessageDelayed(Message.obtain(mHandler, MSG_TIME_OUT, data.data), TIMEOUT);
        }
        getLane(userId + "/" + info.packageName + "/" + info.processName).execute(() -> {
            try {
                IBActivityThread thread = getThread(info, userId, start);
                if (thread != null) {
                    thread.scheduleReceiver(data);
                    return;
                }
            } catch (Throwable e) {
                Slog.w(TAG, "Could not deliver " + data.intent, e);
            }
            finishBroadcast(data.data);
        });
    }

    /**
     * Has the user's Play services register the device with Google, unless they did lately. On a phone
     * they do so as it starts, and a virtual user never starts: without it no message token is given out.
     */
    public void askToCheckIn(int userId) {
        Intent intent = new Intent("android.server.checkin.CHECKIN").setPackage(GmsCore.GMS_PKG);
        BlackBoxCore.getContext().sendBroadcast(standIn(intent, userId));
    }

    /** Does what a guest's pending intent is for. Android sent [received] for it, with what the sender added. */
    public void send(ProxyPendingRecord pending, Intent received, BroadcastReceiver.PendingResult result) {
        Intent target = pending.fillIn(received);
        int userId = pending.mUserId;
        if (pending.mType == ActivityManagerCompat.INTENT_SENDER_BROADCAST) {
            if (target.getComponent() != null) {
                deliver(target.getComponent(), target, userId, true, result);
            } else {
                BlackBoxCore.getContext().sendBroadcast(standIn(target, userId));
                result.finish();
            }
            return;
        }
        // The service's process may have to start first.
        String packageName = target.getComponent() != null ? target.getComponent().getPackageName() : target.getPackage();
        getLane(userId + "/" + packageName).execute(() -> {
            try {
                if (mayStart(packageName, userId)) {
                    mAms.startService(target, target.resolveTypeIfNeeded(BlackBoxCore.getContext().getContentResolver()),
                            pending.mType == ActivityManagerCompat.INTENT_SENDER_FOREGROUND_SERVICE, userId);
                }
            } catch (Throwable e) {
                Slog.w(TAG, "Could not start " + target, e);
            }
            result.finish();
        });
    }

    /** Google's packages set alarms for ever: without an app to serve, they would keep the phone awake. */
    private static boolean mayStart(String packageName, int userId) {
        return !GmsCore.isGoogleAppOrService(packageName) || BProcessManagerService.get().isAppRunning(userId);
    }

    /**
     * Where deliveries to a process wait, as it may have to start first: in order, and without
     * holding up those to other processes. Its thread ends by itself.
     */
    private Executor getLane(String process) {
        synchronized (mLanes) {
            ThreadPoolExecutor lane = mLanes.get(process);
            if (lane == null) {
                lane = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
                lane.allowCoreThreadTimeOut(true);
                mLanes.put(process, lane);
            }
            return lane;
        }
    }

    private static IBActivityThread getThread(ActivityInfo info, int userId, boolean start) {
        BProcessManagerService processes = BProcessManagerService.get();
        ProcessRecord process = processes.findProcessRecord(info.packageName, info.processName, userId);
        if (start && (process != null || mayStart(info.packageName, userId))) {
            process = processes.startProcessLocked(info.packageName, info.processName, userId, -1, Process.myPid());
        }
        // One that is still starting has no receiver yet, like one that does not run.
        return process == null ? null : process.bActivityThread;
    }

    /** Gives Android the answer of a receiver. */
    public void finishBroadcast(PendingResultData data) {
        synchronized (mReceiversData) {
            PendingResultData expected = mReceiversData.remove(data.mBToken);
            // It took too long, and Android was answered without it.
            if (expected == null) return;
            mHandler.removeMessages(MSG_TIME_OUT, expected);
        }
        BroadcastReceiver.PendingResult result = data.build();
        if (data.mAbortBroadcast) result.abortBroadcast();
        result.finish();
    }

    private void unregisterPackage(String packageName) {
        synchronized (mReceivers) {
            List<BroadcastReceiver> broadcastReceivers = mReceivers.remove(packageName);
            if (broadcastReceivers == null) return;
            Slog.d(TAG, "unregisterReceiver Package: " + packageName + ", size: " + broadcastReceivers.size());
            for (BroadcastReceiver broadcastReceiver : broadcastReceivers) {
                try {
                    BlackBoxCore.getContext().unregisterReceiver(broadcastReceiver);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    public void onPackageUninstalled(String packageName, boolean removeApp, int userId) {
        if (removeApp) {
            unregisterPackage(packageName);
        }
    }

    @Override
    public void onPackageInstalled(String packageName, int userId) {
        synchronized (mReceivers) {
            // Those of the version before an update.
            unregisterPackage(packageName);
            BPackageSettings bPackageSetting = mPms.getBPackageSetting(packageName);
            if (bPackageSetting != null) {
                registerPackage(bPackageSetting.pkg);
            }
        }
    }
}
