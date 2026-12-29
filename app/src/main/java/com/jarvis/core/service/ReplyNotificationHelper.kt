package com.jarvis.core.service

import android.Manifest
import android.app.AlarmManager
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
import com.jarvis.core.notifications.InboxDraft
import kotlin.math.abs

/**
 * Manages heads-up Quick-Reply approval notifications (unique ID per chat thread so
 * 5-6 concurrent messages produce 5-6 distinct notifications), VIP unreplied reminder
 * alarms (with optional auto-send trigger), and auto-reply confirmation notices.
 * Strictly offline and uses inexact doze-safe AlarmManager (no exact-alarm permission needed).
 */
object ReplyNotificationHelper {
    const val DRAFT_CHANNEL_ID = "lili_draft_reply_channel"
    const val VIP_CHANNEL_ID = "lili_vip_reminder_channel"

    const val ACTION_SEND_DRAFT = "com.jarvis.core.action.SEND_DRAFT"
    const val ACTION_DENY_DRAFT = "com.jarvis.core.action.DENY_DRAFT"
    const val ACTION_LATER_DRAFT = "com.jarvis.core.action.LATER_DRAFT"
    const val ACTION_VIP_REMINDER = "com.jarvis.core.action.VIP_REMINDER"
    const val ACTION_VIP_DONE = "com.jarvis.core.action.VIP_DONE"
    const val ACTION_VIP_SNOOZE = "com.jarvis.core.action.VIP_SNOOZE"

    const val EXTRA_DRAFT_ID = "extra_draft_id"
    const val EXTRA_SENDER = "extra_sender"
    const val EXTRA_PREVIEW = "extra_preview"
    const val EXTRA_APP_LABEL = "extra_app_label"
    const val EXTRA_TIMEOUT_MIN = "extra_timeout_min"
    const val EXTRA_AUTO_SEND = "extra_auto_send"
    const val EXTRA_AUTO_REPLY_MSG = "extra_auto_reply_msg"

