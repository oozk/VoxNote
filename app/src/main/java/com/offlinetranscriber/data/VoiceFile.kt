package com.offlinetranscriber.data

import com.offlinetranscriber.live.KnownVoice
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Base64

/** The voice register as a file, to keep as a backup or to take to another phone or Mac. It holds numbers, no sound. */
object VoiceFile {
    private const val MARK = "VoxNote voices"
    /** Prints of another voice model mean nothing to this one. */
    private const val MODEL = "campplus-zh-en-192"

    fun isVoiceFile(text: String) = text.trimStart().startsWith("{") && text.contains(MARK)

    fun write(voices: List<KnownVoice>): String = JSONObject().put("app", MARK).put("format", 1).put("model", MODEL)
        .put("about", "Voiceprints: numbers that describe voices. There is no sound in this file. It does say who the people are, so keep it private.")
        .put("people", toJson(voices)).toString(1)

    /** Throws [IllegalArgumentException] with a text for the user. */
    fun read(text: String): List<KnownVoice> {
        val o = try { JSONObject(text) } catch (_: JSONException) { throw IllegalArgumentException("this voice register is damaged or not complete") }
        require(o.optString("app") == MARK) { "this is not a VoxNote voice register" }
        require(o.optInt("format") == 1 && o.optString("model") == MODEL) { "this voice register comes from another version of VoxNote" }
        return fromJson(o.optJSONArray("people"))
    }

    fun toJson(voices: List<KnownVoice>) = JSONArray(voices.map { v ->
        val a = v.about
        JSONObject().put("name", v.name).put("named", v.named).put("prints", prints(v.prints)).put("notPrints", prints(v.not))
            .put("seconds", a.seconds).put("conversations", a.conversations).put("firstAt", a.firstAt).put("heardAt", a.heardAt).put("heardIn", a.heardIn)
    })

    /** Leaves out entries that cannot be right. */
    fun fromJson(a: JSONArray?): List<KnownVoice> = if (a == null) emptyList() else List(a.length()) { a.optJSONObject(it) }.filterNotNull().mapNotNull { v ->
        try {
            val about = KnownVoice.About(v.optInt("seconds"), v.optInt("conversations"), v.optLong("firstAt"), v.optLong("heardAt"), v.optString("heardIn").ifEmpty { null })
            KnownVoice(0, v.getString("name").trim().replace('\n', ' '), prints(v.getJSONArray("prints")), v.optBoolean("named", true), prints(v.optJSONArray("notPrints")), about)
                .takeIf { it.name.isNotEmpty() && it.prints.isNotEmpty() && (it.prints + it.not).all { p -> p.isNotEmpty() && p.size == it.prints[0].size && p.all(Float::isFinite) } }
        } catch (_: JSONException) { null } catch (_: IllegalArgumentException) { null }
    }

    private fun prints(l: List<FloatArray>) = JSONArray(l.map { p -> Base64.getEncoder().encodeToString(ByteBuffer.allocate(p.size * 4).apply { p.forEach(::putFloat) }.array()) })
    private fun prints(a: JSONArray?) = if (a == null) emptyList() else List(minOf(a.length(), KnownVoice.MAX_PRINTS)) { i ->
        val b = ByteBuffer.wrap(Base64.getDecoder().decode(a.getString(i))).asFloatBuffer()
        FloatArray(b.remaining()).also { b.get(it) }
    }
}
