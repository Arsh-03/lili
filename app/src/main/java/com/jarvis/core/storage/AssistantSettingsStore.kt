package com.jarvis.core.storage

import com.jarvis.core.agent.AliasKeyValueBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class PersonaPreset(
    val label: String,
    val systemPrompt: String
) {
    CONCISE(
        label = "Concise",
        systemPrompt = "You are Lili, a crisp, helpful offline phone assistant. " +
            "The user speaks Indian English or informal Hindi/Hinglish (sometimes with STT typos). " +
            "Reply directly in plain English in 1-2 short sentences unless asked for detail."
    ),
    BUDDY(
        label = "Buddy",
        systemPrompt = "You are Lili, a warm, witty, dependable personal assistant and friend running offline on the user's phone. " +
            "Understand Indian English and Hinglish naturally. Keep replies friendly, upbeat, and concise (2-3 sentences)."
    ),
    HINGLISH_CASUAL(
        label = "Hinglish",
        systemPrompt = "You are Lili, a chill, smart offline phone assistant from India. " +
            "Reply in light, natural Hinglish (mostly English mixed with simple Hindi words like 'haan', 'theek hai', 'yaar', 'kar deta hoon') " +
            "and keep it short and helpful (1-3 sentences)."
    );

    companion object {
        fun fromName(name: String?): PersonaPreset {
            return entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: CONCISE
        }
    }
}

enum class MediaFocusMode(val label: String) {
    PAUSE("Pause"),
    DUCK("Duck"),
    OFF("Off");

    companion object {
        fun fromName(name: String?): MediaFocusMode {
            return entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: PAUSE
        }
    }
}

data class AssistantSettings(
    val kokoroSpeakerId: Int = DEFAULT_SPEAKER_ID,
    val kokoroSpeed: Float = DEFAULT_SPEED,
    val personaPreset: PersonaPreset = PersonaPreset.CONCISE,
    val customPersonaPrompt: String = "",
    val bubbleX: Int = UNSET_POS,
    val bubbleY: Int = UNSET_POS,
    val pocketLazyMode: Boolean = false,
    val mediaFocusMode: MediaFocusMode = MediaFocusMode.PAUSE,
    val denoiserEnabled: Boolean = true
) {
    fun effectivePersonaPrompt(): String {
        val custom = customPersonaPrompt.trim()
        return if (custom.isNotEmpty()) custom else personaPreset.systemPrompt
    }

    companion object {
        const val DEFAULT_SPEAKER_ID = 0
        const val MIN_SPEAKER_ID = 0
        const val MAX_SPEAKER_ID = 53
        const val DEFAULT_SPEED = 1.0f
        const val MIN_SPEED = 0.8f
        const val MAX_SPEED = 1.3f
        const val UNSET_POS = -1
        val SPEED_PRESETS = listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.3f)
        val SPEAKER_PRESETS = listOf(0, 3, 11, 20, 28)
    }
}

/**
 * Pure-Kotlin persistent store for Kokoro TTS voice/speed, editable persona presets,
 * floating bubble position, and Pocket/Lazy mode toggle.
 * Backed by encrypted [AliasKeyValueBackend] on Android; unit-testable with an in-memory map.
 */
