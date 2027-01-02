package top.niunaijun.blackbox.fake.delegate;

import android.database.IContentObserver;
import android.net.Uri;
import android.os.IBinder;
import android.os.RemoteException;

import java.util.HashMap;
import java.util.Map;

import top.niunaijun.blackbox.proxy.ProxyManifest;

/**
 * A guest's content observer, as Android knows it. Android does not know the providers of the
 * virtual user and refuses their URIs, so they go to it as paths of a provider of the host:
 * content://[authority]/[path] as content://[host provider]/[user]/[authority]/[path]. It tells
 * those who watch a path of its changes as ever, and here the URI becomes the guest's again.
 */
public class ContentObserverDelegate extends IContentObserver.Stub {
    private static final Map<IBinder, ContentObserverDelegate> sDelegates = new HashMap<>();

    private final IContentObserver mBase;

    private ContentObserverDelegate(IContentObserver base) {
        mBase = base;
    }

    /** What stands for [observer], the same one each time: Android tells observers apart by their binder. */
    public static synchronized IContentObserver register(IContentObserver observer) {
        ContentObserverDelegate delegate = sDelegates.get(observer.asBinder());
        if (delegate == null) {
            delegate = new ContentObserverDelegate(observer);
            sDelegates.put(observer.asBinder(), delegate);
        }
        return delegate;
    }

    /** What stands for [observer], or itself when it watches nothing. */
    public static synchronized IContentObserver find(IContentObserver observer) {
        ContentObserverDelegate delegate = sDelegates.get(observer.asBinder());
        return delegate == null ? observer : delegate;
    }

    public static synchronized IContentObserver unregister(IContentObserver observer) {
        ContentObserverDelegate delegate = sDelegates.remove(observer.asBinder());
        return delegate == null ? observer : delegate;
    }

    public static Uri toHost(Uri uri, int userId) {
        String path = uri.getEncodedPath();
        return uri.buildUpon()
                .authority(ProxyManifest.getBindProvider())
                .encodedPath("/" + userId + "/" + Uri.encode(uri.getAuthority()) + (path == null ? "" : path))
                .build();
    }

    private static Uri toGuest(Uri uri) {
        if (uri == null || !ProxyManifest.getBindProvider().equals(uri.getAuthority())) return uri;
        String path = uri.getEncodedPath();
        int authority = path.indexOf('/', 1) + 1;
        int rest = path.indexOf('/', authority);
        if (rest < 0) rest = path.length();
        return uri.buildUpon()
                .authority(Uri.decode(path.substring(authority, rest)))
                .encodedPath(path.substring(rest))
                .build();
    }

    // Android 10 and older.
    @Override
    public void onChange(boolean selfUpdate, Uri uri, int userId) throws RemoteException {
        mBase.onChange(selfUpdate, toGuest(uri), userId);
    }

    @Override
    public void onChangeEtc(boolean selfUpdate, Uri[] uris, int flags, int userId) throws RemoteException {
        for (int i = 0; i < uris.length; i++) {
            uris[i] = toGuest(uris[i]);
        }
        mBase.onChangeEtc(selfUpdate, uris, flags, userId);
    }
}
