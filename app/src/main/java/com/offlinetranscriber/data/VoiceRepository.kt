package com.offlinetranscriber.data

import com.offlinetranscriber.live.KnownVoice
import com.offlinetranscriber.live.Voices
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The voice register: the people the app recognises by their voice. It holds voiceprints, never sound. */
class VoiceRepository(private val dao: VoiceDao) {
    private val mutex = Mutex()
    val all: Flow<List<KnownVoice>> = dao.observeAll().map { l -> l.map(::toVoice) }

    suspend fun list(): List<KnownVoice> = dao.all().map(::toVoice)

    /** Saves [print] under [name]; a name that is there already learns it in addition. Returns the voice's id. */
    suspend fun remember(name: String, print: FloatArray, seconds: Int = 0, heardIn: String? = null, newConversation: Boolean = true): Long = mutex.withLock {
        val n = name.trim()
        val old = list().firstOrNull { it.named && it.name.equals(n, ignoreCase = true) && it.prints[0].size == print.size }
        put(heard((old ?: KnownVoice(0, n, emptyList())).learn(print), seconds, newConversation, heardIn))
    }

    /** Keeps somebody without a name, so that they are recognised another time. Returns the id. */
    suspend fun keep(print: FloatArray, seconds: Int, heardIn: String?): Long = mutex.withLock {
        // while conversations end in quick succession, this voice may have been kept a moment ago
        list().filter { it.prints[0].size == print.size }.maxByOrNull { it.likeness(print) }?.takeIf { it.likeness(print) >= Voices.SURELY_SAME }?.let { return@withLock put(heard(it.learn(print), seconds, true, heardIn)) }
        val id = put(heard(KnownVoice(0, "Voice", listOf(print), named = false), seconds, true, heardIn))
        // the id makes the label, so that it is never used for somebody else
        get(id)?.let { put(it.with(name = "Voice $id")) }
        id
    }

    /** Somebody in the register was heard again; without a [print] when there was too little to learn from. */
    suspend fun learn(id: Long, print: FloatArray?, seconds: Int, newConversation: Boolean, heardIn: String?) = mutex.withLock {
        get(id)?.let { put(heard(if (print != null) it.learn(print) else it, seconds, newConversation, heardIn)) }
        Unit
    }

    /** [print] was taken for [id] and is somebody else. */
    suspend fun unlearn(id: Long, print: FloatArray) = mutex.withLock { get(id)?.let { put(it.unlearn(print)) }; Unit }

    private fun heard(v: KnownVoice, seconds: Int, newConversation: Boolean, heardIn: String?): KnownVoice {
        val now = System.currentTimeMillis()
        val a = v.about
        return v.with(about = a.copy(seconds = a.seconds + seconds, conversations = a.conversations + if (newConversation) 1 else 0,
            firstAt = if (a.firstAt == 0L) now else a.firstAt, heardAt = now, heardIn = heardIn ?: a.heardIn))
    }

    /** What an import did. */
    class Restored(val added: Int, val completed: Int)

    /**
     * Adds the people of another register. Somebody who is here already, by name or surely by voice, gets the prints that are
     * new; nobody is removed. Two people with one name whose voices differ are both kept.
     */
    suspend fun restore(list: List<KnownVoice>): Restored = mutex.withLock {
        var added = 0
        var completed = 0
        for (v in list) {
            val have = list().filter { it.prints[0].size == v.prints[0].size }
            fun like(o: KnownVoice) = v.prints.maxOf(o::likeness)
            val byName = if (v.named) have.firstOrNull { it.named && it.name.equals(v.name, true) } else null
            val old = byName?.takeIf { like(it) >= Voices.SAME }
                ?: have.filter { like(it) >= Voices.SURELY_SAME && (!it.named || !v.named) }.maxByOrNull(::like)
            if (old == null) {
                var name = v.name
                var n = 2
                if (v.named) while (have.any { it.named && it.name.equals(name, true) }) name = "${v.name} (${n++})"
                val id = put(KnownVoice(0, name, v.prints.map { it.copyOf() }, v.named, v.not, v.about))
                if (!v.named) get(id)?.let { put(it.with(name = "Voice $id")) }
                added++
            } else {
                val m = merged(old, v)
                if (m.prints.size != old.prints.size || m.name != old.name || m.prints.zip(old.prints).any { (a, b) -> !a.contentEquals(b) }) { put(m); completed++ }
            }
        }
        Restored(added, completed)
    }

