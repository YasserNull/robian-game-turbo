package top.niunaijun.blackbox.core;


import android.os.Process;
import android.util.Log;

import androidx.annotation.Keep;

import java.io.File;
import java.util.List;

import dalvik.system.DexFile;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.compat.DexFileCompat;

import top.niunaijun.blackbox.core.system.JarManager;
import top.niunaijun.blackbox.utils.Slog;


public class NativeCore {
    public static final String TAG = "NativeCore";

    /** Real system UID of the currently-running virtual app, cached before PM hooks fire. */
    private static volatile int sCachedRealUid = -1;
    private static volatile String sCachedRealUidPkg = null;
    /**
     * Called from BlackBoxLoader.beforeCreateApplication() BEFORE any PM proxy hooks fire.
     * At that point BlackBoxCore.getPackageManager() still returns the raw system PM.
     */
    public static void cacheRealUid(String packageName) {
        // Strategy 1: parse /data/system/packages.list via su — bypasses all Java PM hooks
        try {
            java.lang.Process suProcess = Runtime.getRuntime().exec(
                    new String[]{"su", "-c",
                            "grep '^" + packageName + " ' /data/system/packages.list"});
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(suProcess.getInputStream()));
            String line = reader.readLine();
            reader.close();
            suProcess.waitFor();
            if (line != null && !line.isEmpty()) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2) {
                    int uid = Integer.parseInt(parts[1]);
                    if (uid >= Process.FIRST_APPLICATION_UID
                            && uid <= Process.LAST_APPLICATION_UID) {
                        sCachedRealUid = uid;
                        sCachedRealUidPkg = packageName;
                        Log.d(TAG, "cacheRealUid: " + packageName + "=" + uid + " (su)");
                        return;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "cacheRealUid su failed for " + packageName + ": " + e.getMessage());
        }
        // Strategy 2: raw PM fallback (may be hooked inside virtual process)
        try {
            android.content.pm.PackageManager pm = BlackBoxCore.getPackageManager();
            int uid = pm.getApplicationInfo(packageName, 0).uid;
            if (uid >= Process.FIRST_APPLICATION_UID && uid <= Process.LAST_APPLICATION_UID) {
                sCachedRealUid = uid;
                sCachedRealUidPkg = packageName;
                Log.d(TAG, "cacheRealUid: " + packageName + "=" + uid + " (PM)");
            } else {
                Log.w(TAG, "cacheRealUid: PM uid=" + uid + " out of range for " + packageName);
            }
        } catch (Exception e) {
            Log.w(TAG, "cacheRealUid PM failed for " + packageName + ": " + e.getMessage());
        }
    }

    static {

        System.loadLibrary("blackbox");
    }

    public static native void init(int apiLevel);

    public static native void setVirtualGpuConfig(String[] keys, String[] values);

    public static native void installVirtualCrashCapture(String path);

    /** Copies this process's log lines into the file, ahead of any system log quota. */
    public static native void installVirtualLogTee(String path);
    /** Copies them into a new log in the folder too, the ten newest kept (engine::startSessionLog). */
    public static native void startVirtualSessionLog(String folder);

    /** {scaleX, scaleY} from window pixels into the size the game draws at; {1, 1} when they match. */
    public static native float[] getVirtualTouchScale();

    /** Frames the game has presented in this process (GLES and Vulkan). */
    public static native long getVirtualPresentedFrames();

    public static native void setVirtualScreen(int width, int height, float fps);

    /** The real display size, for windows laid out in the reduced size (see VirtualScreen). */
    public static native void setVirtualWindowSize(int width, int height);
    /** Whether the game's activity is a NativeActivity (engine::setNativeActivity). */
    public static native void setVirtualNativeActivity(boolean value);
    /**
     * The density native code reads from the game's configuration; 0 = the display's own. follows:
     * reduced as the resolution is, not chosen by the player.
     */
    public static native void setVirtualDisplayDensity(int dpi, boolean follows);
    /** Whether the game maps its touches from window pixels itself (engine::mapsWindowTouches). */
    public static native boolean mapsVirtualWindowTouches();
    /** 0 = off (system scaling), 1 = SGSR, 2 = SGSR quality, 3 = nearest. */
    public static native void setVirtualUpscaler(int mode);
    /**
     * Texture quality, read once at launch. lodBias -4..4 (0 = the game's); filtering 0 = quality,
     * 1 = balanced, 2 = performance; anisotropy 0 = the game's, else 1, 2, 4, 8 or 16.
     */
    public static native void setVirtualTextureSettings(float lodBias, int filtering, int anisotropy);
    /** Most MSAA samples for OpenGL ES and Vulkan rendering, read once at launch: 0 = the game's, 1 = off, 2 or 4. */
    public static native void setVirtualMsaa(int maxSamples);
    public static native void setVirtualDisplayMaxRefreshRate(float fps);
    /**
     * Starts the graphics engine for the game from its profile file, as the patched game and
     * the module start it, and follows the file's changes.
     */
    public static native void startVirtualEngine(String profilePath, float displayMaxRefreshRate);
    public static native void setVirtualLiveConfig(String path);
    /** Profile text (key=value lines) applied at once, without a file. */
    public static native void applyVirtualConfig(String text);
    /** Black hole scene on the surface through frame generation (the app's test screen). */
    public static native boolean startVirtualTestScene(android.view.Surface surface, int width, int height);
    public static native void stopVirtualTestScene();
    /** Camera orbit around the black hole, in radians. */
    public static native void setVirtualTestCamera(float yaw, float pitch);
    /** Frame cap of the scene (0 = none) and a CPU load of 0..100 that makes each frame slower. */
    public static native void setVirtualTestLoad(int fps, int cpuPercent);
    public static native void setVirtualTestScene(int kind);
    /**
     * For the next startVirtualTestScene: drawn straight into its surface with no frame generation of
     * its own, on a virtual display whose picture startDisplayGame's session generates frames from.
     */
    public static native void setVirtualTestDirect(boolean direct);
    /** {real fps, generated fps, tenths of a millisecond between real frames}. */
    public static native int[] getVirtualTestStats();
    /**
     * A game on a separate screen (Shizuku's virtual display): its frames go through frame
     * generation in the app's process and show in output. Returns the surface the screen draws
     * into, width x height, or null. upscaleMode as VIRTUAL_UPSCALER reads (Upscaler.mode).
     */
    public static native android.view.Surface startDisplayGame(android.view.Surface output, int width, int height, int upscaleMode, int outputWidth, int outputHeight);
    public static native void stopDisplayGame();
    /** {native, generated, displayed (-1 unknown), frame time in tenths of a ms}. */
    public static native int[] getDisplayGameStats();
    public static native void setVirtualMotionBlur(boolean enabled);
    public static native void setVirtualMotionBlurSettings(float strength, float exposureMs, int historyScale, int timeoutMs, int memoryMb, boolean debug, boolean blurLog);

    /** android.os.Build's fields from the profile's prop> overrides, after startVirtualEngine. */
    public static native void applyVirtualBuildFields();

    /** The profile's overrides as the engine encodes them, after startVirtualEngine. */
    public static native byte[] virtualDeviceOverrides();

    public static native void enableIO();

    public static native void addIORule(String targetPath, String relocatePath);

    public static native void setExternalDataProxy(String socketName, String storageRoot, String[] roots);

    public static native void clearExternalDataProxy();

    /**
     * HookSwitch: with nativeHooksOff every native hook installed from
     * now on is skipped; with javaHooksOff every Java native replacement is.
     */
    public static native void setHookGates(boolean nativeHooksOff, boolean javaHooksOff);

    /** HookSwitch.Part.TRACER: lets the tracer, running as the same app user, ptrace this process. */
    public static native boolean allowTracer();

    public static native void hideXposed();

    public static native boolean disableHiddenApi();

    public static native boolean disableResourceLoading();

    // ART Offset Verifier tools — see tools/art-offset-verifier/
    public static native long getArtMethodPtr(java.lang.reflect.Method method);
    public static native int readNativeInt(long address);


    @Keep
    public static int getCallingUid(int origCallingUid) {
        // This callback only reads the cached app configuration and cached UID.
        // It deliberately avoids package-manager queries, which can call Binder
        // again on newer Android releases. No per-call ThreadLocal guard is needed.
        try {
            
            if (origCallingUid > 0 && origCallingUid < Process.FIRST_APPLICATION_UID)
                return origCallingUid;
            
            if (origCallingUid > Process.LAST_APPLICATION_UID)
                return origCallingUid;

            if (origCallingUid == BlackBoxCore.getHostUid()) {
                // Return the real system UID of the virtual app so Telecom/JobScheduler accept it
                String appPackageName = BlackBoxCore.getAppPackageName();
                if (appPackageName != null) {
                    // GMS and WebView need their own process UID
                    if (appPackageName.equals("com.google.android.gms") ||
                        appPackageName.equals("com.google.android.webview")) {
                        return Process.myUid();
                    }
                    // All other virtual apps: return real system UID.
                    // Use the cached real UID set before PM proxy hooks fire.
                    if (sCachedRealUid > 0 && sCachedRealUidPkg != null
                            && sCachedRealUidPkg.equals(appPackageName)) {
                        Log.d(TAG, "getCallingUid: cached uid=" + sCachedRealUid
                                + " spoofing " + origCallingUid + " for " + appPackageName);
                        return sCachedRealUid;
                    }
                    // Fallback: callingBUid
                    try {
                        int callingBUid = BlackBoxCore.getCallingBUid();
                        if (callingBUid > 0 && callingBUid < Process.LAST_APPLICATION_UID) {
                            return callingBUid;
                        }
                    } catch (Exception ignored) {}
                }
                return BlackBoxCore.getHostUid();
            }
            return origCallingUid;
        } catch (Exception e) {
            Log.e(TAG, "Error in getCallingUid: " + e.getMessage());
            return Process.myUid();
        }
    }

    @Keep
    public static String redirectPath(String path) {
        return IOCore.get().redirectPath(path);
    }

    @Keep
    public static File redirectPath(File path) {
        return IOCore.get().redirectPath(path);
    }

    @Keep
    public static long[] loadEmptyDex() {
        try {
            File emptyJar = JarManager.getInstance().getEmptyJar();
            if (emptyJar == null) {
                Log.w(TAG, "Empty JAR not available, attempting sync initialization");
                JarManager.getInstance().initializeSync();
                emptyJar = JarManager.getInstance().getEmptyJar();
            }
            
            if (emptyJar == null || !emptyJar.exists()) {
                Log.e(TAG, "Empty JAR file not found or invalid");
                return new long[]{};
            }
            
            DexFile dexFile = new DexFile(emptyJar);
            List<Long> cookies = DexFileCompat.getCookies(dexFile);
            long[] longs = new long[cookies.size()];
            for (int i = 0; i < cookies.size(); i++) {
                longs[i] = cookies.get(i);
            }
            Log.d(TAG, "Successfully loaded empty DEX with " + cookies.size() + " cookies");
            return longs;
        } catch (Exception e) {
            Log.e(TAG, "Failed to load empty DEX", e);
        }
        return new long[]{};
    }
    
    
    private static long[] createFallbackEmptyDex() {
        try {
            Slog.d(TAG, "Creating fallback empty DEX");
            
            
            
            byte[] emptyDexBytes = createMinimalDexBytes();
            
            
            File tempDexFile = File.createTempFile("fallback_empty", ".dex");
            tempDexFile.deleteOnExit();
            
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tempDexFile);
            fos.write(emptyDexBytes);
            fos.close();
            
            
            DexFile dexFile = new DexFile(tempDexFile);
            List<Long> cookies = DexFileCompat.getCookies(dexFile);
            
            if (cookies != null && !cookies.isEmpty()) {
                long[] longs = new long[cookies.size()];
                for (int i = 0; i < cookies.size(); i++) {
                    longs[i] = cookies.get(i);
                }
                
                Slog.d(TAG, "Successfully created fallback empty DEX with " + cookies.size() + " cookies");
                return longs;
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Error creating fallback empty DEX: " + e.getMessage());
        }
        
        
        Slog.w(TAG, "Returning empty DEX array as last resort");
        return new long[]{};
    }
    
    
    private static byte[] createMinimalDexBytes() {
        
        
        
        
        
        byte[] dexHeader = {
            'd', 'e', 'x', '\n',  
            0x30, 0x33, 0x35, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x70, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00   
        };
        
        return dexHeader;
    }
}
