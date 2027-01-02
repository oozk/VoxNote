package com.offlinetranscriber.live

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.data.AppSettings
import com.offlinetranscriber.data.PerformanceMode
import com.offlinetranscriber.export.ExportDocument
import com.offlinetranscriber.export.ExportSegment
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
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

    /** The sound heard last, such as "Doorbell"; null when there is nothing to show. */
    val sound = MutableStateFlow<String?>(null)
    private var sounds: SoundLabels? = null

    /** True while the phone itself is speaking, so that a reply read aloud is not written down again. */
    @Volatile var deaf = false

    private val current = MutableStateFlow<LiveTranscriber?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val text: StateFlow<LiveText> = current.flatMapLatest { it?.text ?: flowOf(LiveText()) }.stateIn(scope, SharingStarted.Eagerly, LiveText())

    // the conversation on screen; continues after a stop until "New"
    private var savedId: Long? = null
    private var title = ""
    @Volatile private var terms: List<VocabTerm> = emptyList()
    private var saver: Job? = null
    private var vocabularyWatcher: Job? = null
    private var nameWatcher: Job? = null
    private var endedAt = 0L

    init {
        // a text deleted in History also leaves the live screen; listening goes on with an empty one
        scope.launch {
            c.transcriptions.history.collect { mutex.withLock { if (savedId != null) dropIfDeleted() } }
        }
    }

    /**
     * Gets ready to receive audio with [feed]. Returns false when something else is already listening.
     * [opened]: the app was just opened; an old conversation then makes room for a new one.
     */
    suspend fun begin(source: LiveSource, opened: Boolean = false): Boolean = mutex.withLock {
        if (_source.value != null) return false
        problem.value = null
        val s = c.settings.current()
        dropIfDeleted()
        if (opened && System.currentTimeMillis() - endedAt > NEW_AFTER_MS) reset()
        if (title.isEmpty() || current.value == null) title = newTitle(source)
        terms = loadTerms()
        val (language, candidates) = languageFor(s)
        val backend = TinyLiveBackend(c.tiny, phrases(terms, s), TinyBoost.score(s.vocabularyBoost.strength), lowCpu = s.performanceMode != PerformanceMode.MAXIMUM)   // half the CPU, same accuracy on FLEURS clips
        val t = LiveTranscriber(backend, language, candidates, polisher(s, terms), current.value?.text?.value?.paragraphs.orEmpty())
        current.value = t
        t.start()
        _source.value = source
        // words added or changed while listening count from the next sentence on
        vocabularyWatcher = scope.launch {
            combine(c.vocabulary.all.map { l -> l.map { listOf(it.phrase, it.alternatives, it.priority) } }, c.vocabulary.replacements,
                c.settings.settings.map { it.alertNames }) { k, r, n -> Triple(k, r, n) }
                .distinctUntilChanged().drop(1).collect {
                    val fresh = loadTerms()
                    backend.setPhrases(phrases(fresh, c.settings.current()))
                    t.polish = polisher(s, fresh)
                    terms = fresh
                }
        }
        saver = if (s.saveLiveText) scope.launch { while (isActive) { delay(SAVE_EVERY_MS); mutex.withLock { save(t) } } } else null
        nameWatcher = scope.launch {
            c.settings.settings.map { it.alertNames }.distinctUntilChanged().collectLatest { names ->
                val alert = NameAlert(names)
                if (names.isNotEmpty()) t.text.collect { if (alert.heard(it, System.currentTimeMillis())) vibrate() }
            }
        }
        sound.value = null
        sounds = if (s.soundLabels) runCatching { SoundLabels(c.context.assets) { sound.value = it } }.getOrNull() else null
        true
    }

    fun feed(samples: FloatArray) {
        if (deaf) { _level.value = 0f; return }
        sounds?.feed(samples)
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
        vocabularyWatcher?.cancel()
        nameWatcher?.cancel()
        sounds?.close()
        sounds = null
        sound.value = null
        t.finish()
        _level.value = 0f
        withContext(Dispatchers.IO) { t.join(120_000) }
        dropIfDeleted()
        if (c.settings.current().saveLiveText) save(t)
        val engine = CorrectionEngine(terms)
        if (!engine.isEmpty) c.vocabulary.recordHits(t.text.value.paragraphs.filter { !it.typed }.flatMap { engine.analyze(0, it.text).second }.toSet())
        endedAt = System.currentTimeMillis()
        _source.value = null
    }

    private suspend fun loadTerms() = c.vocabulary.termsFor(emptyList())
    private fun phrases(terms: List<VocabTerm>, s: AppSettings) = (s.alertNames + PromptBuilder.rank(terms, emptySet()).map { it.phrase }).distinct()

    /** The conversation on screen as a document to share, with any edits made in History. */
    suspend fun exportDocument(): ExportDocument = mutex.withLock {
        dropIfDeleted()
        val t = current.value ?: error("There is no text yet")
        if (c.settings.current().saveLiveText) save(t)
        savedId?.takeIf { c.transcriptions.get(it) != null }?.let { return@withLock c.transcriptions.exportDocument(it) }
        ExportDocument(title, t.text.value.paragraphs.map { ExportSegment(it.startMs, it.endMs, it.text, if (it.typed) "Me" else null) })
    }

    private suspend fun save(t: LiveTranscriber, unfinished: Boolean = false) {
        val p = t.text.value.let { if (unfinished) it.withPartial() else it.paragraphs }
        if (p.isNotEmpty()) runCatching { savedId = c.transcriptions.saveLive(savedId, title, p, terms) }
            .onFailure { problem.value = "The text could not be saved: ${it.message}" }
    }

    /** Clears the screen for a new conversation, also while listening. The saved text stays in History. */
    suspend fun clear() = mutex.withLock {
        dropIfDeleted()
        current.value?.let { if (c.settings.current().saveLiveText) save(it, unfinished = true) }
        restart()
    }

    /** Adds a typed reply to the conversation, whether or not the app is listening. */
    suspend fun addTyped(text: String) = mutex.withLock {
        dropIfDeleted()
        val s = text.trim()
        if (s.isEmpty()) return@withLock
        if (_source.value != null) { current.value?.addTyped(s); return@withLock }
        val before = current.value?.text?.value?.paragraphs.orEmpty()
        val at = before.lastOrNull()?.endMs ?: 0L
        val language = current.value?.text?.value?.language ?: languageFor(c.settings.current()).first
        if (current.value == null) title = newTitle(LiveSource.MICROPHONE)
        // never started: it only holds the text until listening goes on
        val t = LiveTranscriber(NoBackend, language, listOf(language), initial = before + LiveParagraph(at, at, language, s, s, typed = true))
        current.value = t
        endedAt = System.currentTimeMillis()
        if (c.settings.current().saveLiveText) save(t)
    }

    /** The conversation's saved text is gone from History: forget it here too instead of saving it again. */
    private suspend fun dropIfDeleted() { if (savedId?.let { c.transcriptions.get(it) == null } == true) restart() }

    private fun restart() {
        val source = _source.value
        if (source == null) reset()
        else { current.value?.clear(); savedId = null; title = newTitle(source) }
    }

    private fun reset() { current.value = null; savedId = null; title = "" }

    private fun newTitle(source: LiveSource) = (if (source == LiveSource.MICROPHONE) "Live " else "Phone audio ") +
        java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.getDefault()).format(java.util.Date())

    private object NoBackend : LiveBackend {
        override fun open(language: String) = error("not listening")
        override fun detect(pcm: FloatArray, candidates: List<String>) = error("not listening")
    }

    private fun vibrate() {
        val v = if (Build.VERSION.SDK_INT >= 31) c.context.getSystemService(VibratorManager::class.java).defaultVibrator
            else @Suppress("DEPRECATION") (c.context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 250, 120, 250), -1)
        // as an alarm, or Android drops it when the app is not on screen
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        else @Suppress("DEPRECATION") v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
    }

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
        /** Opening the app this long after the last words starts a new conversation. */
        private const val NEW_AFTER_MS = 30 * 60_000L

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