    private fun merged(a: KnownVoice, b: KnownVoice): KnownVoice {
        // a print that is here already says nothing new
        val fresh = b.prints.filter { p -> a.prints.none { it.contentEquals(p) } }
        val name = if (a.named || !b.named) a else b
        return a.with(if (fresh.isEmpty()) a.prints else KnownVoice.joinAlike(a.prints + fresh), name.name, a.named || b.named, (a.not + b.not.filter { p -> a.not.none { it.contentEquals(p) } }).takeLast(KnownVoice.MAX_PRINTS),
            KnownVoice.About(maxOf(a.about.seconds, b.about.seconds), maxOf(a.about.conversations, b.about.conversations),
                listOf(a.about.firstAt, b.about.firstAt).filter { it > 0 }.minOrNull() ?: 0, maxOf(a.about.heardAt, b.about.heardAt), if (a.about.heardAt >= b.about.heardAt) a.about.heardIn else b.about.heardIn))
    }

    /** Names a voice. A name that somebody else in the register has means that both are that person. Returns the id that is left. */
    suspend fun rename(id: Long, name: String): Long = mutex.withLock {
        val n = name.trim().replace('\n', ' ')
        val v = get(id) ?: return@withLock id
        if (n.isEmpty()) return@withLock id
        val other = list().firstOrNull { it.id != id && it.named && it.name.equals(n, true) && it.prints[0].size == v.prints[0].size }
        if (other == null) { put(v.with(name = n, named = true)); return@withLock id }
        join(v, other)
    }

    /** [from] and [to] are one person, called as [to]. */
    suspend fun merge(from: Long, to: Long): Long = mutex.withLock { join(get(from) ?: return@withLock to, get(to) ?: return@withLock from) }

    private suspend fun join(from: KnownVoice, to: KnownVoice): Long {
        val m = merged(to, from)
        put(m.with(not = m.not.filter { p -> from.prints.none { dot(it, p) > 0.9f } },
            about = m.about.copy(seconds = from.about.seconds + to.about.seconds, conversations = from.about.conversations + to.about.conversations)))
        dao.delete(from.id)
        return to.id
    }
    private fun dot(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    suspend fun forget(id: Long) = dao.delete(id)
    suspend fun forgetUnnamed() = dao.deleteUnnamed(Long.MAX_VALUE)
    /** Voices without a name that were not heard for [KEEP_DAYS] are of no more use. */
    suspend fun tidy(now: Long = System.currentTimeMillis()) = dao.deleteUnnamed(now - KEEP_DAYS * 86_400_000L)

    private suspend fun get(id: Long) = list().firstOrNull { it.id == id }
    private suspend fun put(v: KnownVoice): Long {
        val a = v.about
        val now = System.currentTimeMillis()
        val id = dao.put(VoiceEntity(v.id, v.name, bytes(v.prints), v.prints[0].size, if (a.firstAt > 0) a.firstAt else now, if (a.heardAt > 0) a.heardAt else now,
            v.named, if (v.not.isEmpty()) null else bytes(v.not), a.seconds, a.conversations, a.heardIn))
        return if (v.id != 0L) v.id else id
    }

    private fun toVoice(e: VoiceEntity) = KnownVoice(e.id, e.name, floats(e.prints, e.size), e.named, e.notPrints?.let { floats(it, e.size) }.orEmpty(),
        KnownVoice.About(e.seconds, e.conversations, e.createdAt, e.updatedAt, e.heardIn))

    private fun floats(b: ByteArray, size: Int): List<FloatArray> {
        val f = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return List(f.remaining() / size) { FloatArray(size).also { a -> f.get(a) } }
    }

    private fun bytes(prints: List<FloatArray>): ByteArray {
        val b = ByteBuffer.allocate(prints.sumOf { it.size } * 4).order(ByteOrder.LITTLE_ENDIAN)
        prints.forEach { p -> p.forEach(b::putFloat) }
        return b.array()
    }

    companion object { const val KEEP_DAYS = 90 }
}
