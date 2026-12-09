package io.github.mattburns.maglet

import android.app.AlarmManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import io.github.mattburns.maglet.core.TcpServer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Keeps the slate listening while the screen is off or another app is open:
 * runs the local server and announces the slate on the Wi-Fi.
 *
 * It is careful with the battery. Nothing keeps the CPU or the radio awake
 * while nothing is happening: an arriving connection wakes the tablet by
 * itself, and the CPU is then held only until that connection has been dealt
 * with. How hard the slate looks for others depends on whether it is on screen:
 *
 * - On screen it searches continuously, hears multicast, and re-greets every
 *   slate it knows twice a minute, so the list of names is always fresh.
 * - Off screen it only answers. Every quarter of an hour or so (and whenever
 *   it joins a Wi-Fi network) it wakes for a few seconds to look around,
 *   re-greet everyone and catch up on anything it missed.
 */
class MagletService : Service() {
    private val maglet by lazy { Maglet.of(this) }
    private val alarms by lazy { getSystemService(Context.ALARM_SERVICE) as AlarmManager }

    private var server: TcpServer? = null
    private var discovery: Discovery? = null
    private var ticker: ScheduledExecutorService? = null
    private var fastTicks: List<ScheduledFuture<*>> = emptyList()
    private var busy: Busy? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    /** True during the few seconds of a look around; [rounds] tells overlapping ones apart. */
    private var looking = false
    private var rounds = 0

    private val slowTick = AlarmManager.OnAlarmListener { lookAround() }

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

    @Synchronized private fun begin() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val busy = Busy(getSystemService(Context.POWER_SERVICE) as PowerManager).also { this.busy = it }
        multicastLock = wifi.createMulticastLock("maglet:mdns").apply { setReferenceCounted(false) }

        val server = TcpServer(maglet.node::handle, around = busy::during).also { it.start() }
        this.server = server
        maglet.listenPort = server.port

        val id = maglet.identity?.id ?: return
        discovery = Discovery(this, id, server.port, maglet.node, maglet.io, onWifi = ::lookAround).also { it.start() }
        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "maglet-tick").apply { isDaemon = true } }

        maglet.screenWatcher = { if (maglet.onScreen) lookAround() else settle() }
        lookAround()
    }

    /**
     * Searches afresh and re-greets every known slate, staying awake for a few
     * seconds so that the answers can come in. This is all the looking an
     * off-screen slate does.
     */
    @Synchronized private fun lookAround() {
        val ticker = ticker ?: return
        val busy = busy ?: return
        val round = ++rounds
        if (!looking) {
            looking = true
            busy.begin()
        }
        settle()
        discovery?.lookAgain()
        // Re-greeting catches missed messages and notices slates that have gone.
        maglet.io.execute { busy.during { runCatching { maglet.node.refresh() } } }
        ticker.schedule(Runnable { doneLooking(round) }, LOOK_SECONDS, TimeUnit.SECONDS)
    }

    @Synchronized private fun doneLooking(round: Int) {
        if (!looking || round != rounds) return
        looking = false
        settle()
        busy?.end()
    }

    /** Brings the timers, the search and the multicast lock into line with whether the slate is on screen. */
    @Synchronized private fun settle() {
        val ticker = ticker ?: return
        val onScreen = maglet.onScreen
        alarms.cancel(slowTick)
        if (onScreen) {
            if (fastTicks.isEmpty()) {
                fastTicks = listOf(
                    ticker.scheduleWithFixedDelay({ runCatching { maglet.node.refresh() } }, 30, 30, TimeUnit.SECONDS),
                    // mDNS on Android is known to go quiet; looking afresh now and then keeps the list honest.
                    ticker.scheduleWithFixedDelay({ lookAgainIfOnScreen() }, 3, 3, TimeUnit.MINUTES),
                )
            }
        } else {
            fastTicks.forEach { it.cancel(false) }
            fastTicks = emptyList()
            // Not exact, and Android may hold it back while dozing: that is fine, it is only a safety net.
            alarms.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + SLOW_TICK_MS,
                "maglet:look",
                slowTick,
                null,
            )
        }
        if (onScreen || looking) {
            runCatching { multicastLock?.acquire() }
        } else {
            discovery?.stopLooking()
            runCatching { multicastLock?.release() }
        }
    }

    @Synchronized private fun lookAgainIfOnScreen() {
        if (maglet.onScreen) discovery?.lookAgain()
    }

    @Synchronized override fun onDestroy() {
        maglet.screenWatcher = null
        alarms.cancel(slowTick)
        ticker?.shutdownNow()
        ticker = null
        fastTicks = emptyList()
        looking = false
        discovery?.stop()
        server?.stop()
        maglet.listenPort = 0
        runCatching { multicastLock?.release() }
        busy?.release()
        super.onDestroy()
    }

    /**
     * Keeps the CPU awake while there is work in hand, and for a moment after
     * so that follow-up work (calling a stranger back, the chime) gets going.
     * Every hold has a time limit, so a stuck connection cannot drain the battery.
     */
    private class Busy(power: PowerManager) {
        private val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "maglet:busy").apply {
            setReferenceCounted(false)
        }
        private var inHand = 0

        @Synchronized fun begin() {
            inHand++
            lock.acquire(LONGEST_MS)
        }

        @Synchronized fun end() {
            if (inHand > 0) inHand--
            // Acquiring again with a shorter limit replaces the longer one.
            if (inHand == 0) lock.acquire(LINGER_MS)
        }

        fun during(work: () -> Unit) {
            begin()
            try {
                work()
            } finally {
                end()
            }
        }

        @Synchronized fun release() {
            runCatching { lock.release() }
        }

        private companion object {
            const val LONGEST_MS = 2 * 60_000L
            const val LINGER_MS = 5_000L
        }
    }

    companion object {
        private const val TAG = "Maglet"
        private const val LOOK_SECONDS = 15L
        private const val SLOW_TICK_MS = 15 * 60_000L

        /** Starts listening, if this slate has a name yet. Safe to call repeatedly. */
        fun start(context: Context) {
            if (Maglet.of(context).identity == null) return
            runCatching { context.startForegroundService(Intent(context, MagletService::class.java)) }
                .onFailure { Log.w(TAG, "could not start service", it) }
        }
    }
}
