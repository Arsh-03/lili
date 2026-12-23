package com.jarvis.core.agent

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.jarvis.core.storage.ModelPaths
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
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
 * Offline Deep Brain engine powered by Google AI Edge LiteRT-LM 0.21.0 (Gemma 4 E2B `.litertlm`).
 *
 * Enforces LiteRT-LM runtime mandates:
 * - Single dedicated executor thread owns Engine and Conversation (init, send, close).
 * - Safe single-close lifecycle (only stores Engine after initialize() succeeds).
 * - Memory-gated lazy loading + manual/idle unload for 8 GB phones.
 * - Zero network permissions (loads imported local `.litertlm` files from app-private storage).
 */
class LiteRtLmEngine(
    private val litertDir: File,
    private val cacheDir: File,
    private val hasMemoryHeadroom: () -> Boolean,
    private val maxNumTokens: Int = 2048,
    private val personaPromptProvider: () -> String = { LiteRtPromptHelper.CHAT_SYSTEM_PROMPT },
    private val memoryContextProvider: (String) -> String = { "" }
) : FallbackRuntime {
    private val singleThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lili-litert-lm").apply { isDaemon = true }
    }
    private val dispatcher = singleThread.asCoroutineDispatcher()

    private var engine: Engine? = null
    private var chatConversation: Conversation? = null
    private var activeChatSystemPrompt: String = ""
    private var loadedPath: String = ""

    private val _state = MutableStateFlow(readDiskState())
    val state: StateFlow<DeepBrainState> = _state.asStateFlow()

    fun refreshModelInfo(): DeepBrainState {
        val disk = readDiskState()
        _state.value = disk.copy(
            isLoaded = engine != null,
            isBusy = _state.value.isBusy,
            status = when {
                engine != null -> "LOADED"
                disk.isModelPresent -> "READY_UNLOADED"
                else -> "NOT_IMPORTED"
            },
            lastError = _state.value.lastError,
            messages = _state.value.messages
        )
        return _state.value
    }

    fun hasModel(): Boolean = ModelPaths.resolveLiteRtModelFile(litertDir) != null

    /**
     * Multi-turn offline chat / deep analysis mode.
     * Preserves conversation context inside one LiteRT-LM Conversation until unloaded, cleared,
     * or when the active persona system prompt changes.
     */
    suspend fun chat(userMessage: String): String = withContext(dispatcher) {
        val prompt = userMessage.trim()
        if (prompt.isEmpty()) return@withContext ""
        appendMessage("You", prompt)
        _state.value = _state.value.copy(isBusy = true, status = "THINKING", lastError = null)
        try {
            val loadedEngine = ensureLoadedOnOwnerThread()
                ?: return@withContext (_state.value.lastError ?: "Deep Brain model not ready.")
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
            val replyMsg = conv.sendMessage(messageWithContext)
            val replyText = extractText(replyMsg).ifEmpty { "(empty reply)" }
            appendMessage("Lili", replyText)
            _state.value = _state.value.copy(isBusy = false, isLoaded = true, status = "LOADED")
            replyText
        } catch (t: Throwable) {
            val err = t.message ?: t.javaClass.simpleName
            _state.value = _state.value.copy(isBusy = false, status = "ERROR", lastError = err)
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
        _state.value = _state.value.copy(isBusy = true, status = "CLEANING", lastError = null)
        try {
            val loadedEngine = ensureLoadedOnOwnerThread()
                ?: return@withContext LiteRtPromptHelper.CleanInterpretation(
                    rawTranscript.trim(),
                    _state.value.lastError ?: "No .litertlm model imported yet."
                )
            val systemPrompt = LiteRtPromptHelper.buildCleanSystemPrompt(personaPromptProvider())
            val cleanConv = loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    thinkingConfig = ThinkingConfig(enableThinking = false)
                )
            )
            val vaultCtx = memoryContextProvider(rawTranscript).trim()
            val rawPrompt = LiteRtPromptHelper.buildCleanPrompt(rawTranscript, activeApp)
            val cleanPrompt = if (vaultCtx.isNotEmpty()) "$vaultCtx\n$rawPrompt" else rawPrompt
            val rawReply = try {
                val msg = cleanConv.sendMessage(cleanPrompt)
                extractText(msg)
            } finally {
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
            val err = t.message ?: t.javaClass.simpleName
            _state.value = _state.value.copy(isBusy = false, status = "ERROR", lastError = err)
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
                extractText(conv.sendMessage("From $sender: \"$incomingText\""))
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
            _state.value = _state.value.copy(messages = emptyList())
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
                    extractText(conv.sendMessage(prompt))
                } finally {
                    try {
                        conv.close()
                    } catch (_: Throwable) {
                        // Safe single-close.
                    }
                }
                appendMessage("You", prompt.substringAfter("User:").trim().ifEmpty { prompt })
                appendMessage("Lili", text)
                MiniJson.stringify(mapOf("ok" to true, "text" to text))
            } catch (t: Throwable) {
                val err = t.message ?: t.javaClass.simpleName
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
                status = "NOT_IMPORTED",
                lastError = "No .litertlm model imported yet. Download gemma-4-E2B-it.litertlm and import it."
            )
            return null
        }

        if (engine != null && loadedPath == modelFile.absolutePath) return engine

        closeAllOnOwnerThread()
        if (!hasMemoryHeadroom()) {
            _state.value = readDiskState().copy(
                isLoaded = false,
                status = "BLOCKED_LOW_MEMORY",
                lastError = "Low free RAM — close heavy apps before loading Gemma 4 E2B."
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
                status = "LOADED",
                lastError = null,
                messages = _state.value.messages
            )
            created
        } catch (t: Throwable) {
            val err = t.message ?: t.javaClass.simpleName
            engine = null
            loadedPath = ""
            _state.value = readDiskState().copy(
                isLoaded = false,
                status = "LOAD_FAILED",
                lastError = err,
                messages = _state.value.messages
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
                conv.close()
            } catch (_: Throwable) {
                // Ignore.
            }
        }
    }

    private fun closeAllOnOwnerThread() {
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

    private fun extractText(msg: com.google.ai.edge.litertlm.Message): String {
        return msg.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString("") { it.text }
            .trim()
    }

    private fun appendMessage(role: String, text: String) {
        val updated = (_state.value.messages + (role to text)).takeLast(20)
        _state.value = _state.value.copy(messages = updated)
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
}
