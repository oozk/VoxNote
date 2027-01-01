package com.offlinetranscriber.live

import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.data.AppSettings
import com.offlinetranscriber.data.PerformanceMode
import com.offlinetranscriber.vocab.CorrectionEngine
import com.offlinetranscriber.vocab.PromptBuilder
import com.offlinetranscriber.vocab.TextPipeline
import com.offlinetranscriber.vocab.VocabTerm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.sqrt

enum class LiveSource { MICROPHONE, DEVICE_AUDIO }

/**
 * The one live transcription of the app, shared by the screen and the foreground services that deliver
 * the audio. Audio goes straight to the recogniser and is never written to storage; only text is saved.
 */
class LiveController(private val c: AppContainer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    private val _source = MutableStateFlow<LiveSource?>(null)
    /** What is being listened to now (null = stopped). */
    val source: StateFlow<LiveSource?> = _source.asStateFlow()

    private val _level = MutableStateFlow(0f)
    /** Loudness 0..1. */
    val level: StateFlow<Float> = _level.asStateFlow()

    /** Microphone or capture problem, shown until the next start. */
    val problem = MutableStateFlow<String?>(null)

    private val current = MutableStateFlow<LiveTranscriber?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val text: StateFlow<LiveText> = current.flatMapLatest { it?.text ?: flowOf(LiveText()) }.stateIn(scope, SharingStarted.Eagerly, LiveText())

    // the conversation on screen; continues after a stop until "New"
    private var savedId: Long? = null
    private var title = ""
    private var terms: List<VocabTerm> = emptyList()
    private var saver: Job? = null

    /** Gets ready to receive audio with [feed]. Returns false when something else is already listening. */
    suspend fun begin(source: LiveSource): Boolean = mutex.withLock {
        if (_source.value != null) return false
        problem.value = null
        val s = c.settings.current()
        // the saved text was deleted in History: do not bring it back
        if (savedId?.let { c.transcriptions.get(it) == null } == true) reset()
        if (title.isEmpty() || current.value == null) title = (if (source == LiveSource.MICROPHONE) "Live " else "Phone audio ") +
            java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.getDefault()).format(java.util.Date())
        terms = c.vocabulary.termsFor(emptyList())
        val (language, candidates) = languageFor(s)
        val phrases = PromptBuilder.rank(terms, emptySet()).map { it.phrase }
        val backend = TinyLiveBackend(c.tiny, phrases, TinyBoost.score(s.vocabularyBoost.strength), lowCpu = s.performanceMode != PerformanceMode.MAXIMUM)   // half the CPU, same accuracy on FLEURS clips
        val t = LiveTranscriber(backend, language, candidates, polisher(s, terms), current.value?.text?.value?.paragraphs.orEmpty())
        current.value = t
        t.start()
        _source.value = source
        saver = if (s.saveLiveText) scope.launch { while (isActive) { delay(SAVE_EVERY_MS); mutex.withLock { save(t) } } } else null
        true
    }

    fun feed(samples: FloatArray) {
        current.value?.feed(samples)
        var sum = 0.0
        for (v in samples) sum += v * v
        val db = 20 * log10(sqrt(sum / samples.size.coerceAtLeast(1)) + 1e-9)
        _level.value = ((db + 60) / 50).toFloat().coerceIn(0f, 1f)
    }

    /** Stops listening, waits for the last words and saves the text. Safe to call twice. */
    suspend fun end() = mutex.withLock {
        val t = current.value
        if (_source.value == null || t == null) return@withLock
        saver?.cancel()
        t.finish()
        _level.value = 0f
        withContext(Dispatchers.IO) { t.join(30_000) }
        if (c.settings.current().saveLiveText) save(t)
        val engine = CorrectionEngine(terms)
        if (!engine.isEmpty) c.vocabulary.recordHits(t.text.value.paragraphs.flatMap { engine.analyze(0, it.text).second }.toSet())
        _source.value = null
    }

    private suspend fun save(t: LiveTranscriber) {
        val p = t.text.value.paragraphs
        if (p.isNotEmpty()) runCatching { savedId = c.transcriptions.saveLive(savedId, title, p, terms) }
            .onFailure { problem.value = "The text could not be saved: ${it.message}" }
    }

    /** Clears the screen for a new conversation. The saved text stays in History. */
    suspend fun clear() = mutex.withLock { if (_source.value == null) reset() }

    private fun reset() { current.value = null; savedId = null; title = "" }

    /** Applies a language chosen on screen, also in the middle of a sentence. */
    suspend fun languageChanged() {
        val (l, candidates) = languageFor(c.settings.current())
        if (_source.value != null) current.value?.let { t ->
            // automatic: go on with the language in use when it is one of the candidates
            t.setLanguage(if (candidates.size > 1) t.text.value.language?.takeIf { it in candidates } ?: l else l, candidates)
        }
    }

    private suspend fun languageFor(s: AppSettings): Pair<String, List<String>> {
        if (s.liveLanguage != "auto") c.tinyPacks.resolve(s.liveLanguage)?.let { return it to listOf(it) }
        val mine = c.myLanguages()
        check(mine.isNotEmpty()) { "No TinyASR language pack is installed." }
        return mine.first() to mine
    }

    companion object {
        private const val SAVE_EVERY_MS = 10_000L

        /** My Vocabulary on live text: listed spellings and capitals, exact replacements, then filler words. */
        fun polisher(s: AppSettings, terms: List<VocabTerm>, replacer: com.offlinetranscriber.vocab.WordReplacer?): (String, String) -> String {
            val corrector = CorrectionEngine(terms).takeIf { !it.isEmpty && s.suggestCorrections && s.autoApplyCorrections }
            val pipeline = TextPipeline(replacer, s.removeFillers)
            return { text, language ->
                val fixed = corrector?.let { e -> CorrectionEngine.apply(text, e.analyze(0, text).first.filter { it.confidence >= s.autoApplyThreshold }) } ?: text
                pipeline.process(fixed, language)
            }
        }
    }

    private suspend fun polisher(s: AppSettings, terms: List<VocabTerm>) = polisher(s, terms, c.vocabulary.replacer())
}
