package top.niunaijun.blackbox.core;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.Process;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import top.niunaijun.blackbox.BlackBoxCore;

import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.TrieTree;


@SuppressLint("SdCardPath")
public class IOCore {
    public static final String TAG = "IOCore";
    private static final String EXTERNAL_DATA_PROXY_CONFIG = "external_data_proxy.conf";

    private static final IOCore sIOCore = new IOCore();
    private static final TrieTree mTrieTree = new TrieTree();
    private static final TrieTree sBlackTree = new TrieTree();
    private final Map<String, String> mRedirectMap = new LinkedHashMap<>();
    private volatile boolean mExternalDataProxied;

    private static final Map<String, Map<String, String>> sCachePackageRedirect = new HashMap<>();

    public static IOCore get() {
        return sIOCore;
    }

    
    public void addRedirect(String origPath, String redirectPath) {
        if (TextUtils.isEmpty(origPath) || TextUtils.isEmpty(redirectPath) || mRedirectMap.get(origPath) != null)
            return;
        
        mTrieTree.add(origPath);
        mRedirectMap.put(origPath, redirectPath);
        File redirectFile = new File(redirectPath);
        if (!redirectFile.exists()) {
            FileUtils.mkdirs(redirectPath);
        }
        NativeCore.addIORule(origPath, redirectPath);
    }

    public void addBlackRedirect(String path) {
        if (TextUtils.isEmpty(path))
            return;
        sBlackTree.add(path);
    }

    public String redirectPath(String path) {
        if (TextUtils.isEmpty(path))
            return path;
        if (path.contains("/blackbox/")) {
            return path;
        }
        String search = sBlackTree.search(path);
        if (!TextUtils.isEmpty(search))
            return search;

        
        String key = mTrieTree.search(path);
        if (!TextUtils.isEmpty(key) && (path.length() == key.length() || path.charAt(key.length()) == '/'))
            path = Objects.requireNonNull(mRedirectMap.get(key)) + path.substring(key.length());

        return path;
    }

    public File redirectPath(File path) {
        if (path == null)
            return null;
        String pathStr = path.getAbsolutePath();
        return new File(redirectPath(pathStr));
    }

    public String redirectPath(String path, Map<String, String> rule) {
        if (TextUtils.isEmpty(path))
            return path;

        
        String key = mTrieTree.search(path);
        if (!TextUtils.isEmpty(key) && (path.length() == key.length() || path.charAt(key.length()) == '/'))
            path = Objects.requireNonNull(rule.get(key)) + path.substring(key.length());

        return path;
    }

    public File redirectPath(File path, Map<String, String> rule) {
        if (path == null)
            return null;
        String pathStr = path.getAbsolutePath();
        return new File(redirectPath(pathStr, rule));
    }

    

