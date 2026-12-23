package com.jarvis.core.vault

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract

/**
 * Zero-permission helper launching pre-filled system Calendar event and Alarm/Timer intents.
 */
object AndroidCalendarHelper {
    fun buildCalendarInsertIntent(
        title: String,
        startEpochMs: Long?,
        durationMinutes: Int = 30,
        description: String = ""
    ): Intent {
        val start = startEpochMs ?: (System.currentTimeMillis() + 60 * 60 * 1000L)
        val end = start + durationMinutes.coerceIn(5, 480) * 60 * 1000L
        return Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.take(120))
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            if (description.isNotBlank()) {
                putExtra(CalendarContract.Events.DESCRIPTION, description.take(500))
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun openCalendarEvent(
        context: Context,
        title: String,
        startEpochMs: Long?,
        durationMinutes: Int = 30,
        description: String = ""
    ): Boolean {
        val intent = buildCalendarInsertIntent(title, startEpochMs, durationMinutes, description)
        return launchSafe(context, intent)
    }

    fun openSetAlarm(context: Context, hour: Int, minute: Int, message: String = "Lili Reminder"): Boolean {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, message.take(80))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchSafe(context, intent)
    }

    fun openSetTimer(context: Context, seconds: Int, message: String = "Lili Timer"): Boolean {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceIn(1, 86_400))
            putExtra(AlarmClock.EXTRA_MESSAGE, message.take(80))
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchSafe(context, intent)
    }

    private fun launchSafe(context: Context, intent: Intent): Boolean {
        return try {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }
}
