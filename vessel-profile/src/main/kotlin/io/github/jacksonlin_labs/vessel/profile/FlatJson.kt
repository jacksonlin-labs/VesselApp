/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

/**
 * A flat JSON object of strings, integers, booleans and nulls — all `system-space.json` holds
 * (docs/09 §9). Framework-free so the state file's format is JVM-tested (the platform's `org.json`
 * is a stub off-device). Nested values are rejected rather than half-read.
 */
internal object FlatJson {

    fun encode(values: Map<String, Any?>): String = values.entries.joinToString(",", "{", "}") { (key, value) ->
        quote(key) + ":" + when (value) {
            null -> "null"
            is String -> quote(value)
            is Boolean, is Int, is Long -> value.toString()
            else -> throw IllegalArgumentException("unsupported value for $key")
        }
    }

    /** The object's members (numbers as Long), or null if [text] is not a flat JSON object. */
    fun decode(text: String): Map<String, Any?>? = runCatching { Reader(text).obj() }.getOrNull()

    private fun quote(s: String) = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private class Reader(val s: String) {
        var i = 0

        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            expect('{')
            if (peek() == '}') { i++; return end(out) }
            while (true) {
                val key = string()
                expect(':')
                out[key] = value()
                when (next()) { ',' -> continue; '}' -> return end(out); else -> error("expected , or }") }
            }
        }

        private fun end(out: Map<String, Any?>): Map<String, Any?> { require(peek() == null) { "trailing data" }; return out }

        private fun value(): Any? = when (val c = peek()) {
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c != null && (c == '-' || c.isDigit())) number() else error("unsupported value")
        }

        private fun word(w: String, v: Any?): Any? { require(s.startsWith(w, i)) { "bad literal" }; i += w.length; return v }

        private fun number(): Long {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && s[i].isDigit()) i++
            return s.substring(start, i).toLong()
        }

        private fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (true) {
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> when (val e = s[i++]) {
                        'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000c')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(e)
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun peek(): Char? { while (i < s.length && s[i].isWhitespace()) i++; return s.getOrNull(i) }
        private fun next(): Char? = peek()?.also { i++ }
        private fun expect(c: Char) = require(next() == c) { "expected $c" }
    }
}
