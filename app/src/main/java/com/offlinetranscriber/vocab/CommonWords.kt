package com.offlinetranscriber.vocab

/**
 * Ordinary words per language. A fuzzy or case-only match on one of these is treated with suspicion:
 * the word "apple" should not silently become the company "Apple". The guard looks at the language that is
 * spoken, because the name "Onur" is an ordinary word in Turkish but not in English.
 *
 * The lists hold the most frequent words that a dictionary knows in lower case (docs/TESTING.md says how they were made).
 */
object CommonWords {
    private val LANGUAGES = linkedMapOf("en" to "English", "nl" to "Dutch", "fr" to "French", "de" to "German", "tr" to "Turkish", "es" to "Spanish")
    private const val NAMES = "names"
    private val loaded = HashMap<String, Set<String>>()

    /** Ordinary English words that are also well-known names of companies and products. */
    private val NAMES_TOO = """
        apple apples amazon shell visa target gap oracle mercury jaguar puma dove orange windows office word
        excel teams slack zoom chrome edge safari android fire kindle echo ring nest bird square stripe
        sharp canon delta united frontier spirit discovery genesis eclipse phoenix atlas titan
    """.trim().split(Regex("""\s+""")).toHashSet()

    private fun code(language: String?) = language?.substringBefore('-')?.substringBefore('_')?.lowercase()

    private fun words(code: String): Set<String>? = synchronized(loaded) {
        if (code !in LANGUAGES && code != NAMES) return null
        loaded.getOrPut(code) {
            CommonWords::class.java.getResourceAsStream("/words/$code.txt")?.bufferedReader()?.useLines { l -> l.filterTo(HashSet(50_000)) { it.isNotEmpty() } }.orEmpty()
        }
    }

    /** Is there a word list for [language]? Without one nothing can be said about a word. */
    fun knows(language: String?) = code(language) in LANGUAGES

    /** [language]: what is being spoken; not known or without a list = English. */
    fun isCommon(word: String, language: String? = null): Boolean {
        val c = code(language)?.takeIf { it in LANGUAGES } ?: "en"
        val w = lower(word, c)
        return w in words(c).orEmpty() || c == "en" && w in NAMES_TOO
    }

    // Turkish I and İ are two letters
    private fun lower(s: String, code: String) = (if (code == "tr") s.replace('I', 'ı').replace('İ', 'i') else s).lowercase().replace("ß", "ss")

    /** A name or foreign word that people use often, so it is not a misspelling of something else. */
    fun isKnownName(word: String): Boolean = word.lowercase() in words(NAMES).orEmpty()

    /** The names of the languages in which every word of [phrase] is an ordinary word. */
    fun ordinaryIn(phrase: String): List<String> {
        val parts = Regex("""[\p{L}\p{N}]+""").findAll(phrase).map { it.value }.toList()
        if (parts.isEmpty()) return emptyList()
        return LANGUAGES.filterKeys { c -> parts.all { isCommon(it, c) } }.values.toList()
    }
}
