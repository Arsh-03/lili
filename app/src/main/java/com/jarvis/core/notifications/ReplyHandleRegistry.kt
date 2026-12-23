package com.jarvis.core.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.RemoteInput
import java.util.concurrent.ConcurrentHashMap

data class DirectReplyHandle(
    val actionIntent: PendingIntent,
    val remoteInputs: List<RemoteInput>,
    val primaryResultKey: String
)

/**
 * In-memory registry of live Android RemoteInput reply handles captured from notifications.
 * Never persisted to disk; cleared cleanly on Send/Deny or process exit.
 */
object ReplyHandleRegistry {
    private val handles = ConcurrentHashMap<String, DirectReplyHandle>()

    fun put(draftId: String, handle: DirectReplyHandle) {
        handles[draftId] = handle
    }

    fun remove(draftId: String) {
        handles.remove(draftId)
    }

    fun sendReply(context: Context, draftId: String, replyText: String): Boolean {
        val handle = handles[draftId] ?: return false
        return try {
            val fillIn = Intent()
            val results = Bundle().apply {
                putCharSequence(handle.primaryResultKey, replyText)
            }
            RemoteInput.addResultsToIntent(handle.remoteInputs.toTypedArray(), fillIn, results)
            handle.actionIntent.send(context, 0, fillIn)
            handles.remove(draftId)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
