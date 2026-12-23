package com.jarvis.core.vault

import com.jarvis.core.agent.MiniJson
import com.jarvis.core.notifications.NotificationInboxStore

data class McpToolSpec(
    val name: String,
    val description: String,
    val requiredArgs: List<String> = emptyList()
)

data class McpCallResult(
    val ok: Boolean,
    val tool: String,
    val json: String
)

/**
 * Unified local MCP-style JSON tool registry exposing all strictly offline Vault, Calendar/Alarm,
 * and Smart Notification Inbox capabilities through a single dispatcher.
 */
class LocalMcpRegistry(
    private val notesStore: NotesStore,
    private val memoryStore: MemoryStore,
    private val commitmentStore: CommitmentStore,
    private val inboxStore: NotificationInboxStore? = null,
    private val onCreateCalendarEvent: (title: String, startEpochMs: Long?, description: String) -> Boolean = { _, _, _ -> false },
    private val onSetAlarm: (hour: Int, minute: Int, message: String) -> Boolean = { _, _, _ -> false },
    private val onSetTimer: (seconds: Int, message: String) -> Boolean = { _, _ -> false },
    private val onSendInboxReply: (draftId: String, replyText: String) -> Boolean = { _, _ -> false }
) {
    val tools: List<McpToolSpec> = listOf(
        McpToolSpec("notes_add", "Save a local encrypted note.", listOf("content")),
        McpToolSpec("notes_list", "List recent local notes."),
        McpToolSpec("notes_search", "Search local notes by keyword.", listOf("query")),
        McpToolSpec("notes_delete", "Delete a local note by id.", listOf("id")),
        McpToolSpec("memory_remember", "Store a fact, preference, or person detail.", listOf("key", "value")),
        McpToolSpec("memory_list", "List stored memory items."),
        McpToolSpec("memory_search", "Search stored memory by keyword.", listOf("query")),
        McpToolSpec("memory_delete", "Delete a memory item by id.", listOf("id")),
        McpToolSpec("commitments_add", "Add a commitment or reminder.", listOf("title")),
        McpToolSpec("commitments_list", "List pending and added commitments."),
        McpToolSpec("commitments_update_status", "Mark commitment ADDED or DISMISSED.", listOf("id", "status")),
        McpToolSpec("calendar_create_event", "Open pre-filled Calendar event editor.", listOf("title")),
        McpToolSpec("alarm_set", "Open pre-filled Alarm Clock.", listOf("hour", "minute")),
        McpToolSpec("timer_set", "Open pre-filled Timer.", listOf("seconds")),
        McpToolSpec("inbox_list", "List pending smart reply drafts."),
        McpToolSpec("inbox_reply", "Send a reply through an active RemoteInput handle.", listOf("id", "reply"))
    )

    fun listToolsJson(): String {
        val list = tools.map {
            mapOf(
                "name" to it.name,
                "description" to it.description,
                "required" to it.requiredArgs
            )
        }
        return MiniJson.stringify(mapOf("tools" to list))
    }

    fun callTool(name: String, argsJson: String = "{}"): McpCallResult {
        val args = MiniJson.parseObject(argsJson) ?: emptyMap()
        return when (name.trim()) {
            "notes_add" -> {
                val content = (args["content"] as? String).orEmpty()
                val title = (args["title"] as? String).orEmpty()
                val item = notesStore.add(content, title)
                    ?: return fail(name, "MISSING_CONTENT")
                ok(name, mapOf("id" to item.id, "title" to item.title))
            }
            "notes_list" -> {
                ok(name, mapOf("items" to notesStore.toBackupList()))
            }
            "notes_search" -> {
                val q = (args["query"] as? String).orEmpty()
                val matches = notesStore.search(q).map {
                    mapOf("id" to it.id, "title" to it.title, "content" to it.content)
                }
                ok(name, mapOf("items" to matches))
            }
            "notes_delete" -> {
                val id = (args["id"] as? String).orEmpty()
                val removed = notesStore.delete(id)
                if (removed) ok(name, mapOf("deleted" to id)) else fail(name, "NOT_FOUND")
            }
            "memory_remember" -> {
                val key = (args["key"] as? String).orEmpty()
                val value = (args["value"] as? String).orEmpty()
                val cat = MemoryCategory.fromName(args["category"] as? String)
                val item = memoryStore.remember(key, value, cat)
                    ?: return fail(name, "INVALID_MEMORY_ARGS")
                ok(name, mapOf("id" to item.id, "key" to item.key, "category" to item.category.name))
            }
            "memory_list" -> {
                ok(name, mapOf("items" to memoryStore.toBackupList()))
            }
            "memory_search" -> {
                val q = (args["query"] as? String).orEmpty()
                val matches = memoryStore.search(q).map {
                    mapOf("id" to it.id, "category" to it.category.name, "key" to it.key, "value" to it.value)
                }
                ok(name, mapOf("items" to matches))
            }
            "memory_delete" -> {
                val id = (args["id"] as? String).orEmpty()
                val removed = memoryStore.delete(id)
                if (removed) ok(name, mapOf("deleted" to id)) else fail(name, "NOT_FOUND")
            }
            "commitments_add" -> {
                val title = (args["title"] as? String).orEmpty()
                val source = (args["source_text"] as? String).orEmpty().ifEmpty { title }
                val due = (args["due_epoch_ms"] as? Number)?.toLong()
                val item = commitmentStore.add(title, source, due)
                    ?: return fail(name, "MISSING_TITLE")
                ok(name, mapOf("id" to item.id, "title" to item.title, "status" to item.status.name))
            }
            "commitments_list" -> {
                ok(name, mapOf("items" to commitmentStore.toBackupList()))
            }
            "commitments_update_status" -> {
                val id = (args["id"] as? String).orEmpty()
                val status = CommitmentStatus.fromName(args["status"] as? String)
                val updated = commitmentStore.updateStatus(id, status)
                    ?: return fail(name, "NOT_FOUND")
                ok(name, mapOf("id" to updated.id, "status" to updated.status.name))
            }
            "calendar_create_event" -> {
                val title = (args["title"] as? String).orEmpty()
                if (title.isBlank()) return fail(name, "MISSING_TITLE")
                val start = (args["start_epoch_ms"] as? Number)?.toLong()
                val desc = (args["description"] as? String).orEmpty()
                val launched = onCreateCalendarEvent(title, start, desc)
                if (launched) ok(name, mapOf("launched" to true, "title" to title)) else fail(name, "CALENDAR_UNAVAILABLE")
            }
            "alarm_set" -> {
                val hour = (args["hour"] as? Number)?.toInt() ?: return fail(name, "MISSING_HOUR")
                val minute = (args["minute"] as? Number)?.toInt() ?: 0
                val msg = (args["message"] as? String).orEmpty().ifEmpty { "Lili Reminder" }
                val launched = onSetAlarm(hour, minute, msg)
                if (launched) ok(name, mapOf("launched" to true, "hour" to hour, "minute" to minute)) else fail(name, "ALARM_UNAVAILABLE")
            }
            "timer_set" -> {
                val sec = (args["seconds"] as? Number)?.toInt() ?: return fail(name, "MISSING_SECONDS")
                val msg = (args["message"] as? String).orEmpty().ifEmpty { "Lili Timer" }
                val launched = onSetTimer(sec, msg)
                if (launched) ok(name, mapOf("launched" to true, "seconds" to sec)) else fail(name, "TIMER_UNAVAILABLE")
            }
            "inbox_list" -> {
                val drafts = inboxStore?.drafts?.value.orEmpty().map {
                    mapOf(
                        "id" to it.id,
                        "sender" to it.sender,
                        "app" to it.appLabel,
                        "incoming" to it.incomingText,
                        "draft" to it.draftReply,
                        "is_vip" to it.isVip
                    )
                }
                ok(name, mapOf("items" to drafts))
            }
            "inbox_reply" -> {
                val id = (args["id"] as? String).orEmpty()
                val reply = (args["reply"] as? String).orEmpty()
                if (id.isBlank() || reply.isBlank()) return fail(name, "MISSING_REPLY_ARGS")
                val sent = onSendInboxReply(id, reply)
                if (sent) ok(name, mapOf("sent" to true, "id" to id)) else fail(name, "REPLY_FAILED")
            }
            else -> fail(name, "UNKNOWN_TOOL")
        }
    }

    private fun ok(tool: String, payload: Map<String, Any?>): McpCallResult {
        val out = LinkedHashMap<String, Any?>()
        out["ok"] = true
        out["tool"] = tool
        out.putAll(payload)
        return McpCallResult(true, tool, MiniJson.stringify(out))
    }

    private fun fail(tool: String, errorCode: String): McpCallResult {
        return McpCallResult(false, tool, MiniJson.stringify(mapOf("ok" to false, "tool" to tool, "error" to errorCode)))
    }
}
