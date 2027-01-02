package top.niunaijun.blackbox.core.system;

import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cleans up after processes that died, on a thread of its own. Android tells of each connection of a dead
 * process on a binder thread. They wait for locks that are held while a process starts, and a starting
 * process needs a binder thread of this server: Play services, which restarts itself and has many
 * connections, left none, and every guest waited for good.
 */
public final class DeathNotices {
    private static final ExecutorService sWorker = Executors.newSingleThreadExecutor(
            work -> new Thread(work, "DeathNotices"));

    private DeathNotices() {
    }

    /** Returns at once; the work is done in the order given. */
    public static void handle(Runnable work) {
        sWorker.execute(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                // As Android does with a death notice that fails: the server goes on.
                Log.w("DeathNotices", "Cleaning up after a process failed", e);
            }
        });
    }
}