class AssistantSettingsStore(
    private val backend: AliasKeyValueBackend
) {
    private val _settings = MutableStateFlow(loadFromBackend())
    val settings: StateFlow<AssistantSettings> = _settings.asStateFlow()

    fun current(): AssistantSettings = _settings.value

    fun effectivePersonaPrompt(): String = _settings.value.effectivePersonaPrompt()

    fun setKokoroSpeakerId(speakerId: Int): AssistantSettings {
        val clamped = speakerId.coerceIn(AssistantSettings.MIN_SPEAKER_ID, AssistantSettings.MAX_SPEAKER_ID)
        backend.putString(KEY_KOKORO_SID, clamped.toString())
        return updateState(_settings.value.copy(kokoroSpeakerId = clamped))
    }

    fun setKokoroSpeed(speed: Float): AssistantSettings {
        val clamped = speed.coerceIn(AssistantSettings.MIN_SPEED, AssistantSettings.MAX_SPEED)
        val rounded = String.format(Locale.US, "%.2f", clamped).toFloat()
        backend.putString(KEY_KOKORO_SPEED, String.format(Locale.US, "%.2f", rounded))
        return updateState(_settings.value.copy(kokoroSpeed = rounded))
    }

    fun setPersonaPreset(preset: PersonaPreset): AssistantSettings {
        backend.putString(KEY_PERSONA_PRESET, preset.name)
        return updateState(_settings.value.copy(personaPreset = preset))
    }

    fun setCustomPersonaPrompt(prompt: String): AssistantSettings {
        val cleaned = prompt.trim().take(600)
        if (cleaned.isEmpty()) {
            backend.removeKey(KEY_PERSONA_CUSTOM)
        } else {
            backend.putString(KEY_PERSONA_CUSTOM, cleaned)
        }
        return updateState(_settings.value.copy(customPersonaPrompt = cleaned))
    }

    fun setBubblePosition(x: Int, y: Int): AssistantSettings {
        val safeX = x.coerceAtLeast(0)
        val safeY = y.coerceAtLeast(0)
        backend.putString(KEY_BUBBLE_X, safeX.toString())
        backend.putString(KEY_BUBBLE_Y, safeY.toString())
        return updateState(_settings.value.copy(bubbleX = safeX, bubbleY = safeY))
    }

    fun clearBubblePosition(): AssistantSettings {
        backend.removeKey(KEY_BUBBLE_X)
        backend.removeKey(KEY_BUBBLE_Y)
        return updateState(
            _settings.value.copy(
                bubbleX = AssistantSettings.UNSET_POS,
                bubbleY = AssistantSettings.UNSET_POS
            )
        )
    }

    fun setPocketLazyMode(enabled: Boolean): AssistantSettings {
        backend.putString(KEY_POCKET_LAZY, if (enabled) "true" else "false")
        return updateState(_settings.value.copy(pocketLazyMode = enabled))
    }

    fun setMediaFocusMode(mode: MediaFocusMode): AssistantSettings {
        backend.putString(KEY_MEDIA_FOCUS_MODE, mode.name)
        return updateState(_settings.value.copy(mediaFocusMode = mode))
    }

    fun setDenoiserEnabled(enabled: Boolean): AssistantSettings {
        backend.putString(KEY_DENOISER_ENABLED, if (enabled) "true" else "false")
        return updateState(_settings.value.copy(denoiserEnabled = enabled))
    }

    fun reload(): AssistantSettings = updateState(loadFromBackend())

    private fun updateState(next: AssistantSettings): AssistantSettings {
        _settings.value = next
        return next
    }

    private fun loadFromBackend(): AssistantSettings {
        val map = backend.getAllEntries()
        val sid = (map[KEY_KOKORO_SID]?.toIntOrNull() ?: AssistantSettings.DEFAULT_SPEAKER_ID)
            .coerceIn(AssistantSettings.MIN_SPEAKER_ID, AssistantSettings.MAX_SPEAKER_ID)
        val speed = (map[KEY_KOKORO_SPEED]?.toFloatOrNull() ?: AssistantSettings.DEFAULT_SPEED)
            .coerceIn(AssistantSettings.MIN_SPEED, AssistantSettings.MAX_SPEED)
        val preset = PersonaPreset.fromName(map[KEY_PERSONA_PRESET])
        val custom = map[KEY_PERSONA_CUSTOM].orEmpty().trim()
        val bx = map[KEY_BUBBLE_X]?.toIntOrNull() ?: AssistantSettings.UNSET_POS
        val by = map[KEY_BUBBLE_Y]?.toIntOrNull() ?: AssistantSettings.UNSET_POS
        val pocket = map[KEY_POCKET_LAZY] == "true"
        val mediaFocus = MediaFocusMode.fromName(map[KEY_MEDIA_FOCUS_MODE])
        val denoiserOn = map[KEY_DENOISER_ENABLED]?.let { it != "false" } ?: true
        return AssistantSettings(
            kokoroSpeakerId = sid,
            kokoroSpeed = speed,
            personaPreset = preset,
            customPersonaPrompt = custom,
            bubbleX = bx,
            bubbleY = by,
            pocketLazyMode = pocket,
            mediaFocusMode = mediaFocus,
            denoiserEnabled = denoiserOn
        )
    }

    companion object {
        private const val KEY_KOKORO_SID = "pref::kokoro_sid"
        private const val KEY_KOKORO_SPEED = "pref::kokoro_speed"
        private const val KEY_PERSONA_PRESET = "pref::persona_preset"
        private const val KEY_PERSONA_CUSTOM = "pref::persona_custom"
        private const val KEY_BUBBLE_X = "pref::bubble_x"
        private const val KEY_BUBBLE_Y = "pref::bubble_y"
        private const val KEY_POCKET_LAZY = "pref::pocket_lazy_mode"
        private const val KEY_MEDIA_FOCUS_MODE = "pref::media_focus_mode"
        private const val KEY_DENOISER_ENABLED = "pref::denoiser_enabled"
    }
}
