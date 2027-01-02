package com.offlinetranscriber.data

import com.offlinetranscriber.export.ExportFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class PerformanceMode(val label: String, val description: String) {
    BATTERY("Battery saver", "2 CPU threads. Slower, cooler, uses less battery."),
    BALANCED("Balanced", "Up to 4 threads. Recommended for most phones."),
    MAXIMUM("Maximum speed", "Up to 8 threads. Fastest, phone may get warm."),
}

enum class Quality(val label: String, val description: String, val beamSize: Int) {
    FAST("Fast", "Greedy decoding. Recommended on phones.", 1),
    BETTER("Better", "Beam search (3 beams). About 2× slower.", 3),
    BEST("Best", "Beam search (5 beams). Slowest, slightly more accurate.", 5),
}

enum class BoostLevel(val label: String, val strength: Float) {
    OFF("Off", 0f),
    LOW("Low", 1.5f),
    MEDIUM("Medium", 3f),
    HIGH("High", 5f),
}

data class AppSettings(
    val defaultModelId: Long? = null,
    val language: String = "auto",
    /** 0 = automatic (from [performanceMode]). */
    val threads: Int = 0,
    val performanceMode: PerformanceMode = PerformanceMode.BALANCED,
    val quality: Quality = Quality.FAST,
    val chunkSeconds: Int = 120,
    val timestamps: Boolean = true,
    val flashAttention: Boolean = true,
    /** Vocabulary in the decoder prompt (decoder context). */
    val vocabularyPrompt: Boolean = true,
    /** Decoder logit boost towards keyword spellings. */
    val vocabularyBoost: BoostLevel = BoostLevel.MEDIUM,   // the strongest level that put in no words that were not said (docs/TESTING.md)
    /** Local post-processing: propose corrections. */
    val suggestCorrections: Boolean = true,
    /** Automatically apply corrections at/above [autoApplyThreshold] (exact listed alternative spellings). */
    val autoApplyCorrections: Boolean = true,
    val autoApplyThreshold: Double = 0.95,
    val preserveOriginal: Boolean = true,
    val exportFormat: ExportFormat = ExportFormat.TXT,
    val exportIncludeTimestamps: Boolean = true,
    val allowLowMemoryLoad: Boolean = false,
    val onboardingDone: Boolean = false,
    /** Silero VAD: transcribe only speech, skip silence (whisper.cpp models). */
    val skipSilence: Boolean = true,
    /** Remove "uh/um" and stutters (original text is kept). */
    val removeFillers: Boolean = true,
    /** Start the prompt with a punctuated sentence in the recognised language. */
    val languageStarter: Boolean = true,
    /** Voice input: stop after this many ms of silence once speech started. */
    val voiceSilenceMs: Int = 1500,
    /** Pause music/videos from other apps during dictation. */
    val pauseOtherAudio: Boolean = true,
    /** Shade parts the engine was unsure about. */
    val highlightUncertain: Boolean = true,
    /** Identify speakers by default when a speaker model is installed. */
    val identifySpeakers: Boolean = false,
    /** Live transcription: a language code, or "auto" to detect it among [myLanguages]. */
    val liveLanguage: String = "auto",
    /** Languages the user speaks (codes of installed packs); empty = from the phone's language settings. */
    val myLanguages: List<String> = emptyList(),
    /** Text size of the live transcript in sp. */
    val liveTextSize: Int = 28,
    /** Keep the text of live transcriptions in History (audio is never kept). */
    val saveLiveText: Boolean = true,
    /** Start listening when the app is opened. */
    val listenOnOpen: Boolean = true,
    /** Go on listening when another app is opened or the screen is off. */
    val listenInBackground: Boolean = true,
    /** Stop listening after this many minutes in which nobody speaks; 0 = go on. */
    val stopAfterMinutes: Int = 10,
    /** Vibrate when someone says one of these names. */
    val alertNames: List<String> = emptyList(),
    /** Show sounds such as music, a doorbell or laughter. */
    val soundLabels: Boolean = true,
    /** Show who is speaking in live text. */
    val liveSpeakers: Boolean = true,
    /** Keep the voiceprint of people without a name too, so that they are recognised another time. */
    val keepVoices: Boolean = true,
    /** Chosen microphone, see [com.offlinetranscriber.audio.Microphones]; empty = Android decides. */
    val microphone: String = "",
    /** Delete live texts after this many days; 0 = keep them. */
    val keepLiveDays: Int = 0,
    /** TinyASR was made the default model once; later choices of the user are respected. */
    val tinyDefaultApplied: Boolean = false,
) {
    fun effectiveThreads(cpuCount: Int = Runtime.getRuntime().availableProcessors()): Int {
        if (threads > 0) return threads.coerceIn(1, cpuCount.coerceAtLeast(1))
        return when (performanceMode) {
            PerformanceMode.BATTERY -> 2
            PerformanceMode.BALANCED -> minOf(4, cpuCount).coerceAtLeast(1)
            PerformanceMode.MAXIMUM -> minOf(8, cpuCount).coerceAtLeast(1)
        }
    }

    companion object {
        fun fromMap(m: Map<String, String>): AppSettings {
            val d = AppSettings()
            fun b(k: String, def: Boolean) = m[k]?.toBooleanStrictOrNull() ?: def
            return AppSettings(
                defaultModelId = m["defaultModelId"]?.toLongOrNull(),
                language = m["language"] ?: d.language,
                threads = m["threads"]?.toIntOrNull() ?: d.threads,
                performanceMode = m["performanceMode"]?.let { runCatching { PerformanceMode.valueOf(it) }.getOrNull() } ?: d.performanceMode,
                quality = m["quality"]?.let { runCatching { Quality.valueOf(it) }.getOrNull() } ?: d.quality,
                chunkSeconds = m["chunkSeconds"]?.toIntOrNull() ?: d.chunkSeconds,
                timestamps = b("timestamps", d.timestamps),
                flashAttention = b("flashAttention", d.flashAttention),
                vocabularyPrompt = b("vocabularyPrompt", d.vocabularyPrompt),
                vocabularyBoost = m["vocabularyBoost"]?.let { runCatching { BoostLevel.valueOf(it) }.getOrNull() } ?: d.vocabularyBoost,
                suggestCorrections = b("suggestCorrections", d.suggestCorrections),
                autoApplyCorrections = b("autoApplyCorrections", d.autoApplyCorrections),
                autoApplyThreshold = m["autoApplyThreshold"]?.toDoubleOrNull() ?: d.autoApplyThreshold,
                preserveOriginal = b("preserveOriginal", d.preserveOriginal),
                exportFormat = m["exportFormat"]?.let { runCatching { ExportFormat.valueOf(it) }.getOrNull() } ?: d.exportFormat,
                exportIncludeTimestamps = b("exportIncludeTimestamps", d.exportIncludeTimestamps),
                allowLowMemoryLoad = b("allowLowMemoryLoad", d.allowLowMemoryLoad),
                onboardingDone = b("onboardingDone", d.onboardingDone),
                skipSilence = b("skipSilence", d.skipSilence),
                removeFillers = b("removeFillers", d.removeFillers),
                languageStarter = b("languageStarter", d.languageStarter),
                voiceSilenceMs = m["voiceSilenceMs"]?.toIntOrNull() ?: d.voiceSilenceMs,
                pauseOtherAudio = b("pauseOtherAudio", d.pauseOtherAudio),
                highlightUncertain = b("highlightUncertain", d.highlightUncertain),
                identifySpeakers = b("identifySpeakers", d.identifySpeakers),
                liveLanguage = m["liveLanguage"] ?: d.liveLanguage,
                myLanguages = m["myLanguages"]?.split(',')?.filter { it.isNotBlank() } ?: d.myLanguages,
                liveTextSize = m["liveTextSize"]?.toIntOrNull() ?: d.liveTextSize,
                saveLiveText = b("saveLiveText", d.saveLiveText),
                listenOnOpen = b("listenOnOpen", d.listenOnOpen),
                listenInBackground = b("listenInBackground", d.listenInBackground),
                stopAfterMinutes = m["stopAfterMinutes"]?.toIntOrNull() ?: d.stopAfterMinutes,
                alertNames = m["alertNames"]?.lines()?.filter { it.isNotBlank() } ?: d.alertNames,
                soundLabels = b("soundLabels", d.soundLabels),
                liveSpeakers = b("liveSpeakers", d.liveSpeakers),
                keepVoices = b("keepVoices", d.keepVoices),
                microphone = m["microphone"] ?: d.microphone,
                keepLiveDays = m["keepLiveDays"]?.toIntOrNull() ?: d.keepLiveDays,
                tinyDefaultApplied = b("tinyDefaultApplied", d.tinyDefaultApplied),
            )
        }

        fun toMap(s: AppSettings): Map<String, String> = buildMap {
            s.defaultModelId?.let { put("defaultModelId", it.toString()) }
            put("language", s.language)
            put("threads", s.threads.toString())
            put("performanceMode", s.performanceMode.name)
            put("quality", s.quality.name)
            put("chunkSeconds", s.chunkSeconds.toString())
            put("timestamps", s.timestamps.toString())
            put("flashAttention", s.flashAttention.toString())
            put("vocabularyPrompt", s.vocabularyPrompt.toString())
            put("vocabularyBoost", s.vocabularyBoost.name)
            put("suggestCorrections", s.suggestCorrections.toString())
            put("autoApplyCorrections", s.autoApplyCorrections.toString())
            put("autoApplyThreshold", s.autoApplyThreshold.toString())
            put("preserveOriginal", s.preserveOriginal.toString())
            put("exportFormat", s.exportFormat.name)
            put("exportIncludeTimestamps", s.exportIncludeTimestamps.toString())
            put("allowLowMemoryLoad", s.allowLowMemoryLoad.toString())
            put("onboardingDone", s.onboardingDone.toString())
            put("skipSilence", s.skipSilence.toString())
            put("removeFillers", s.removeFillers.toString())
            put("languageStarter", s.languageStarter.toString())
            put("voiceSilenceMs", s.voiceSilenceMs.toString())
            put("pauseOtherAudio", s.pauseOtherAudio.toString())
            put("highlightUncertain", s.highlightUncertain.toString())
            put("identifySpeakers", s.identifySpeakers.toString())
            put("liveLanguage", s.liveLanguage)
            put("myLanguages", s.myLanguages.joinToString(","))
            put("liveTextSize", s.liveTextSize.toString())
            put("saveLiveText", s.saveLiveText.toString())
            put("listenOnOpen", s.listenOnOpen.toString())
            put("listenInBackground", s.listenInBackground.toString())
            put("stopAfterMinutes", s.stopAfterMinutes.toString())
            put("alertNames", s.alertNames.joinToString("\n"))
            put("soundLabels", s.soundLabels.toString())
            put("liveSpeakers", s.liveSpeakers.toString())
            put("keepVoices", s.keepVoices.toString())
            put("microphone", s.microphone)
            put("keepLiveDays", s.keepLiveDays.toString())
            put("tinyDefaultApplied", s.tinyDefaultApplied.toString())
        }
    }
}

/** Settings persisted in the Room `settings` table (key/value). */
class SettingsRepository(private val dao: SettingDao) {
    private val mutex = Mutex()

    val settings: Flow<AppSettings> = dao.observeAll().map { rows -> AppSettings.fromMap(rows.associate { it.key to it.value }) }

    suspend fun current(): AppSettings = AppSettings.fromMap(dao.all().associate { it.key to it.value })

    suspend fun update(transform: (AppSettings) -> AppSettings) = mutex.withLock {
        val old = current()
        val new = transform(old)
        val oldMap = AppSettings.toMap(old)
        for ((k, v) in AppSettings.toMap(new)) if (oldMap[k] != v) dao.put(SettingEntity(k, v))
        if (new.defaultModelId == null && old.defaultModelId != null) dao.put(SettingEntity("defaultModelId", ""))
    }
}
