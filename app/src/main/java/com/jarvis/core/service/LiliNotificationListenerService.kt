package com.jarvis.core.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.jarvis.core.JarvisApp
import com.jarvis.core.notifications.DirectReplyHandle
import com.jarvis.core.notifications.InboxDraft
import com.jarvis.core.notifications.MessageInboxLogic
import com.jarvis.core.notifications.ReplyHandleRegistry
import com.jarvis.core.security.PackageGuard
import com.jarvis.core.widget.QuickReplyWidgetProvider
import kotlinx.coroutines.launch

/**
 * Captures incoming messaging notifications (WhatsApp, Telegram, Signal, SMS, Instagram DMs)
 * completely offline, drafts quick replies locally, posts Approve/Deny notifications & updates
 * the Home-Screen widget, and schedules VIP unreplied reminders.
 *
 * Strictly skips banking/UPI/password-manager apps (PackageGuard) and OTP/bank messages.
 */
class LiliNotificationListenerService : NotificationListenerService() {
    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        fun isPermissionGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val expected = ComponentName(context, LiliNotificationListenerService::class.java).flattenToString()
            return flat.split(':').any { it.equals(expected, ignoreCase = true) || it.contains(context.packageName) }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        // Hard privacy gate: never read banking, UPI, or password manager notifications.
        if (PackageGuard.isBlocked(pkg)) return
        if (!MessageInboxLogic.isSupportedMessagingApp(pkg)) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?.toString()?.trim().orEmpty()
        val text = extractMessageText(extras)
        if (title.isEmpty() || text.isEmpty()) return

        // Hard OTP & financial alert gate: never store or pass to any LLM.
        if (MessageInboxLogic.isSensitiveOrOtp(pkg, title, text)) return

        val app = (applicationContext as? JarvisApp) ?: return
        val sender = if (conversationTitle.isNotEmpty() && title.contains(":")) {
            title.substringAfter(":").trim().ifEmpty { title }
        } else {
            title
        }
        val draftId = sbn.key.ifEmpty { "$pkg:$sender" }
        val replyAction = findRemoteInputAction(notification)
        if (replyAction != null) {
            ReplyHandleRegistry.put(draftId, replyAction)
        }

        val vipCfg = app.inboxStore.vipConfig.value
        val isVip = MessageInboxLogic.isVipMatch(sender, conversationTitle, vipCfg.contacts)
        val appLabel = MessageInboxLogic.appLabel(pkg)
        val templateDraft = MessageInboxLogic.draftOfflineTemplateReply(sender, text)

        val draft = InboxDraft(
            id = draftId,
            packageName = pkg,
            appLabel = appLabel,
            sender = sender,
            groupName = conversationTitle,
            incomingText = text.take(240),
            draftReply = templateDraft,
            timestampMs = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
            isVip = isVip,
            canDirectReply = (replyAction != null)
        )
        app.inboxStore.upsertDraft(draft)
        ReplyNotificationHelper.showDraftNotification(this, draft)
        QuickReplyWidgetProvider.updateAllWidgets(this)

        if (isVip) {
            ReplyNotificationHelper.scheduleVipReminder(
                context = this,
                draftId = draftId,
                sender = sender,
                appLabel = appLabel,
                preview = draft.incomingText.take(120),
                delayMinutes = vipCfg.timeoutMinutes
            )
        }

        // If Gemma 4 E2B is ALREADY loaded in RAM, upgrade the draft reply asynchronously.
        // Never force-load a 2.5 GB model silently on every incoming WhatsApp ping.
        if (app.liteRtEngine.state.value.isLoaded) {
            app.agentScope.launch {
                val aiReply = app.liteRtEngine.draftReplyIfLoaded(sender, draft.incomingText)
                if (!aiReply.isNullOrBlank()) {
                    val updated = app.inboxStore.updateDraftText(draftId, aiReply)
                    if (updated != null) {
                        ReplyNotificationHelper.showDraftNotification(this@LiliNotificationListenerService, updated)
                        QuickReplyWidgetProvider.updateAllWidgets(this@LiliNotificationListenerService)
                    }
                }
            }
        }
    }

    private fun extractMessageText(extras: android.os.Bundle): String {
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val raw = if (bigText.length >= shortText.length) bigText else shortText
        if (raw.isNotEmpty()) return raw

        // Fallback to MessagingStyle latest message.
        return try {
            val messages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Parcelable::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            }
            val last = messages?.lastOrNull() as? android.os.Bundle
            last?.getCharSequence("text")?.toString()?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun findRemoteInputAction(notification: Notification): DirectReplyHandle? {
        val count = NotificationCompat.getActionCount(notification)
        for (i in 0 until count) {
            val action = NotificationCompat.getAction(notification, i) ?: continue
            val inputs = action.remoteInputs?.filterNotNull().orEmpty()
            val pending = action.actionIntent ?: continue
            if (inputs.isNotEmpty()) {
                return DirectReplyHandle(
                    actionIntent = pending,
                    remoteInputs = inputs,
                    primaryResultKey = inputs.first().resultKey
                )
            }
        }
        return null
    }
}
