package com.offlinetranscriber.live

/**
 * A person in the register, with up to [MAX_PRINTS] voiceprints from different occasions (another microphone, a cold).
 * [named]: the user gave the name; otherwise the app kept the voice by itself and [name] is a label such as "Voice 7".
 * [not]: prints that were taken for this person and were somebody else.
 */
class KnownVoice(val id: Long, val name: String, val prints: List<FloatArray>, val named: Boolean = true, val not: List<FloatArray> = emptyList(),
                 val about: About = About()) {
    /** [conversations]: in how many it was heard, the last time at [heardAt] in the text called [heardIn]. */
    data class About(val seconds: Int = 0, val conversations: Int = 0, val firstAt: Long = 0, val heardAt: Long = 0, val heardIn: String? = null)

    /** How much [print] is like this person; -1 when it is more like somebody who was mistaken for them. */
    fun likeness(print: FloatArray): Float {
        val like = prints.maxOfOrNull { dot(it, print) } ?: return -1f
        return if (not.any { dot(it, print) >= like }) -1f else like
    }

    fun with(prints: List<FloatArray> = this.prints, name: String = this.name, named: Boolean = this.named, not: List<FloatArray> = this.not, about: About = this.about) =
        KnownVoice(id, name, prints, named, not, about)

    /** With one more print; the two that are most alike become one when there are too many or they are nearly the same. */
    fun learn(print: FloatArray): KnownVoice = with(joinAlike(prints + print), not = not.filter { dot(it, print) < SAME_SOUND })

    /** [print] was taken for this person and is somebody else. */
    fun unlearn(print: FloatArray): KnownVoice = with(prints.filter { dot(it, print) < SAME_SOUND }.ifEmpty { prints }, not = joinAlike(not + print))

    companion object {
        const val MAX_PRINTS = 6
        private const val SAME_SOUND = 0.9f

        fun joinAlike(all: List<FloatArray>): List<FloatArray> {
            val l = all.toMutableList()
            while (l.size > 1) {
                var a = 0; var b = 1; var best = -2f
                for (i in l.indices) for (j in i + 1 until l.size) { val d = dot(l[i], l[j]); if (d > best) { best = d; a = i; b = j } }
                if (l.size <= MAX_PRINTS && best <= 0.8f) break
                val y = l.removeAt(b)
                val x = l.removeAt(a)
                l.add(FloatArray(x.size) { x[it] + y[it] }.unit())
            }
            return l
        }
    }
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
        /** The user said that two voices are this person, so more than one group can be. */
        var several = false
        /** Not to be kept in the register: the user removed it there or said so. */
        var notKept = false
        /** Seconds of speech that the register has learned from, and whether it counted this conversation. */
        var learned = 0f
        var counted = false
        /** [name] is a label of the app, not a person's name. */
        fun unnamed(all: List<KnownVoice>) = name == null || known != null && all.any { it.id == known && !it.named }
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
        return p.unnamed(known) || q.unnamed(known) || p.name == q.name
    }

    private fun centre(voice: Int): FloatArray? {
        val mine = groups.filter { it.voice == voice }
        if (mine.isEmpty()) return null
        return FloatArray(mine[0].sum.size) { i -> mine.sumOf { it.sum[i].toDouble() }.toFloat() }.unit()
    }

    /** Is this someone in the register? */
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
        if (other != null) { if (k.likeness(c) >= JOIN && mayJoin(other.id, voice)) join(other.id, voice); return }
        p.known = k.id
        p.name = k.name
        p.doubt = k.likeness(c) < CERTAIN
        version++
    }

    /**
     * The whole conversation was looked at again: [found] are its voices, and [heardAs] says for each of them for how many
     * seconds it was shown as which voice. Numbers and names stay with the voice that had them most. A voice that the second look
     * did not find goes to whoever said its words, except the ones in [fresh] and those that the user named. Returns the
     * number of each group.
     */
    @Synchronized fun regroup(found: List<SecondLook.Group>, heardAs: List<Map<Int, Float>>, fresh: Set<Int>): IntArray {
        val out = IntArray(found.size) { -1 }
        val taken = HashSet<Int>()
        val votes = heardAs.flatMapIndexed { g, m -> m.entries.filter { it.key in people }.map { Triple(g, it.key, it.value) } }.sortedByDescending { it.third }
        for ((g, id, _) in votes) if (out[g] < 0 && (taken.add(id) || people.getValue(id).several)) out[g] = id
        for (g in found.indices) if (out[g] < 0) { out[g] = next; people[next] = Person(next); taken.add(next); next++ }
        val stay = people.values.filter { it.id !in taken && (it.byUser && it.name != null || it.id in fresh) }.map { it.id }
        val kept = groups.filter { it.voice in stay }
        for (p in people.values.toList()) if (p.id !in taken && p.id !in stay) {
            people.remove(p.id)
            heardAs.indices.maxByOrNull { heardAs[it][p.id] ?: 0f }?.let { joined[p.id] = out[it] }
        }
        groups.clear()
        groups.addAll(kept)
        found.forEachIndexed { g, f -> val n = maxOf(SURE, (f.seconds / 0.75f).toInt()); groups.add(Group(out[g], FloatArray(f.centre.size) { f.centre[it] * n }, n)) }
        unclear.clear()
        recogniseAll(out.toSet())
        version++
        return out
    }

    /** Gives [voices] their names anew, the surest first, so nobody is there twice. */
    private fun recogniseAll(voices: Set<Int>) {
        val open = people.values.filter { it.id in voices && !it.byUser }
        val before = open.associate { it.id to it.known }
        for (p in open) { p.name = null; p.known = null; p.doubt = false }
        val used = people.values.mapNotNullTo(HashSet()) { it.known }
        open.flatMap { p -> centre(p.id)?.let { c -> known.map { k -> Triple(p, k, k.likeness(c)) } }.orEmpty() }.filter { it.third >= NOT_KNOWN }.sortedByDescending { it.third }.forEach { (p, k, like) ->
            if (p.known != null || !used.add(k.id)) return@forEach
            p.known = k.id
            // a voice that this conversation itself brought into the register keeps its number
            if (k.named || k.id !in own) p.name = k.name
            p.doubt = like < CERTAIN
        }
        // what the register learned from a voice that now is somebody else counts anew
        for (p in open) if (p.known != before[p.id]) { p.learned = 0f; p.counted = false }
    }
    /** Entries of the register that were made from this conversation. */
    private val own = HashSet<Long>()

    /** Makes [a] and [b] one voice, which keeps the lower number and the name of whichever has one. */
    private fun join(a: Int, b: Int): Int {
        val keep = people.getValue(minOf(a, b))
        val gone = people.getValue(maxOf(a, b))
        if (keep.unnamed(known) && !keep.byUser && gone.name != null || gone.byUser && !keep.byUser) { keep.name = gone.name; keep.known = gone.known; keep.byUser = gone.byUser; keep.doubt = gone.doubt; keep.learned = gone.learned; keep.counted = gone.counted }
        keep.several = keep.several || gone.several
        keep.notKept = keep.notKept || gone.notKept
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
        val first = if (b.unnamed(known) && !a.unnamed(known)) a else b
        val name = first.name ?: a.name ?: b.name
        val id = first.known ?: a.known ?: b.known
        people[join(a.id, b.id)]?.let { it.name = name; it.known = id; it.byUser = true; it.doubt = false; it.several = true }
    }

    /** Gives a voice a name (null or blank: takes it away). [knownId]: the saved voice it now belongs to. */
    @Synchronized fun name(id: Int, name: String?, knownId: Long? = null, keep: Boolean = true) {
        val p = people[resolve(id)] ?: return
        p.notKept = !keep
        p.name = name?.trim()?.ifEmpty { null }
        p.known = knownId
        p.byUser = true
        p.doubt = false
        // the register has just learned this voice
        if (knownId != null) { p.learned = groups.filter { it.voice == p.id }.sumOf { it.count } * 0.75f; p.counted = true }
        version++
    }

    @Synchronized fun isOwn(id: Int) = people[resolve(id)]?.known in own
    @Synchronized fun hasLabelOnly(id: Int) = people[resolve(id)]?.let { it.unnamed(known) } != false
    @Synchronized fun namedByUser(id: Int) = people[resolve(id)]?.let { it.byUser && it.name != null } == true
    /** The register counted this conversation for this voice already. */
    @Synchronized fun counted(id: Int) = people[resolve(id)]?.counted == true
    /** Seconds of speech that the register has not learned from. */
    @Synchronized fun untaught(id: Int): Float = resolve(id).let { v -> (groups.filter { it.voice == v }.sumOf { it.count } * 0.75f - (people[v]?.learned ?: 0f)).coerceAtLeast(0f) }

    /** In the register [from] became part of [to]. */
    @Synchronized fun moved(from: Long, to: Long) { if (from != to) for (p in people.values) if (p.known == from) p.known = to }

    /** What to save so that this voice is recognised another time. */
    @Synchronized fun printOf(id: Int): FloatArray? = centre(resolve(id))

    /** Something the register can learn. [print] belongs to the voice [known] or, when null, to somebody new. [seconds]: of speech since the last time. */
    class Lesson(val voice: Int, val known: Long?, val print: FloatArray, val seconds: Float, val newConversation: Boolean) {
        /** False: this person was heard, but too shortly to learn from. */
        val enough get() = seconds >= LEARN_S
    }

    /** What this conversation can teach the register now. Doubtful voices and short ones are left out. */
    @Synchronized fun lessons(keepNew: Boolean): List<Lesson> = people.values.mapNotNull { p ->
        val n = groups.filter { it.voice == p.id }.sumOf { it.count } * 0.75f
        val k = p.known?.let { id -> known.firstOrNull { it.id == id } }
        val c = centre(p.id) ?: return@mapNotNull null
        val fresh = n - p.learned
        when {
            p.notKept || p.doubt || fresh < (if (k != null && !p.counted) HEARD_S else LEARN_S) -> null
            k != null -> if (p.byUser || k.likeness(c) >= CERTAIN) Lesson(p.id, k.id, c, fresh, !p.counted) else null
            keepNew && n >= KEEP_S && p.name == null -> Lesson(p.id, null, c, fresh, true)
            else -> null
        }
    }

    /** The register learned [l] and saved it under [id]. */
    @Synchronized fun learned(l: Lesson, id: Long) {
        val p = people[resolve(l.voice)] ?: return
        if (l.enough) p.learned += l.seconds
        p.counted = true
        if (l.known == null) { p.known = id; own.add(id) }
    }

    /** The register changed: somebody was renamed, added or removed. */
    @Synchronized fun setKnown(list: List<KnownVoice>) {
        known = list
        version++
        for (p in people.values) p.known?.let { k ->
            val v = list.firstOrNull { it.id == k }
            if (v == null) { p.known = null; p.byUser = true; p.doubt = false; p.notKept = true } else if (v.named || p.name != null) p.name = v.name
        }
    }

    /** A new conversation: numbers start at 1 again, the register stays known. */
    @Synchronized fun clear() { groups.clear(); people.clear(); joined.clear(); unclear.clear(); own.clear(); next = 1; version++ }

    companion object {
        /** From this likeness on a print belongs to a voice. */
        const val SAME = 0.45f
        /** The same person without a doubt. Different people stayed under 0.58 in all measurements. */
        const val SURELY_SAME = 0.8f
        /** From this likeness on two voices are one person. */
        const val JOIN = 0.7f
        /** From this likeness on a voice is a saved one. */
        const val KNOWN = 0.6f
        /** Below this likeness the name of a saved voice is shown with a question mark. */
        const val CERTAIN = 0.7f
        /** A doubtful name is taken away below this. */
        const val NOT_KNOWN = 0.55f
        /** A voice without a name is kept in the register after this many seconds of speech. */
        const val KEEP_S = 20f
        private const val LEARN_S = 10f
        private const val HEARD_S = 4f
        private const val NEW_AFTER = 3
        private const val SURE = 6
        private const val FORGET_S = 30.0
    }
}