    public void enableRedirect(Context context) {
        Map<String, String> rule = new LinkedHashMap<>();
        String packageName = context.getPackageName();
        ExternalDataProxyConfig proxy = null;
        List<String> proxyRoots = null;
        String proxyState;
        Throwable proxyError = null;
        try {
            File configFile = new File(BlackBoxCore.getContext().getFilesDir(), EXTERNAL_DATA_PROXY_CONFIG);
            ExternalDataProxyConfig candidate = ExternalDataProxyConfig.read(configFile);
            if (candidate == null) {
                proxyState = "no config at " + configFile + " (exists=" + configFile.exists() + ")";
            } else if (!candidate.isAlive()) {
                proxyState = "host pid " + candidate.pid + " is not running";
            } else if (!candidate.hasPackage(packageName)) {
                proxyState = "config has no entry for " + packageName + " " + candidate.packages;
            } else {
                List<String> roots = candidate.rootsFor(packageName);
                if (roots.isEmpty()) {
                    proxyState = "config has no roots for " + packageName + " " + candidate.roots;
                } else {
                    proxy = candidate;
                    proxyRoots = roots;
                    proxyState = "active socket=" + candidate.socketName + " roots=" + roots;
                }
            }
        } catch (Throwable error) {
            proxyState = "config could not be read";
            proxyError = error;
        }
        // The game's Android/data folder comes either from the Shizuku proxy or
        // from an empty sandbox folder: say which one, and why.
        Log.i(TAG, "External data proxy: " + proxyState, proxyError);
        GuestDiagnostics.event("IO_PROXY", proxyState, proxyError);

        try {
            ApplicationInfo packageInfo = BlackBoxCore.getBPackageManager().getApplicationInfo(packageName, PackageManager.GET_META_DATA, BlackBoxCore.getUserId());
            int systemUserId = BlackBoxCore.getHostUserId();
            rule.put(String.format("/data/data/%s/lib", packageName), packageInfo.nativeLibraryDir);
            rule.put(String.format("/data/user/%d/%s/lib", systemUserId, packageName), packageInfo.nativeLibraryDir);

            rule.put(String.format("/data/data/%s", packageName), packageInfo.dataDir);
            rule.put(String.format("/data/user/%d/%s", systemUserId, packageName), packageInfo.dataDir);

            if ("site.fivestarport.app".equals(packageName)) {
                File sandbox = new File(BEnvironment.getDataDir(packageName, BlackBoxCore.getUserId()), "sandbox");
                FileUtils.mkdirs(sandbox.getAbsolutePath());
                rule.put("/sandbox", sandbox.getAbsolutePath());
            }

            
            File profilesRoot = new File(BEnvironment.getVirtualRoot(), "profiles");
            FileUtils.mkdirs(profilesRoot.getAbsolutePath());
            
            rule.put("/data/misc/profiles", profilesRoot.getAbsolutePath());

            File profilesCurDir = new File(profilesRoot, String.format("cur/%d/%s", BlackBoxCore.getUserId(), packageName));
            File profilesRefDir = new File(profilesRoot, String.format("ref/%d/%s", BlackBoxCore.getUserId(), packageName));
            FileUtils.mkdirs(profilesCurDir.getAbsolutePath());
            FileUtils.mkdirs(profilesRefDir.getAbsolutePath());
            rule.put(String.format("/data/misc/profiles/cur/%d/%s", BlackBoxCore.getUserId(), packageName), profilesCurDir.getAbsolutePath());
            rule.put(String.format("/data/misc/profiles/ref/%d/%s", BlackBoxCore.getUserId(), packageName), profilesRefDir.getAbsolutePath());

            if (BlackBoxCore.getContext().getExternalCacheDir() != null && context.getExternalCacheDir() != null) {
                // Share ordinary phone storage with the real app. Android still blocks
                // the host UID from another app's Android/data and Android/obb folders,
                // so keep only this guest's app-specific folders in its virtual space.
                // When Shizuku file proxying is active, those folders are served by the
                // privileged user service instead of being redirected into the host.
                if (proxy == null) {
                    String[] roots = {
                            "/sdcard",
                            "/mnt/sdcard",
                            "/storage/self/primary",
                            String.format("/storage/emulated/%d", systemUserId)
                    };
                    String externalData = BEnvironment.getExternalDataDir(packageName, BlackBoxCore.getUserId()).getAbsolutePath();
                    String externalObb = BEnvironment.getExternalObbDir(packageName, BlackBoxCore.getUserId()).getAbsolutePath();
                    for (String root : roots) {
                        rule.put(root + "/Android/data/" + packageName, externalData);
                        rule.put(root + "/Android/obb/" + packageName, externalObb);
                    }
                }
            }
            if (BlackBoxCore.get().isHideRoot()) {
                hideRoot(rule);
            }
            proc(rule);
        } catch (Exception e) {
            e.printStackTrace();
        }
        for (String key : rule.keySet()) {
            get().addRedirect(key, rule.get(key));
        }
        NativeCore.enableIO();
        if (proxy != null && proxyRoots != null) {
            NativeCore.setExternalDataProxy(proxy.socketName, proxy.storageRoot,
                    proxyRoots.toArray(new String[0]));
            mExternalDataProxied = true;
        }
    }

    /** Whether this guest's Android/data and Android/obb are its real folders, served by Shizuku. */
    public boolean isExternalDataProxied() {
        return mExternalDataProxied;
    }

    private void hideRoot(Map<String, String> rule) {
        rule.put("/system/app/Superuser.apk", "/system/app/Superuser.apk-fake");
        rule.put("/sbin/su", "/sbin/su-fake");
        rule.put("/system/bin/su", "/system/bin/su-fake");
        rule.put("/system/xbin/su", "/system/xbin/su-fake");
        rule.put("/data/local/xbin/su", "/data/local/xbin/su-fake");
        rule.put("/data/local/bin/su", "/data/local/bin/su-fake");
        rule.put("/system/sd/xbin/su", "/system/sd/xbin/su-fake");
        rule.put("/system/bin/failsafe/su", "/system/bin/failsafe/su-fake");
        rule.put("/data/local/su", "/data/local/su-fake");
        rule.put("/su/bin/su", "/su/bin/su-fake");
    }

    private void proc(Map<String, String> rule) {
        int appPid = BlackBoxCore.getAppPid();
        int pid = Process.myPid();
        String selfProc = "/proc/self/";
        String proc = "/proc/" + pid + "/";

        String cmdline = new File(BEnvironment.getProcDir(appPid), "cmdline").getAbsolutePath();
        rule.put(proc + "cmdline", cmdline);
        rule.put(selfProc + "cmdline", cmdline);
    }
}
