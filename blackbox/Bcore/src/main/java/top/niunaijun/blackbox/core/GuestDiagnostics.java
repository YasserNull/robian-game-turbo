package top.niunaijun.blackbox.core;

import android.content.Context;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/** Bounded, per-process diagnostic journal. No guest behavior is changed by recording. */
public final class GuestDiagnostics {
    private static final String TAG = "GuestCrash";
    private static final int LIMIT = 128 * 1024;
    private static RandomAccessFile journal;
    private static RandomAccessFile crash;
    private static File nativeFile;
    private static File logFile;
    private static String guest;
    private static String process;
    private static boolean target;
    private static boolean fatalWritten;
    private static boolean writing;
    private static long window;
    private static int count;
    private static int dropped;
    private GuestDiagnostics() {}

    /** Called before guest IO redirection and Application creation. */
    public static synchronized void start(Context host, String packageName, String processName) {
        if (journal != null || writing) return;
        writing = true;
        try {
            File root = host.getFilesDir();
            File marker = new File(root, "virtual-diagnostic-session");
            String session;
            String selected;
            try (BufferedReader reader = new BufferedReader(new FileReader(marker))) {
                session = reader.readLine();
                selected = reader.readLine();
            }
            if (session == null || !session.matches("[0-9]{1,19}") || selected == null) return;
            File dir = new File(root, "virtual-diagnostics/" + session);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            String pid = Integer.toString(Process.myPid());
            Properties identity = new Properties();
            identity.setProperty("package", packageName);
            identity.setProperty("process", processName);
            identity.setProperty("bound_at", Long.toString(System.currentTimeMillis()));
            try (FileOutputStream out = new FileOutputStream(new File(dir, pid + ".identity"))) {
                identity.store(out, "Guest process identity");
            }
            guest = packageName;
            process = processName;
            target = packageName.equals(selected);
            journal = new RandomAccessFile(new File(dir, pid + ".events"), "rw");
            journal.setLength(0);
            crash = new RandomAccessFile(new File(dir, pid + ".java"), "rw");
            crash.setLength(0);
            nativeFile = new File(dir, pid + ".native");
            logFile = new File(dir, pid + ".log");
        } catch (Throwable ignored) {
            // Diagnostics must not prevent guest startup.
        } finally {
            writing = false;
        }
        event("BIND", "package=" + packageName + " process=" + processName, null);
        if (target && journal != null) {
            startTracerObservation();
            startFrameWatch();
        }
    }

    private static final long FRAMES_STOPPED_MS = 6000;
    private static final int STACK_DUMPS = 2;
    private static final int STACK_FRAMES = 30;

