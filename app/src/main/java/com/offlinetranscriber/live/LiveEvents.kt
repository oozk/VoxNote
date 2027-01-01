package com.offlinetranscriber.live

import org.json.JSONArray
import org.json.JSONObject

/** A recognised word; [start] and [end] are seconds from the start of the session. */
data class LiveWord(val text: String, val start: Double, val end: Double, val join: Boolean = false)

sealed interface LiveEvent {
    /** Final words, to be appended. */
    data class Commit(val words: List<LiveWord>) : LiveEvent
    /** Words that may still change; replaces the previous partial. */
    data class Partial(val words: List<LiveWord>) : LiveEvent
    /** At a pause: has the speaker finished the sentence? */
    data class Pause(val finished: Boolean) : LiveEvent
}

object LiveEvents {
    fun parse(json: String?): List<LiveEvent> {
        if (json.isNullOrEmpty() || json == "[]") return emptyList()
        val a = JSONArray(json)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            when (o.getString("type")) {
                "commit" -> LiveEvent.Commit(words(o, "words"))
                "partial" -> LiveEvent.Partial(words(o, "open") + words(o, "tail"))
                "eou" -> LiveEvent.Pause(o.getDouble("p") > 0.5)
                else -> null
            }
        }
    }

    fun words(json: String): List<LiveWord> = words(JSONArray(json))

    private fun words(o: JSONObject, key: String) = o.optJSONArray(key)?.let(::words).orEmpty()

    private fun words(a: JSONArray) = (0 until a.length()).map { i ->
        val w = a.getJSONObject(i)
        LiveWord(w.getString("text"), w.getDouble("start"), w.getDouble("end"), w.optBoolean("join", false))
    }

    fun join(words: List<LiveWord>): String = buildString {
        for (w in words) { if (isNotEmpty() && !w.join) append(' '); append(w.text) }
    }.trim()
}
