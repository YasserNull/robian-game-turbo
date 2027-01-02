package top.niunaijun.blackbox.fake.delegate;

import android.content.IIntentReceiver;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import black.android.app.BRActivityThread;
import black.android.content.BRBroadcastReceiverPendingResultM;
import black.android.content.BRIIntentReceiver;
import top.niunaijun.blackbox.fake.service.context.providers.DownloadProviderStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.frameworks.BPackageManager;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;


public class InnerReceiverDelegate extends IIntentReceiver.Stub {
    public static final String TAG = "InnerReceiverDelegate";

    /** PendingResult.TYPE_REGISTERED. */
    private static final int TYPE_REGISTERED = 1;

    private static final Map<IBinder, InnerReceiverDelegate> sInnerReceiverDelegate = new HashMap<>();
    private final WeakReference<IIntentReceiver> mIntentReceiver;

    private InnerReceiverDelegate(IIntentReceiver iIntentReceiver) {
        this.mIntentReceiver = new WeakReference<>(iIntentReceiver);
    }

    public static InnerReceiverDelegate getDelegate(IBinder iBinder) {
        return sInnerReceiverDelegate.get(iBinder);
    }

    public static IIntentReceiver createProxy(IIntentReceiver base) {
        if (base instanceof InnerReceiverDelegate) {
            return base;
        }
        final IBinder iBinder = base.asBinder();
        InnerReceiverDelegate delegate = sInnerReceiverDelegate.get(iBinder);
        if (delegate == null) {
            try {
                iBinder.linkToDeath(new DeathRecipient() {
                    @Override
                    public void binderDied() {
                        sInnerReceiverDelegate.remove(iBinder);
                        iBinder.unlinkToDeath(this, 0);
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
            delegate = new InnerReceiverDelegate(base);
            sInnerReceiverDelegate.put(iBinder, delegate);
        }
        return delegate;
    }

    /** All guests are one app to Android, which gives a broadcast to the receivers of each. */
    private static boolean isForGuest(ProxyBroadcastRecord record) {
        if (record.mUserId != BActivityThread.getUserId()) return false;
        String packageName = record.mIntent.getPackage();
        return packageName == null || packageName.equals(BActivityThread.getAppPackageName())
                || Arrays.asList(BPackageManager.get().getPackagesForUid(BActivityThread.getBUid())).contains(packageName);
    }

    @Override
    public void performReceive(Intent intent, int resultCode, String data, Bundle extras, boolean ordered, boolean sticky, int sendingUser) throws RemoteException {
        intent.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
        ProxyBroadcastRecord proxyBroadcastRecord = ProxyBroadcastRecord.create(intent);
        if (proxyBroadcastRecord.mIntent != null && !isForGuest(proxyBroadcastRecord)) {
            if (ordered) {
                // Android waits for the answer of every receiver before it goes on to the next.
                IBinder token = Build.VERSION.SDK_INT >= 34
                        ? BRActivityThread.get(BlackBoxCore.mainThread()).getApplicationThread() : asBinder();
                BRBroadcastReceiverPendingResultM.get()._new(resultCode, data, extras, TYPE_REGISTERED, true, sticky,
                        token, sendingUser, intent.getFlags()).finish();
            }
            return;
        }
        Intent perIntent;
        if (proxyBroadcastRecord.mIntent != null) {
            proxyBroadcastRecord.mIntent.setExtrasClassLoader(BlackBoxCore.getApplication().getClassLoader());
            perIntent = proxyBroadcastRecord.mIntent;
        } else {
            perIntent = intent;
        }
        DownloadProviderStub.onBroadcast(perIntent);
        IIntentReceiver iIntentReceiver = mIntentReceiver.get();
        if (iIntentReceiver != null) {
            BRIIntentReceiver.get(iIntentReceiver).performReceive(perIntent, resultCode, data, extras, ordered, sticky, sendingUser);
        }
    }
}