    /**
     * When a game that was presenting frames stops for a few seconds, logs where
     * each of its threads is: the Java stack of every thread, and for every
     * native thread its kernel state and wait channel (futex, binder, ...). A
     * game that freezes without crashing leaves nothing else to find the cause.
     * Observation only; also fires when the game is simply sent to the background.
     */
    private static void startFrameWatch() {
        Thread watcher = new Thread(() -> {
            long last = -1, changedAt = SystemClock.uptimeMillis();
            boolean dumped = false;
            int dumps = 0;
            while (dumps < STACK_DUMPS) {
                try { Thread.sleep(1000); } catch (InterruptedException stopped) { return; }
                long frames;
                try {
                    frames = NativeCore.getVirtualPresentedFrames();
                } catch (Throwable notLoaded) {
                    continue;
                }
                long now = SystemClock.uptimeMillis();
                if (frames != last) {
                    last = frames;
                    changedAt = now;
                    dumped = false;
                } else if (frames > 0 && !dumped && now - changedAt >= FRAMES_STOPPED_MS) {
                    dumped = true;
                    dumps++;
                    dumpThreads(frames, now - changedAt);
                }
            }
        }, "FrameWatch");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static void dumpThreads(long frames, long stoppedMs) {
        String diag = "VirtualDiag";
        Log.i(diag, "Frames stopped: none presented for " + stoppedMs + " ms after " + frames
                + "; thread states follow");
        for (java.util.Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            StackTraceElement[] stack = entry.getValue();
            StringBuilder text = new StringBuilder("Java thread \"").append(thread.getName()).append("\" ")
                    .append(thread.getState());
            for (int i = 0; i < stack.length && i < STACK_FRAMES; ++i) text.append("\n    at ").append(stack[i]);
            if (stack.length > STACK_FRAMES) text.append("\n    ...");
            Log.i(diag, text.toString());
        }
        File[] tasks = new File("/proc/self/task").listFiles();
        if (tasks == null) return;
        StringBuilder text = new StringBuilder("Native threads (tid name state wait):");
        for (File task : tasks) {
            String stat = readFirstLine(new File(task, "stat"));
            String wchan = readFirstLine(new File(task, "wchan"));
            if (stat == null) continue;
            int open = stat.indexOf('('), close = stat.lastIndexOf(')');
            if (open < 0 || close < open || close + 2 >= stat.length()) continue;
            text.append("\n  ").append(task.getName()).append(' ').append(stat, open + 1, close)
                    .append(' ').append(stat.charAt(close + 2)).append(' ')
                    .append(wchan == null || wchan.isEmpty() ? "-" : wchan);
            if (text.length() > 3500) {
                Log.i(diag, text.toString());
                text.setLength(0);
                text.append("Native threads (continued):");
            }
        }
        Log.i(diag, text.toString());
    }

    private static String readFirstLine(File file) {
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            return reader.readLine();
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    // Observation only: read the kernel's reported TracerPid of our own process.
    // Do not attach, detach, signal, modify or interfere with another process.
    private static void startTracerObservation() {
        try {
            Thread watcher = new Thread(() -> {
                String previous = null;
                // Startup is the reported failure window. Stop after 60 seconds.
                long deadline = SystemClock.elapsedRealtime() + 60000;
                while (SystemClock.elapsedRealtime() < deadline) {
                    String tracer = readTracerPid();
                    if (!tracer.equals(previous)) {
                        event("TRACER_STATUS", "TracerPid=" + tracer, null);
                        Log.i("GuestCrashEvidence", "pid=" + Process.myPid() + " TracerPid=" + tracer);
                        previous = tracer;
                    }
                    try { Thread.sleep(500); }
                    catch (InterruptedException interrupted) { return; }
                }
            }, "tracer-observer");
            watcher.setDaemon(true);
            watcher.start();
        } catch (Throwable ignored) {
            // Optional diagnostic; do not fail guest startup.
        }
    }

    private static String readTracerPid() {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("TracerPid:")) {
                    String value = line.substring("TracerPid:".length()).trim();
                    return value.matches("[0-9]+") ? value : "unavailable";
                }
            }
        } catch (Throwable ignored) {}
        return "unavailable";
    }

    /** Where the game process's own log lines are copied; null outside the selected game. */
    public static synchronized String logCapturePath() {
        return target && logFile != null ? logFile.getAbsolutePath() : null;
    }

    public static synchronized String nativeCapturePath() {
        return target && nativeFile != null ? nativeFile.getAbsolutePath() : null;
    }

    public static synchronized void event(String stage, String message, Throwable error) {
        // A session bundle holds the journals of the processes it started. Play services may
        // already be running, so its bind steps also go to logcat, which the bundle always has.
        if (stage.startsWith("SERVICE_")) android.util.Log.i("BindTrace", stage + " " + message);
        if (journal == null || writing) return;
        writing = true;
        try {
            long now = SystemClock.elapsedRealtime();
            if (now - window >= 1000) {
                if (dropped != 0) append("RATE_LIMIT", "dropped=" + dropped);
                window = now;
                count = 0;
                dropped = 0;
            }
            if (++count > 32) { dropped++; return; }
            String detail = message == null ? "" : message;
            if (error != null) detail += " | " + stack(error);
            append(stage, detail);
        } catch (Throwable ignored) {
        } finally {
            writing = false;
        }
    }

    private static final java.util.Set<String> threadsScheduled = new java.util.HashSet<>();

    /**
     * Records, once per process and reason, where its threads stand {@code delayMs} from now, the
     * waiting one first if there is one. For a request that is never answered and leaves no error.
     */
    public static synchronized void recordThreadsLater(String reason, Thread waiting, long delayMs) {
        if (!threadsScheduled.add(reason)) return;
        Thread recorder = new Thread(() -> {
            SystemClock.sleep(delayMs);
            java.util.Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            if (waiting != null) {
                event("SERVICE_STACK", describe(reason + " waiting", waiting, waiting.getStackTrace()), null);
            }
            // event() keeps 32 records a second; the rest of the app's events need some too.
            int left = 24;
            for (java.util.Map.Entry<Thread, StackTraceElement[]> entry : all.entrySet()) {
                Thread thread = entry.getKey();
                if (thread == waiting || thread == Thread.currentThread() || idle(entry.getValue())) continue;
                if (left-- == 0) break;
                event("SERVICE_STACK", describe(reason + " other", thread, entry.getValue()), null);
            }
        }, "stack-recorder");
        recorder.setDaemon(true);
        recorder.start();
    }

    /** A thread with no Java frames, or one only waiting for its next message or task. */
    private static boolean idle(StackTraceElement[] frames) {
        if (frames.length == 0 || "nativePollOnce".equals(frames[0].getMethodName())) return true;
        for (StackTraceElement frame : frames) {
            if ("getTask".equals(frame.getMethodName())
                    && frame.getClassName().endsWith("ThreadPoolExecutor")) return true;
        }
        return false;
    }

    private static String describe(String role, Thread thread, StackTraceElement[] frames) {
        StringBuilder text = new StringBuilder(role).append(' ').append(thread.getName())
                .append(' ').append(thread.getState());
        for (StackTraceElement frame : frames) {
            String type = frame.getClassName();
            text.append(" < ").append(type.substring(type.lastIndexOf('.') + 1))
                    .append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            if (text.length() > 2000) break;
        }
        return text.toString();
    }

    private static void append(String stage, String detail) throws IOException {
        // Single-line records prevent multiline messages from obscuring event boundaries.
        String clean = detail.replace('\r', ' ').replace('\n', ' ');
        if (clean.length() > 2048) clean = clean.substring(0, 2048);
        byte[] bytes = (System.currentTimeMillis() + " " + SystemClock.elapsedRealtime()
                + " tid=" + Process.myTid() + " " + stage + " " + clean + "\n")
                .getBytes(StandardCharsets.UTF_8);
        long size = journal.length();
        if (size + bytes.length > LIMIT) {
            // Keep the newest half; align the retained bytes to a record boundary.
            byte[] tail = new byte[(int) Math.min(size, LIMIT / 2)];
            journal.seek(size - tail.length);
            journal.readFully(tail);
            int first = 0;
            while (first < tail.length && tail[first++] != '\n') {}
            journal.seek(0);
            journal.write(tail, first, tail.length - first);
            journal.setLength(tail.length - first);
        }
        journal.seek(journal.length());
        journal.write(bytes);
    }

    private static String stack(Throwable error) {
        StringWriter out = new StringWriter();
        error.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    public static synchronized void fatal(Thread thread, Throwable error) {
        if (crash == null || writing || fatalWritten) return;
        writing = true;
        try {
            String trace = stack(error);
            if (trace.length() > 64 * 1024) trace = trace.substring(0, 64 * 1024);
            String report = "Package: " + guest + "\nProcess: " + process
                    + "\nPID: " + Process.myPid() + "\nThread: " + thread.getName()
                    + "\nTime: " + System.currentTimeMillis() + "\n" + trace;
            crash.seek(0);
            crash.write(report.getBytes(StandardCharsets.UTF_8));
            crash.setLength(crash.getFilePointer());
            fatalWritten = true;
            crash.getFD().sync();
            Log.e(TAG, "Java crash package=" + guest + " process=" + process
                    + " pid=" + Process.myPid(), error);
        } catch (Throwable ignored) {
        } finally {
            writing = false;
        }
    }
}
