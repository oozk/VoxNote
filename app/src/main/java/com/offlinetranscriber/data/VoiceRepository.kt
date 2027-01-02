package com.offlinetranscriber.data

import com.offlinetranscriber.live.KnownVoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The voices the user named, so that live text shows their names another time. */
class VoiceRepository(private val dao: VoiceDao) {
    val all: Flow<List<KnownVoice>> = dao.observeAll().map { l -> l.map(::toVoice) }

    suspend fun list(): List<KnownVoice> = dao.all().map(::toVoice)

    /** Saves [print] under [name]; a name that is saved already learns it in addition. Returns the voice's id. */
    suspend fun remember(name: String, print: FloatArray): Long {
        val n = name.trim()
        val old = dao.all().firstOrNull { it.name.equals(n, ignoreCase = true) && it.size == print.size }
        val v = (old?.let(::toVoice) ?: KnownVoice(0, n, emptyList())).learn(print)
        val id = dao.put(VoiceEntity(v.id, v.name, bytes(v.prints), print.size, old?.createdAt ?: System.currentTimeMillis()))
        return old?.id ?: id
    }

    /** Adds voices from a backup whose name is not known here yet. Returns how many. */
    suspend fun restore(list: List<KnownVoice>): Int {
        val have = dao.all().mapTo(HashSet()) { it.name.lowercase() }
        val fresh = list.filter { have.add(it.name.lowercase()) }
        fresh.forEach { dao.put(VoiceEntity(0, it.name, bytes(it.prints), it.prints[0].size)) }
        return fresh.size
    }

    suspend fun rename(id: Long, name: String) { if (name.isNotBlank()) dao.rename(id, name.trim()) }
    suspend fun forget(id: Long) = dao.delete(id)

    private fun toVoice(e: VoiceEntity): KnownVoice {
        val f = ByteBuffer.wrap(e.prints).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return KnownVoice(e.id, e.name, List(f.remaining() / e.size) { FloatArray(e.size).also { a -> f.get(a) } })
    }

    private fun bytes(prints: List<FloatArray>): ByteArray {
        val b = ByteBuffer.allocate(prints.sumOf { it.size } * 4).order(ByteOrder.LITTLE_ENDIAN)
        prints.forEach { p -> p.forEach(b::putFloat) }
        return b.array()
    }
}
