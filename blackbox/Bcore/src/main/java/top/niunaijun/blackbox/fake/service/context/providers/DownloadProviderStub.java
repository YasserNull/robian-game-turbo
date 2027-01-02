package top.niunaijun.blackbox.fake.service.context.providers;

import android.app.DownloadManager;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.CursorWrapper;
import android.net.Uri;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.IOCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Android's download provider, as DownloadManager in a guest sees it.
 *
 * The provider writes the file itself, outside the guest, so no path redirect applies to it, and
 * it accepts only a folder of the calling package, which is the host. A destination in the
 * guest's own Android/data or Android/obb folder is therefore sent as the virtual folder that
 * stands for it, which is inside the host's. That is where the guest looks too, unless Shizuku
 * serves its real folder: then the finished file is copied there before the guest is told of it.
 */
public class DownloadProviderStub extends SystemProviderStub {
    private static final String TAG = "DownloadProviderStub";
    public static final String AUTHORITY = "downloads";

    // Columns of android.provider.Downloads.Impl, which is hidden.
    private static final String NOTIFICATION_PACKAGE = "notificationpackage";
    private static final String FILE_NAME_HINT = "hint";
    private static final String DATA = "_data";
    private static final String ID = "_id";
    private static final String STATUS = "status";
    // What DownloadManager calls DATA and STATUS in the projection it queries with.
    private static final String LOCAL_FILENAME = DownloadManager.COLUMN_LOCAL_FILENAME;
    private static final int STATUS_SUCCESS = 200;

    private static final Object sCopyLock = new Object();

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if (args != null) {
            if ("insert".equals(name)) {
                for (int i = 0; i < args.length; i++) {
                    if (args[i] instanceof ContentValues) args[i] = forHost((ContentValues) args[i]);
                }
            } else if ("call".equals(name) && args.length > 0
                    && BActivityThread.getAppPackageName().equals(args[0])) {
                args[0] = BlackBoxCore.getHostPkg(); // before Android 12 the caller is a plain name
            }
        }
        Object result;
        try {
            result = super.invoke(proxy, method, args);
        } catch (InvocationTargetException error) {
            throw error.getCause() != null ? error.getCause() : error;
        }
        if (result instanceof Cursor && IOCore.get().isExternalDataProxied()) {
            return new GuestCursor((Cursor) result);
        }
        return result;
    }

    private static ContentValues forHost(ContentValues request) {
        ContentValues values = new ContentValues(request);
        if (values.getAsString(NOTIFICATION_PACKAGE) != null) {
            // The package told when the download ends; the provider drops one the caller does not own.
            values.put(NOTIFICATION_PACKAGE, BlackBoxCore.getHostPkg());
        }
        String hint = values.getAsString(FILE_NAME_HINT);
        Uri uri = hint == null ? null : Uri.parse(hint);
        if (uri != null && "file".equals(uri.getScheme()) && uri.getPath() != null) {
            File file = toVirtual(uri.getPath());
            if (file != null) {
                File parent = file.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    Slog.w(TAG, "could not create " + parent);
                }
                values.put(FILE_NAME_HINT, Uri.fromFile(file).toString());
            }
        }
        String path = values.getAsString(DATA); // DownloadManager.addCompletedDownload
        File file = path == null ? null : toVirtual(path);
        if (file != null) values.put(DATA, file.getPath());
        return values;
    }

    /** The virtual file for a path in the guest's own external folders; null for any other path. */
    static File toVirtual(String path) {
        String guest = BActivityThread.getAppPackageName();
        int user = BActivityThread.getUserId();
        String[] storages = {
                realStorage(), "/sdcard", "/mnt/sdcard", "/storage/self/primary"
        };
        for (String storage : storages) {
            File data = under(path, storage + "/Android/data/" + guest, BEnvironment.getExternalDataDir(guest, user));
            if (data != null) return data;
            File obb = under(path, storage + "/Android/obb/" + guest, BEnvironment.getExternalObbDir(guest, user));
            if (obb != null) return obb;
        }
        return null;
    }

    /** The guest's own path for a virtual file; null for any other path. */
    static File toReal(String path) {
        String guest = BActivityThread.getAppPackageName();
        int user = BActivityThread.getUserId();
        File data = under(path, BEnvironment.getExternalDataDir(guest, user).getPath(),
                new File(realStorage(), "Android/data/" + guest));
        return data != null ? data : under(path, BEnvironment.getExternalObbDir(guest, user).getPath(),
                new File(realStorage(), "Android/obb/" + guest));
    }

    private static String realStorage() {
        return Environment.getExternalStorageDirectory().getPath();
    }

    private static File under(String path, String from, File to) {
        if (path.equals(from)) return to;
        return path.startsWith(from + "/") ? new File(to, path.substring(from.length() + 1)) : null;
    }

    /** Puts a finished download in place before the guest's receiver hears of it. */
    public static void onBroadcast(Intent intent) {
        if (intent == null || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())
                || !IOCore.get().isExternalDataProxied()) return;
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
        Uri uri = Uri.parse("content://" + AUTHORITY + "/my_downloads/" + id);
        try (Cursor cursor = BlackBoxCore.getContext().getContentResolver()
                .query(uri, new String[]{ID, STATUS, DATA}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                place(cursor.getLong(0), cursor.getInt(1), cursor.getString(2));
            }
        } catch (RuntimeException error) {
            Slog.e(TAG, "could not look up download " + id, error);
        }
    }

    /**
     * Copies a finished file to the guest's real folder, once. The virtual copy stays until the
     * download is removed, because openDownloadedFile reads it.
     *
     * @return where the guest finds the file
     */
    static String place(long id, int status, String path) {
        File target = path == null ? null : toReal(path);
        if (target == null) return path;
        if (status != STATUS_SUCCESS) return target.getPath();
        File source = new File(path);
        File done = new File(source.getParentFile(), ".placed-" + id);
        synchronized (sCopyLock) {
            if (done.exists() || !source.isFile()) return target.getPath();
            File part = new File(target.getPath() + ".part");
            try {
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("could not create " + parent);
                }
                try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(part)) {
                    byte[] buffer = new byte[1 << 20];
                    for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                }
                if (!part.renameTo(target)) throw new IOException("could not rename " + part);
                if (!done.createNewFile()) throw new IOException("could not create " + done);
            } catch (IOException error) {
                Slog.e(TAG, "could not place download " + id + " in " + target, error);
                part.delete();
                return path; // the virtual copy, which the guest can still read
            }
        }
        return target.getPath();
    }

    private static final class GuestCursor extends CursorWrapper {
        GuestCursor(Cursor cursor) {
            super(cursor);
        }

        @Override
        public String getString(int column) {
            String value = super.getString(column);
            if (value == null) return null;
            String name = getColumnName(column);
            if (!DATA.equals(name) && !LOCAL_FILENAME.equals(name)) return value;
            int id = getColumnIndex(ID);
            int status = getColumnIndex(STATUS);
            return id < 0 || status < 0 ? value : place(getLong(id), getInt(status), value);
        }
    }
}
