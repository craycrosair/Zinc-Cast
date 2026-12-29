package com.zinccast.app.core

/** TV names as people say them; lists that have to tell two TVs apart show the full one. Pure. */
object TvNames {
    private val MAKER = Regex("^\\[([^\\]]{1,20})]\\s*")
    private val BRACKETS = Regex("\\s*[(\\[][^)\\]]*[)\\]]\\s*$")
    /** "NANO79TND", "UE55MU6179", "43PUS7304/12": capitals and digits mixed. */
    private val MODEL = Regex("(?=.*\\d)(?=.*[A-Z])[A-Z0-9][A-Z0-9/\\-_.]{4,}")

    /** "[LG] webOS TV NANO79TND" is "LG webOS TV"; a name somebody gave stays as it is. */
    fun short(name: String): String {
        val full = name.trim()
        val plain = BRACKETS.replace(MAKER.replace(full) { it.groupValues[1] + " " }, "").trim()
        val words = plain.split(' ').filter { it.isNotEmpty() }
        val kept = words.filterIndexed { i, w -> i == 0 || !MODEL.matches(w) }
        // Something has to be left that says what it is.
        return (if (kept.size >= 2) kept else words).joinToString(" ").ifEmpty { full }
    }
}
