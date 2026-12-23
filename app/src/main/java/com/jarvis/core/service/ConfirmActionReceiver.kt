package com.jarvis.core.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jarvis.core.JarvisApp
import kotlinx.coroutines.launch

/**
 * Handles Yes / No button taps directly from Lili's confirmation notification.
 * Runs off the main thread via JarvisApp.agentScope and dismisses the notification immediately.
 */
class ConfirmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ConfirmNotificationHelper.ACTION_CONFIRM_YES &&
            action != ConfirmNotificationHelper.ACTION_CONFIRM_NO
        ) {
            return
        }

        ConfirmNotificationHelper.dismiss(context)
        val app = (context.applicationContext as? JarvisApp) ?: JarvisApp.instance ?: return
        val pendingResult = goAsync()
        app.agentScope.launch {
            try {
                if (action == ConfirmNotificationHelper.ACTION_CONFIRM_YES) {
                    app.agentController.confirmPending()
                } else {
                    app.agentController.cancelPending()
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
