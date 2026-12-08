package io.github.mattburns.maglet

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import io.github.mattburns.maglet.core.Drawing
import io.github.mattburns.maglet.core.Identity
import io.github.mattburns.maglet.core.Message

/** The slate's one and only screen. All it does is hold the [SlateView] and speak to Android for it. */
class MainActivity : Activity(), SlateHost, Maglet.Watcher {
    private lateinit var maglet: Maglet
    private lateinit var slate: SlateView
    private var awaitingSetup = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        maglet = Maglet.of(this)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        slate = SlateView(this, this)
        setContentView(slate)
        hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onStart() {
        super.onStart()
        maglet.onScreen = true
        maglet.watch(this)
        MagletService.start(this)
        slate.onPeersChanged()
        slate.onHistoryChanged()
        slate.onShown()
        openedFrom(intent)
    }

    override fun onResume() {
        super.onResume()
        if (awaitingSetup) {
            awaitingSetup = false
            slate.continueSetup()
        }
    }

    override fun onStop() {
        maglet.onScreen = false
        maglet.unwatch(this)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openedFrom(intent)
    }

    /** If we were opened by tapping a "message has appeared" notification, show that message. */
    private fun openedFrom(intent: Intent?) {
        val id = intent?.getStringExtra(Notifier.EXTRA_MESSAGE) ?: return
        intent.removeExtra(Notifier.EXTRA_MESSAGE)
        slate.revealNow(id)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!slate.goBack()) super.onBackPressed()
    }

    // ---- SlateHost -----------------------------------------------------------

    override val identity: Identity? get() = maglet.identity

    override fun keepName(name: Drawing) {
        maglet.keepName(name)
        MagletService.start(this)
    }

    override fun peers(): List<Identity> = maglet.peers()
    override fun history(): List<Message> = maglet.store.all()
    override fun send(to: Identity, drawing: Drawing) = maglet.send(to, drawing)
    override fun unseen(): List<Message> = maglet.unseen()
    override fun markSeen(id: String) = maglet.markSeen(id)

    override fun nextSetupStep(): SetupStep? {
        val needsChime = Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsChime && !maglet.wasAsked("chime")) return SetupStep.CHIME
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isIgnoringBatteryOptimizations(packageName) && !maglet.wasAsked("awake")) return SetupStep.AWAKE
        return null
    }

    @SuppressLint("BatteryLife") // Sideloaded for one family; staying awake to receive is the whole point.
    override fun beginSetupStep(step: SetupStep) {
        when (step) {
            SetupStep.CHIME -> {
                maglet.setAsked("chime")
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                else slate.continueSetup()
            }
            SetupStep.AWAKE -> {
                maglet.setAsked("awake")
                awaitingSetup = true
                val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                if (runCatching { startActivity(ask) }.isFailure && runCatching { startActivity(list) }.isFailure) {
                    awaitingSetup = false
                    slate.continueSetup()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        slate.continueSetup()
    }

    // ---- Maglet.Watcher (main thread) ------------------------------------------

    override fun onPeersChanged() = slate.onPeersChanged()
    override fun onHistoryChanged() {
        slate.onHistoryChanged()
        // History loads in the background at start-up; a drawing that was waiting may only now be readable.
        slate.onShown()
    }
    override fun onArrived(message: Message) = slate.onArrived()
}
