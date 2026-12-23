package com.jarvis.core.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.core.MainActivity

/**
 * Displays a high-importance heads-up confirmation notification with Yes / No action buttons
 * whenever Lili pauses for confirmation (e.g. sensitive button tap or medium-confidence UI call),
 * so the user can approve or cancel directly from any screen without opening the app.
 */
object ConfirmNotificationHelper {
    const val CHANNEL_ID = "jarvis_confirm_channel"
    const val NOTIFICATION_ID = 1002
    const val ACTION_CONFIRM_YES = "com.jarvis.core.action.CONFIRM_YES"
    const val ACTION_CONFIRM_NO = "com.jarvis.core.action.CONFIRM_NO"

    fun show(context: Context, prompt: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)

        val openAppIntent = PendingIntent.getActivity(
            context,
            20,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val yesIntent = PendingIntent.getBroadcast(
            context,
            21,
            Intent(context, ConfirmActionReceiver::class.java).apply {
                action = ACTION_CONFIRM_YES
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val noIntent = PendingIntent.getBroadcast(
            context,
            22,
            Intent(context, ConfirmActionReceiver::class.java).apply {
                action = ACTION_CONFIRM_NO
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Lili — Confirm Action")
            .setContentText(prompt)
            .setStyle(NotificationCompat.BigTextStyle().bigText(prompt))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_input_add, "Yes (Run)", yesIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "No (Cancel)", noIntent)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    fun dismiss(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Lili Action Confirmations",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Heads-up Yes/No buttons to confirm sensitive or medium-confidence actions."
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
