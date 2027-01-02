package com.offlinetranscriber.data

import com.offlinetranscriber.engine.ENGINE_TINYASR
import kotlinx.coroutines.flow.Flow

/** On the Mac there is one model, TinyASR. It is in the table because texts and settings refer to it. */
class ModelRepository(db: AppDatabase, private val settings: SettingsRepository) {
    private val dao = db.models()
    val models: Flow<List<ModelEntity>> = dao.observeAll()
    suspend fun get(id: Long) = dao.get(id)

    suspend fun ensureBuiltIn(languages: List<String>) {
        val langs = languages.joinToString(",")
        val old = dao.all().firstOrNull { it.engine == ENGINE_TINYASR }
        val id = when {
            old == null -> dao.insert(ModelEntity(displayName = "TinyASR", filePath = null, contentUri = null, sizeBytes = 0, format = "built in",
                sizeClass = null, quantization = "int4", multilingual = true, compatible = true, compatibilityMessage = "Built in.",
                verified = 1, engine = ENGINE_TINYASR, languages = langs))
            old.languages != langs -> { dao.update(old.copy(languages = langs)); old.id }
            else -> old.id
        }
        if (settings.current().defaultModelId != id) settings.update { it.copy(defaultModelId = id, tinyDefaultApplied = true) }
    }

    /** Speaker models for audio files are not available on the Mac. */
    suspend fun speakerModel(): ModelEntity? = null
}
