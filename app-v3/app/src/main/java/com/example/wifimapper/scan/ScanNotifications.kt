package com.example.wifimapper.scan

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.wifimapper.R
import com.example.wifimapper.data.ScanState
import com.example.wifimapper.ui.MainActivity

/** Notificación fija que Android exige mientras el escaneo corre en segundo plano. */
object ScanNotifications {

    const val CHANNEL_ID = "escaneo"
    const val NOTIFICATION_ID = 1001

    fun createChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.notif_channel_name))
            .setDescription(context.getString(R.string.notif_channel_description))
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun build(context: Context, state: ScanState): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val openApp = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags,
        )
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, ScanService::class.java).setAction(ScanService.ACTION_STOP),
            flags,
        )
        val text = context.getString(R.string.notif_text, state.networks.size, state.scanCount)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_wifimapper)
            .setContentTitle(context.getString(R.string.notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setColor(ContextCompat.getColor(context, R.color.wm_primary))
            .setContentIntent(openApp)
            .addAction(R.drawable.ic_stop, context.getString(R.string.action_stop), stop)
            .build()
    }

    /** Actualiza el texto de la notificación (si el usuario dio permiso para mostrarlas). */
    fun update(context: Context, state: ScanState) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(context, state))
        } catch (e: SecurityException) {
            // El permiso se retiró mientras escaneaba: no es grave.
        }
    }
}
