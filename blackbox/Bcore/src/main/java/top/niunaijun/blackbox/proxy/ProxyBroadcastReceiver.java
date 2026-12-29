package top.niunaijun.blackbox.proxy;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.RemoteException;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.entity.am.PendingResultData;
import top.niunaijun.blackbox.proxy.record.ProxyBroadcastRecord;


public class ProxyBroadcastReceiver extends BroadcastReceiver {
    public static final String TAG = "ProxyBroadcastReceiver";

    private final String mPackageName;

    /** The one in Bcore's manifest, which only guests send to. */
    public ProxyBroadcastReceiver() {
        this(null);
    }

    /** Stands for one receiver of the guest [packageName]'s manifest. */
    public ProxyBroadcastReceiver(String packageName) {
        mPackageName = packageName;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        intent.setExtrasClassLoader(context.getClassLoader());
        ProxyBroadcastRecord record = ProxyBroadcastRecord.create(intent);
        if (record.mIntent == null) {
            // Sent by Android, not by a guest. The end of a download is addressed to the host,
            // in whose name the guest asked for it.
            if (mPackageName == null || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
            record.mIntent = new Intent(intent).setPackage(mPackageName);
        }
        PendingResult pendingResult = goAsync();
        try {
            BlackBoxCore.getBActivityManager().scheduleBroadcastReceiver(record.mIntent, new PendingResultData(pendingResult), record.mUserId);
        } catch (RemoteException e) {
            pendingResult.finish();
        }
    }
}