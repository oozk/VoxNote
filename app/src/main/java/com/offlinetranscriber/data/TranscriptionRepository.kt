package com.offlinetranscriber.data

import android.net.Uri
import androidx.room.withTransaction
import com.offlinetranscriber.audio.AudioDecoder
import com.offlinetranscriber.audio.Wav
import com.offlinetranscriber.export.ExportDocument
import com.offlinetranscriber.export.ExportSegment
import com.offlinetranscriber.util.AppStorage
import com.offlinetranscriber.util.Format
import com.offlinetranscriber.util.Languages
import com.offlinetranscriber.vocab.CorrectionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

class TranscriptionRepository(private val db: AppDatabase, private val storage: AppStorage) {
    private val jobs = db.transcriptions()
    private val segments = db.segments()
    private val suggestions = db.suggestions()

    val history: Flow<List<TranscriptionEntity>> = jobs.observeAll()
    val previews: Flow<List<TranscriptPreview>> = jobs.observePreviews()

    fun observe(id: Long) = jobs.observe(id)
    fun observeSegments(id: Long) = segments.observeFor(id)
    fun observeSuggestions(id: Long) = suggestions.observeFor(id)
    suspend fun get(id: Long) = jobs.get(id)
    suspend fun segmentsOf(id: Long) = segments.forTranscription(id)
    suspend fun update(t: TranscriptionEntity) = jobs.update(t.copy(updatedAt = System.currentTimeMillis()))

    /**
     * Saves the text of a live transcription (there is no audio). Called repeatedly during a long one,
     * so a crash loses a few seconds at most. Returns its id. [names]: the voices that have one, [namesBefore]: at the last save. [speakersBefore]:
     * who said each part at the last save, so that a speaker the user corrected in History is left alone.
     * [listenedFor]: how many of [terms] the recogniser knew. [polish] shows words after an edited part.
     */
    suspend fun saveLive(id: Long?, title: String, paragraphs: List<com.offlinetranscriber.live.LiveParagraph>, terms: List<com.offlinetranscriber.vocab.VocabTerm>,
                         names: Map<Int, String> = emptyMap(), speakersBefore: List<Int?> = emptyList(), listenedFor: Int = terms.size,
                         namesBefore: Map<Int, String> = emptyMap(),
                         polish: (String, String) -> String = { t, _ -> t }): Long = db.withTransaction {
        val old = id?.let { jobs.get(it) }
        val t = (old ?: TranscriptionEntity(title = title, audioPath = "", modelName = "TinyASR live")).copy(
            status = JobStatus.COMPLETED, progress = 1f, audioDurationMs = paragraphs.lastOrNull()?.endMs ?: 0,
            languageDetected = paragraphs.groupingBy { it.language }.eachCount().maxByOrNull { it.value }?.key?.let { com.offlinetranscriber.live.TinyLang.base(it) },
            speakerNames = nameLines(names + (if (paragraphs.any { it.typed }) mapOf(TYPED_SPEAKER to "Me") else emptyMap()) +
                // what the user wrote in History stays; what the app wrote can have changed
                old?.speakerNameMap().orEmpty().filter { (k, v) -> v != namesBefore[k] && !v.endsWith("?") }),
            vocabularyNote = if (terms.isEmpty()) "No vocabulary used." else "${terms.size} vocabulary terms (TinyASR)." +
                (if (listenedFor < terms.size) " The recogniser listened for $listenedFor of them; all were used to correct the text." else ""),
            updatedAt = System.currentTimeMillis())
        val tid = if (old == null) jobs.insert(t) else { jobs.update(t); old.id }
        // parts that did not change stay as they are, and so do parts that the user edited
        val stored = segments.forTranscription(tid)
        val plan = LivePlan.make(stored, paragraphs)
        val kept = plan.filterIsInstance<LivePlan.Keep>().mapTo(HashSet()) { it.segment.id }
        stored.forEach { if (it.id !in kept) segments.delete(it.id) }
        val moved = plan.mapIndexedNotNull { at, slot ->
            if (slot !is LivePlan.Keep) return@mapIndexedNotNull null
            val p = paragraphs.getOrNull(slot.paragraph)
            // unless the user said who it was
            val follow = p != null && !p.typed && slot.paragraph < speakersBefore.size && slot.segment.speaker == speakersBefore[slot.paragraph]
            slot.segment.copy(position = at, speaker = if (follow) p!!.speaker else slot.segment.speaker, alsoSpeaker = if (follow) p!!.also else slot.segment.alsoSpeaker).takeIf { it != slot.segment }
        }
        if (moved.isNotEmpty()) segments.updateAll(moved)
        val places = plan.withIndex().filter { it.value is LivePlan.Fresh }
        val fresh = places.map { (_, slot) ->
            slot as LivePlan.Fresh
            val p = paragraphs[slot.paragraph]
            if (slot.rest == null) p else p.copy(raw = slot.rest, text = polish(slot.rest, p.language))
        }
        val ids = segments.insertAll(fresh.mapIndexed { i, p ->
            SegmentEntity(transcriptionId = tid, position = places[i].index, startMs = p.startMs, endMs = p.endMs, originalText = p.raw, text = p.text,
                speaker = if (p.typed) TYPED_SPEAKER else p.speaker, alsoSpeaker = p.also)
        })
        if (terms.isNotEmpty() && fresh.isNotEmpty()) {
            val engine = CorrectionEngine(terms)
            val s = fresh.flatMapIndexed { i, p -> if (p.typed || p.gap) emptyList() else engine.analyze(i, p.text, p.language).first.map { g ->
                SuggestionEntity(transcriptionId = tid, segmentId = ids[i], startOffset = g.start, endOffset = g.end, original = g.original,
                    replacement = g.replacement, termId = g.termId, confidence = g.confidence, kind = g.kind.name)
            } }
            if (s.isNotEmpty()) suggestions.insertAll(s)
        }
        tid
    }

