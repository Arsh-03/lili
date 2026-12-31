package com.jarvis.core.agent

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ThinkingConfig
import com.jarvis.core.storage.ModelPaths
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

data class DeepBrainState(
    val modelFileName: String = "none",
    val modelSizeMb: Double = 0.0,
    val isModelPresent: Boolean = false,
    val isLoaded: Boolean = false,
    val isBusy: Boolean = false,
    val status: String = "NOT_IMPORTED",
    val lastError: String? = null,
    val messages: List<Pair<String, String>> = emptyList() // (role: "You"/"Lili", text)
)

/**
 * Offline Deep Brain engine powered by Google AI Edge LiteRT-LM 0.19.1 (Gemma 4 E2B `.litertlm`).
 *
 * Key fixes:
 * - Never lets `ensureLoadedOnOwnerThread()` wipe `isBusy = true / status = "THINKING"`.
 * - Streams tokens live via `sendMessageAsync()` with a visible placeholder & 90s timeout.
 * - Falls back to inspecting `Message.channels` if `Content.Text` is empty.
 * - Exposes `cancelGeneration()` so slow CPU prompts can always be interrupted cleanly.
 * - Always appends errors directly to the chat thread so failures are never silent.
 */
class LiteRtLmEngine(
    private val litertDir: File,
    private val cacheDir: File,
    private val hasMemoryHeadroom: () -> Boolean,
    private val maxNumTokens: Int = 1024,
    private val personaPromptProvider: () -> String = { LiteRtPromptHelper.CHAT_SYSTEM_PROMPT },
    private val memoryContextProvider: (String) -> String = { "" }
) : FallbackRuntime {
    private val singleThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lili-litert-lm").apply { isDaemon = true }
    }
    private val dispatcher = singleThread.asCoroutineDispatcher()

    private var engine: Engine? = null
    @Volatile
    private var chatConversation: Conversation? = null
    @Volatile
    private var activeOneShotConversation: Conversation? = null
    private var activeChatSystemPrompt: String = ""
    private var loadedPath: String = ""

    private val _state = MutableStateFlow(readDiskState())
    val state: StateFlow<DeepBrainState> = _state.asStateFlow()

    fun refreshModelInfo(): DeepBrainState {
        val disk = readDiskState()
        val prev = _state.value
        val activeStatus = when {
            prev.isBusy -> prev.status
            prev.status == "ERROR" && prev.lastError != null -> "ERROR"
            engine != null -> "LOADED"
            disk.isModelPresent -> "READY_UNLOADED"
            else -> "NOT_IMPORTED"
        }
        _state.value = disk.copy(
            isLoaded = engine != null,
            isBusy = prev.isBusy,
            status = activeStatus,
            lastError = prev.lastError,
            messages = prev.messages
        )
        return _state.value
    }

    fun hasModel(): Boolean = ModelPaths.resolveLiteRtModelFile(litertDir) != null

    fun cancelGeneration() {
        try {
            activeOneShotConversation?.cancelProcess()
        } catch (_: Throwable) {
            // Ignore.
        }
        try {
            chatConversation?.cancelProcess()
        } catch (_: Throwable) {
            // Ignore.
        }
    }

    /**
     * Multi-turn offline chat / deep analysis mode with live token streaming.
     */
    suspend fun chat(userMessage: String): String = withContext(dispatcher) {
        val prompt = userMessage.trim()
        if (prompt.isEmpty()) return@withContext ""
        appendMessage("You", prompt)
        val placeholderIdx = appendMessage("Lili", "Loading Gemma 4 E2B...")
        _state.value = _state.value.copy(isBusy = true, status = "LOADING", lastError = null)
        try {
            val loadedEngine = ensureLoadedOnOwnerThread() ?: run {
                val err = _state.value.lastError ?: "Deep Brain model not ready."
                replaceMessageAt(placeholderIdx, "Lili", "Error: $err")
                return@withContext "Deep Brain error: $err"
            }

            // Re-assert THINKING after ensureLoadedOnOwnerThread() so UI never looks idle!
            _state.value = _state.value.copy(isBusy = true, isLoaded = true, status = "THINKING", lastError = null)
            replaceMessageAt(placeholderIdx, "Lili", "Thinking...")

            val desiredSystem = personaPromptProvider().trim().ifEmpty { LiteRtPromptHelper.CHAT_SYSTEM_PROMPT }
            if (chatConversation != null && activeChatSystemPrompt != desiredSystem) {
                closeChatConversationOnly()
            }
            val conv = chatConversation ?: loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(desiredSystem),
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
            ).also {
                chatConversation = it
                activeChatSystemPrompt = desiredSystem
            }

            val vaultCtx = memoryContextProvider(prompt).trim()
            val messageWithContext = if (vaultCtx.isNotEmpty()) {
                "[$vaultCtx]\n\nUser: $prompt"
            } else {
                prompt
            }

            val streamBuilder = StringBuilder()
            val rawChannelFallback = StringBuilder()
            val completed = withTimeoutOrNull(CHAT_TIMEOUT_MS) {
                conv.sendMessageAsync(messageWithContext).collect { chunk ->
                    val delta = extractText(chunk)
                    if (delta.isNotEmpty()) {
                        streamBuilder.append(delta)
                        replaceMessageAt(placeholderIdx, "Lili", streamBuilder.toString())
                    } else {
                        val ch = extractChannelText(chunk)
                        if (ch.isNotEmpty()) rawChannelFallback.append(ch)
                    }
                }
                true
            }

            if (completed == null) {
                try { conv.cancelProcess() } catch (_: Throwable) {}
                val partial = streamBuilder.toString().trim()
                val msg = if (partial.isNotEmpty()) {
                    "$partial\n(timed out after ${CHAT_TIMEOUT_MS / 1000}s)"
                } else {
                    "Timed out waiting for Gemma 4 E2B (${CHAT_TIMEOUT_MS / 1000}s). Try Unload + shorter prompt."
                }
                replaceMessageAt(placeholderIdx, "Lili", msg)
                _state.value = _state.value.copy(isBusy = false, isLoaded = true, status = "ERROR", lastError = msg)
                return@withContext "Deep Brain error: $msg"
            }

            val finalReply = streamBuilder.toString().trim()
                .ifEmpty { rawChannelFallback.toString().trim() }
                .ifEmpty {
                    // One-shot fallback without thinkingConfig if streaming yielded zero text chunks.
                    try {
                        val fallbackConv = loadedEngine.createConversation(
                            ConversationConfig(systemInstruction = Contents.of(desiredSystem))
                        )
                        try {
                            val msg = fallbackConv.sendMessage(prompt)
                            extractText(msg).ifEmpty { extractChannelText(msg) }
                        } finally {
                            try { fallbackConv.close() } catch (_: Throwable) {}
                        }
                    } catch (t: Throwable) {
                        ""
                    }
                }

            val displayText = finalReply.ifEmpty {
                "Gemma 4 returned an empty reply. Try tapping Clear or Unload and asking again."
            }
            replaceMessageAt(placeholderIdx, "Lili", displayText)
            _state.value = _state.value.copy(
                isBusy = false,
                isLoaded = true,
                status = if (finalReply.isNotEmpty()) "LOADED" else "ERROR",
                lastError = if (finalReply.isNotEmpty()) null else displayText
            )
            if (finalReply.isNotEmpty()) finalReply else "Deep Brain error: $displayText"
        } catch (t: Throwable) {
            val err = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            replaceMessageAt(placeholderIdx, "Lili", "Deep Brain error: $err")
            _state.value = _state.value.copy(
                isBusy = false,
                isLoaded = engine != null,
                status = "ERROR",
                lastError = err
            )
            "Deep Brain error: $err"
        }
    }

    /**
     * Cleans noisy STT text and interprets the user's real intent using Gemma 4 E2B.
     * Uses an isolated one-shot Conversation so chat history stays clean.
     */
    suspend fun cleanAndInterpret(
        rawTranscript: String,
        activeApp: String = ""
    ): LiteRtPromptHelper.CleanInterpretation = withContext(dispatcher) {
        _state.value = _state.value.copy(isBusy = true, status = "LOADING", lastError = null)
        try {
            val loadedEngine = ensureLoadedOnOwnerThread()
                ?: return@withContext LiteRtPromptHelper.CleanInterpretation(
                    rawTranscript.trim(),
                    _state.value.lastError ?: "No .litertlm model imported yet."
                )
            _state.value = _state.value.copy(isBusy = true, isLoaded = true, status = "CLEANING", lastError = null)
            val systemPrompt = LiteRtPromptHelper.buildCleanSystemPrompt(personaPromptProvider())
            val cleanConv = loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
            )
            activeOneShotConversation = cleanConv
            val vaultCtx = memoryContextProvider(rawTranscript).trim()
            val rawPrompt = LiteRtPromptHelper.buildCleanPrompt(rawTranscript, activeApp)
            val cleanPrompt = if (vaultCtx.isNotEmpty()) "$vaultCtx\n$rawPrompt" else rawPrompt
            val rawReply = try {
                val msg = cleanConv.sendMessage(cleanPrompt)
                extractText(msg).ifEmpty { extractChannelText(msg) }
            } finally {
                activeOneShotConversation = null
                try {
                    cleanConv.close()
                } catch (_: Throwable) {
                    // Safe single-close.
                }
            }
            val parsed = LiteRtPromptHelper.parseCleanResponse(rawReply, rawTranscript)
            _state.value = _state.value.copy(isBusy = false, isLoaded = true, status = "LOADED")
            parsed
        } catch (t: Throwable) {
            val err = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            _state.value = _state.value.copy(isBusy = false, isLoaded = engine != null, status = "ERROR", lastError = err)
            LiteRtPromptHelper.CleanInterpretation(rawTranscript.trim(), "Deep Brain error: $err")
        }
    }

    /**
     * Drafts a short reply ONLY if Gemma 4 E2B is already loaded in RAM (never causes surprise RAM spikes).
     */
    suspend fun draftReplyIfLoaded(sender: String, incomingText: String): String? = withContext(dispatcher) {
        val loadedEngine = engine ?: return@withContext null
        try {
            val systemPrompt = LiteRtPromptHelper.buildDraftSystemPrompt(personaPromptProvider())
            val conv = loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    thinkingConfig = ThinkingConfig(enableThinking = false),
                    maxOutputToken = 64
                )
            )
            try {
                val msg = conv.sendMessage("From $sender: \"$incomingText\"")
                extractText(msg).ifEmpty { extractChannelText(msg) }
                    .trim('"', '\'', ' ')
                    .takeIf { it.isNotEmpty() }
            } finally {
                try {
                    conv.close()
                } catch (_: Throwable) {
                    // Safe single-close.
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun clearChatHistory() {
        singleThread.execute {
            closeChatConversationOnly()
            _state.value = _state.value.copy(messages = emptyList(), lastError = null, status = if (engine != null) "LOADED" else if (hasModel()) "READY_UNLOADED" else "NOT_IMPORTED")
        }
    }

    suspend fun unloadAsync() = withContext(dispatcher) {
        closeAllOnOwnerThread()
    }

    // --- FallbackRuntime synchronous adapter (called from FallbackLlmManager on Dispatchers.IO) ---

    override fun load(config: FallbackConfig): Boolean {
        val future = singleThread.submit<Boolean> {
            ensureLoadedOnOwnerThread() != null
        }
        return try {
            future.get()
        } catch (t: Throwable) {
            _state.value = _state.value.copy(status = "LOAD_FAILED", lastError = t.message)
            false
        }
    }

    override fun generate(prompt: String, maxTokens: Int): String {
        val future = singleThread.submit<String> {
            val loadedEngine = ensureLoadedOnOwnerThread()
                ?: return@submit MiniJson.stringify(
                    mapOf(
                        "ok" to false,
                        "error_code" to "NO_FALLBACK_MODEL",
                        "message" to (_state.value.lastError ?: "Import gemma-4-E2B-it.litertlm in Deep Brain.")
                    )
                )
            try {
                val desiredSystem = personaPromptProvider().trim().ifEmpty { LiteRtPromptHelper.CHAT_SYSTEM_PROMPT }
                val conv = loadedEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(desiredSystem),
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                        maxOutputToken = maxTokens.coerceIn(64, 512)
                    )
                )
                val text = try {
                    val msg = conv.sendMessage(prompt)
                    extractText(msg).ifEmpty { extractChannelText(msg) }
                } finally {
                    try {
                        conv.close()
                    } catch (_: Throwable) {
                        // Safe single-close.
                    }
                }
                appendMessage("You", prompt.substringAfter("User:").trim().ifEmpty { prompt })
                appendMessage("Lili", text.ifEmpty { "(empty reply)" })
                MiniJson.stringify(mapOf("ok" to text.isNotEmpty(), "text" to text))
            } catch (t: Throwable) {
                val err = t.cause?.message ?: t.message ?: t.javaClass.simpleName
                _state.value = _state.value.copy(lastError = err, status = "ERROR")
                MiniJson.stringify(mapOf("ok" to false, "error_code" to "LITERT_FAILED", "message" to err))
            }
        }
        return try {
            future.get()
        } catch (t: Throwable) {
            MiniJson.stringify(
                mapOf("ok" to false, "error_code" to "LITERT_FAILED", "message" to (t.message ?: "unknown"))
            )
        }
    }

    override fun unload(): Boolean {
        val future = singleThread.submit<Boolean> {
            closeAllOnOwnerThread()
            true
        }
        return try {
            future.get()
        } catch (_: Throwable) {
            false
        }
    }

    private fun ensureLoadedOnOwnerThread(): Engine? {
        val modelFile = ModelPaths.resolveLiteRtModelFile(litertDir) ?: run {
            closeAllOnOwnerThread()
            _state.value = readDiskState().copy(
                isLoaded = false,
                isBusy = false,
                status = "NOT_IMPORTED",
                lastError = "No .litertlm model imported yet. Download gemma-4-E2B-it.litertlm and import it.",
                messages = _state.value.messages
            )
            return null
        }

        if (engine != null && loadedPath == modelFile.absolutePath) return engine

        val savedMessages = _state.value.messages
        closeAllOnOwnerThread()
        if (!hasMemoryHeadroom()) {
            _state.value = readDiskState().copy(
                isLoaded = false,
                isBusy = false,
                status = "BLOCKED_LOW_MEMORY",
                lastError = "Low free RAM — close heavy apps before loading Gemma 4 E2B.",
                messages = savedMessages
            )
            return null
        }

        return try {
            cacheDir.mkdirs()
            val config = EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.CPU(threadCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)),
                maxNumTokens = maxNumTokens,
                cacheDir = cacheDir.absolutePath
            )
            val created = Engine(config)
            created.initialize()
            // Only store after initialize() returns (LiteRT-LM single-close rule).
            engine = created
            loadedPath = modelFile.absolutePath
            _state.value = readDiskState().copy(
                isLoaded = true,
                isBusy = _state.value.isBusy,
                status = if (_state.value.isBusy) _state.value.status else "LOADED",
                lastError = null,
                messages = savedMessages
            )
            created
        } catch (t: Throwable) {
            val err = t.cause?.message ?: t.message ?: t.javaClass.simpleName
            engine = null
            loadedPath = ""
            _state.value = readDiskState().copy(
                isLoaded = false,
                isBusy = false,
                status = "LOAD_FAILED",
                lastError = err,
                messages = savedMessages
            )
            null
        }
    }

    private fun closeChatConversationOnly() {
        val conv = chatConversation
        chatConversation = null
        activeChatSystemPrompt = ""
        if (conv != null) {
            try {
                conv.cancelProcess()
            } catch (_: Throwable) {
                // Ignore.
            }
            try {
                conv.close()
            } catch (_: Throwable) {
                // Ignore.
            }
        }
    }

    private fun closeAllOnOwnerThread() {
        cancelGeneration()
        closeChatConversationOnly()
        val eng = engine
        engine = null
        loadedPath = ""
        if (eng != null) {
            try {
                eng.close()
            } catch (_: Throwable) {
                // Ignore.
            }
        }
        val disk = readDiskState()
        _state.value = disk.copy(
            isLoaded = false,
            isBusy = false,
            status = if (disk.isModelPresent) "READY_UNLOADED" else "NOT_IMPORTED",
            lastError = _state.value.lastError,
            messages = _state.value.messages
        )
    }

    private fun extractText(msg: Message): String {
        return msg.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString("") { it.text }
            .trim()
    }

    private fun extractChannelText(msg: Message): String {
        return try {
            msg.channels.entries
                .filterNot { it.key.contains("thought", ignoreCase = true) }
                .map { it.value.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
                .trim()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun appendMessage(role: String, text: String): Int {
        val list = (_state.value.messages + (role to text)).takeLast(20)
        _state.value = _state.value.copy(messages = list)
        return list.lastIndex
    }

    private fun replaceMessageAt(index: Int, role: String, text: String) {
        val current = _state.value.messages.toMutableList()
        if (index in current.indices) {
            current[index] = role to text
        } else {
            current.add(role to text)
        }
        _state.value = _state.value.copy(messages = current.takeLast(20))
    }

    private fun readDiskState(): DeepBrainState {
        val f = ModelPaths.resolveLiteRtModelFile(litertDir)
        val sizeMb = if (f != null) f.length() / (1024.0 * 1024.0) else 0.0
        return DeepBrainState(
            modelFileName = f?.name ?: "none",
            modelSizeMb = sizeMb,
            isModelPresent = f != null,
            status = if (f != null) "READY_UNLOADED" else "NOT_IMPORTED"
        )
    }

    fun formatSize(mb: Double): String = String.format(Locale.US, "%.1f MB", mb)

    companion object {
        private const val CHAT_TIMEOUT_MS = 90_000L
    }
}
