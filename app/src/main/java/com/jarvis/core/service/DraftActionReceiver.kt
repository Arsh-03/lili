package com.jarvis.core.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jarvis.core.JarvisApp
import com.jarvis.core.notifications.ReplyHandleRegistry
import com.jarvis.core.widget.QuickReplyWidgetProvider

/**
 * Handles Send / Dismiss / Snooze buttons from Quick-Reply notifications and the
 * Home-Screen widget, plus AlarmManager VIP unreplied reminders & delayed auto-send triggers.
 */
class DraftActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val draftId = intent.getStringExtra(ReplyNotificationHelper.EXTRA_DRAFT_ID).orEmpty()
        if (draftId.isEmpty()) return

        val app = (context.applicationContext as? JarvisApp) ?: return
        val store = app.inboxStore

        when (action) {
            ReplyNotificationHelper.ACTION_SEND_DRAFT -> {
                val draft = store.getDraft(draftId)
                val sent = if (draft != null) {
                    ReplyHandleRegistry.sendReply(context, draftId, draft.draftReply)
                } else {
                    false
                }
                ReplyNotificationHelper.dismissDraftNotification(context, draftId)
                ReplyNotificationHelper.dismissVipNotification(context, draftId)
                ReplyNotificationHelper.cancelVipReminder(context, draftId)
                if (sent && draft != null) {
                    store.removeDraft(draftId, "Sent reply to ${draft.sender}: \"${draft.draftReply}\"")
                } else {
                    ReplyHandleRegistry.remove(draftId)
                    store.removeDraft(draftId, "Reply handle expired — open the app to reply.")
                }
                QuickReplyWidgetProvider.updateAllWidgets(context)
            }

            ReplyNotificationHelper.ACTION_DENY_DRAFT -> {
                ReplyHandleRegistry.remove(draftId)
                ReplyNotificationHelper.dismissDraftNotification(context, draftId)
                ReplyNotificationHelper.dismissVipNotification(context, draftId)
                ReplyNotificationHelper.cancelVipReminder(context, draftId)
                val removed = store.removeDraft(draftId, "Dismissed draft.")
                if (removed != null) {
                    store.setNote("Dismissed draft for ${removed.sender}.")
                }
                QuickReplyWidgetProvider.updateAllWidgets(context)
            }

            ReplyNotificationHelper.ACTION_LATER_DRAFT -> {
                val sender = intent.getStringExtra(ReplyNotificationHelper.EXTRA_SENDER).orEmpty()
                val preview = intent.getStringExtra(ReplyNotificationHelper.EXTRA_PREVIEW).orEmpty()
                val appLabel = intent.getStringExtra(ReplyNotificationHelper.EXTRA_APP_LABEL).orEmpty()
                ReplyNotificationHelper.dismissDraftNotification(context, draftId)
                ReplyNotificationHelper.scheduleVipReminder(
                    context = context,
                    draftId = draftId,
                    sender = sender.ifEmpty { "Contact" },
                    appLabel = appLabel.ifEmpty { "Chat" },
                    preview = preview,
                    delayMinutes = 15,
                    autoSend = false,
                    autoReplyMsg = ""
                )
                store.setNote("Reminder set for $sender in 15 min.")
            }

            ReplyNotificationHelper.ACTION_VIP_REMINDER -> {
                val draft = store.getDraft(draftId) ?: return
                val sender = intent.getStringExtra(ReplyNotificationHelper.EXTRA_SENDER)
                    .orEmpty().ifEmpty { draft.sender }
                val preview = intent.getStringExtra(ReplyNotificationHelper.EXTRA_PREVIEW)
                    .orEmpty().ifEmpty { draft.incomingText }
                val appLabel = intent.getStringExtra(ReplyNotificationHelper.EXTRA_APP_LABEL)
                    .orEmpty().ifEmpty { draft.appLabel }
                val elapsed = intent.getIntExtra(ReplyNotificationHelper.EXTRA_TIMEOUT_MIN, 30)
                val autoSend = intent.getBooleanExtra(ReplyNotificationHelper.EXTRA_AUTO_SEND, false)
                val autoMsg = intent.getStringExtra(ReplyNotificationHelper.EXTRA_AUTO_REPLY_MSG).orEmpty()

                if (autoSend) {
                    val replyText = autoMsg.ifBlank { draft.draftReply }
                    val sent = ReplyHandleRegistry.sendReply(context, draftId, replyText)
                    if (sent) {
                        ReplyNotificationHelper.dismissDraftNotification(context, draftId)
                        ReplyNotificationHelper.dismissVipNotification(context, draftId)
                        store.removeDraft(draftId, "Auto-replied to $sender after ${elapsed}m: \"$replyText\"")
                        QuickReplyWidgetProvider.updateAllWidgets(context)
                        ReplyNotificationHelper.showAutoReplySentNotification(
                            context = context,
                            draftId = draftId,
                            sender = sender,
                            appLabel = appLabel,
                            sentText = replyText,
                            reason = "Unreplied ${elapsed}m VIP auto-reply"
                        )
                        return
                    }
                    // Reply handle expired before timeout fired — post loud reminder to user.
                    ReplyNotificationHelper.showVipReminder(
                        context = context,
                        draftId = draftId,
                        sender = sender,
                        appLabel = appLabel,
                        preview = preview,
                        elapsedMinutes = elapsed,
                        extraNote = "Auto-reply handle expired — please open $appLabel to reply."
                    )
                    return
                }

                ReplyNotificationHelper.showVipReminder(
                    context = context,
                    draftId = draftId,
                    sender = sender,
                    appLabel = appLabel,
                    preview = preview,
                    elapsedMinutes = elapsed
                )
            }

            ReplyNotificationHelper.ACTION_VIP_DONE -> {
                ReplyNotificationHelper.dismissVipNotification(context, draftId)
                ReplyNotificationHelper.cancelVipReminder(context, draftId)
                ReplyHandleRegistry.remove(draftId)
                store.removeDraft(draftId, "Marked VIP message done.")
                QuickReplyWidgetProvider.updateAllWidgets(context)
            }

            ReplyNotificationHelper.ACTION_VIP_SNOOZE -> {
                val sender = intent.getStringExtra(ReplyNotificationHelper.EXTRA_SENDER).orEmpty()
                val preview = intent.getStringExtra(ReplyNotificationHelper.EXTRA_PREVIEW).orEmpty()
                val appLabel = intent.getStringExtra(ReplyNotificationHelper.EXTRA_APP_LABEL).orEmpty()
                ReplyNotificationHelper.dismissVipNotification(context, draftId)
                ReplyNotificationHelper.scheduleVipReminder(
                    context = context,
                    draftId = draftId,
                    sender = sender.ifEmpty { "VIP" },
                    appLabel = appLabel.ifEmpty { "Chat" },
                    preview = preview,
                    delayMinutes = 15,
                    autoSend = false,
                    autoReplyMsg = ""
                )
            }
        }
    }
}