    /** Copies shared/imported audio into app storage so the transcript keeps a link to it. */
    suspend fun importAudio(uri: Uri, isCancelled: () -> Boolean = { false }, onProgress: (Long, Long) -> Unit = { _, _ -> }): Long =
        withContext(Dispatchers.IO) {
            val name = storage.displayName(uri) ?: "audio"
            val size = storage.sizeOf(uri)
            if (size > 0 && size + 20L * 1024 * 1024 > storage.freeBytes()) throw IllegalStateException("Not enough free storage to import this file.")
            val dest = storage.uniqueFile(storage.audioDir, name)
            storage.copyUriTo(uri, dest, isCancelled) { onProgress(it, size) }
            val duration = AudioDecoder.probeDurationMs(dest)
            val ready = Wav.readInfo(dest)?.isWhisperReady == true
            jobs.insert(TranscriptionEntity(title = name.substringBeforeLast('.'), audioPath = dest.absolutePath,
                audioDurationMs = duration, pcmPath = if (ready) dest.absolutePath else null, status = JobStatus.NOT_STARTED))
        }

    /**
     * Queues a job. A job that has completed, or whose settings changed, restarts from
     * scratch; an interrupted job with the same settings resumes where it stopped.
     */
    suspend fun queue(id: Long, modelId: Long?, language: String?, categories: List<String>?, restart: Boolean = false,
                      identifySpeakers: Boolean? = null) {
        val t = jobs.get(id) ?: return
        val settingsChanged = (modelId != null && modelId != t.modelId) ||
            (language != null && language != t.languageRequested) ||
            (categories != null && categories.joinToString("\n") != t.vocabularyCategories) ||
            (identifySpeakers != null && identifySpeakers != t.identifySpeakers)
        val fresh = restart || t.status == JobStatus.COMPLETED || settingsChanged || t.chunkPlan == null
        db.withTransaction {
            if (fresh) {
                suggestions.deleteFor(id)
                segments.deleteFor(id)
            }
            jobs.update(t.copy(
                modelId = modelId ?: t.modelId,
                languageRequested = language ?: t.languageRequested,
                vocabularyCategories = categories?.joinToString("\n") ?: t.vocabularyCategories,
                identifySpeakers = identifySpeakers ?: t.identifySpeakers,
                status = JobStatus.QUEUED, error = null,
                nextChunk = if (fresh) 0 else t.nextChunk,
                chunkPlan = if (fresh) null else t.chunkPlan,
                previousText = if (fresh) null else t.previousText,
                seenTermIds = if (fresh) "" else t.seenTermIds,
                languageDetected = if (fresh) null else t.languageDetected,
                progress = if (fresh) 0f else t.progress,
                processingMs = if (fresh) 0 else t.processingMs,
                updatedAt = System.currentTimeMillis(),
            ))
        }
    }