    fun showDraftNotification(context: Context, draft: InboxDraft, silent: Boolean = false) {
        if (!hasPostNotificationPermission(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannels(manager)

        val notifId = draftNotificationId(draft.id)
        val slot = stableSlot(draft.id)
        val reqBase = 200_000 + slot * 4

        val openAppIntent = PendingIntent.getActivity(
            context,
            reqBase,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val sendIntent = PendingIntent.getBroadcast(
            context,
            reqBase + 1,
            Intent(context, DraftActionReceiver::class.java).apply {
                action = ACTION_SEND_DRAFT
                putExtra(EXTRA_DRAFT_ID, draft.id)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val denyIntent = PendingIntent.getBroadcast(
            context,
            reqBase + 2,
            Intent(context, DraftActionReceiver::class.java).apply {
                action = ACTION_DENY_DRAFT
                putExtra(EXTRA_DRAFT_ID, draft.id)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val laterIntent = PendingIntent.getBroadcast(
            context,
            reqBase + 3,
            Intent(context, DraftActionReceiver::class.java).apply {
                action = ACTION_LATER_DRAFT
                putExtra(EXTRA_DRAFT_ID, draft.id)
                putExtra(EXTRA_SENDER, draft.sender)
                putExtra(EXTRA_PREVIEW, draft.incomingText)
                putExtra(EXTRA_APP_LABEL, draft.appLabel)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val vipBadge = if (draft.isVip) "★ VIP • " else ""
        val header = if (draft.groupName.isNotBlank() && draft.groupName != draft.sender) {
            "$vipBadge${draft.sender} (${draft.groupName})"
        } else {
            "$vipBadge${draft.sender} (${draft.appLabel})"
        }
        val body = buildString {
            append("${draft.sender}: \"${draft.incomingText}\"\n\n")
            append("Suggested (${draft.draftSource}):\n\"${draft.draftReply}\"")
            if (draft.suggestions.size > 1) {
                append("\n\nTap notification to pick from ${draft.suggestions.size} suggestions.")
            }
        }

        val builder = NotificationCompat.Builder(context, DRAFT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(header)
            .setContentText("Reply: \"${draft.draftReply}\"")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(silent)
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)

        if (draft.canDirectReply) {
            builder.addAction(android.R.drawable.ic_menu_send, "Send Reply", sendIntent)
        }
        builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dismiss", denyIntent)
        builder.addAction(android.R.drawable.ic_menu_recent_history, "Snooze 15m", laterIntent)

        manager.notify(notifId, builder.build())
    }

    fun dismissDraftNotification(context: Context, draftId: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(draftNotificationId(draftId))
    }

    fun showAutoReplySentNotification(
        context: Context,
        draftId: String,
        sender: String,
        appLabel: String,
        sentText: String,
        reason: String
    ) {
        if (!hasPostNotificationPermission(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannels(manager)

        val openAppIntent = PendingIntent.getActivity(
            context,
            500_000 + stableSlot(draftId),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val body = "$reason on $appLabel.\nSent: \"$sentText\""
        val notif = NotificationCompat.Builder(context, VIP_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setContentTitle("Auto-replied to $sender")
            .setContentText("Sent: \"$sentText\"")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(autoReplyNotificationId(draftId), notif)
    }

    fun showVipReminder(
        context: Context,
        draftId: String,
        sender: String,
        appLabel: String,
        preview: String,
        elapsedMinutes: Int,
        extraNote: String = ""
    ) {
        if (!hasPostNotificationPermission(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannels(manager)

        val notifId = vipNotificationId(draftId)
        val reqBase = 300_000 + stableSlot(draftId) * 3

        val openAppIntent = PendingIntent.getActivity(
            context,
            reqBase,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val doneIntent = PendingIntent.getBroadcast(
            context,
            reqBase + 1,
            Intent(context, DraftActionReceiver::class.java).apply {
                action = ACTION_VIP_DONE
                putExtra(EXTRA_DRAFT_ID, draftId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val snoozeIntent = PendingIntent.getBroadcast(
            context,
            reqBase + 2,
            Intent(context, DraftActionReceiver::class.java).apply {
                action = ACTION_VIP_SNOOZE
                putExtra(EXTRA_DRAFT_ID, draftId)
                putExtra(EXTRA_SENDER, sender)
                putExtra(EXTRA_APP_LABEL, appLabel)
                putExtra(EXTRA_PREVIEW, preview)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val text = buildString {
            append("You haven't replied to $sender on $appLabel (${elapsedMinutes}m ago): \"$preview\"")
            if (extraNote.isNotBlank()) append("\n$extraNote")
        }
        val notif = NotificationCompat.Builder(context, VIP_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("★ VIP Unreplied: $sender")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Done", doneIntent)
            .addAction(android.R.drawable.ic_menu_recent_history, "Snooze 15m", snoozeIntent)
            .build()

        manager.notify(notifId, notif)
    }

    fun dismissVipNotification(context: Context, draftId: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(vipNotificationId(draftId))
    }

    fun scheduleVipReminder(
        context: Context,
        draftId: String,
        sender: String,
        appLabel: String,
        preview: String,
        delayMinutes: Int,
        autoSend: Boolean = false,
        autoReplyMsg: String = ""
    ) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildVipAlarmPendingIntent(
            context, draftId, sender, appLabel, preview, delayMinutes, autoSend, autoReplyMsg
        )
        val triggerAt = System.currentTimeMillis() + (delayMinutes.coerceAtLeast(1) * 60_000L)
        try {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } catch (_: Throwable) {
            alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun cancelVipReminder(context: Context, draftId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildVipAlarmPendingIntent(context, draftId, "", "", "", 15, false, "")
        alarmManager.cancel(pi)
    }

    private fun buildVipAlarmPendingIntent(
        context: Context,
        draftId: String,
        sender: String,
        appLabel: String,
        preview: String,
        timeoutMin: Int,
        autoSend: Boolean,
        autoReplyMsg: String
    ): PendingIntent {
        val reqCode = 400_000 + stableSlot(draftId)
        val intent = Intent(context, DraftActionReceiver::class.java).apply {
            action = ACTION_VIP_REMINDER
            putExtra(EXTRA_DRAFT_ID, draftId)
            putExtra(EXTRA_SENDER, sender)
            putExtra(EXTRA_APP_LABEL, appLabel)
            putExtra(EXTRA_PREVIEW, preview)
            putExtra(EXTRA_TIMEOUT_MIN, timeoutMin)
            putExtra(EXTRA_AUTO_SEND, autoSend)
            putExtra(EXTRA_AUTO_REPLY_MSG, autoReplyMsg)
        }
        return PendingIntent.getBroadcast(
            context,
            reqCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun hasPostNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun stableSlot(draftId: String): Int = abs(draftId.hashCode() and 0x7FFFFFFF) % 10_000
    private fun draftNotificationId(draftId: String): Int = 20_000 + stableSlot(draftId)
    private fun vipNotificationId(draftId: String): Int = 30_000 + stableSlot(draftId)
    private fun autoReplyNotificationId(draftId: String): Int = 40_000 + stableSlot(draftId)

    private fun ensureChannels(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (manager.getNotificationChannel(DRAFT_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    DRAFT_CHANNEL_ID,
                    "Lili Draft Replies",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Approve, deny, or snooze locally drafted message replies."
                    enableVibration(true)
                }
            )
        }
        if (manager.getNotificationChannel(VIP_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    VIP_CHANNEL_ID,
                    "Lili VIP Reminders & Auto-Reply",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Reminders and auto-reply confirmations for VIP contacts."
                    enableVibration(true)
                }
            )
        }
    }
}
