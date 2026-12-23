package com.jarvis.core.vault

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.agent.MiniJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class NoteItem(
    val id: String,
    val title: String,
    val content: String,
    val createdAtMs: Long
)

enum class MemoryCategory {
    FACT,
    PREFERENCE,
    PERSON;

    companion object {
        fun fromName(name: String?): MemoryCategory {
            return entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: FACT
        }
    }
}

data class MemoryItem(
    val id: String,
    val category: MemoryCategory,
    val key: String,
    val value: String,
    val updatedAtMs: Long
)

enum class CommitmentStatus {
    PENDING,
    ADDED,
    DISMISSED;

    companion object {
        fun fromName(name: String?): CommitmentStatus {
            return entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: PENDING
        }
    }
}

data class CommitmentItem(
    val id: String,
    val title: String,
    val sourceText: String,
    val dueEpochMs: Long?,
    val speakerLabel: String,
    val status: CommitmentStatus,
    val createdAtMs: Long
)

/**
 * Encrypted local Notes store backed by [AliasKeyValueBackend] (zero external storage or network).
 */
class NotesStore(
    private val backend: AliasKeyValueBackend,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val _notes = MutableStateFlow(load())
    val notes: StateFlow<List<NoteItem>> = _notes.asStateFlow()

    fun list(): List<NoteItem> = _notes.value

    fun add(content: String, title: String = ""): NoteItem? {
        val cleanContent = content.trim().take(2_000)
        if (cleanContent.isEmpty()) return null
        val derivedTitle = title.trim().take(80)
            .ifEmpty { cleanContent.lineSequence().firstOrNull()?.take(48).orEmpty() }
        val item = NoteItem(
            id = UUID.randomUUID().toString().take(8),
            title = derivedTitle,
            content = cleanContent,
            createdAtMs = nowMs()
        )
        synchronized(lock) {
            val next = (listOf(item) + _notes.value).take(MAX_NOTES)
            saveLocked(next)
            return item
        }
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val filtered = _notes.value.filterNot { it.id == id }
        if (filtered.size == _notes.value.size) return false
        saveLocked(filtered)
        true
    }

    fun search(query: String, limit: Int = 10): List<NoteItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return _notes.value.take(limit)
        val tokens = tokenize(q)
        return _notes.value.filter { n ->
            val hay = "${n.title} ${n.content}".lowercase()
            hay.contains(q) || tokens.any { t -> hay.contains(t) }
        }.take(limit)
    }

    fun toBackupList(): List<Map<String, Any?>> = _notes.value.map { n ->
        mapOf(
            "id" to n.id,
            "title" to n.title,
            "content" to n.content,
            "created_at_ms" to n.createdAtMs
        )
    }

    fun restoreFromList(raw: List<*>): Int = synchronized(lock) {
        val merged = LinkedHashMap<String, NoteItem>()
        _notes.value.forEach { merged[it.id] = it }
        var restored = 0
        for (entry in raw) {
            val map = entry as? Map<*, *> ?: continue
            val content = (map["content"] as? String)?.trim().orEmpty()
            if (content.isEmpty()) continue
            val id = (map["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: UUID.randomUUID().toString().take(8)
            val title = (map["title"] as? String)?.trim().orEmpty().ifEmpty { content.take(48) }
            val ts = (map["created_at_ms"] as? Number)?.toLong() ?: nowMs()
            merged[id] = NoteItem(id, title, content, ts)
            restored++
        }
        val next = merged.values.sortedByDescending { it.createdAtMs }.take(MAX_NOTES)
        saveLocked(next)
        restored
    }

    private fun saveLocked(items: List<NoteItem>) {
        _notes.value = items
        val wrapped = mapOf("items" to items.map {
            mapOf(
                "id" to it.id,
                "title" to it.title,
                "content" to it.content,
                "created_at_ms" to it.createdAtMs
            )
        })
        backend.putString(KEY_NOTES, MiniJson.stringify(wrapped))
    }

    private fun load(): List<NoteItem> {
        val raw = backend.getAllEntries()[KEY_NOTES] ?: return emptyList()
        val obj = MiniJson.parseObject(raw) ?: return emptyList()
        val items = obj["items"] as? List<*> ?: return emptyList()
        return items.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val content = (map["content"] as? String)?.trim().orEmpty()
            if (content.isEmpty()) return@mapNotNull null
            val id = (map["id"] as? String)?.trim().orEmpty().ifEmpty { UUID.randomUUID().toString().take(8) }
            val title = (map["title"] as? String)?.trim().orEmpty().ifEmpty { content.take(48) }
            val ts = (map["created_at_ms"] as? Number)?.toLong() ?: 0L
            NoteItem(id, title, content, ts)
        }.take(MAX_NOTES)
    }

    companion object {
        const val MAX_NOTES = 100
        private const val KEY_NOTES = "vault::notes_json"
    }
}

