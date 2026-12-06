package com.voiceguard.ai.data

import android.content.Context
import com.voiceguard.ai.audio.ProcessingMode

data class AppSettings(
    val defaultMode: ProcessingMode = ProcessingMode.AUTO_HYBRID,
    val suppressionStrength: Float = 0.88f,
    val openAiModel: String = "gpt-transcribe",
    val transcriptionLanguage: String = ""
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("voiceguard_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val modeName = prefs.getString(KEY_MODE, ProcessingMode.AUTO_HYBRID.name)
        val mode = ProcessingMode.entries.find { it.name == modeName } ?: ProcessingMode.AUTO_HYBRID
        val strength = prefs.getFloat(KEY_STRENGTH, 0.88f).coerceIn(0f, 1f)
        val model = prefs.getString(KEY_OPENAI_MODEL, "gpt-transcribe") ?: "gpt-transcribe"
        val lang = prefs.getString(KEY_LANGUAGE, "") ?: ""
        return AppSettings(
            defaultMode = mode,
            suppressionStrength = strength,
            openAiModel = model,
            transcriptionLanguage = lang
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_MODE, settings.defaultMode.name)
            .putFloat(KEY_STRENGTH, settings.suppressionStrength.coerceIn(0f, 1f))
            .putString(KEY_OPENAI_MODEL, settings.openAiModel)
            .putString(KEY_LANGUAGE, settings.transcriptionLanguage.trim())
            .apply()
    }

    fun update(transform: (AppSettings) -> AppSettings): AppSettings {
        val next = transform(load())
        save(next)
        return next
    }

    companion object {
        private const val KEY_MODE = "default_mode"
        private const val KEY_STRENGTH = "suppression_strength"
        private const val KEY_OPENAI_MODEL = "openai_model"
        private const val KEY_LANGUAGE = "transcription_language"
    }
}
