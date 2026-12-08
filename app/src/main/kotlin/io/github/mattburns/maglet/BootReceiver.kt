package io.github.mattburns.maglet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts listening again after the tablet restarts or the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MagletService.start(context)
    }
}
