package io.github.ravindren_sm.openstream.provider

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Reads the objects of the first list of objects in a JSON answer one at a time, so an answer of any length needs memory for
 * one entry only. Works for {"js":[{...},...]} and {"js":{"data":[{...},...]}}; everything outside that list is skipped.
 */
internal object JsonObjectStream {
    /** Calls [onObject] with each entry's text. Returns true when the list was read to its end, false when the input stopped early. */
    fun read(input: InputStream, onObject: (String) -> Unit): Boolean {
        val buffer = ByteArray(16 * 1024)
        val entry = ByteArrayOutputStream(4096)
        var inString = false; var escaped = false
        var listJustOpened = false      // a '[' was the last thing seen: an object next means this is the list
        var inList = false
        var depth = 0                   // braces and brackets open inside the current entry
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return false
            for (i in 0 until n) {
                val b = buffer[i]; val c = b.toInt().toChar()
                if (depth > 0) entry.write(b.toInt())
                if (inString) {
                    when { escaped -> escaped = false; c == '\\' -> escaped = true; c == '"' -> inString = false }
                    continue
                }
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue
                when {
                    c == '"' -> inString = true
                    depth > 0 -> when (c) {
                        '{', '[' -> depth++
                        '}', ']' -> if (--depth == 0) { onObject(entry.toString("UTF-8")); entry.reset() }
                    }
                    inList -> when (c) { '{' -> { depth = 1; entry.write(b.toInt()) }; ']' -> return true }
                    listJustOpened && c == '{' -> { inList = true; depth = 1; entry.write(b.toInt()) }
                }
                listJustOpened = !inList && c == '['
            }
        }
    }
}
