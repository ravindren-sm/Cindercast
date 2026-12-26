package io.github.ravindren_sm.cindercast.data

import java.text.Normalizer
import kotlin.math.abs

/**
 * Finds names that sound or look like what was typed: other punctuation ("spiderman", "Spider-Man"), other spellings of
 * Indian names ("chota", "chhota"), and small typing mistakes. Lower scores are closer; null is no match.
 * One instance serves one query and is not for several threads. Plain Kotlin, tested without Android.
 */
class NameMatch(query: String) {
    private val words = split(plain(SearchRanking.normalize(query))).map(::fold).filter { it.isNotEmpty() }
    private val joined = words.joinToString("")
    /** How each word met so far compares with each typed word: names share most of their words. */
    private val seen = HashMap<String, IntArray>()
    val usable: Boolean get() = joined.length >= 3

    /** [closeOnly]: only the same letters in the same order (punctuation, spaces and spelling variants ignored). */
    fun score(nameKey: String, closeOnly: Boolean = false): Int? {
        val nameWords = split(plain(nameKey)).map(::fold).filter { it.isNotEmpty() }
        val name = nameWords.joinToString("")
        val extra = (name.length - joined.length).coerceIn(0, 40)
        // Short text must end where a word of the name ends: "walle" is WALL-E, not the start of "Valley".
        fun ends(at: Int): Boolean { if (joined.length >= 6) return true; var n = 0; for (w in nameWords) { n += w.length; if (n >= at) return n == at }; return false }
        if (name.startsWith(joined) && ends(joined.length)) return extra
        // Inside a longer name, but only from the start of a word: "bluey" is not in "Double You".
        var at = 0
        if (joined.length >= 4) for (w in nameWords) { if (at > 0 && name.startsWith(joined, at) && ends(at + joined.length)) return INSIDE + extra; at += w.length }
        if (closeOnly || joined.length < 4) return null
        // Every typed word close to some word of the name.
        var sum = 0
        for (i in words.indices) {
            val best = nameWords.minOfOrNull { w -> seen.getOrPut(w) { IntArray(words.size) { k -> distance(words[k], w) } }[i] } ?: return null
            if (best > allowed(words[i].length)) { sum = -1; break }
            sum += best
        }
        if (sum >= 0) return LOOSE + 20 * sum + extra
        // The whole text with a few mistakes, however it is cut into words.
        val most = joined.length / 7
        if (most > 0 && joined[0] == name.firstOrNull()) {
            val d = distance(joined, name.take(joined.length + most), most)
            if (d <= most) return 300 + 20 * d + extra
        }
        return null
    }

    private fun allowed(length: Int) = when { length < 4 -> 0; length < 8 -> 1; else -> 2 }
    private fun distance(typed: String, word: String): Int = distance(typed, word, allowed(typed.length))

    internal companion object {
        /** Scores below this: the name starts with what was typed. */
        const val INSIDE = 100
        /** Scores below this: the same letters, at the start or at a later word; from here on there are mistakes. */
        const val LOOSE = 200
        private val MARKS = Regex("\\p{M}+")
        private fun plain(text: String): String = if (text.all { it.code < 128 }) text else MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")

        private fun split(text: String): List<String> {
            val out = ArrayList<String>(6); val w = StringBuilder()
            for (c in text) if (c.isLetterOrDigit()) w.append(c) else if (c != '\'' && c != '’' && w.isNotEmpty()) { out += w.toString(); w.setLength(0) }
            if (w.isNotEmpty()) out += w.toString()
            return out
        }

        /** One spelling for sounds that are written several ways: aa/a, ee/i, oo/u, w/v, ph/f, chh/ch/c, bh/b, doubled letters. */
        internal fun fold(word: String): String {
            val out = StringBuilder(word.length)
            for (i in word.indices) {
                val c = word[i]; val before = if (i > 0) word[i - 1] else ' '
                when {
                    c == 'h' && before == 'p' -> out.setCharAt(out.length - 1, 'f')
                    c == 'h' && before in "ckgtdbjh" -> Unit
                    c == 'e' && before == 'e' && out.isNotEmpty() -> out.setCharAt(out.length - 1, 'i')
                    c == 'o' && before == 'o' && out.isNotEmpty() -> out.setCharAt(out.length - 1, 'u')
                    else -> { val f = when (c) { 'w' -> 'v'; 'q' -> 'k'; else -> c }; if (out.isEmpty() || out.last() != f || f.isDigit()) out.append(f) }
                }
            }
            return out.toString()
        }

        /** Edits (insert, delete, replace, swap of neighbours) between [a] and [b], or [most] + 1 once it is clear there are more. */
        internal fun distance(a: String, b: String, most: Int): Int {
            if (a == b) return 0
            if (most == 0 || abs(a.length - b.length) > most) return most + 1
            var two = IntArray(b.length + 1); var one = IntArray(b.length + 1) { it }; var now = IntArray(b.length + 1)
            for (i in 1..a.length) {
                now[0] = i; var least = i
                for (j in 1..b.length) {
                    var v = minOf(one[j] + 1, now[j - 1] + 1, one[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, two[j - 2] + 1)
                    now[j] = v; if (v < least) least = v
                }
                if (least > most) return most + 1
                val t = two; two = one; one = now; now = t
            }
            return minOf(one[b.length], most + 1)
        }
    }
}
