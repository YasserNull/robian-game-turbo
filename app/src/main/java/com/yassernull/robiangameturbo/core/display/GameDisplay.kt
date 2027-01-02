package com.yassernull.robiangameturbo.core.display

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.yassernull.robiangameturbo.core.managers.ShizukuFileProxy
import com.yassernull.robiangameturbo.services.GameDisplayUserService
import com.yassernull.robiangameturbo.services.IGameDisplayUserService
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The app's side of the Shizuku service that copies the phone's screen and shows frame generation over
 * the game, and copies the screen for the recorder.
 */
internal object GameDisplay {
    private const val TAG = "GameDisplay"
    private const val CONNECT_TIMEOUT_SECONDS = 5L

    /** VirtualDisplayConfig, which the copy is made with, needs Android 14. */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    private val lock = Any()
    private var service: IGameDisplayUserService? = null

    /** Shizuku runs and lets the app use it: frame generation over the game can be chosen. */
    fun available(): Boolean = supported && ShizukuFileProxy.hasPermission()

    /**
     * The service, bound if it was not. Waits up to five seconds: call it off the main thread. Null
     * when Shizuku is not running, not allowed or did not answer.
     */
    fun connect(context: Context): IGameDisplayUserService? {
        synchronized(lock) { service?.takeIf { it.asBinder().isBinderAlive }?.let { return it } }
        if (!available()) return null
        val serviceArgs = Shizuku.UserServiceArgs(ComponentName(context.applicationContext, GameDisplayUserService::class.java))
            .daemon(false)
            .debuggable(false)
            .version(1)
            .processNameSuffix("display")
        val latch = CountDownLatch(1)
        var bound: IBinder? = null
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                bound = binder
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                synchronized(lock) { service = null }
            }
        }
        val started = runCatching { Shizuku.bindUserService(serviceArgs, serviceConnection) }
            .onFailure { Log.w(TAG, "Could not bind the screen service", it) }
            .isSuccess
        if (!started) return null
        val connected = runCatching { latch.await(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS) }.getOrDefault(false)
        val binder = bound
        if (!connected || binder == null) {
            Log.w(TAG, "The screen service did not answer")
            runCatching { Shizuku.unbindUserService(serviceArgs, serviceConnection, true) }
            return null
        }
        val connectedService = IGameDisplayUserService.Stub.asInterface(binder)
        synchronized(lock) {
            service = connectedService
        }
        return connectedService
    }

    /** The service if it is bound, for calls that must not wait. */
    fun current(): IGameDisplayUserService? = synchronized(lock) { service }
}
