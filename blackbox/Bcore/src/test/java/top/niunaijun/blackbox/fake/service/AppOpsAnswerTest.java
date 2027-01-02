package top.niunaijun.blackbox.fake.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.app.AppOpsManager;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.List;

/** The answer must fit the method, or the framework's own code in the guest fails on it. */
public class AppOpsAnswerTest {
    /** Stands for android.app.SyncNotedAppOp, whose constructor the SDK does not show. */
    public static final class SyncNotedAppOp {
        final int mode;
        final int op;
        final String tag;
        final String packageName;

        public SyncNotedAppOp(int mode, int op, String tag, String packageName) {
            this.mode = mode;
            this.op = op;
            this.tag = tag;
            this.packageName = packageName;
        }
    }

    /** Shapes from IAppOpsService.aidl: Android 11's noteOperation, and the later ones. */
    public interface Service {
        int checkOperation(int op, int uid, String packageName);

        int noteOperationR(int op, int uid, String packageName, String tag, boolean async, String message, boolean collect);

        SyncNotedAppOp noteOperation(int op, int uid, String packageName, String tag, boolean async, String message, boolean collect);

        SyncNotedAppOp startOperation(Object client, int op, int uid, String packageName, String tag, boolean byDefault);

        SyncNotedAppOp noteProxyOperation(int op, Object attributionSource, boolean async, String message);

        boolean isOperationActive(int op, int uid, String packageName);

        List<Object> getPackagesForOps(int[] ops);

        void startWatchingMode(int op, String packageName, Object callback);
    }

    private final Service service = (Service) Proxy.newProxyInstance(Service.class.getClassLoader(),
            new Class<?>[]{Service.class}, (proxy, method, args) -> IAppOpsManagerProxy.allowed(method, args));

    @Test
    public void plainModes() {
        assertEquals(AppOpsManager.MODE_ALLOWED, service.checkOperation(27, 10123, "a.b"));
        assertEquals(AppOpsManager.MODE_ALLOWED, service.noteOperationR(27, 10123, "a.b", null, false, null, false));
    }

    @Test
    public void notedOperationNamesWhatWasNoted() {
        SyncNotedAppOp noted = service.noteOperation(27, 10123, "a.b", "tag", false, "message", false);
        assertEquals(AppOpsManager.MODE_ALLOWED, noted.mode);
        assertEquals(27, noted.op);
        assertEquals("tag", noted.tag);
        assertEquals("a.b", noted.packageName);
    }

    @Test
    public void startedOperationHasAClientFirst() {
        SyncNotedAppOp started = service.startOperation(new Object(), 26, 10123, "a.b", null, true);
        assertEquals(26, started.op);
        assertNull(started.tag);
        assertEquals("a.b", started.packageName);
        assertEquals(26, service.startOperation(null, 26, 10123, "a.b", null, true).op);
    }

    @Test
    public void proxiedOperationHasNoNames() {
        SyncNotedAppOp noted = service.noteProxyOperation(26, new Object(), false, "message");
        assertEquals(26, noted.op);
        assertNull(noted.tag);
        assertNull(noted.packageName);
    }

    @Test
    public void everythingElse() {
        assertEquals(false, service.isOperationActive(26, 10123, "a.b"));
        assertNull(service.getPackagesForOps(new int[]{26}));
        service.startWatchingMode(26, "a.b", null);
    }
}
