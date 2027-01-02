package com.offlinetranscriber.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The streaming recogniser behind [LiveTranscriber] (TinyASR in the app, a fake in tests). */
interface LiveBackend {
    /** Called once on the thread that will make all other calls. */
    fun prepareThread() {}
    fun open(language: String): Session
    fun detect(pcm: FloatArray, candidates: List<String>): Detection

    interface Session : AutoCloseable {
        fun push(pcm: FloatArray): List<LiveEvent>
        fun finish(): List<LiveEvent>
    }
}

data class LiveParagraph(
    val startMs: Long,
    val endMs: Long,
    val language: String,
    /** What the recogniser wrote. */
    val raw: String,
    /** After My Vocabulary corrections, replacements and filler removal. */
    val text: String,
    /** Typed by the user as a reply, not spoken. */
    val typed: Boolean = false,
    /** Number of the voice, see [Voices]; null = not known. */
    val speaker: Int? = null,
    /** This voice spoke at the same time, so words may be missing or mixed up. */
    val also: Int? = null,
    /** Nobody said this: it marks a place where sound is missing. */
    val gap: Boolean = false,
)

/** How a passage is labelled in which a second person speaks too. */
fun together(name: String, other: String?) = if (other == null || other == name) name else "$name and $other at once"

data class LiveText(
    val paragraphs: List<LiveParagraph> = emptyList(),
    /** Words being spoken right now; they can still change. */
    val partial: String = "",
    /** [partial] goes on in the last paragraph instead of starting a new one. */
    val partialContinues: Boolean = false,
    /** Language in use, null until known. */
    val language: String? = null,
    /** The model is loaded and text can appear. */
    val ready: Boolean = false,
    /** How far recognition is behind the microphone. */
    val behindMs: Long = 0,
    /** Audio skipped because the device could not keep up. */
    val skippedMs: Long = 0,
    val error: String? = null,
    /** Who says [partial], as far as known. */
    val partialSpeaker: Int? = null,
    /** Names of the voices that have one. */
    val names: Map<Int, String> = emptyMap(),
    /** Voices whose name is only likely; shown with a question mark. */
    val doubtful: Set<Int> = emptySet(),
) {
    fun nameOf(speaker: Int) = names[speaker]?.let { if (speaker in doubtful) "$it?" else it } ?: "Speaker $speaker"

    /** The voice to show above paragraph [i], when it is not the one before it. */
    fun labelAt(i: Int): Int? = paragraphs[i].speaker?.takeIf { it != paragraphs.getOrNull(i - 1)?.speaker || paragraphs[i].also != paragraphs[i - 1].also }

    /** "Anna", or "Anna and Ben at once". */
    fun labelOf(p: LiveParagraph): String? = p.speaker?.let { s -> together(nameOf(s), p.also?.let(::nameOf)) }

    /** [paragraphs] with the words being spoken right now. */
    fun withPartial(): List<LiveParagraph> {
        if (partial.isBlank()) return paragraphs
        val last = paragraphs.lastOrNull()
        return if (partialContinues && last != null) paragraphs.dropLast(1) + last.copy(raw = last.raw + " " + partial, text = last.text + " " + partial)
        else paragraphs + LiveParagraph(last?.endMs ?: 0, last?.endMs ?: 0, language ?: "en", partial, partial, speaker = partialSpeaker)
    }
    val isEmpty get() = paragraphs.isEmpty() && partial.isBlank()
    val showsNames: Boolean get() = withPartial().mapNotNull { it.speaker }.distinct().let { v -> v.size > 1 || v.any { it in names } }

    /** The text as people read it. Names are left out while only one voice without a name was heard. */
    fun plain(): String {
        val all = withPartial()
        val named = showsNames
        var before: String? = null
        return all.filter { it.text.isNotBlank() }.joinToString("\n\n") { p ->
            val label = labelOf(p)?.takeIf { named && it != before }
            before = labelOf(p)
            when { named && p.typed -> "Me: ${p.text}"; label == null -> p.text; else -> "$label: ${p.text}" }
        }.trim()
    }
}

