package com.jarvis.core.service

/**
 * Lightweight, Android-free representation of a screen node for pure-Kotlin pruning and testing.
 */
data class RawUiNode(
    val label: String,
    val role: String,
    val cx: Int,
    val cy: Int,
    val isInteractive: Boolean
)

data class PrunedNode(
    val id: Int,
    val label: String,
    val role: String,
    val cx: Int,
    val cy: Int,
    val sourceIndex: Int = -1
)

data class PrunedScreen(
    val nodes: List<PrunedNode>,
    val json: String,
    val estimatedTokens: Int
)

/**
 * Strips non-interactive containers and emits a compact JSON array of
 * [id, label, role, cx, cy] strictly under Needle 3's 1,024-token limit.
 */
object NodePruner {
    const val MAX_TOKENS = 1_024
    // Conservative char-per-token ratio (3.5 chars/token) keeps real tokenization safely < 1,024.
    private const val MAX_JSON_CHARS = 3_400
    private const val MAX_LABEL_CHARS = 40

    fun prune(rawNodes: List<RawUiNode>): PrunedScreen {
        val emitted = mutableListOf<PrunedNode>()
        val sb = StringBuilder(512)
        sb.append('[')

        var nextId = 1
        for ((index, node) in rawNodes.withIndex()) {
            val cleanLabel = sanitize(node.label)
            // Keep interactive nodes or meaningfully labeled text elements only.
            if (!node.isInteractive && cleanLabel.isEmpty()) continue
            if (!node.isInteractive && node.role == "container") continue

            val truncatedLabel = if (cleanLabel.length > MAX_LABEL_CHARS) {
                cleanLabel.substring(0, MAX_LABEL_CHARS)
            } else {
                cleanLabel
            }
            val roleShort = sanitize(node.role).ifEmpty { "view" }.take(16)
            val entry = StringBuilder(64)
            if (emitted.isNotEmpty()) entry.append(',')
            entry.append('[')
                .append(nextId).append(',')
                .append('"').append(escapeJson(truncatedLabel)).append('"').append(',')
                .append('"').append(escapeJson(roleShort)).append('"').append(',')
                .append(node.cx).append(',')
                .append(node.cy)
                .append(']')

            // Reserve 1 char for closing ']'.
            if (sb.length + entry.length + 1 > MAX_JSON_CHARS) break

            sb.append(entry)
            emitted.add(PrunedNode(nextId, truncatedLabel, roleShort, node.cx, node.cy, sourceIndex = index))
            nextId++
        }

        sb.append(']')
        val json = sb.toString()
        val estTokens = estimateTokens(json)
        return PrunedScreen(nodes = emitted, json = json, estimatedTokens = estTokens)
    }

    fun estimateTokens(text: String): Int = ((text.length + 3) / 4).coerceAtLeast(1)

    private fun sanitize(input: String): String =
        input.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim()

    private fun escapeJson(input: String): String =
        input.replace("\\", "\\\\").replace("\"", "\\\"")
}