    suspend fun nextQueued(): TranscriptionEntity? = jobs.withStatus(listOf(JobStatus.QUEUED)).minByOrNull { it.updatedAt }

    /** After a process restart nothing can be running: mark such jobs as interrupted (resumable). */
    suspend fun markInterrupted(processStartMs: Long) {
        for (t in jobs.withStatus(JobStatus.ACTIVE.toList()).filter { it.updatedAt < processStartMs }) {
            jobs.update(t.copy(status = JobStatus.INTERRUPTED, error = "Processing was interrupted. Tap Resume to continue."))
        }
    }

    /** Queues the jobs that Android stopped after its time limit for work in the background. Returns how many. */
    suspend fun resumePaused(): Int {
        val paused = jobs.withStatus(listOf(JobStatus.INTERRUPTED)).filter { it.error == PAUSED }
        paused.forEach { queue(it.id, null, null, null) }
        return paused.size
    }

    suspend fun workFilesToKeep(): Set<String> =
        jobs.withStatus(listOf(JobStatus.INTERRUPTED, JobStatus.FAILED, JobStatus.CANCELLED, JobStatus.QUEUED))
            .mapNotNull { it.pcmPath }.toSet()

    suspend fun rename(id: Long, title: String) {
        val t = jobs.get(id) ?: return
        jobs.update(t.copy(title = title.trim().ifEmpty { t.title }, updatedAt = System.currentTimeMillis()))
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        val t = jobs.get(id) ?: return@withContext
        jobs.delete(id)
        if (t.audioPath.isNotEmpty()) File(t.audioPath).delete()
        t.pcmPath?.let { p -> if (p != t.audioPath) File(p).delete() }
    }

    /** Ids of the texts that contain [query], looking through all of each text. */
    suspend fun search(query: String): Set<Long> = withContext(Dispatchers.IO) {
        segments.texts().filter { it.text.contains(query, ignoreCase = true) }.mapTo(HashSet()) { it.transcriptionId }
    }

    /** Deletes live texts that were last changed before [time]. Audio files the user added stay. */
    suspend fun deleteLiveBefore(time: Long) = jobs.liveBefore(time).forEach { delete(it) }

    // ---------- speakers ----------

    suspend fun renameSpeaker(tid: Long, speaker: Int, name: String) {
        val t = jobs.get(tid) ?: return
        val map = t.speakerNameMap().toMutableMap()
        if (name.isBlank()) map.remove(speaker) else map[speaker] = name.trim().replace('\n', ' ')
        jobs.update(t.copy(speakerNames = nameLines(map)))
    }

