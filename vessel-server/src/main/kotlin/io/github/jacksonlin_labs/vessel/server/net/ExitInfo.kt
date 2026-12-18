/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Public address lookup stays inside the exit tunnel, including target name resolution. */
object ExitInfo {
    data class Info(val ip: String, val countryCode: String?, val region: String?, val city: String?)

    fun fetch(scheme: Scheme, host: String, port: Int, timeoutMs: Int): Info? {
        val primary = request(scheme, host, port, timeoutMs, "ipinfo.io", "/json")?.let(::parseIpinfo)
        return primary ?: request(scheme, host, port, timeoutMs, "one.one.one.one", "/cdn-cgi/trace")?.let(::parseTrace)
    }

    private fun request(scheme: Scheme, host: String, port: Int, timeoutMs: Int, target: String, path: String): String? = try {
        EgressConnector.connect(scheme, host, port, Target(target, 443), timeoutMs).use { socket ->
            (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(socket, target, 443, true).use { wrapped ->
                val tls = wrapped as SSLSocket
                tls.soTimeout = timeoutMs
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                tls.getOutputStream().apply {
                    write(("GET $path HTTP/1.0\r\nHost: $target\r\nAccept: application/json\r\n" +
                        "User-Agent: Vessel\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val input = tls.getInputStream()
                val response = ByteArray(65537)
                var size = 0
                while (size < response.size) {
                    val read = input.read(response, size, response.size - size)
                    if (read < 0) break
                    size += read
                }
                if (size > 65536) null else bodyOf(String(response, 0, size, Charsets.UTF_8))
            }
        }
    } catch (_: Exception) {
        null
    }

    internal fun bodyOf(response: String): String? {
        val headersEnd = response.indexOf("\r\n\r\n")
        if (headersEnd < 0) return null
        val status = response.substringBefore("\r\n")
        if (!Regex("HTTP/1\\.[0-9] 200(?: [^\\r\\n]*)?").matches(status)) return null
        return response.substring(headersEnd + 4)
    }

    internal fun parseIpinfo(body: String): Info? {
        val fields = flatStrings(body) ?: return null
        val ip = fields["ip"]?.takeIf(::literal) ?: return null
        return Info(ip, fields["country"].nonBlank(), fields["region"].nonBlank(), fields["city"].nonBlank())
    }

    internal fun parseTrace(body: String): Info? {
        val fields = body.lineSequence().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=').trim() }
        val ip = fields["ip"]?.takeIf(::literal) ?: return null
        return Info(ip, fields["loc"].nonBlank(), null, null)
    }

    fun describe(info: Info, locale: Locale): String {
        val country = info.countryCode.nonBlank()?.let { code ->
            when (val name = Locale("", code).getDisplayCountry(locale).ifBlank { code }) {
                "中国香港特别行政区", "中國香港特別行政區" -> "香港"
                "Hong Kong SAR China" -> "Hong Kong"
                else -> name
            }
        }
        // ipinfo names cities in English: "Singapore" under 新加坡 is no extra information.
        val english = info.countryCode.nonBlank()?.let { Locale("", it).getDisplayCountry(Locale.ENGLISH) }
        val city = info.city.nonBlank()?.takeUnless { it.equals(country, ignoreCase = true) || it.equals(english, ignoreCase = true) || english?.startsWith(it) == true }
        return listOfNotNull("IP ${info.ip}", country, city).joinToString(" · ")
    }

    private fun String?.nonBlank(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    private fun literal(ip: String): Boolean {
        if (ip.isEmpty() || ip.length > 45 || ip.any { it !in "0123456789abcdefABCDEF.:" }) return false
        fun ipv4(text: String): Boolean = text.split('.').let { parts ->
            parts.size == 4 && parts.all { part ->
                part.length in 1..3 && part.all { it in '0'..'9' } && part.toInt() <= 255
            }
        }
        if (':' !in ip) return ipv4(ip)
        val expanded = if ('.' in ip) {
            val colon = ip.lastIndexOf(':')
            if (!ipv4(ip.substring(colon + 1))) return false
            ip.substring(0, colon + 1) + "0:0"
        } else ip
        val halves = expanded.split("::")
        if (halves.size > 2) return false
        val words = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
        if (words.any { it.length !in 1..4 || it.any { c -> c !in "0123456789abcdefABCDEF" } }) return false
        return if (halves.size == 2) words.size < 8 else words.size == 8
    }

    /** Parse flat fields without Android's JSON stubs, preserving escaped string boundaries. */
    private fun flatStrings(body: String): Map<String, String>? {
        var at = 0
        fun whitespace() { while (at < body.length && body[at] in " \t\r\n") at++ }
        fun consume(c: Char): Boolean {
            whitespace()
            if (at >= body.length || body[at] != c) return false
            at++
            return true
        }
        fun string(): String? {
            if (!consume('"')) return null
            val value = StringBuilder()
            while (at < body.length) {
                val c = body[at++]
                when {
                    c == '"' -> return value.toString()
                    c == '\\' -> {
                        if (at >= body.length) return null
                        value.append(when (body[at++]) {
                            '"' -> '"'
                            '\\' -> '\\'
                            '/' -> '/'
                            'b' -> '\b'
                            'f' -> '\u000c'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'u' -> {
                                if (at + 4 > body.length) return null
                                val code = body.substring(at, at + 4).takeIf { hex -> hex.all { it in "0123456789abcdefABCDEF" } }
                                    ?.toInt(16) ?: return null
                                at += 4
                                code.toChar()
                            }
                            else -> return null
                        })
                    }
                    c < ' ' -> return null
                    else -> value.append(c)
                }
            }
            return null
        }
        if (!consume('{')) return null
        val fields = mutableMapOf<String, String>()
        if (!consume('}')) {
            do {
                val key = string() ?: return null
                if (!consume(':')) return null
                whitespace()
                if (at < body.length && body[at] == '"') {
                    fields[key] = string() ?: return null
                } else {
                    val start = at
                    while (at < body.length && body[at] != ',' && body[at] != '}') at++
                    val value = body.substring(start, at).trim()
                    if (value !in listOf("null", "true", "false") &&
                        !Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?").matches(value)) return null
                    fields.remove(key)
                }
            } while (consume(','))
            if (!consume('}')) return null
        }
        whitespace()
        return fields.takeIf { at == body.length }
    }
}
