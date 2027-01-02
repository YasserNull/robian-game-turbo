package top.niunaijun.blackbox.entity;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A guest's service in its process, and the intents it is bound with. */
public class ServiceRecord {
    private final Service mService;
    private final Map<Intent.FilterComparison, BoundInfo> mBounds = new ConcurrentHashMap<>();

    private static class BoundInfo {
        volatile IBinder mIBinder;
        int mConnections;
        boolean mRebind;
    }

    public ServiceRecord(Service service) {
        mService = service;
    }

    public Service getService() {
        return mService;
    }

    public IBinder getBinder(Intent intent) {
        BoundInfo boundInfo = mBounds.get(new Intent.FilterComparison(intent));
        return boundInfo == null ? null : boundInfo.mIBinder;
    }

    public void addBinder(Intent intent, final IBinder iBinder) {
        final Intent.FilterComparison filterComparison = new Intent.FilterComparison(intent);
        final BoundInfo boundInfo = mBounds.get(filterComparison);
        if (boundInfo == null || iBinder == null) return;
        boundInfo.mIBinder = iBinder;
        try {
            // Of another process when the service hands on a binder it got there.
            iBinder.linkToDeath(() -> boundInfo.mIBinder = null, 0);
        } catch (RemoteException e) {
            boundInfo.mIBinder = null;
        }
    }

    public void addConnection(Intent intent) {
        Intent.FilterComparison filterComparison = new Intent.FilterComparison(intent);
        BoundInfo boundInfo = mBounds.get(filterComparison);
        if (boundInfo == null) {
            boundInfo = new BoundInfo();
            mBounds.put(filterComparison, boundInfo);
        }
        boundInfo.mConnections++;
    }

    /** Whether that was the last connection with this intent. */
    public boolean removeConnection(Intent intent) {
        BoundInfo boundInfo = mBounds.get(new Intent.FilterComparison(intent));
        return boundInfo != null && boundInfo.mConnections > 0 && --boundInfo.mConnections == 0;
    }

    public boolean isBound() {
        for (BoundInfo boundInfo : mBounds.values()) {
            if (boundInfo.mConnections > 0) return true;
        }
        return false;
    }

    /** What onUnbind() answered: whether the next connection is told to the service by onRebind(). */
    public void setRebind(Intent intent, boolean rebind) {
        BoundInfo boundInfo = mBounds.get(new Intent.FilterComparison(intent));
        if (boundInfo != null) boundInfo.mRebind = rebind;
    }

    public boolean takeRebind(Intent intent) {
        BoundInfo boundInfo = mBounds.get(new Intent.FilterComparison(intent));
        boolean rebind = boundInfo != null && boundInfo.mRebind;
        if (rebind) boundInfo.mRebind = false;
        return rebind;
    }
}
