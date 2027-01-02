package top.niunaijun.blackbox.core.system;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Who waits when processes die. */
public class DeathNoticesTest {
    @Test(timeout = 10_000)
    public void theTellerNeverWaitsForTheLockOfTheWork() throws Exception {
        Object lock = new Object();
        List<Integer> done = new ArrayList<>();
        CountDownLatch all = new CountDownLatch(50);
        synchronized (lock) { // held while a process starts
            for (int i = 0; i < 50; i++) {
                int number = i;
                DeathNotices.handle(() -> {
                    synchronized (lock) {
                        done.add(number);
                    }
                    all.countDown();
                });
            }
            assertEquals(50, all.getCount());
        }
        assertTrue(all.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 50; i++) assertEquals(i, (int) done.get(i));
    }

    @Test(timeout = 10_000)
    public void oneThatFailsDoesNotStopTheNext() throws Exception {
        CountDownLatch next = new CountDownLatch(1);
        DeathNotices.handle(() -> {
            throw new IllegalStateException("meant to fail");
        });
        DeathNotices.handle(next::countDown);
        assertTrue(next.await(5, TimeUnit.SECONDS));
    }
}
