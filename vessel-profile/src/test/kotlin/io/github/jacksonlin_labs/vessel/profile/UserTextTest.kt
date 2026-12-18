/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import io.github.jacksonlin_labs.vessel.pm.install.PlacementReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * User-visible text for the system space (docs/09 §2, §10; S21): the [SpaceStrings] set is complete
 * in both languages, and no user-visible text anywhere in the product names the platform's technical
 * terms. The scan reads the sources of `vessel-app`, `vessel-profile` and `vessel-pm`: every
 * `L.text(…)`, `L.space(…)` and `SpaceText.t(…)` call's literals, every prose literal of `vessel-pm`
 * (its refusal and limitation lines are shown as written in English), and any `strings.xml`.
 */
class UserTextTest {

    @Test fun every_text_exists_in_both_languages() {
        for ((key, pair) in SpaceStrings.TABLE) {
            val (zh, en) = pair
            assertTrue("$key zh", zh.isNotBlank() && zh.any(::isCjk))
            assertTrue("$key en", en.isNotBlank() && en.none(::isCjk))
            assertEquals("$key placeholders", placeholders(zh), placeholders(en))
        }
        assertTrue("about 40 or more texts per language (docs/09 §10)", SpaceStrings.TABLE.size >= 40)
    }

    @Test fun every_code_reason_and_restriction_has_its_text() {
        for (code in SpaceProtocol.CODES) assertTrue(code, SpaceProtocol.messageKey(code) in SpaceStrings.TABLE)
        for (code in SpaceClient.Code.entries) assertTrue(code.name, code.key in SpaceStrings.TABLE)
        for (reason in PlacementReason.entries) assertTrue(reason.key, reason.key in SpaceStrings.TABLE)
        for (reason in SpaceAvailability.Reason.entries) assertTrue(reason.name, SpaceAvailability.textKey(reason) in SpaceStrings.TABLE)
        assertEquals(SpaceAvailability.textKey(SpaceAvailability.Reason.UNKNOWN), SpaceAvailability.textKey(null))
        // The platform's defaults on a new space (stage A), listed as they are on "About the system space".
        for (r in listOf("no_debugging_features", "no_bluetooth_sharing", "no_install_unknown_sources")) {
            assertTrue(r, SpaceStrings.restriction(r, english = true) != r)
        }
        assertEquals("an unknown restriction is shown as the platform names it", "no_sms", SpaceStrings.restriction("no_sms", english = false))
    }

    @Test fun the_systems_name_appears_only_where_it_is_explained() {
        for ((key, pair) in SpaceStrings.TABLE) {
            val mentions = "工作资料" in pair.first || "work profile" in pair.second.lowercase()
            assertEquals(key, key in SpaceStrings.SYSTEM_TERM_KEYS, mentions)
        }
        // The setup flow says what the system calls the space (docs/09 §2).
        assertTrue("工作资料" in SpaceStrings.get("setup_2_body", english = false))
        assertTrue("work profile" in SpaceStrings.get("setup_2_body", english = true))
    }

    @Test fun formatting_fills_placeholders() {
        assertEquals("应用（3）", SpaceStrings.format("manage_apps", false, 3))
        assertEquals("YouTube is in the system space. You'll also find it in your launcher's Work tab.", SpaceStrings.format("add_done_system", true, "YouTube"))
    }

    @Test fun no_user_visible_text_names_the_platforms_technical_terms() {
        val found = mutableListOf<String>()
        var scanned = 0
        for ((key, pair) in SpaceStrings.TABLE) for (text in pair.toList()) banned(text)?.let { found += "SpaceStrings.$key: $it" }
        for (file in sources("vessel-app") + sources("vessel-profile")) {
            for (text in UserText.callLiterals(file.readText(), CALLS)) { scanned++; banned(text)?.let { found += "${file.name}: $it in \"$text\"" } }
        }
        for (file in sources("vessel-pm")) {
            for (text in UserText.literals(file.readText()).filter { it.any(Char::isWhitespace) }) { scanned++; banned(text)?.let { found += "${file.name}: $it in \"$text\"" } }
        }
        for (file in resources()) banned(file.readText())?.let { found += "${file.path}: $it" }
        assertEquals(emptyList<String>(), found)
        // The product's bilingual text is several hundred literals; a lexer gone wrong would see few.
        assertTrue("scanned $scanned literals", scanned > 500)
    }

