package com.offlinetranscriber.live

/** A person the user gave a name, with up to [MAX_PRINTS] voice prints from different occasions. */
class KnownVoice(val id: Long, val name: String, val prints: List<FloatArray>) {
    fun likeness(print: FloatArray): Float = prints.maxOfOrNull { dot(it, print) } ?: -1f

    /** With one more print; one that is nearly the same as an old one replaces it. */
    fun learn(print: FloatArray): KnownVoice {
        val same = prints.indexOfFirst { dot(it, print) > 0.8f }
        val rest = if (same >= 0) prints.filterIndexed { i, _ -> i != same } else prints.takeLast(MAX_PRINTS - 1)
        val fresh = if (same >= 0) FloatArray(print.size) { prints[same][it] + print[it] }.unit() else print
        return KnownVoice(id, name, rest + fresh)
    }

    companion object { const val MAX_PRINTS = 6 }
}

/**
 * The voices of one conversation, numbered in the order in which they were first heard. Every voice print
 * joins the voice it is most like; a few prints that are like each other but like nobody else are a new
 * voice. The limits were set on meetings and talk shows, see docs/TESTING.md.
 */
class Voices(known: List<KnownVoice> = emptyList()) {
    /** Prints that belong together. Two groups can turn out to be the same person. */
    private class Group(var voice: Int, val sum: FloatArray, var count: Int) { val centre get() = sum.unit() }
    private class Person(val id: Int) {
        var name: String? = null
        var known: Long? = null
        /** [known] is only likely. */
        var doubt = false
        /** The user gave or removed the name, so it is not changed any more. */
        var byUser = false
    }
    private class Sample(val at: Double, val mixed: FloatArray, val own: FloatArray, val decided: (Int) -> Unit)

    private var known = known
    private val groups = ArrayList<Group>()
    private val people = LinkedHashMap<Int, Person>()
    private val joined = HashMap<Int, Int>()
    private val unclear = ArrayList<Sample>()
    private var next = 1
    /** Goes up when a voice is added, joined or named. */
    @Volatile var version = 0
        private set

    /** The voice that [id] is part of now, after voices were joined. */
    @Synchronized fun resolve(id: Int): Int { var v = id; while (true) v = joined[v] ?: return v }

    @Synchronized fun names(): Map<Int, String> = buildMap { for (p in people.values) p.name?.let { put(p.id, it) } }
    /** Voices that got a saved name without being surely like it. */
    @Synchronized fun doubtful(): Set<Int> = people.values.filter { it.doubt && it.name != null }.mapTo(HashSet()) { it.id }
    /** All voices heard in this conversation. */
    @Synchronized fun ids(): List<Int> = people.keys.toList()
    @Synchronized fun knownId(id: Int): Long? = people[resolve(id)]?.known

    /** The likeliest voice, without learning from it; null when it is like nobody. */
    @Synchronized fun guess(print: FloatArray): Int? = groups.maxByOrNull { dot(it.centre, print) }?.takeIf { dot(it.centre, print) >= SAME }?.voice

    /**
     * Places a print heard at second [at]. [mixed] includes its neighbours, [own] does not. [decided] is called
     * at once when there is a likeliest voice, and again when it turns out to be a new one.
     */
    @Synchronized fun add(at: Double, mixed: FloatArray, own: FloatArray, decided: (Int) -> Unit) {
        val best = groups.maxByOrNull { dot(it.centre, mixed) }
        val g: Group
        if (best != null && dot(best.centre, mixed) >= SAME) {
            g = best
            for (i in own.indices) g.sum[i] += own[i]
            g.count++
            decided(g.voice)
        } else {
            best?.let { decided(it.voice) }
            unclear.removeAll { at - it.at > FORGET_S }
            val s = Sample(at, mixed, own, decided)
            unclear.add(s)
            val near = unclear.filter { dot(it.mixed, mixed) >= SAME }
            if (near.size < NEW_AFTER) return
            unclear.removeAll(near.toSet())
            val sum = FloatArray(own.size)
            for (n in near) for (i in sum.indices) sum[i] += n.own[i]
            g = Group(next, sum, near.size)
            people[next] = Person(next)
            next++
            groups.add(g)
            near.forEach { it.decided(g.voice) }
            version++
        }
        if (g.count >= SURE) groups.firstOrNull { it.voice != g.voice && it.count >= SURE && dot(it.centre, g.centre) >= JOIN && mayJoin(it.voice, g.voice) }?.let { join(it.voice, g.voice) }
        recognise(g.voice)
    }

