package com.jarvis.core.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.jarvis.core.JarvisApp
import com.jarvis.core.MainActivity
import com.jarvis.core.R
import com.jarvis.core.service.DraftActionReceiver
import com.jarvis.core.service.ReplyNotificationHelper

/**
 * Home-Screen AppWidget showing the latest pending Quick-Reply draft with
 * 1-tap Approve & Send and Deny buttons (zero extra RAM, zero overlay overhead).
 */
class QuickReplyWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (id in appWidgetIds) {
            renderWidget(context, appWidgetManager, id)
        }
    }

    companion object {
        fun updateAllWidgets(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(
                ComponentName(context, QuickReplyWidgetProvider::class.java)
            )
            if (ids.isEmpty()) return
            for (id in ids) {
                renderWidget(context, manager, id)
            }
        }

        private fun renderWidget(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_quick_reply)
            val openAppIntent = PendingIntent.getActivity(
                context,
                9100 + widgetId,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_title, openAppIntent)

            val app = context.applicationContext as? JarvisApp
            val drafts = app?.inboxStore?.drafts?.value.orEmpty()
            val latest = drafts.firstOrNull()

            if (latest == null) {
                views.setTextViewText(R.id.widget_title, "Lili Quick Reply")
                views.setTextViewText(R.id.widget_count, "0")
                views.setTextViewText(R.id.widget_incoming, "No pending replies.")
                views.setTextViewText(R.id.widget_draft, "")
                views.setViewVisibility(R.id.widget_buttons, View.GONE)
            } else {
                val vipPrefix = if (latest.isVip) "★ " else ""
                views.setTextViewText(R.id.widget_title, "$vipPrefix${latest.sender} • ${latest.appLabel}")
                views.setTextViewText(R.id.widget_count, "${drafts.size}")
                views.setTextViewText(R.id.widget_incoming, "\"${latest.incomingText}\"")
                views.setTextViewText(R.id.widget_draft, "Draft: ${latest.draftReply}")
                views.setViewVisibility(R.id.widget_buttons, View.VISIBLE)

                val sendPi = PendingIntent.getBroadcast(
                    context,
                    9200 + widgetId,
                    Intent(context, DraftActionReceiver::class.java).apply {
                        action = ReplyNotificationHelper.ACTION_SEND_DRAFT
                        putExtra(ReplyNotificationHelper.EXTRA_DRAFT_ID, latest.id)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val denyPi = PendingIntent.getBroadcast(
                    context,
                    9300 + widgetId,
                    Intent(context, DraftActionReceiver::class.java).apply {
                        action = ReplyNotificationHelper.ACTION_DENY_DRAFT
                        putExtra(ReplyNotificationHelper.EXTRA_DRAFT_ID, latest.id)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                views.setOnClickPendingIntent(R.id.widget_btn_send, sendPi)
                views.setOnClickPendingIntent(R.id.widget_btn_deny, denyPi)
                views.setBoolean(R.id.widget_btn_send, "setEnabled", latest.canDirectReply)
            }

            manager.updateAppWidget(widgetId, views)
        }
    }
}