/**
 * Turns a 16 kHz audio stream into text while people speak. Audio is only held in memory: a few
 * seconds inside the recogniser, plus the current stretch of speech (at most about half a minute) so it
 * can be read again when the spoken language turns out to be another one.
 *
 * Automatic language: TinyASR recognises one language at a time, so the language detector listens along.
 * It is asked after 1, 2, 5, 10 and 20 s of speech and at the end of every sentence. When it is sure enough of
 * another language, the current stretch is transcribed again in that language.
 */
class LiveTranscriber(
    private val backend: LiveBackend,
    language: String,
    candidates: List<String>,
    /** Vocabulary, replacements and clean-up: (recognised text, language) -> shown text. */
    @Volatile var polish: (String, String) -> String = { t, _ -> t },
    /** Text of this conversation from before (pause and continue). */
    initial: List<LiveParagraph> = emptyList(),
    /** Finds out who is speaking; null = not wanted. */
    private val speakers: SpeakerTracker? = null,
    /** The voices of this conversation, also those of [initial]. */
    private val voices: Voices? = speakers?.voices,
) {
    private var offsetMs = initial.lastOrNull()?.endMs ?: 0L
    private val _text = MutableStateFlow(LiveText(initial, language = language, names = voices?.names().orEmpty(), doubtful = voices?.doubtful().orEmpty()))
    val text: StateFlow<LiveText> = _text.asStateFlow()

    // ---- shared with the audio thread ----
    private val lock = Object()
    private val queue = ArrayDeque<FloatArray>()
    private var queued = 0
    private var skipped = 0L
    private var lost = 0L              // skipped and not marked in the text yet
    private var note: String? = null   // a gap to mark for another reason
    private var ending = false
    private var request: Pair<String, List<String>>? = null
    private val typing = ArrayDeque<String>()
    /** [clear] was called and the worker has not started over yet; what it still publishes is old. */
    private var clearing = false
    private var regroup = false

    // ---- worker thread only ----
    private class Word(val text: String, val join: Boolean, val from: Long, val to: Long)   // in samples
    private class Piece(val from: Int, val to: Int, val speaker: Int?, val view: LiveParagraph, val also: Int? = null)
    /** [words] is empty for text from before this session and for typed text, which stay whole. */
    private class Para(val startMs: Long, var endMs: Long, val language: String, val raw: StringBuilder, var text: String, val typed: Boolean = false,
                       val speaker: Int? = null, val words: ArrayList<Word> = ArrayList(), val gap: Boolean = false, val also: Int? = null) {
        var pieces: List<Piece> = emptyList()
        fun copy() = Para(startMs, endMs, language, StringBuilder(raw), text, typed, speaker, ArrayList(words), gap, also)
    }
    private var lang = language
    private var candidates = candidates
    private val auto get() = candidates.size > 1
    private val paras = initial.mapTo(ArrayList()) { Para(it.startMs, it.endMs, it.language, StringBuilder(it.raw), it.text, it.typed, it.speaker, gap = it.gap, also = it.also) }
    private var initialCount = initial.size
    private var session: LiveBackend.Session? = null
    private var sessionStart = 0L          // sample position where the session began
    private var pos = 0L                   // samples given to the session so far
    private var block = FloatArray(SR * 8) // audio since the last settled sentence
    private var blockLen = 0
    private var blockStart = 0L
    private var saved: List<Para> = emptyList()   // last paragraph (copy) before the block
    private var savedCount = 0
    private var checkAt = FIRST_CHECK
    private var sure = false               // the language was confirmed at least once
    private var finishedSentence = false

    private val worker = Thread(::work, "live-transcriber").apply { isDaemon = true }

    fun start() = apply {
        speakers?.onChange = ::speakersChanged
        speakers?.start()
        worker.start()
    }

    /** Somebody was recognised, named or joined with another voice: show the text accordingly. */
    fun speakersChanged() {
        synchronized(lock) { if (worker.isAlive) { regroup = true; lock.notifyAll(); return } }
        publishParagraphs()   // stopped
    }

    /** 16 kHz mono samples of any length. Never blocks on recognition. */
    fun feed(samples: FloatArray) = synchronized(lock) {
        if (ending) return@synchronized
        queue.addLast(samples)
        queued += samples.size
        // one long gap that can be marked, instead of holes all over the text
        if (queued > MAX_BEHIND) while (queued > CATCH_UP_TO) { val d = queue.removeFirst(); queued -= d.size; skipped += d.size; lost += d.size }
        lock.notifyAll()
    }

    /** Marks a place where sound is missing with [text]; what was said before it is finished first. */
    fun gap(text: String) = synchronized(lock) { if (!ending) { note = text; lock.notifyAll() } }

    /** Uses another language (or automatic detection among several) from the current sentence on. */
    fun setLanguage(language: String, candidates: List<String>) = synchronized(lock) { request = language to candidates; lock.notifyAll() }

    /**
     * Empties the conversation at once and goes on listening: what was said before, also in the middle of
     * a sentence, does not come back.
     */
    fun clear() = synchronized(lock) {
        queue.clear()
        typing.clear()
        queued = 0
        skipped = 0
        lost = 0
        note = null
        clearing = true
        _text.value = _text.value.let { LiveText(language = it.language, ready = it.ready, error = it.error) }
        lock.notifyAll()
    }

    /** Adds a typed reply to the conversation. It shows at once, also when recognition is behind. */
    fun addTyped(text: String) = synchronized(lock) {
        if (ending) return@synchronized
        typing.addLast(text)
        _text.value = _text.value.let { it.copy(paragraphs = it.paragraphs + typedView(text, it.paragraphs), partialContinues = false) }
        lock.notifyAll()
    }

    private fun typedView(s: String, after: List<LiveParagraph>): LiveParagraph {
        val at = after.lastOrNull()?.endMs ?: 0L
        return LiveParagraph(at, at, _text.value.language ?: "en", s, s, typed = true)
    }

    /** Audio received but not recognised yet. */
    val waitingMs: Long get() = synchronized(lock) { queued * 1000L / SR }

    /** Ends the stream; [join] waits until the last words are final. */
    fun finish() = synchronized(lock) { ending = true; lock.notifyAll() }
    fun join(timeoutMs: Long = 0) {
        worker.join(timeoutMs)
        if (speakers != null) { speakers.join(20_000); speakersChanged() }
    }

    private fun work() {
        try {
            backend.prepareThread()
            session = backend.open(lang)
            saveMark()
            publish { it.copy(ready = true, language = lang) }
            while (true) {
                var chunk: FloatArray? = null
                var change: Pair<String, List<String>>? = null
                var behind = 0
                var restart = false
                var typed: List<String> = emptyList()
                var who = false
                var missing: String? = null
                synchronized(lock) {
                    while (queue.isEmpty() && request == null && typing.isEmpty() && note == null && !clearing && !regroup && !ending) lock.wait()
                    restart = clearing
                    if (restart) startOver()
                    typed = typing.toList()
                    typing.clear()
                    who = regroup
                    regroup = false
                    change = request.also { request = null }
                    missing = note ?: if (lost > 0) skippedNote(lost * 1000L / SR) else null
                    if (note == null) lost = 0
                    note = null
                    chunk = take()
                    behind = queued
                }
                if (restart) { session?.close(); session = null; session = backend.open(lang); publish { it.copy(ready = true, language = lang) } }
                typed.forEach(::insertTyped)
                if (who) publishParagraphs()
                change?.let { (l, c) ->
                    candidates = c
                    sure = !auto
                    checkAt = minOf(checkAt, blockLen + 1)
                    if (l != lang) redo(l)
                }
                missing?.let(::cut)
                val x = chunk
                if (x == null) { if (change == null && typed.isEmpty() && !restart && !who && missing == null) break else continue }
                publish { it.copy(behindMs = behind * 1000L / SR, skippedMs = skipped * 1000L / SR) }
                append(x)
                speakers?.sound(x)
                handle(session!!.push(x).also { pos += x.size }, live = true)
                if (auto && blockLen >= checkAt) check(sentenceEnd = false)
            }
            if (auto && blockLen > 0) check(sentenceEnd = true)   // the last sentence may be in another language
            handle(session!!.finish(), live = false)
            speakers?.finish()
            publish { it.copy(partial = "", partialSpeaker = null, behindMs = 0) }
        } catch (t: Throwable) {
            synchronized(lock) { ending = true; clearing = false; queue.clear(); queued = 0 }
            publish { it.copy(partial = "", error = t.message ?: t.javaClass.simpleName) }
        } finally {
            speakers?.finish()
            session?.close()
            session = null
        }
    }

    /** Forgets everything heard so far; the next audio is the start of a new conversation. Needs [lock]. */
    private fun startOver() {
        clearing = false
        paras.clear()
        initialCount = 0
        blockLen = 0
        blockStart = pos
        sessionStart = pos
        offsetMs = -pos * 1000 / SR
        checkAt = FIRST_CHECK
        finishedSentence = false
        openWords = emptyList()
        speakers?.clear() ?: voices?.clear()
        saveMark()
    }

    /** Finishes what was said so far, marks the gap and listens on with a fresh session. */
    private fun cut(s: String) {
        if (auto && blockLen > 0) check(sentenceEnd = true)
        handle(session!!.finish(), live = false)
        session?.close()
        session = null
        val now = maxOf(offsetMs + pos * 1000 / SR, paras.lastOrNull()?.endMs ?: 0L)
        paras.add(Para(now, now, lang, StringBuilder(s), s, gap = true))
        session = backend.open(lang)
        sessionStart = pos
        blockLen = 0
        blockStart = pos
        checkAt = FIRST_CHECK
        finishedSentence = false
        openWords = emptyList()
        openGoesOn = false
        saveMark()
        publish { it.copy(partial = "", partialSpeaker = null, partialContinues = false) }
        publishParagraphs()
    }

    private fun insertTyped(s: String) {
        val now = maxOf(offsetMs + pos * 1000 / SR, paras.lastOrNull()?.endMs ?: 0L)
        paras.add(Para(now, now, lang, StringBuilder(s), s, typed = true))
        publishParagraphs()
        publish { it.copy(partialContinues = false) }
    }

    /** Up to half a second of waiting audio as one array. */
    private fun take(): FloatArray? {
        if (queue.isEmpty()) return null
        val parts = ArrayList<FloatArray>()
        var n = 0
        while (queue.isNotEmpty() && (n == 0 || n + queue.first().size <= SR / 2)) { val a = queue.removeFirst(); parts.add(a); n += a.size }
        queued -= n
        if (parts.size == 1) return parts[0]
        val out = FloatArray(n)
        var o = 0
        for (p in parts) { p.copyInto(out, o); o += p.size }
        return out
    }

    private fun handle(events: List<LiveEvent>, live: Boolean) {
        for (e in events) when (e) {
            is LiveEvent.Pause -> finishedSentence = e.finished
            is LiveEvent.Partial -> {
                val s = polishPartial(LiveEvents.join(e.words))
                openWords = e.words.map { placed(it) }
                openGoesOn = e.words.isNotEmpty() && !startsParagraph(at(e.words.first().start))
                speakers?.words(emptyList(), openWords.map { it.from..it.to })
                val who = openSpeaker()
                publish { it.copy(partial = s, partialSpeaker = who, partialContinues = openGoesOn && typing.isEmpty() && sameVoice(it, who)) }
            }
            is LiveEvent.Commit -> if (e.words.isNotEmpty()) {
                commit(e.words)
                val done = finishedSentence || endsSentence(e.words.last().text)
                finishedSentence = false
                publish { it.copy(partial = "", partialSpeaker = null) }
                // a switch replaces this block's text and the session, so the remaining events are void
                if (live && done && auto && check(sentenceEnd = true)) return
                if (done || blockLen > MAX_BLOCK) settle(sessionStart + (e.words.last().end * SR).toLong())
            }
        }
    }

    /** Time in the conversation (ms) of a second in the session. */
    private fun at(second: Double) = offsetMs + sessionStart * 1000 / SR + (second * 1000).toLong()

    private fun placed(w: LiveWord) = Word(w.text, w.join, sessionStart + (w.start * SR).toLong(), sessionStart + (w.end * SR).toLong())

    private var openWords: List<Word> = emptyList()
    private var openGoesOn = false

    private fun openSpeaker(): Int? = openWords.lastOrNull()?.let { speakers?.voiceAt((it.from + it.to) / 2) }
    private fun sameVoice(t: LiveText, who: Int?) = who == null || t.paragraphs.lastOrNull()?.speaker.let { it == null || it == who }

    private fun startsParagraph(startMs: Long): Boolean {
        val last = paras.lastOrNull()?.takeIf { paras.size > initialCount } ?: return true
        return last.typed || last.gap || last.language != lang || (endsSentence(last.raw) && (startMs - last.endMs >= PARAGRAPH_GAP_MS || last.raw.length >= PARAGRAPH_CHARS))
    }

    private fun commit(words: List<LiveWord>) {
        val start = at(words.first().start)
        val end = at(words.last().end)
        val s = LiveEvents.join(words)
        val p = if (startsParagraph(start)) Para(start, end, lang, StringBuilder(s), "").also { paras.add(it) } else paras.last().apply {
            if (!words.first().join) raw.append(' ')
            raw.append(s)
            endMs = maxOf(endMs, end)
        }
        words.mapTo(p.words) { placed(it) }
        openWords = emptyList()
        speakers?.words(words.map { w -> placed(w).let { it.from..it.to } }, emptyList())
        if (speakers == null) p.text = polish(p.raw.toString(), lang)
        publishParagraphs()
    }

    // filler removal can empty a partial such as "Uh": then show what was heard
    private fun polishPartial(s: String) = if (s.isEmpty()) s else polish(s, lang).ifBlank { s }

    // ---- language ----

    private fun append(x: FloatArray) {
        if (blockLen + x.size > block.size) block = block.copyOf(maxOf(blockLen + x.size, block.size * 2))
        x.copyInto(block, blockLen)
        blockLen += x.size
        // without automatic language only the last stretch is needed (for a manual change)
        if (blockLen > MAX_BLOCK * 2) { dropBlock(blockLen - MAX_BLOCK) }
    }

    private fun dropBlock(n: Int) {
        block.copyInto(block, 0, n, blockLen)
        blockLen -= n
        blockStart += n
    }

    private fun saveMark() { savedCount = paras.size; saved = listOfNotNull(paras.lastOrNull()?.copy()) }

    /** Everything up to sample [end] is final in its language. */
    private fun settle(end: Long) {
        dropBlock((end - blockStart).coerceIn(0, blockLen.toLong()).toInt())
        checkAt = FIRST_CHECK
        saveMark()
    }

    /** Asks the detector about the current block. Returns true when it switched the language. */
    private fun check(sentenceEnd: Boolean): Boolean {
        val d = backend.detect(block.copyOf(blockLen), candidates)
        val s = d.speechSeconds
        if (s < 0.1f && !sentenceEnd && _text.value.partial.isEmpty() && paras.size == savedCount) {
            // nothing but silence or noise so far: no need to keep it
            if (blockLen > SR) dropBlock(blockLen - SR)
            checkAt = blockLen + SR
            return false
        }
        val next = CHECKPOINTS.firstOrNull { it > s + 0.05f }
        checkAt = if (next == null) Int.MAX_VALUE else blockLen + maxOf(0.8f, next - s).times(SR).toInt()
        val found = d.language ?: return false
        // measured on FLEURS clips (see docs/TESTING.md): wrong answers stay under 0.7 up to 2 s of speech, 0.58 after
        val needed = when {
            s < 0.9f || (sure && s < 1.5f) -> return false
            s < 2.2f -> if (sure) 0.8f else 0.7f
            s < 5f -> if (sure) 0.65f else 0.55f
            else -> if (sure) 0.6f else 0.4f
        }
        if (d.probability < needed) return false
        sure = true
        if (found == lang) return false
        redo(found)
        return true
    }

    /** Takes back the current block's text and transcribes its audio again in [language]. */
    private fun redo(language: String) {
        session?.close()
        session = null
        val typed = paras.drop(savedCount).filter { it.typed || it.gap }
        while (paras.size > savedCount) paras.removeAt(paras.lastIndex)
        if (saved.isNotEmpty()) paras[paras.lastIndex] = saved[0].copy()
        paras.addAll(typed)
        lang = language
        finishedSentence = false
        openWords = emptyList()
        session = backend.open(language)
        sessionStart = blockStart
        pos = blockStart
        publishParagraphs()
        publish { it.copy(partial = "", language = language) }
        val audio = block.copyOf(blockLen)
        var i = 0
        while (i < audio.size) {
            val n = minOf(SR / 2, audio.size - i)
            val ev = session!!.push(audio.copyOfRange(i, i + n))
            i += n
            pos += n
            handle(ev, live = false)
        }
    }

    private var grouped = -1   // version of [voices] that the paragraphs were divided with

    private fun publishParagraphs() = synchronized(paras) {
        val version = voices?.version ?: 0
        val names = voices?.names().orEmpty()
        val doubtful = voices?.doubtful().orEmpty()
        // who said what settles within half a minute, except when voices are joined
        val settled = offsetMs + pos * 1000 / SR - 60_000
        val list = paras.flatMap { p ->
            if (p.pieces.isEmpty() || version != grouped || p.endMs > settled) p.pieces = pieces(p)
            p.pieces.map { it.view }
        }
        grouped = version
        val who = openSpeaker()
        publish {
            // finished paragraphs are reused, so long conversations stay cheap
            val same = list.mapIndexed { i, v -> it.paragraphs.getOrNull(i)?.takeIf { o -> o == v } ?: v }
            // replies that the worker has not placed yet stay at the end
            val t = it.copy(paragraphs = typing.fold(same) { l, s -> l + typedView(s, l) }, names = names, doubtful = doubtful)
            if (t.partial.isEmpty()) t else t.copy(partialSpeaker = who, partialContinues = openGoesOn && typing.isEmpty() && sameVoice(t, who))
        }
    }

    /** A paragraph as it is shown: in parts when more than one person spoke. */
    private fun pieces(p: Para): List<Piece> {
        if (p.words.isEmpty() || speakers == null) {
            val v = LiveParagraph(p.startMs, p.endMs, p.language, p.raw.toString(), p.text, p.typed, p.speaker?.let { voices?.resolve(it) ?: it }, p.also?.let { voices?.resolve(it) ?: it }, p.gap)
            return listOf(Piece(0, 0, v.speaker, v))
        }
        val w = p.words
        val turns = SpeakerTurns.split(w.map { SpeakerTurns.Word(it.from, it.to, endsSentence(it.text), speakers.voiceAt((it.from + it.to) / 2), speakers.alsoAt(it.from, it.to)) })
        return turns.map { t ->
            p.pieces.firstOrNull { it.from == t.from && it.to == t.to && it.speaker == t.speaker && it.also == t.also } ?: run {
                val raw = LiveEvents.join(w.subList(t.from, t.to).map { LiveWord(it.text, 0.0, 0.0, it.join) })
                val ms = { x: Long -> offsetMs + x * 1000 / SR }
                Piece(t.from, t.to, t.speaker, LiveParagraph(ms(w[t.from].from), ms(w[t.to - 1].to), p.language, raw, polish(raw, p.language), speaker = t.speaker, also = t.also), t.also)
            }
        }
    }

    /** This conversation is behind with its text. */
    val isBehind: Boolean get() = waitingMs > 3_000

    private fun publish(f: (LiveText) -> LiveText) = synchronized(lock) { if (!clearing) _text.value = f(_text.value) }

    companion object {
        const val SR = 16_000
        private const val FIRST_CHECK = SR * 5 / 4
        private const val MAX_BLOCK = SR * 20
        private const val MAX_BEHIND = SR * 30
        private const val CATCH_UP_TO = SR * 10
        private const val PARAGRAPH_GAP_MS = 2_500L
        private const val PARAGRAPH_CHARS = 350
        private val CHECKPOINTS = floatArrayOf(1f, 2f, 5f, 10f, 20f)
        private const val SENTENCE_ENDS = ".!?…。！？؟۔।॥።"

        fun skippedNote(ms: Long) = "[${(ms / 1000).coerceAtLeast(1)} seconds missing: this phone could not keep up]"

        fun endsSentence(s: CharSequence): Boolean = s.trimEnd('"', '\'', '”', '’', '»', ')', ' ', '\n').lastOrNull()?.let { it in SENTENCE_ENDS } == true
    }
}