/**
 * Encrypted local Memory store for durable facts, user preferences, and people context.
 */
class MemoryStore(
    private val backend: AliasKeyValueBackend,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val _memories = MutableStateFlow(load())
    val memories: StateFlow<List<MemoryItem>> = _memories.asStateFlow()

    fun list(): List<MemoryItem> = _memories.value

    fun remember(key: String, value: String, category: MemoryCategory = MemoryCategory.FACT): MemoryItem? {
        val k = key.trim().take(80)
        val v = value.trim().take(400)
        if (k.isEmpty() || v.isEmpty()) return null
        synchronized(lock) {
            val existing = _memories.value.firstOrNull {
                it.key.equals(k, ignoreCase = true) && it.category == category
            }
            val item = MemoryItem(
                id = existing?.id ?: UUID.randomUUID().toString().take(8),
                category = category,
                key = k,
                value = v,
                updatedAtMs = nowMs()
            )
            val rest = _memories.value.filterNot { it.id == item.id }
            val next = (listOf(item) + rest).take(MAX_MEMORIES)
            saveLocked(next)
            return item
        }
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val filtered = _memories.value.filterNot { it.id == id }
        if (filtered.size == _memories.value.size) return false
        saveLocked(filtered)
        true
    }

    fun search(query: String, limit: Int = 8): List<MemoryItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return _memories.value.take(limit)
        val tokens = tokenize(q)
        return _memories.value.mapNotNull { item ->
            val hay = "${item.category.name} ${item.key} ${item.value}".lowercase()
            var score = 0
            if (hay.contains(q)) score += 5
            for (t in tokens) {
                if (hay.contains(t)) score += 1
            }
            if (score > 0) score to item else null
        }.sortedByDescending { it.first }
            .map { it.second }
            .take(limit)
    }

    /**
     * Compact prompt context string injected into Gemma 4 E2B chat / cleanup.
     */
    fun buildPromptContext(query: String, notesStore: NotesStore? = null, maxItems: Int = 5): String {
        val memMatches = search(query, limit = maxItems).ifEmpty { _memories.value.take(3) }
        val noteMatches = notesStore?.search(query, limit = 2).orEmpty()
        if (memMatches.isEmpty() && noteMatches.isEmpty()) return ""
        return buildString {
            if (memMatches.isNotEmpty()) {
                append("Known user memory:\n")
                memMatches.forEach { m ->
                    append("- [${m.category.name}] ${m.key}: ${m.value}\n")
                }
            }
            if (noteMatches.isNotEmpty()) {
                append("Relevant saved notes:\n")
                noteMatches.forEach { n ->
                    append("- ${n.title}: ${n.content.take(140)}\n")
                }
            }
        }.trim()
    }

    fun toBackupList(): List<Map<String, Any?>> = _memories.value.map { m ->
        mapOf(
            "id" to m.id,
            "category" to m.category.name,
            "key" to m.key,
            "value" to m.value,
            "updated_at_ms" to m.updatedAtMs
        )
    }

    fun restoreFromList(raw: List<*>): Int = synchronized(lock) {
        val merged = LinkedHashMap<String, MemoryItem>()
        _memories.value.forEach { merged[it.id] = it }
        var restored = 0
        for (entry in raw) {
            val map = entry as? Map<*, *> ?: continue
            val key = (map["key"] as? String)?.trim().orEmpty()
            val value = (map["value"] as? String)?.trim().orEmpty()
            if (key.isEmpty() || value.isEmpty()) continue
            val id = (map["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: UUID.randomUUID().toString().take(8)
            val cat = MemoryCategory.fromName(map["category"] as? String)
            val ts = (map["updated_at_ms"] as? Number)?.toLong() ?: nowMs()
            merged[id] = MemoryItem(id, cat, key, value, ts)
            restored++
        }
        val next = merged.values.sortedByDescending { it.updatedAtMs }.take(MAX_MEMORIES)
        saveLocked(next)
        restored
    }

    private fun saveLocked(items: List<MemoryItem>) {
        _memories.value = items
        val wrapped = mapOf("items" to items.map {
            mapOf(
                "id" to it.id,
                "category" to it.category.name,
                "key" to it.key,
                "value" to it.value,
                "updated_at_ms" to it.updatedAtMs
            )
        })
        backend.putString(KEY_MEMORY, MiniJson.stringify(wrapped))
    }

    private fun load(): List<MemoryItem> {
        val raw = backend.getAllEntries()[KEY_MEMORY] ?: return emptyList()
        val obj = MiniJson.parseObject(raw) ?: return emptyList()
        val items = obj["items"] as? List<*> ?: return emptyList()
        return items.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val key = (map["key"] as? String)?.trim().orEmpty()
            val value = (map["value"] as? String)?.trim().orEmpty()
            if (key.isEmpty() || value.isEmpty()) return@mapNotNull null
            val id = (map["id"] as? String)?.trim().orEmpty().ifEmpty { UUID.randomUUID().toString().take(8) }
            val cat = MemoryCategory.fromName(map["category"] as? String)
            val ts = (map["updated_at_ms"] as? Number)?.toLong() ?: 0L
            MemoryItem(id, cat, key, value, ts)
        }.take(MAX_MEMORIES)
    }

    companion object {
        const val MAX_MEMORIES = 100
        private const val KEY_MEMORY = "vault::memory_json"
    }
}

