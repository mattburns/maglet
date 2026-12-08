package io.github.mattburns.maglet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.media.AudioAttributes
import android.net.Uri
import io.github.mattburns.maglet.core.Message
import io.github.mattburns.maglet.core.Slate

/** The only system-looking things the slate ever shows: Android insists on these. */
object Notifier {
    private const val LISTENING = "listening"
    private const val MESSAGES = "messages"
    const val LISTENING_ID = 1
    const val EXTRA_MESSAGE = "message"

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureChannels(context: Context) {
        val nm = manager(context)
        nm.createNotificationChannel(
            NotificationChannel(LISTENING, context.getString(R.string.channel_listening), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.channel_listening_about)
                setShowBadge(false)
            },
        )
        val chime = Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${context.packageName}/${R.raw.chime}")
        nm.createNotificationChannel(
            NotificationChannel(MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.channel_messages_about)
                // The system plays the chime itself, so it sounds even while we are dozing.
                setSound(
                    chime,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private fun open(context: Context, messageId: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_MESSAGE, messageId)
        return PendingIntent.getActivity(
            context, messageId.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** The mandatory, quiet notification that keeps the listening service alive. */
    fun listening(context: Context): Notification {
        ensureChannels(context)
        return Notification.Builder(context, LISTENING)
            .setSmallIcon(R.drawable.ic_stat_slate)
            .setColor(context.getColor(R.color.gold))
            .setContentTitle(context.getString(R.string.listening_title))
            .setContentText(context.getString(R.string.listening_text))
            .setContentIntent(open(context, null))
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    /** Chime and show that a drawing has arrived while the slate is asleep or out of sight. */
    fun announce(context: Context, message: Message) {
        runCatching {
            ensureChannels(context)
            val picture = picture(context, message)
            val notification = Notification.Builder(context, MESSAGES)
                .setSmallIcon(R.drawable.ic_stat_slate)
                .setColor(context.getColor(R.color.gold))
                .setContentTitle(context.getString(R.string.arrived_title))
                .setContentText(context.getString(R.string.arrived_text))
                .setLargeIcon(picture)
                .setStyle(Notification.BigPictureStyle().bigPicture(picture).bigLargeIcon(null as Bitmap?))
                .setContentIntent(open(context, message.id))
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .build()
            manager(context).notify(message.id, 2, notification)
        }
    }

    fun cancelMessage(context: Context, id: String) = manager(context).cancel(id, 2)

    /** The drawing itself, on parchment, with the sender's handwritten name in the corner. */
    private fun picture(context: Context, message: Message): Bitmap {
        val h = 420
        val w = (h * Slate.ASPECT).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Wood.PARCHMENT)
        val paint = Ink.paint()
        Ink.draw(canvas, message.drawing, h.toFloat(), 0f, 0f, paint, minWidth = 2f)
        Ink.drawFitted(canvas, message.from.name, RectF(10f, 8f, w * 0.3f, h * 0.16f), paint, minWidth = 1.5f)
        return bitmap
    }
}
