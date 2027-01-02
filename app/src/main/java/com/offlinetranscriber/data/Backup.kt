package com.offlinetranscriber.data

import com.offlinetranscriber.live.KnownVoice
import com.offlinetranscriber.vocab.BuiltInCategories
import com.offlinetranscriber.vocab.ImportAction
import com.offlinetranscriber.vocab.ImportPreview
import com.offlinetranscriber.vocab.KeywordImport
import com.offlinetranscriber.vocab.ParsedKeyword
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Base64

/**
 * Everything the user taught the app, in one file: keywords, categories, replacements, names to warn for and,
 * when asked for, the named voices. Restoring adds what is missing and never overwrites or deletes.
 */
class Backup(private val vocabulary: VocabularyRepository, private val voices: VoiceRepository, private val settings: SettingsRepository) {
    class Content(val keywords: List<ParsedKeyword>, val categories: List<String>, val replacements: List<WordReplacementEntity>, val alertNames: List<String>, val voices: List<KnownVoice>) {
        override fun toString() = listOfNotNull("${keywords.size} keywords", "${replacements.size} replacements", "${voices.size} voices".takeIf { voices.isNotEmpty() },
            "${alertNames.size} names to vibrate for".takeIf { alertNames.isNotEmpty() }).joinToString(", ")
    }

    class Restored(val keywords: Int, val merged: Int, val replacements: Int, val voices: Int) {
        override fun toString() = "Added $keywords keywords, $replacements replacements and $voices voices" + (if (merged > 0) ", completed $merged keywords" else "") + ". What you had stays."
    }

    suspend fun write(withVoices: Boolean): String {
        val o = JSONObject().put("app", MARK).put("format", 1)
        o.put("keywords", JSONArray(vocabulary.exportRows().map {
            JSONObject().put("phrase", it.phrase).put("alternatives", JSONArray(it.alternatives)).put("category", it.category)
                .put("pronunciation", it.pronunciation.orEmpty()).put("notes", it.notes.orEmpty()).put("important", it.important)
        }))
        o.put("categories", JSONArray(vocabulary.categoryList.first().filter { !it.builtIn }.map { it.name }))
        o.put("replacements", JSONArray(vocabulary.replacements.first().map {
            JSONObject().put("find", it.find).put("replace", it.replace).put("wholeWord", it.wholeWord).put("matchCase", it.matchCase).put("enabled", it.enabled)
        }))
        o.put("alertNames", JSONArray(settings.current().alertNames))
        if (withVoices) o.put("voices", JSONArray(voices.list().map { v ->
            JSONObject().put("name", v.name).put("prints", JSONArray(v.prints.map { p -> Base64.getEncoder().encodeToString(ByteBuffer.allocate(p.size * 4).apply { p.forEach(::putFloat) }.array()) }))
        }))
        return o.toString(1)
    }

    /** What restoring would do to the keywords, as for an imported word list. */
    suspend fun preview(b: Content): ImportPreview = vocabulary.preview(b.keywords)

    suspend fun restore(b: Content): Restored {
        b.categories.filter { it.isNotBlank() }.forEach { vocabulary.addCategory(it) }
        val words = vocabulary.commit(preview(b), BuiltInCategories.CUSTOM)
        val have = vocabulary.replacements.first().mapTo(HashSet()) { it.find.lowercase() to it.matchCase }
        val rules = b.replacements.filter { it.find.isNotBlank() && have.add(it.find.lowercase() to it.matchCase) }
        rules.forEach { vocabulary.addReplacement(it) }
        val people = voices.restore(b.voices)
        settings.update { s -> s.copy(alertNames = s.alertNames + b.alertNames.filter { n -> n.isNotBlank() && s.alertNames.none { it.equals(n, true) } }) }
        return Restored(words.added, words.merged, rules.size, people)
    }

    companion object {
        private const val MARK = "VoxNote backup"

        fun isBackup(text: String) = text.trimStart().startsWith("{") && text.contains(MARK)

        fun read(text: String): Content {
            val o = runCatching { JSONObject(text) }.getOrElse { throw IllegalArgumentException("this backup is damaged or not complete") }
            require(o.optString("app") == MARK) { "this is not a VoxNote backup" }
            require(o.optInt("format") == 1) { "this backup comes from a newer version of VoxNote" }
            fun objects(key: String) = o.optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
            fun JSONArray?.strings() = this?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            return Content(
                objects("keywords").filter { it.getString("phrase").length in 1..KeywordImport.MAX_PHRASE_LENGTH }.map {
                    ParsedKeyword(it.getString("phrase"), it.optJSONArray("alternatives").strings(), it.optString("category").ifEmpty { null }, it.optString("pronunciation").ifEmpty { null },
                        it.optString("notes").ifEmpty { null }, it.optBoolean("important"))
                },
                o.optJSONArray("categories").strings(),
                objects("replacements").map { WordReplacementEntity(find = it.getString("find"), replace = it.getString("replace"), wholeWord = it.optBoolean("wholeWord", true), matchCase = it.optBoolean("matchCase"), enabled = it.optBoolean("enabled", true)) },
                o.optJSONArray("alertNames").strings(),
                objects("voices").map { v ->
                    KnownVoice(0, v.getString("name"), v.getJSONArray("prints").strings().map { s -> val b = ByteBuffer.wrap(Base64.getDecoder().decode(s)).asFloatBuffer(); FloatArray(b.remaining()).also { b.get(it) } })
                }.filter { it.name.isNotBlank() && it.prints.isNotEmpty() && it.prints.all { p -> p.isNotEmpty() && p.size == it.prints[0].size } },
            )
        }
    }
}