/**
 * Encrypted local Commitments / Reminders store (cap 50, PENDING / ADDED / DISMISSED).
 */
class CommitmentStore(
    private val backend: AliasKeyValueBackend,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val _commitments = MutableStateFlow(load())
    val commitments: StateFlow<List<CommitmentItem>> = _commitments.asStateFlow()

    fun list(includeDismissed: Boolean = false): List<CommitmentItem> {
        return if (includeDismissed) _commitments.value
        else _commitments.value.filterNot { it.status == CommitmentStatus.DISMISSED }
    }

    fun pending(): List<CommitmentItem> = _commitments.value.filter { it.status == CommitmentStatus.PENDING }

    fun add(
        title: String,
        sourceText: String = title,
        dueEpochMs: Long? = null,
        speakerLabel: String = "OWNER"
    ): CommitmentItem? {
        val cleanTitle = title.trim().take(120)
        if (cleanTitle.isEmpty()) return null
        val item = CommitmentItem(
            id = UUID.randomUUID().toString().take(8),
            title = cleanTitle,
            sourceText = sourceText.trim().take(300),
            dueEpochMs = dueEpochMs,
            speakerLabel = speakerLabel.trim().ifEmpty { "OWNER" },
            status = CommitmentStatus.PENDING,
            createdAtMs = nowMs()
        )
        synchronized(lock) {
            // Avoid exact duplicate PENDING entries.
            val exists = _commitments.value.any {
                it.status == CommitmentStatus.PENDING &&
                    it.title.equals(cleanTitle, ignoreCase = true)
            }
            if (exists) return _commitments.value.first {
                it.status == CommitmentStatus.PENDING && it.title.equals(cleanTitle, ignoreCase = true)
            }
            val next = (listOf(item) + _commitments.value).take(MAX_COMMITMENTS)
            saveLocked(next)
            return item
        }
    }

    fun updateStatus(id: String, status: CommitmentStatus): CommitmentItem? = synchronized(lock) {
        var updated: CommitmentItem? = null
        val next = _commitments.value.map { c ->
            if (c.id == id) {
                c.copy(status = status).also { updated = it }
            } else c
        }
        if (updated != null) saveLocked(next)
        updated
    }

    fun toBackupList(): List<Map<String, Any?>> = _commitments.value.map { c ->
        mapOf(
            "id" to c.id,
            "title" to c.title,
            "source_text" to c.sourceText,
            "due_epoch_ms" to c.dueEpochMs,
            "speaker_label" to c.speakerLabel,
            "status" to c.status.name,
            "created_at_ms" to c.createdAtMs
        )
    }

    fun restoreFromList(raw: List<*>): Int = synchronized(lock) {
        val merged = LinkedHashMap<String, CommitmentItem>()
        _commitments.value.forEach { merged[it.id] = it }
        var restored = 0
        for (entry in raw) {
            val map = entry as? Map<*, *> ?: continue
            val title = (map["title"] as? String)?.trim().orEmpty()
            if (title.isEmpty()) continue
            val id = (map["id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: UUID.randomUUID().toString().take(8)
            val sourceText = (map["source_text"] as? String)?.trim().orEmpty().ifEmpty { title }
            val due = (map["due_epoch_ms"] as? Number)?.toLong()
            val speaker = (map["speaker_label"] as? String)?.trim().orEmpty().ifEmpty { "OWNER" }
            val status = CommitmentStatus.fromName(map["status"] as? String)
            val ts = (map["created_at_ms"] as? Number)?.toLong() ?: nowMs()
            merged[id] = CommitmentItem(id, title, sourceText, due, speaker, status, ts)
            restored++
        }
        val next = merged.values.sortedByDescending { it.createdAtMs }.take(MAX_COMMITMENTS)
        saveLocked(next)
        restored
    }

    private fun saveLocked(items: List<CommitmentItem>) {
        _commitments.value = items
        val wrapped = mapOf("items" to items.map {
            mapOf(
                "id" to it.id,
                "title" to it.title,
                "source_text" to it.sourceText,
                "due_epoch_ms" to it.dueEpochMs,
                "speaker_label" to it.speakerLabel,
                "status" to it.status.name,
                "created_at_ms" to it.createdAtMs
            )
        })
        backend.putString(KEY_COMMITMENTS, MiniJson.stringify(wrapped))
    }

    private fun load(): List<CommitmentItem> {
        val raw = backend.getAllEntries()[KEY_COMMITMENTS] ?: return emptyList()
        val obj = MiniJson.parseObject(raw) ?: return emptyList()
        val items = obj["items"] as? List<*> ?: return emptyList()
        return items.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val title = (map["title"] as? String)?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val id = (map["id"] as? String)?.trim().orEmpty().ifEmpty { UUID.randomUUID().toString().take(8) }
            val sourceText = (map["source_text"] as? String)?.trim().orEmpty().ifEmpty { title }
            val due = (map["due_epoch_ms"] as? Number)?.toLong()
            val speaker = (map["speaker_label"] as? String)?.trim().orEmpty().ifEmpty { "OWNER" }
            val status = CommitmentStatus.fromName(map["status"] as? String)
            val ts = (map["created_at_ms"] as? Number)?.toLong() ?: 0L
            CommitmentItem(id, title, sourceText, due, speaker, status, ts)
        }.take(MAX_COMMITMENTS)
    }

    companion object {
        const val MAX_COMMITMENTS = 50
        private const val KEY_COMMITMENTS = "vault::commitments_json"
    }
}

private val STOP_WORDS = setOf(
    "the", "and", "for", "with", "that", "this", "what", "when", "where", "how",
    "are", "was", "were", "can", "you", "your", "from", "have", "has", "about",
    "into", "mera", "meri", "mere", "kya", "hai", "hain", "ko", "ke", "ka"
)

internal fun tokenize(text: String): List<String> {
    return text.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 && it !in STOP_WORDS }
        .distinct()
}
