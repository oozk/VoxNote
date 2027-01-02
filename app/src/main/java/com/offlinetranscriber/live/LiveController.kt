package com.offlinetranscriber.live

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Process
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

    /** Why no sound comes in although the app listens, such as a phone call; null when all is well. */
    private val _silenced = MutableStateFlow<String?>(null)
    val silenced: StateFlow<String?> = _silenced.asStateFlow()
    private var silencedAt = 0L

    /** Entries of My Vocabulary that the recogniser listens for now; the others only correct the text. */
    private val _active = MutableStateFlow(ActiveTerms.NONE)
    val active: StateFlow<ActiveTerms> = _active.asStateFlow()
    /** Entries heard in the conversation on screen. */
    private val heard = MutableStateFlow<Set<Long>>(emptySet())

    /** True while the phone itself is speaking, so that a reply read aloud is not written down again. */
    @Volatile var deaf = false

    private val current = MutableStateFlow<LiveTranscriber?>(null)
    @OptIn(ExperimentalCoroutinesApi::class)
    val text: StateFlow<LiveText> = current.flatMapLatest { it?.text ?: flowOf(LiveText()) }.stateIn(scope, SharingStarted.Eagerly, LiveText())

    /** Sound that waits for the recogniser. */
    internal val waitingMs: Long get() = current.value?.waitingMs ?: 0

    // the conversation on screen; continues after a stop until "New"
    private var savedId: Long? = null
    private var title = ""
    @Volatile private var terms: List<VocabTerm> = emptyList()
    private var keeper: Job? = null
    // closes the microphone; every way of ending goes through it
    private val captureLock = Any()
    private var closeCapture: (() -> Unit)? = null
    private var accepting = false
    /** When something was said or typed last. */
    @Volatile private var lastWords = 0L
    private var lastSeen: Any? = null
    /** The app stopped by itself because nobody spoke. */
    private var quietStop = false
    private var saved: Any? = null
    internal var clock: () -> Long = System::currentTimeMillis
    internal var tickMs = 5_000L
    private var vocabularyWatcher: Job? = null
    private var nameWatcher: Job? = null
    private var endedAt = 0L
    /** Who is who in the conversation on screen. */
    private val voices = Voices()
    private var savedSpeakers: List<Int?> = emptyList()
    private var savedNames: Map<Int, String> = emptyMap()

    init {
        // read again under the lock, so that an older list never undoes what was just learned
        scope.launch { c.voices.all.collect { mutex.withLock { voices.setKnown(c.voices.list()) }; current.value?.speakersChanged() } }
        scope.launch {
            combine(c.vocabulary.all.map { l -> l.map { it.toTerm() } }.distinctUntilChanged(), c.settings.settings.map { it.alertNames to it.myLanguages }.distinctUntilChanged(), heard) { t, (names, _), h -> Triple(t, names, h) }
                .collectLatest { (t, names, h) -> _active.value = ActiveTerms.choose(t, names, h, c.myLanguages()) }
        }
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
        if (opened && clock() - endedAt > NEW_AFTER_MS) reset()
        // nobody spoke for so long that the app stopped by itself: what comes now is another conversation
        else if (opened && quietStop) reset()
        quietStop = false
        if (title.isEmpty() || current.value == null) title = newTitle(source)
        terms = loadTerms()
        voices.setKnown(c.voices.list())
        val speakers = if (s.liveSpeakers) SpeakerTracker(voices, { CamPlusEncoder(c.context.assets.model(VOICE_MODEL)) }, { PyannoteSplitter(c.context.assets.model(SPLIT_MODEL)) },
            busy = { current.value?.isBehind == true || c.tooWarm() },
            // never in the way of speech recognition
            prepareThread = { runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } }) else null
        val (language, candidates) = languageFor(s)
        val backend = TinyLiveBackend(c.tiny, choose(terms, s).phrases, TinyBoost.score(s.vocabularyBoost.strength), lowCpu = s.performanceMode != PerformanceMode.MAXIMUM)   // half the CPU, same accuracy on FLEURS clips
        val t = LiveTranscriber(backend, language, candidates, polisher(s, terms), current.value?.text?.value?.paragraphs.orEmpty(), speakers, voices)
        current.value = t
        t.start()
        synchronized(captureLock) { accepting = true; closeCapture = null }
        lastWords = clock()
        lastSeen = null
        _silenced.value = null
        _source.value = source
        // words added or changed while listening count from the next sentence on
        vocabularyWatcher = scope.launch {
            launch { active.collect { backend.setPhrases(it.phrases) } }
            combine(c.vocabulary.all.map { l -> l.map { listOf(it.phrase, it.alternatives) } }, c.vocabulary.replacements) { k, r -> k to r }
                .distinctUntilChanged().drop(1).collect {
                    val fresh = loadTerms()
                    t.polish = polisher(s, fresh)
                    terms = fresh
                }
        }
        keeper = scope.launch {
            var n = 0
            while (isActive) {
                delay(tickMs)
                noteHeard(t)
                if (++n % 2 == 0 && s.saveLiveText) mutex.withLock { if (current.value === t) save(t) }
                if (quietTooLong(t)) break
            }
        }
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

    /**
     * Hands over the way to close the microphone. Returns false when listening has ended already; the caller
     * then closes it. So no microphone stays open after any kind of stop.
     */
    fun attach(close: () -> Unit): Boolean = synchronized(captureLock) { if (accepting) closeCapture = close; accepting }

    private fun closeMicrophone() {
        val close = synchronized(captureLock) { accepting = false; closeCapture.also { closeCapture = null } }
        runCatching { close?.invoke() }
    }

    /** The microphone gives no sound because of [why]; null = it works again. */
    fun silenced(why: String?) {
        val before = _silenced.value
        if (why == before || why != null && _source.value == null) return
        _silenced.value = why
        if (before == null) silencedAt = clock()
        if (why == null) {
            val ms = clock() - silencedAt
            lastWords = maxOf(lastWords, clock())
            if (ms >= GAP_MS) current.value?.gap("[No sound for ${span(ms)}: the microphone was used by another app or switched off]")
        }
    }

    private fun span(ms: Long) = if (ms < 90_000) "${ms / 1000} seconds" else "${(ms + 30_000) / 60_000} minutes"

    private suspend fun noteHeard(t: LiveTranscriber) {
        val text = t.text.value
        val now = text.paragraphs.size to (text.paragraphs.lastOrNull()?.raw to text.partial)
        if (now == lastSeen) return
        if (lastSeen != null || !text.isEmpty) lastWords = clock()
        lastSeen = now
        val engine = CorrectionEngine(terms)
        if (engine.isEmpty) return
        // the last parts are enough, this runs every few seconds
        val ids = text.paragraphs.takeLast(4).filter { !it.typed && !it.gap }.flatMap { p -> engine.analyze(0, p.text, p.language).let { (s, known) -> known + s.map { it.termId } } }
        heard.value = heard.value + ids
    }

    /** Stops or starts a new conversation when nobody has spoken for a long time. Returns true when it stops. */
    private suspend fun quietTooLong(t: LiveTranscriber): Boolean {
        // during a phone call nothing can be heard, and listening goes on after it
        if (_silenced.value == MIC_TAKEN) return false
        val limit = c.settings.current().stopAfterMinutes
        val quiet = clock() - lastWords
        if (limit > 0 && quiet >= limit * 60_000L) {
            scope.launch { end(t, "VoxNote stopped listening because nobody spoke for $limit minutes.") }
            return true
        }
        if (limit == 0 && quiet >= NEW_AFTER_MS && t.text.value.paragraphs.isNotEmpty() && c.settings.current().saveLiveText) {
            clear()
            lastWords = clock()
            problem.value = "Nobody spoke for half an hour, so a new conversation has started. The earlier text is in History."
        }
        return false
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
    suspend fun end() = end(null, null)

    /** [only]: does nothing when another session has started in the meantime. [why]: nobody asked for this stop. */
    private suspend fun end(only: LiveTranscriber?, why: String?) = mutex.withLock {
        val t = current.value
        if (_source.value == null || t == null || only != null && only !== t) return@withLock
        silenced(null)
        closeMicrophone()
        keeper?.cancel()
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
        teach()
        val engine = CorrectionEngine(terms)
        if (!engine.isEmpty) c.vocabulary.recordHits(t.text.value.paragraphs.filter { !it.typed && !it.gap }.flatMap { engine.analyze(0, it.text, it.language).second }.toSet())
        endedAt = clock()
        if (why != null) { problem.value = why; quietStop = true }
        _source.value = null
    }

    private suspend fun loadTerms() = c.vocabulary.termsFor(emptyList())
    private suspend fun choose(terms: List<VocabTerm>, s: AppSettings) = ActiveTerms.choose(terms, s.alertNames, heard.value, c.myLanguages()).also { _active.value = it }

    /** The conversation on screen as a document to share, with any edits made in History. */
    suspend fun exportDocument(): ExportDocument = mutex.withLock {
        dropIfDeleted()
        val t = current.value ?: error("There is no text yet")
        if (c.settings.current().saveLiveText) save(t)
        savedId?.takeIf { c.transcriptions.get(it) != null }?.let { return@withLock c.transcriptions.exportDocument(it) }
        val text = t.text.value
        ExportDocument(title, text.paragraphs.map { p -> ExportSegment(p.startMs, p.endMs, p.text, if (p.typed) "Me" else if (text.showsNames) text.labelOf(p) else null) })
    }

    private suspend fun save(t: LiveTranscriber, unfinished: Boolean = false) {
        val p = t.text.value.let { if (unfinished) it.withPartial() else it.paragraphs }
        val names = shownNames()
        val now = listOf(p, names, terms.size)
        if (savedId != null && now == saved) return   // nothing new was said: leave the storage alone
        if (p.isNotEmpty()) runCatching {
            savedId = c.transcriptions.saveLive(savedId, title, p, terms, names, savedSpeakers, _active.value.ids.size, savedNames, t.polish)
            savedSpeakers = p.map { it.speaker }
            savedNames = names
            saved = now
        }
            .onFailure { problem.value = "The text could not be saved: ${it.message}" }
    }

    /** Names with a question mark where the voice is only likely that person's. */
    private fun shownNames(): Map<Int, String> { val d = voices.doubtful(); return voices.names().mapValues { (id, n) -> if (id in d) "$n?" else n } }

    /** Clears the screen for a new conversation, also while listening. The saved text stays in History. */
    suspend fun clear() = mutex.withLock {
        dropIfDeleted()
        current.value?.let { if (c.settings.current().saveLiveText) save(it, unfinished = true) }
        teach()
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
        val t = LiveTranscriber(NoBackend, language, listOf(language), initial = before + LiveParagraph(at, at, language, s, s, typed = true), voices = voices)
        current.value = t
        endedAt = clock()
        if (c.settings.current().saveLiveText) save(t)
    }

    // ---- who is speaking ----

    /** Entry of the register that a voice belongs to. */
    fun knownAs(speaker: Int): Long? = voices.knownId(speaker)
    /** This conversation itself brought the voice into the register. */
    fun keptNow(speaker: Int) = voices.isOwn(speaker)
    /** What is shown is a label such as "Voice 7", not a name. */
    fun hasLabelOnly(speaker: Int) = voices.hasLabelOnly(speaker)
    /** Other voices in this conversation. */
    fun othersThan(speaker: Int): List<Int> = voices.ids() - voices.resolve(speaker)

    /** Names a voice in this conversation. [remember]: also save it, so it is recognised another time. */
    suspend fun nameSpeaker(speaker: Int, name: String, remember: Boolean) = mutex.withLock {
        val n = name.trim().replace('\n', ' ')
        val print = voices.printOf(speaker)
        val old = voices.knownId(speaker)?.let { id -> c.voices.list().firstOrNull { it.id == id } }
        val mistaken = old != null && old.named && !old.name.equals(n, ignoreCase = true)
        // a name given in this conversation can be a typing error; an older one was somebody else's voice
        val typo = mistaken && n.isNotEmpty() && remember && voices.namedByUser(speaker) && old!!.about.conversations <= 1
        if (mistaken && !typo && print != null) c.voices.unlearn(old!!.id, print)
        val known = when {
            n.isEmpty() -> null
            !remember -> { if (old?.named == false) c.voices.forget(old.id); old?.id?.takeIf { old.named && !mistaken } }
            print == null -> old?.id?.takeIf { old.named && !mistaken }
            else -> {
                val id = if (old != null && (typo || !old.named)) renameInRegister(old, n) else null
                if (id == null || !voices.counted(speaker)) c.voices.remember(n, print, voices.untaught(speaker).toInt(), title.takeIf { c.settings.current().saveLiveText }, !voices.counted(speaker)) else id
            }
        }
        voices.setKnown(c.voices.list())
        // the name of somebody who is already on screen: it is the same person
        val other = voices.names().entries.firstOrNull { it.value.equals(n, ignoreCase = true) && it.key != voices.resolve(speaker) }?.key
        if (n.isNotEmpty() && other != null) voices.same(speaker, other)
        voices.name(speaker, n, known ?: voices.knownId(speaker).takeIf { n.isNotEmpty() && other != null }, keep = remember || n.isEmpty())
        speakersEdited(speaker)
    }

    /** The user says that two voices are one person. */
    suspend fun sameSpeaker(speaker: Int, other: Int) = mutex.withLock {
        val list = c.voices.list()
        val (a, b) = listOf(speaker, other).map { s -> voices.knownId(s)?.let { id -> list.firstOrNull { it.id == id } } }
        voices.same(speaker, other)
        // one of them was kept without a name: that is this person too
        if (a != null && b != null && a.id != b.id && !(a.named && b.named)) {
            val (gone, stays) = if (b.named || !a.named) a to b else b to a
            mergeKnown(gone, stays)
        }
        speakersEdited(speaker)
    }

    // ---- the register ----

    /** Names somebody in the register; a name that is there already means the same person. */
    suspend fun renameKnown(id: Long, name: String) = mutex.withLock { c.voices.list().firstOrNull { it.id == id }?.let { renameInRegister(it, name) }; registerChanged() }

    /** Two entries of the register are one person, called as [to]. */
    suspend fun sameKnown(from: Long, to: Long) = mutex.withLock {
        val list = c.voices.list()
        mergeKnown(list.firstOrNull { it.id == from } ?: return@withLock, list.firstOrNull { it.id == to } ?: return@withLock)
        registerChanged()
    }

    private fun registerChanged() { current.value?.speakersChanged() }

    private suspend fun renameInRegister(v: KnownVoice, name: String): Long {
        val id = c.voices.rename(v.id, name)
        voices.moved(v.id, id)
        voices.setKnown(c.voices.list())
        if (!v.named) c.transcriptions.renameVoice(v.name, name.trim().replace('\n', ' '))
        return id
    }

    private suspend fun mergeKnown(from: KnownVoice, to: KnownVoice) {
        c.voices.merge(from.id, to.id)
        voices.moved(from.id, to.id)
        voices.setKnown(c.voices.list())
        if (!from.named) c.transcriptions.renameVoice(from.name, to.name)
    }

    /** The register learns from the conversation that ends: new prints of people it knows, and who was new. */
    private suspend fun teach() = runCatching {
        val s = c.settings.current()
        val heardIn = title.takeIf { s.saveLiveText && savedId != null }
        val lessons = voices.lessons(s.keepVoices)
        for (l in lessons) {
            val id = l.known?.also { c.voices.learn(it, l.print.takeIf { l.enough }, if (l.enough) l.seconds.toInt() else 0, l.newConversation, heardIn) } ?: c.voices.keep(l.print, l.seconds.toInt(), heardIn)
            voices.learned(l, id)
        }
        if (lessons.isNotEmpty()) voices.setKnown(c.voices.list())
        c.voices.tidy()
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }

    private suspend fun speakersEdited(speaker: Int) {
        val t = current.value ?: return
        t.speakersChanged()
        val id = voices.resolve(speaker)
        savedId?.takeIf { c.transcriptions.get(it) != null }?.let { c.transcriptions.renameSpeaker(it, id, voices.names()[id].orEmpty()) }
        // while listening the next save follows by itself
        if (_source.value == null && c.settings.current().saveLiveText) save(t)
    }

    /** The conversation's saved text is gone from History: forget it here too instead of saving it again. */
    private suspend fun dropIfDeleted() { if (savedId?.let { c.transcriptions.get(it) == null } == true) restart() }

    private fun restart() {
        val source = _source.value
        if (source == null) reset()
        else { current.value?.clear(); savedId = null; savedSpeakers = emptyList(); savedNames = emptyMap(); saved = null; heard.value = emptySet(); title = newTitle(source) }
    }

    private fun reset() { current.value = null; savedId = null; savedSpeakers = emptyList(); savedNames = emptyMap(); saved = null; heard.value = emptySet(); title = ""; voices.clear() }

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
        private const val VOICE_MODEL = "speakers/campplus.onnx"
        private const val SPLIT_MODEL = "speakers/segmentation.onnx"
        /** Shorter silences of the microphone are not marked in the text. */
        private const val GAP_MS = 5_000L
        const val MIC_TAKEN = "A call or another app is using the microphone, so VoxNote hears nothing. It goes on by itself when the microphone is free."
        const val MIC_MUTED = "The microphone gives no sound. Check that it is not blocked in Android's quick settings or switched off on the headset."
        /** Opening the app this long after the last words starts a new conversation. */
        private const val NEW_AFTER_MS = 30 * 60_000L

        /** My Vocabulary on live text: listed spellings, capitals and clear misspellings, exact replacements, then filler words. */
        fun polisher(s: AppSettings, terms: List<VocabTerm>, replacer: com.offlinetranscriber.vocab.WordReplacer?): (String, String) -> String {
            val corrector = CorrectionEngine(terms).takeIf { !it.isEmpty && s.suggestCorrections && s.autoApplyCorrections }
            val pipeline = TextPipeline(replacer, s.removeFillers)
            return { text, language ->
                val fixed = corrector?.let { e -> CorrectionEngine.apply(text, CorrectionEngine.certain(e.analyze(0, text, language).first, s.autoApplyThreshold)) } ?: text
                pipeline.process(fixed, language)
            }
        }
    }

    private suspend fun polisher(s: AppSettings, terms: List<VocabTerm>) = polisher(s, terms, c.vocabulary.replacer())
}
