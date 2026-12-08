package io.github.mattburns.maglet

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.github.mattburns.maglet.core.TcpServer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Keeps the slate listening while the screen is off or another app is open:
 * runs the local server, announces and discovers slates on the Wi-Fi, and
 * holds the locks that stop Android putting the radio and CPU to sleep.
 */
class MagletService : Service() {
    private var server: TcpServer? = null
    private var discovery: Discovery? = null
    private var ticker: ScheduledExecutorService? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val notification = Notifier.listening(this)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Notifier.LISTENING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(Notifier.LISTENING_ID, notification)
            }
        } catch (e: Exception) {
            // Android refused (for example, started from the background at a bad moment).
            // The slate still works while it is on screen; we try again next time it opens.
            Log.w(TAG, "could not start in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (server == null) begin()
        return START_STICKY
    }

    private fun begin() {
        val maglet = Maglet.of(this)
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager

        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "maglet:listen").apply {
            setReferenceCounted(false); acquire()
        }
        @Suppress("DEPRECATION") // The replacement mode only works with the screen on, which defeats the point.
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "maglet:wifi").apply {
            setReferenceCounted(false); acquire()
        }
        multicastLock = wifi.createMulticastLock("maglet:mdns").apply {
            setReferenceCounted(false); acquire()
        }

        val server = TcpServer(maglet.node::handle).also { it.start() }
        this.server = server
        maglet.listenPort = server.port

        val id = maglet.identity?.id ?: return
        discovery = Discovery(this, id, server.port, maglet.node, maglet.io).also { it.start() }

        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "maglet-tick").apply { isDaemon = true } }.also {
            // Re-greet everyone regularly: catches missed messages and notices slates that have gone.
            it.scheduleWithFixedDelay({ runCatching { maglet.node.refresh() } }, 20, 30, TimeUnit.SECONDS)
            // mDNS on Android is known to go quiet; looking afresh now and then keeps the list honest.
            it.scheduleWithFixedDelay({ runCatching { discovery?.lookAgain() } }, 3, 3, TimeUnit.MINUTES)
        }
    }

    override fun onDestroy() {
        ticker?.shutdownNow()
        discovery?.stop()
        server?.stop()
        Maglet.of(this).listenPort = 0
        runCatching { multicastLock?.release() }
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Maglet"

        /** Starts listening, if this slate has a name yet. Safe to call repeatedly. */
        fun start(context: Context) {
            if (Maglet.of(context).identity == null) return
            runCatching { context.startForegroundService(Intent(context, MagletService::class.java)) }
                .onFailure { Log.w(TAG, "could not start service", it) }
        }
    }
}