    private fun nameLines(m: Map<Int, String>) = m.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value.replace('\n', ' ')}" }

    /** An unnamed voice got a name: "Voice 7" becomes that name in every text. */
    suspend fun renameVoice(label: String, name: String) = db.withTransaction {
        for (t in jobs.withSpeakerName("%=$label%")) {
            val map = t.speakerNameMap()
            val fixed = map.mapValues { (_, v) -> if (v == label || v == "$label?") name else v }
            if (fixed != map) jobs.update(t.copy(speakerNames = nameLines(fixed)))
        }
    }

    /** All parts of speaker [from] become speaker [to] (fixes one person split into two). */
    suspend fun mergeSpeakers(tid: Long, from: Int, to: Int) {
        if (from == to) return
        segments.mergeSpeaker(tid, from, to)
        renameSpeaker(tid, from, "")
    }

    suspend fun setSegmentSpeaker(segmentId: Long, speaker: Int?) {
        val s = segments.get(segmentId) ?: return
        segments.update(s.copy(speaker = speaker, alsoSpeaker = null, edited = true))
    }

    // ---------- editing ----------

    suspend fun editSegment(segmentId: Long, text: String) {
        val s = segments.get(segmentId) ?: return
        segments.update(s.copy(text = text, edited = true))
    }

    suspend fun restoreOriginal(segmentId: Long) {
        val s = segments.get(segmentId) ?: return
        s.originalText?.let { segments.update(s.copy(text = it, edited = true)) }
    }

    /** Applies an accepted correction to the current segment text (which may have been edited since). */
    suspend fun acceptSuggestion(id: Long): Boolean = db.withTransaction {
        val sug = suggestions.get(id) ?: return@withTransaction false
        val seg = segments.get(sug.segmentId) ?: return@withTransaction false
        val at = CorrectionEngine.locate(seg.text, sug.original, sug.startOffset)
        if (at < 0) {
            suggestions.update(sug.copy(status = SuggestionStatus.STALE))
            return@withTransaction false
        }
        segments.update(seg.copy(text = seg.text.replaceRange(at, at + sug.original.length, sug.replacement), edited = true))
        suggestions.update(sug.copy(status = SuggestionStatus.ACCEPTED))
        true
    }

    suspend fun rejectSuggestion(id: Long) {
        val s = suggestions.get(id) ?: return
        suggestions.update(s.copy(status = SuggestionStatus.REJECTED))
    }

    /** Reverts an automatically applied or accepted correction. */
    suspend fun undoSuggestion(id: Long) = db.withTransaction {
        val sug = suggestions.get(id) ?: return@withTransaction
        val seg = segments.get(sug.segmentId) ?: return@withTransaction
        val at = CorrectionEngine.locate(seg.text, sug.replacement, sug.startOffset)
        if (at >= 0) segments.update(seg.copy(text = seg.text.replaceRange(at, at + sug.replacement.length, sug.original), edited = true))
        suggestions.update(sug.copy(status = SuggestionStatus.REJECTED))
    }

    suspend fun acceptAll(tid: Long): Int {
        var n = 0
        for (s in suggestions.withStatus(tid, SuggestionStatus.PENDING).sortedByDescending { it.startOffset }) {
            if (acceptSuggestion(s.id)) n++
        }
        return n
    }

    /** Find & replace across the whole transcript. Returns the number of replacements. */
    suspend fun replaceAll(tid: Long, find: String, replace: String, matchCase: Boolean, wholeWord: Boolean): Int {
        if (find.isEmpty()) return 0
        val regex = findRegex(find, matchCase, wholeWord)
        var count = 0
        val changed = segments.forTranscription(tid).mapNotNull { s ->
            val n = regex.findAll(s.text).count()
            if (n == 0) null else { count += n; s.copy(text = regex.replace(s.text, Regex.escapeReplacement(replace)), edited = true) }
        }
        if (changed.isNotEmpty()) segments.updateAll(changed)
        return count
    }

    suspend fun exportDocument(tid: Long, includeMetadata: Boolean = true): ExportDocument {
        val t = jobs.get(tid) ?: error("Transcription not found")
        val parts = segments.forTranscription(tid)
        // one voice without a name says nothing
        val labels = parts.mapNotNull { it.speaker }.distinct().let { it.size > 1 || it.any { s -> s in t.speakerNameMap() } }
        val segs = parts.map { ExportSegment(it.startMs, it.endMs, it.text, if (labels) t.speakerLabel(it) else null) }
        val meta = if (!includeMetadata) emptyList() else listOfNotNull(
            "Date" to Format.date(t.createdAt),
            "Duration" to Format.duration(t.audioDurationMs),
            t.modelName?.let { "Model" to it },
            "Language" to Languages.name(t.languageDetected ?: t.languageRequested),
            t.audioPath.takeIf { it.isNotEmpty() }?.let { "Audio file" to File(it).name },
            "Transcribed locally with" to "VoxNote (${t.modelName ?: "on-device model"})",
        )
        return ExportDocument(t.title, segs, meta)
    }

    companion object {
        /** Marks typed replies in a saved live text (1 in version 2.1, with the same name "Me"). */
        const val TYPED_SPEAKER = 0

        const val PAUSED = "Android paused this long job. It goes on by itself when you open VoxNote."

        fun findRegex(find: String, matchCase: Boolean, wholeWord: Boolean): Regex {
            val p = Regex.escape(find).let { if (wholeWord) "(?<![\\p{L}\\p{N}])$it(?![\\p{L}\\p{N}])" else it }
            return if (matchCase) Regex(p) else Regex(p, setOf(RegexOption.IGNORE_CASE))
        }
    }
}
