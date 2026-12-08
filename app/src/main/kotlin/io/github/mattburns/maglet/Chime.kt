package io.github.mattburns.maglet

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer

/** The sound of a message arriving while the slate is on screen. */
object Chime {
    fun play(context: Context) {
        runCatching {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val player = MediaPlayer.create(context, R.raw.chime, attributes, audio.generateAudioSessionId()) ?: return
            player.setOnCompletionListener { it.release() }
            player.start()
        }
    }
}
