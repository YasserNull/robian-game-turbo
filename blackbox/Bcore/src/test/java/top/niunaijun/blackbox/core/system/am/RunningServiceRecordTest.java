package top.niunaijun.blackbox.core.system.am;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.os.Binder;
import android.os.IBinder;

import org.junit.Test;

/** When a guest's service ends. */
public class RunningServiceRecordTest {
    private final ActiveServices.RunningServiceRecord service =
            new ActiveServices.RunningServiceRecord(null, null, null);

    @Test
    public void startIdsCountTheStarts() {
        assertEquals(1, service.start());
        assertEquals(2, service.start());
    }

    @Test
    public void anOldStartIdDoesNotStopIt() {
        int first = service.start();
        int second = service.start();
        assertFalse(service.stop(first));
        assertFalse(service.isIdle());
        assertTrue(service.stop(second));
        assertTrue(service.isIdle());
    }

    @Test
    public void stoppingWithoutAStartIdAlwaysDoes() {
        service.start();
        service.start();
        assertTrue(service.stop(-1));
        assertTrue(service.isIdle());
    }

    @Test
    public void aConnectionKeepsItAfterItIsStopped() {
        IBinder connection = new Binder();
        service.mConnections.add(connection);
        service.start();
        service.stop(-1);
        assertFalse(service.isIdle());
        service.mConnections.remove(connection);
        assertTrue(service.isIdle());
    }
}
