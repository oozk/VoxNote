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
)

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
) {
    /** [paragraphs] with the words being spoken right now. */
    fun withPartial(): List<LiveParagraph> {
        if (partial.isBlank()) return paragraphs
        val last = paragraphs.lastOrNull()
        return if (partialContinues && last != null) paragraphs.dropLast(1) + last.copy(raw = last.raw + " " + partial, text = last.text + " " + partial)
        else paragraphs + LiveParagraph(last?.endMs ?: 0, last?.endMs ?: 0, language ?: "en", partial, partial)
    }
    val isEmpty get() = paragraphs.isEmpty() && partial.isBlank()
    fun plain(): String = (paragraphs.map { it.text }.filter { it.isNotBlank() }.joinToString("\n\n") +
        (if (paragraphs.isEmpty() || partial.isBlank()) "" else if (partialContinues) " " else "\n\n") + partial).trim()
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
) {
    private var offsetMs = initial.lastOrNull()?.endMs ?: 0L
    private val _text = MutableStateFlow(LiveText(initial, language = language))
    val text: StateFlow<LiveText> = _text.asStateFlow()

    // ---- shared with the audio thread ----
    private val lock = Object()
    private val queue = ArrayDeque<FloatArray>()
    private var queued = 0
    private var skipped = 0L
    private var ending = false
    private var request: Pair<String, List<String>>? = null
    private val typing = ArrayDeque<String>()
    /** [clear] was called and the worker has not started over yet; what it still publishes is old. */
    private var clearing = false

    // ---- worker thread only ----
    private class Para(val startMs: Long, var endMs: Long, val language: String, val raw: StringBuilder, var text: String, val typed: Boolean = false) {
        fun copy() = Para(startMs, endMs, language, StringBuilder(raw), text, typed)
        fun view() = LiveParagraph(startMs, endMs, language, raw.toString(), text, typed)
    }
    private var lang = language
    private var candidates = candidates
    private val auto get() = candidates.size > 1
    private val paras = initial.mapTo(ArrayList()) { Para(it.startMs, it.endMs, it.language, StringBuilder(it.raw), it.text, it.typed) }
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

    fun start() = apply { worker.start() }

    /** 16 kHz mono samples of any length. Never blocks on recognition. */
    fun feed(samples: FloatArray) = synchronized(lock) {
        if (ending) return@synchronized
        queue.addLast(samples)
        queued += samples.size
        while (queued > MAX_BEHIND) { val d = queue.removeFirst(); queued -= d.size; skipped += d.size }
        lock.notifyAll()
    }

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
    fun join(timeoutMs: Long = 0) = worker.join(timeoutMs)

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
                synchronized(lock) {
                    while (queue.isEmpty() && request == null && typing.isEmpty() && !clearing && !ending) lock.wait()
                    restart = clearing
                    if (restart) startOver()
                    typed = typing.toList()
                    typing.clear()
                    change = request.also { request = null }
                    chunk = take()
                    behind = queued
                }
                if (restart) { session?.close(); session = null; session = backend.open(lang); publish { it.copy(ready = true, language = lang) } }
                typed.forEach(::insertTyped)
                change?.let { (l, c) ->
                    candidates = c
                    sure = !auto
                    checkAt = minOf(checkAt, blockLen + 1)
                    if (l != lang) redo(l)
                }
                val x = chunk
                if (x == null) { if (change == null && typed.isEmpty() && !restart) break else continue }
                publish { it.copy(behindMs = behind * 1000L / SR, skippedMs = skipped * 1000L / SR) }
                append(x)
                handle(session!!.push(x).also { pos += x.size }, live = true)
                if (auto && blockLen >= checkAt) check(sentenceEnd = false)
            }
            if (auto && blockLen > 0) check(sentenceEnd = true)   // the last sentence may be in another language
            handle(session!!.finish(), live = false)
            publish { it.copy(partial = "", behindMs = 0) }
        } catch (t: Throwable) {
            synchronized(lock) { ending = true; clearing = false; queue.clear(); queued = 0 }
            publish { it.copy(partial = "", error = t.message ?: t.javaClass.simpleName) }
        } finally {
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
        saveMark()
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
                val goesOn = e.words.isNotEmpty() && !startsParagraph(at(e.words.first().start))
                publish { it.copy(partial = s, partialContinues = goesOn && typing.isEmpty()) }
            }
            is LiveEvent.Commit -> if (e.words.isNotEmpty()) {
                commit(e.words)
                val done = finishedSentence || endsSentence(e.words.last().text)
                finishedSentence = false
                publish { it.copy(partial = "") }
                // a switch replaces this block's text and the session, so the remaining events are void
                if (live && done && auto && check(sentenceEnd = true)) return
                if (done || blockLen > MAX_BLOCK) settle(sessionStart + (e.words.last().end * SR).toLong())
            }
        }
    }

    /** Time in the conversation (ms) of a second in the session. */
    private fun at(second: Double) = offsetMs + sessionStart * 1000 / SR + (second * 1000).toLong()

    private fun startsParagraph(startMs: Long): Boolean {
        val last = paras.lastOrNull()?.takeIf { paras.size > initialCount } ?: return true
        return last.typed || last.language != lang || (endsSentence(last.raw) && (startMs - last.endMs >= PARAGRAPH_GAP_MS || last.raw.length >= PARAGRAPH_CHARS))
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
        p.text = polish(p.raw.toString(), lang)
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
        val typed = paras.drop(savedCount).filter { it.typed }
        while (paras.size > savedCount) paras.removeAt(paras.lastIndex)
        if (saved.isNotEmpty()) paras[paras.lastIndex] = saved[0].copy()
        paras.addAll(typed)
        lang = language
        finishedSentence = false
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

    private fun publishParagraphs() {
        // finished paragraphs are reused, so long conversations stay cheap
        val old = _text.value.paragraphs
        val list = paras.mapIndexed { i, p ->
            old.getOrNull(i)?.takeIf { it.startMs == p.startMs && it.endMs == p.endMs && it.language == p.language && it.raw.length == p.raw.length && it.text == p.text } ?: p.view()
        }
        // replies that the worker has not placed yet stay at the end
        publish { it.copy(paragraphs = typing.fold(list) { l, s -> l + typedView(s, l) }) }
    }

    private fun publish(f: (LiveText) -> LiveText) = synchronized(lock) { if (!clearing) _text.value = f(_text.value) }

    companion object {
        const val SR = 16_000
        private const val FIRST_CHECK = SR * 5 / 4
        private const val MAX_BLOCK = SR * 20
        private const val MAX_BEHIND = SR * 30
        private const val PARAGRAPH_GAP_MS = 2_500L
        private const val PARAGRAPH_CHARS = 350
        private val CHECKPOINTS = floatArrayOf(1f, 2f, 5f, 10f, 20f)
        private const val SENTENCE_ENDS = ".!?…。！？؟۔।॥።"

        fun endsSentence(s: CharSequence): Boolean = s.trimEnd('"', '\'', '”', '’', '»', ')', ' ', '\n').lastOrNull()?.let { it in SENTENCE_ENDS } == true
    }
}
