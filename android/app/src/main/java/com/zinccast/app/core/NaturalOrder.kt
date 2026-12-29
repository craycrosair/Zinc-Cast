package com.zinccast.app.core

/** Text order in which numbers count as numbers: "Episode 2" comes before "Episode 10". Pure. */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (isDigit(a[i]) && isDigit(b[j])) {
                val endA = end(a, i)
                val endB = end(b, j)
                // Without leading zeros the longer number is the greater one, however long.
                val startA = (i until endA).firstOrNull { a[it] != '0' } ?: endA
                val startB = (j until endB).firstOrNull { b[it] != '0' } ?: endB
                val byLength = (endA - startA).compareTo(endB - startB)
                if (byLength != 0) return byLength
                for (k in 0 until endA - startA) {
                    val c = a[startA + k].compareTo(b[startB + k])
                    if (c != 0) return c
                }
                i = endA
                j = endB
            } else {
                val c = a[i].compareTo(b[j])
                if (c != 0) return c
                i++
                j++
            }
        }
        val rest = (a.length - i).compareTo(b.length - j)
        // "01" and "1" are the same number; keep an order all the same.
        return if (rest != 0) rest else a.compareTo(b)
    }

    private fun isDigit(c: Char) = c in '0'..'9'

    private fun end(s: String, from: Int): Int {
        var k = from
        while (k < s.length && isDigit(s[k])) k++
        return k
    }
}
