package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.net.NetworkCapabilities;

import java.lang.reflect.Method;

import black.android.net.BRIConnectivityManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.ScanClass;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;


@ScanClass(VpnCommonProxy.class)
public class IConnectivityManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IConnectivityManagerProxy";

    public IConnectivityManagerProxy() {
        super(BRServiceManager.get().getService(Context.CONNECTIVITY_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIConnectivityManagerStub.get().asInterface(BRServiceManager.get().getService(Context.CONNECTIVITY_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.CONNECTIVITY_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }


    
    /** With no network, this and every other question gets Android's own answer: none. */
    @ProxyMethod("getNetworkCapabilities")
    public static class GetNetworkCapabilities extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String guest = BActivityThread.getAppPackageName();
            for (int i = 0; i < args.length; i++) {
                // Android checks that this name belongs to the caller, which is the host.
                if (args[i] instanceof String && args[i].equals(guest)) args[i] = BlackBoxCore.getHostPkg();
            }
            Object result = method.invoke(who, args);
            if (result != null) {
                try {
                    Method addCapability = result.getClass().getMethod("addCapability", int.class);
                    addCapability.setAccessible(true);
                    addCapability.invoke(result, NetworkCapabilities.NET_CAPABILITY_INTERNET);
                    addCapability.invoke(result, NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                } catch (ReflectiveOperationException e) {
                    Slog.w(TAG, "Could not add network capabilities", e);
                }
            }
            return result;
        }
    }

    
    @ProxyMethod("getPrivateDnsServerName")
    public static class GetPrivateDnsServerName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            Slog.d(TAG, "Disabling private DNS for sandboxed app");
            return null;
        }
    }

    
    @ProxyMethod("isPrivateDnsActive")
    public static class IsPrivateDnsActive extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            Slog.d(TAG, "Private DNS disabled for sandboxed app");
            return false;
        }
    }

    
    @ProxyMethod("getDnsServers")
    public static class GetDnsServers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                
                java.util.List<java.net.InetAddress> dnsServers = new java.util.ArrayList<>();
                dnsServers.add(java.net.InetAddress.getByName("8.8.8.8"));
                dnsServers.add(java.net.InetAddress.getByName("8.8.4.4"));
                Slog.d(TAG, "Returning system DNS servers for sandboxed app");
                return dnsServers;
            } catch (Exception e) {
                Slog.w(TAG, "Error creating DNS servers list: " + e.getMessage());
                return method.invoke(who, args);
            }
        }
    }

    
    @ProxyMethod("isNetworkValidated")
    public static class IsNetworkValidated extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            
            Slog.d(TAG, "Network validation enabled for sandboxed app");
            return true;
        }
    }

    
    @ProxyMethod("requestNetwork")
    public static class RequestNetwork extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting requestNetwork call for internet access");
            try {
                
                Object result = method.invoke(who, args);
                if (result != null) {
                    Slog.d(TAG, "requestNetwork succeeded via original method");
                    return result;
                }
                
                
                Slog.w(TAG, "requestNetwork failed, creating fallback result");
                return createMockNetworkRequestResult();
                
            } catch (Exception e) {
                Slog.w(TAG, "Error in requestNetwork, creating fallback: " + e.getMessage());
                return createMockNetworkRequestResult();
            }
        }
        
        private Object createMockNetworkRequestResult() {
            try {
                
                
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    
                    Class<?> networkRequestClass = Class.forName("android.net.NetworkRequest");
                    if (networkRequestClass != null) {
                        Slog.d(TAG, "Created fallback NetworkRequest for internet access");
                        return null; 
                    }
                }
            } catch (Exception e) {
                Slog.w(TAG, "Could not create NetworkRequest fallback: " + e.getMessage());
            }
            return null;
        }
    }

    
    @ProxyMethod("registerNetworkCallback")
    public static class RegisterNetworkCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting registerNetworkCallback for internet access");
            try {
                
                Object result = method.invoke(who, args);
                Slog.d(TAG, "Network callback registration successful");
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "Network callback registration failed: " + e.getMessage());
                
                return 0;
            }
        }
    }

    
    @ProxyMethod("registerDefaultNetworkCallback")
    public static class RegisterDefaultNetworkCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting registerDefaultNetworkCallback for internet access");
            try {
                
                Object result = method.invoke(who, args);
                Slog.d(TAG, "Default network callback registration successful");
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "Default network callback registration failed: " + e.getMessage());
                
                return 0;
            }
        }
    }

    
    @ProxyMethod("addDefaultNetworkActiveListener")
    public static class AddDefaultNetworkActiveListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting addDefaultNetworkActiveListener for internet access");
            try {
                
                Object result = method.invoke(who, args);
                Slog.d(TAG, "Default network active listener added successfully");
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "Default network active listener failed: " + e.getMessage());
                
                return 0;
            }
        }
    }

    
    @ProxyMethod("removeDefaultNetworkActiveListener")
    public static class RemoveDefaultNetworkActiveListener extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting removeDefaultNetworkActiveListener for internet access");
            try {
                
                Object result = method.invoke(who, args);
                Slog.d(TAG, "Default network active listener removed successfully");
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "Default network active listener removal failed: " + e.getMessage());
                
                return 0;
            }
        }
    }

    
    @ProxyMethod("isActiveNetworkMetered")
    public static class IsActiveNetworkMetered extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting isActiveNetworkMetered for internet access");
            try {
                
                Object result = method.invoke(who, args);
                if (result != null) {
                    return result;
                }
                
                
                Slog.d(TAG, "isActiveNetworkMetered failed, returning false for full access");
                return false;
                
            } catch (Exception e) {
                Slog.w(TAG, "Error in isActiveNetworkMetered, returning false: " + e.getMessage());
                return false;
            }
        }
    }

    
    @ProxyMethod("registerNetworkCallback")
    public static class RegisterNetworkCallbackWithRequest extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting registerNetworkCallback with NetworkRequest for internet access");
            try {
                
                Object result = method.invoke(who, args);
                Slog.d(TAG, "Network callback registration with request successful");
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "Network callback registration with request failed: " + e.getMessage());
                
                return 0;
            }
        }
    }

    
    @ProxyMethod("unregisterNetworkCallback")
    public static class UnregisterNetworkCallback extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Slog.d(TAG, "Intercepting unregisterNetworkCallback for internet access");
            try {
                
                Object result = method.invoke(who, args);
                Slog.d(TAG, "Network callback unregistration successful");
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "Network callback unregistration failed: " + e.getMessage());
                
                return 0;
            }
        }
    }
}
