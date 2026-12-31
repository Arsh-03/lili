package com.jarvis.core.agent

import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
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
 * Key hardening fixes:
 * - Clears stale `cacheDir` automatically on runtime version bump (prevents 0.18->0.19 cache corruption).
 * - Leaves `maxNumTokens = null` so Gemma 4 uses its native exported KV cache shape.
 * - Uses deterministic greedy `SamplerConfig(topK=1, topP=1.0, temperature=0.0, seed=0)` on CPU.
 * - Detects mixed-script token-salad gibberish early, cancels, clears cache, and retries once with
 *   `ActivationDataType.FLOAT32` (never dumps random Unicode soup into chat or TTS).
 * - Streams tokens live via `sendMessageAsync()` with a `Stop` button and honest status pills.
 */
class LiteRtLmEngine(
    private val litertDir: File,
    private val cacheDir: File,
    private val hasMemoryHeadroom: () -> Boolean,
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
    private var useSafeFp32: Boolean = false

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

    suspend fun resetCacheAndReload(): String = withContext(dispatcher) {
        closeAllOnOwnerThread()
        wipeCacheDir()
        useSafeFp32 = false
        val loaded = ensureLoadedOnOwnerThread(forceFp32 = false)
        if (loaded != null) "Cache cleared & Gemma 4 reloaded." else (_state.value.lastError ?: "Reload failed.")
    }

    /**
     * Multi-turn offline chat / deep analysis mode with live token streaming & gibberish guard.
     */
    suspend fun chat(userMessage: String): String = withContext(dispatcher) {
        val prompt = userMessage.trim()
        if (prompt.isEmpty()) return@withContext ""
        appendMessage("You", prompt)
        val placeholderIdx = appendMessage("Lili", "Loading Gemma 4 E2B...")
        _state.value = _state.value.copy(isBusy = true, status = "LOADING", lastError = null)
        try {
            val loadedEngine = ensureLoadedOnOwnerThread(forceFp32 = useSafeFp32) ?: run {
                val err = _state.value.lastError ?: "Deep Brain model not ready."
                replaceMessageAt(placeholderIdx, "Lili", "Error: $err")
                return@withContext "Deep Brain error: $err"
            }

            _state.value = _state.value.copy(isBusy = true, isLoaded = true, status = "THINKING", lastError = null)
            replaceMessageAt(placeholderIdx, "Lili", "Thinking...")

            val desiredSystem = personaPromptProvider().trim().ifEmpty { LiteRtPromptHelper.CHAT_SYSTEM_PROMPT }
            var reply = runChatTurn(loadedEngine, desiredSystem, prompt, placeholderIdx)

            // Automatic recovery if runtime emitted mixed-script token salad (cache/FP16 precision issue).
            if (LiteRtPromptHelper.isLikelyGibberish(reply) && !useSafeFp32) {
                replaceMessageAt(placeholderIdx, "Lili", "Detected corrupted tokens — clearing cache & retrying FP32...")
                closeAllOnOwnerThread()
                wipeCacheDir()
                useSafeFp32 = true
                val safeEngine = ensureLoadedOnOwnerThread(forceFp32 = true)
                if (safeEngine != null) {
                    _state.value = _state.value.copy(isBusy = true, isLoaded = true, status = "THINKING", lastError = null)
                    reply = runChatTurn(safeEngine, desiredSystem, prompt, placeholderIdx)
                }
            }

            if (LiteRtPromptHelper.isLikelyGibberish(reply)) {
                val msg = "Gemma 4 emitted corrupted multilingual tokens even after cache reset + FP32. " +
                    "Verify gemma-4-E2B-it.litertlm SHA-256 (not corrupted download) or re-import the model."
                replaceMessageAt(placeholderIdx, "Lili", msg)
                _state.value = _state.value.copy(isBusy = false, isLoaded = engine != null, status = "ERROR", lastError = msg)
                return@withContext "Deep Brain error: $msg"
            }

            val displayText = reply.ifEmpty {
                "Gemma 4 returned an empty reply. Try Clear or Unload and ask again."
            }
            replaceMessageAt(placeholderIdx, "Lili", displayText)
            _state.value = _state.value.copy(
                isBusy = false,
                isLoaded = true,
                status = if (reply.isNotEmpty()) "LOADED" else "ERROR",
                lastError = if (reply.isNotEmpty()) null else displayText
            )
            if (reply.isNotEmpty()) reply else "Deep Brain error: $displayText"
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

    private suspend fun runChatTurn(
        loadedEngine: Engine,
        desiredSystem: String,
        prompt: String,
        placeholderIdx: Int
    ): String {
        if (chatConversation != null && activeChatSystemPrompt != desiredSystem) {
            closeChatConversationOnly()
        }
        val conv = chatConversation ?: loadedEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(desiredSystem),
                samplerConfig = GREEDY_SAMPLER,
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
        var gibberishHit = false
        val completed = withTimeoutOrNull(CHAT_TIMEOUT_MS) {
            conv.sendMessageAsync(messageWithContext).collect { chunk ->
                val delta = extractText(chunk)
                if (delta.isNotEmpty()) {
                    streamBuilder.append(delta)
                    val soFar = streamBuilder.toString()
                    if (LiteRtPromptHelper.isLikelyGibberish(soFar)) {
                        gibberishHit = true
                        try { conv.cancelProcess() } catch (_: Throwable) {}
                        return@collect
                    }
                    replaceMessageAt(placeholderIdx, "Lili", soFar)
                } else {
                    val ch = extractChannelText(chunk)
                    if (ch.isNotEmpty()) rawChannelFallback.append(ch)
                }
            }
            true
        }

        if (gibberishHit) return streamBuilder.toString().trim()
        if (completed == null) {
            try { conv.cancelProcess() } catch (_: Throwable) {}
            throw IllegalStateException("Timed out after ${CHAT_TIMEOUT_MS / 1000}s.")
        }

        val finalReply = streamBuilder.toString().trim()
            .ifEmpty { rawChannelFallback.toString().trim() }
        if (finalReply.isNotEmpty()) return finalReply

        // One-shot fallback without thinkingConfig if streaming returned zero chunks.
        return try {
            val fallbackConv = loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(desiredSystem),
                    samplerConfig = GREEDY_SAMPLER
                )
            )
            try {
                val msg = fallbackConv.sendMessage(prompt)
                extractText(msg).ifEmpty { extractChannelText(msg) }
            } finally {
                try { fallbackConv.close() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Cleans noisy STT text and interprets the user's real intent using Gemma 4 E2B.
     */
    suspend fun cleanAndInterpret(
        rawTranscript: String,
        activeApp: String = ""
    ): LiteRtPromptHelper.CleanInterpretation = withContext(dispatcher) {
        _state.value = _state.value.copy(isBusy = true, status = "LOADING", lastError = null)
        try {
            val loadedEngine = ensureLoadedOnOwnerThread(forceFp32 = useSafeFp32)
                ?: return@withContext LiteRtPromptHelper.CleanInterpretation(
                    rawTranscript.trim(),
                    _state.value.lastError ?: "No .litertlm model imported yet."
                )
            _state.value = _state.value.copy(isBusy = true, isLoaded = true, status = "CLEANING", lastError = null)
            val systemPrompt = LiteRtPromptHelper.buildCleanSystemPrompt(personaPromptProvider())
            val cleanConv = loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    samplerConfig = GREEDY_SAMPLER,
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
                try { cleanConv.close() } catch (_: Throwable) {}
            }
            if (LiteRtPromptHelper.isLikelyGibberish(rawReply)) {
                wipeCacheDir()
                val err = "Gemma 4 returned corrupted tokens (cache cleared). Try Reload or check model file."
                _state.value = _state.value.copy(isBusy = false, isLoaded = true, status = "ERROR", lastError = err)
                return@withContext LiteRtPromptHelper.CleanInterpretation(rawTranscript.trim(), err)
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

    suspend fun draftReplyIfLoaded(sender: String, incomingText: String): String? = withContext(dispatcher) {
        val loadedEngine = engine ?: return@withContext null
        try {
            val systemPrompt = LiteRtPromptHelper.buildDraftSystemPrompt(personaPromptProvider())
            val conv = loadedEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    samplerConfig = GREEDY_SAMPLER,
                    thinkingConfig = ThinkingConfig(enableThinking = false),
                    maxOutputToken = 64
                )
            )
            try {
                val msg = conv.sendMessage("From $sender: \"$incomingText\"")
                extractText(msg).ifEmpty { extractChannelText(msg) }
                    .trim('"', '\'', ' ')
                    .takeIf { it.isNotEmpty() && !LiteRtPromptHelper.isLikelyGibberish(it) }
            } finally {
                try { conv.close() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun clearChatHistory() {
        singleThread.execute {
            closeChatConversationOnly()
            _state.value = _state.value.copy(
                messages = emptyList(),
                lastError = null,
                status = if (engine != null) "LOADED" else if (hasModel()) "READY_UNLOADED" else "NOT_IMPORTED"
            )
        }
    }

    suspend fun unloadAsync() = withContext(dispatcher) {
        closeAllOnOwnerThread()
    }

    // --- FallbackRuntime synchronous adapter ---

    override fun load(config: FallbackConfig): Boolean {
        val future = singleThread.submit<Boolean> {
            ensureLoadedOnOwnerThread(forceFp32 = useSafeFp32) != null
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
            val loadedEngine = ensureLoadedOnOwnerThread(forceFp32 = useSafeFp32)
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
                        samplerConfig = GREEDY_SAMPLER,
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                        maxOutputToken = maxTokens.coerceIn(64, 256)
                    )
                )
                val text = try {
                    val msg = conv.sendMessage(prompt)
                    extractText(msg).ifEmpty { extractChannelText(msg) }
                } finally {
                    try { conv.close() } catch (_: Throwable) {}
                }
                if (LiteRtPromptHelper.isLikelyGibberish(text)) {
                    wipeCacheDir()
                    useSafeFp32 = true
                    val err = "Corrupted Gemma 4 token output blocked (cache cleared, FP32 enabled for next run)."
                    _state.value = _state.value.copy(lastError = err, status = "ERROR")
                    return@submit MiniJson.stringify(mapOf("ok" to false, "error_code" to "LITERT_GIBBERISH", "message" to err))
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

    private fun ensureLoadedOnOwnerThread(forceFp32: Boolean): Engine? {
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

        ensureFreshCacheDir()

        return try {
            val threadCount = if (forceFp32) 2 else Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val config = EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.CPU(threadCount = threadCount),
                // Leave maxNumTokens null so Gemma 4 uses its native exported KV cache shape.
                cacheDir = cacheDir.absolutePath,
                activationDataType = if (forceFp32) ActivationDataType.FLOAT32 else null
            )
            val created = Engine(config)
            created.initialize()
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

    private fun ensureFreshCacheDir() {
        cacheDir.mkdirs()
        val versionFile = File(cacheDir, CACHE_VERSION_FILE)
        val existing = if (versionFile.isFile) versionFile.readText().trim() else ""
        if (existing != CACHE_VERSION_STAMP) {
            wipeCacheDir()
            cacheDir.mkdirs()
            versionFile.writeText(CACHE_VERSION_STAMP)
        }
    }

    private fun wipeCacheDir() {
        try {
            cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        } catch (_: Throwable) {
            // Safe cleanup.
        }
    }

    private fun closeChatConversationOnly() {
        val conv = chatConversation
        chatConversation = null
        activeChatSystemPrompt = ""
        if (conv != null) {
            try { conv.cancelProcess() } catch (_: Throwable) {}
            try { conv.close() } catch (_: Throwable) {}
        }
    }

    private fun closeAllOnOwnerThread() {
        cancelGeneration()
        closeChatConversationOnly()
        val eng = engine
        engine = null
        loadedPath = ""
        if (eng != null) {
            try { eng.close() } catch (_: Throwable) {}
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
        private const val CACHE_VERSION_FILE = "cache_version.txt"
        private const val CACHE_VERSION_STAMP = "litertlm-0.19.1-cpu-v2"
        private val GREEDY_SAMPLER = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 0)
    }
}