    @Test fun keyed_calls_name_existing_texts() {
        val missing = mutableListOf<String>()
        for (file in sources("vessel-app") + sources("vessel-profile")) {
            for (key in UserText.firstLiterals(file.readText(), listOf("SpaceText.t(", "L.space("))) {
                if (key !in SpaceStrings.TABLE) missing += "${file.name}: $key"
            }
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test fun the_scan_catches_what_it_is_meant_to() {
        val sample = """
            val a = L.text("由设备所有者管理", "Managed by the profile owner")
            val b = L.text("${'$'}{if (x) "DPC 设置" else "其他"}说明", "about ${'$'}{count} items")
            Log.i(TAG, "provisioning_complete")   // not user-visible
            val c = L.text(""${'"'}raw "managed profile" text""${'"'}, "x")
        """.trimIndent()
        val texts = UserText.callLiterals(sample, CALLS)
        assertTrue(texts.toString(), texts.any { banned(it) == "profile owner" })
        assertTrue(texts.toString(), texts.any { banned(it) == "dpc" })
        assertTrue(texts.toString(), texts.any { banned(it) == "managed profile" })
        assertTrue("a log tag is not user text", texts.none { "provisioning" in it })
        assertEquals("provisioning", banned("Provisioning failed"))
        assertEquals(null, banned("Device admin will not work in a virtual space."))
    }

    private fun banned(text: String): String? = BANNED.firstNotNullOfOrNull { it.find(text.lowercase())?.value?.replace('-', ' ') }

    private fun placeholders(s: String) = Regex("""\{\d}""").findAll(s).map { it.value }.toSortedSet()

    private fun isCjk(c: Char) = c in '一'..'鿿' || c in '　'..'〿' || c in '＀'..'￯'

    /** Main sources of a sibling module; the test runs with this module as its working directory. */
    private fun sources(module: String): List<File> {
        val root = File("../$module/src/main/kotlin")
        assertTrue(root.absolutePath, root.isDirectory)
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun resources(): List<File> = listOf("vessel-app", "vessel-profile").flatMap { module ->
        File("../$module/src/main/res").takeIf { it.isDirectory }?.walkTopDown()
            ?.filter { it.isFile && it.name == "strings.xml" }?.toList().orEmpty()
    }

    private companion object {
        val CALLS = listOf("L.text(", "SpaceText.t(", "L.space(")
        val BANNED = listOf(
            Regex("""\bdpc\b"""), Regex("""profile[ -]owner"""), Regex("""managed[ -]profile"""), Regex("""provisioning"""),
            Regex("""托管资料"""), Regex("""资料所有者"""), Regex("""设备政策控制器"""),
        )
    }
}

/** A small Kotlin lexer for the text scan: string literals, with `${…}` templates and raw strings. */
internal object UserText {

    /** The literals inside the argument list of every call to one of [calls]. */
    fun callLiterals(source: String, calls: List<String>): List<String> = calls.flatMap { call ->
        occurrences(source, call).flatMap { start -> Lexer(source).also { it.code(start + call.length, ')') }.literals }
    }

    /** Each call's first argument when it is a plain literal (a [SpaceStrings] key). */
    fun firstLiterals(source: String, calls: List<String>): List<String> = calls.flatMap { call ->
        occurrences(source, call).mapNotNull { start ->
            val i = source.indexOfFirst(start + call.length) { !it.isWhitespace() }
            if (i < 0 || source[i] != '"') return@mapNotNull null
            val lexer = Lexer(source)
            lexer.string(i + 1)
            lexer.literals.firstOrNull()
        }
    }

    /** Every literal in [source]. */
    fun literals(source: String): List<String> = Lexer(source).also { it.code(0, '\u0000') }.literals

    private fun occurrences(source: String, call: String): List<Int> = generateSequence(source.indexOf(call)) { source.indexOf(call, it + 1).takeIf { i -> i >= 0 } }
        .takeWhile { it >= 0 }.filter { it == 0 || !(source[it - 1].isLetterOrDigit() || source[it - 1] == '_' || source[it - 1] == '.') }.toList()

    private inline fun String.indexOfFirst(from: Int, predicate: (Char) -> Boolean): Int {
        for (i in from until length) if (predicate(this[i])) return i
        return -1
    }

    private class Lexer(val s: String) {
        val literals = mutableListOf<String>()

        /** Code from [start] up to its unmatched [close]; returns the index after it. */
        fun code(start: Int, close: Char): Int {
            var i = start
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    s.startsWith("\"\"\"", i) -> i = raw(i + 3)
                    c == '"' -> i = string(i + 1)
                    c == '\'' -> i = s.indexOf('\'', if (s.getOrNull(i + 1) == '\\') i + 3 else i + 2).let { if (it < 0) s.length else it + 1 }
                    s.startsWith("//", i) -> i = s.indexOf('\n', i).let { if (it < 0) s.length else it }
                    s.startsWith("/*", i) -> i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 }
                    c == '(' || c == '{' || c == '[' -> { depth++; i++ }
                    c == ')' || c == '}' || c == ']' -> { if (depth == 0 && c == close) return i + 1; depth--; i++ }
                    else -> i++
                }
            }
            return i
        }

        fun string(start: Int): Int {
            val b = StringBuilder()
            var i = start
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\\' -> { b.append(s.getOrNull(i + 1) ?: ' '); i += 2 }
                    c == '"' -> { literals += b.toString(); return i + 1 }
                    s.startsWith("\${", i) -> { b.append(' '); i = code(i + 2, '}') }
                    else -> { b.append(c); i++ }
                }
            }
            return i
        }

        private fun raw(start: Int): Int {
            val b = StringBuilder()
            var i = start
            while (i < s.length) {
                when {
                    s.startsWith("\"\"\"", i) -> { literals += b.toString(); return i + 3 }
                    s.startsWith("\${", i) -> { b.append(' '); i = code(i + 2, '}') }
                    else -> { b.append(s[i]); i++ }
                }
            }
            return i
        }
    }
}