    private fun mayJoin(a: Int, b: Int): Boolean {
        val p = people.getValue(a)
        val q = people.getValue(b)
        return p.name == null || q.name == null || p.name == q.name
    }

    private fun centre(voice: Int): FloatArray? {
        val mine = groups.filter { it.voice == voice }
        if (mine.isEmpty()) return null
        return FloatArray(mine[0].sum.size) { i -> mine.sumOf { it.sum[i].toDouble() }.toFloat() }.unit()
    }

    /** Is this someone the user named before? */
    private fun recognise(voice: Int) {
        val p = people.getValue(voice)
        if (p.byUser || p.known != null && !p.doubt) return
        val c = centre(voice) ?: return
        if (p.doubt) {
            // more speech settles it: surely this person, or not after all
            val like = known.firstOrNull { it.id == p.known }?.likeness(c) ?: -1f
            if (like >= CERTAIN) p.doubt = false
            else if (like < NOT_KNOWN) { p.doubt = false; p.known = null; p.name = null }
            else return
            version++
            return
        }
        val k = known.maxByOrNull { it.likeness(c) } ?: return
        if (k.likeness(c) < KNOWN) return
        val other = people.values.firstOrNull { it.known == k.id }
        if (other != null) { if (k.likeness(c) >= JOIN) join(other.id, voice); return }
        p.known = k.id
        p.name = k.name
        p.doubt = k.likeness(c) < CERTAIN
        version++
    }

    /** Makes [a] and [b] one voice, which keeps the lower number and the name of whichever has one. */
    private fun join(a: Int, b: Int): Int {
        val keep = people.getValue(minOf(a, b))
        val gone = people.getValue(maxOf(a, b))
        if (keep.name == null && !keep.byUser || gone.byUser && !keep.byUser) { keep.name = gone.name; keep.known = gone.known; keep.byUser = gone.byUser; keep.doubt = gone.doubt }
        groups.forEach { if (it.voice == gone.id) it.voice = keep.id }
        people.remove(gone.id)
        joined[gone.id] = keep.id
        version++
        return keep.id
    }

    // ---- by the user ----

    /** The user says that [from] is the same person as [to]; that person's name stays. */
    @Synchronized fun same(from: Int, to: Int) {
        val a = people[resolve(from)] ?: return
        val b = people[resolve(to)] ?: return
        if (a === b) return
        val name = b.name ?: a.name
        val id = if (b.name != null) b.known else a.known
        people[join(a.id, b.id)]?.let { it.name = name; it.known = id; it.byUser = true; it.doubt = false }
    }

    /** Gives a voice a name (null or blank: takes it away). [knownId]: the saved voice it now belongs to. */
    @Synchronized fun name(id: Int, name: String?, knownId: Long? = null) {
        val p = people[resolve(id)] ?: return
        p.name = name?.trim()?.ifEmpty { null }
        p.known = knownId
        p.byUser = true
        p.doubt = false
        version++
    }

    /** What to save so that this voice is recognised another time. */
    @Synchronized fun printOf(id: Int): FloatArray? = centre(resolve(id))

    /** Saved voices were renamed, added or forgotten. */
    @Synchronized fun setKnown(list: List<KnownVoice>) {
        known = list
        version++
        for (p in people.values) p.known?.let { k -> val v = list.firstOrNull { it.id == k }; if (v == null) { p.known = null; p.byUser = true; p.doubt = false } else p.name = v.name }
    }

    /** A new conversation: numbers start at 1 again, saved voices stay known. */
    @Synchronized fun clear() { groups.clear(); people.clear(); joined.clear(); unclear.clear(); next = 1; version++ }

    companion object {
        /** From this likeness on a print belongs to a voice. */
        const val SAME = 0.45f
        /** From this likeness on two voices are one person. */
        const val JOIN = 0.7f
        /** From this likeness on a voice is a saved one. */
        const val KNOWN = 0.6f
        /** Below this likeness the name of a saved voice is shown with a question mark. */
        const val CERTAIN = 0.7f
        /** A doubtful name is taken away below this. */
        const val NOT_KNOWN = 0.55f
        private const val NEW_AFTER = 3
        private const val SURE = 6
        private const val FORGET_S = 30.0
    }
}
