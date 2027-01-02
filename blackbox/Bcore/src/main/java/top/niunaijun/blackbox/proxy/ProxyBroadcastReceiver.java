package top.niunaijun.blackbox.proxy;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

import top.niunaijun.blackbox.core.system.am.BroadcastManager;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;
import top.niunaijun.blackbox.proxy.record.ProxyPendingRecord;


/** Receives for the receivers of the guests' manifests, always in the server's process. */
public class ProxyBroadcastReceiver extends BroadcastReceiver {
    public static final String TAG = "ProxyBroadcastReceiver";

    private final ComponentName mReceiver;

    /** The one in Bcore's manifest: it receives what names the guest's receiver, and the guests' pending intents. */
    public ProxyBroadcastReceiver() {
        this(null);
    }

    /** Stands for one receiver of a guest's manifest, registered with its filters. */
    public ProxyBroadcastReceiver(ComponentName receiver) {
        mReceiver = receiver;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        intent.setExtrasClassLoader(context.getClassLoader());
        ProxyPendingRecord pending = mReceiver == null ? ProxyPendingRecord.create(intent) : null;
        if (pending != null && pending.mTarget != null) {
            BroadcastManager.get().send(pending, intent, goAsync());
            return;
        }
        ProxyBroadcastRecord record = ProxyBroadcastRecord.create(intent);
        Intent target = record.mIntent;
        if (mReceiver == null) {
            if (target == null || target.getComponent() == null) return;
            BroadcastManager.get().deliver(target.getComponent(), target, record.mUserId, true, goAsync());
            return;
        }
        if (target == null) {
            // Sent by Android, not by a guest. The end of a download is addressed to the host,
            // in whose name the guest asked for it.
            if (!DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
            BroadcastManager.get().deliver(mReceiver, intent, record.mUserId, false, goAsync());
            return;
        }
        if ((target.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) != 0) return;
        String packageName = target.getPackage();
        if (packageName != null && !packageName.equals(mReceiver.getPackageName())) return;
        // Since Android 8, a broadcast that does not name the app starts none of its processes.
        BroadcastManager.get().deliver(mReceiver, target, record.mUserId, packageName != null, goAsync());
    }
}
