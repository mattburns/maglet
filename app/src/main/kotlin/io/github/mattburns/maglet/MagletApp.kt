package io.github.mattburns.maglet

import android.app.Application

class MagletApp : Application() {
    lateinit var maglet: Maglet
        private set

    override fun onCreate() {
        super.onCreate()
        maglet = Maglet(this)
    }
}
