/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ExitInfoTest {
    @Test fun ipinfo_reads_flat_fields_with_spaces_and_newlines() {
        assertEquals(ExitInfo.Info("1.2.3.4", "JP", "Tokyo", "Tokyo"), ExitInfo.parseIpinfo("""
            {
              "ip" : "1.2.3.4",
              "country": "JP", "region": "Tokyo", "city": "Tokyo",
              "anycast": true, "postal": null
            }
        """.trimIndent()))
        assertEquals(ExitInfo.Info("2001:db8::1", null, null, null),
            ExitInfo.parseIpinfo("""{"ip":"2001:db8::1", "city":"  "}"""))
    }

    @Test fun ipinfo_requires_a_literal_ip() {
        for (body in listOf("{}", """{"country":"JP"}""", """{"ip":null}""", """{"ip":123}""")) {
            assertNull(body, ExitInfo.parseIpinfo(body))
        }
        for (ip in listOf("", "ipinfo.io", "deadbeef", "1.2.3", "256.1.2.3", "1.2.3.4:443", "1:2", ":::1", "2001:db8::g", "::1%lo0")) {
            assertNull(ip, ExitInfo.parseIpinfo("""{"ip":"$ip"}"""))
        }
        for (ip in listOf("::1", "2001:db8:0:0:0:0:0:1", "::ffff:192.0.2.1")) {
            assertEquals(ip, ExitInfo.parseIpinfo("""{"ip":"$ip"}""")?.ip)
        }
    }

    @Test fun ipinfo_preserves_escaped_quotes_and_unicode_without_reading_fake_fields() {
        val body = """{"org":"text \"ip\":\"8.8.8.8\"", "ip":"1.2.3.4", "city":"A \"quoted\" city", "region":"\u6771\u4eac"}"""
        assertEquals(ExitInfo.Info("1.2.3.4", null, "東京", "A \"quoted\" city"), ExitInfo.parseIpinfo(body))
        assertNull(ExitInfo.parseIpinfo("""{"org":"\"ip\":\"8.8.8.8\""}"""))
        for (malformed in listOf("""{"ip":"1.2.3.4""", """{"ip":"1.2.3.4",}""", """{"ip":"1.2.3.4","city":"\q"}""",
            """{"ip":"1.2.3.4","city":"\uZZZZ"}""", """{"ip":"1.2.3.4"} garbage""")) {
            assertNull(malformed, ExitInfo.parseIpinfo(malformed))
        }
    }

    @Test fun trace_reads_ip_and_country_and_requires_a_literal_ip() {
        assertEquals(ExitInfo.Info("1.2.3.4", "HK", null, null),
            ExitInfo.parseTrace("fl=123\r\nip=1.2.3.4\r\nloc=HK\r\ntls=TLSv1.3\r\n"))
        assertEquals(ExitInfo.Info("2001:db8::2", null, null, null), ExitInfo.parseTrace("ip=2001:db8::2\n"))
        assertNull(ExitInfo.parseTrace("loc=JP\n"))
        assertNull(ExitInfo.parseTrace("ip=example.com\nloc=JP\n"))
    }

    @Test fun body_requires_http_1x_status_200_and_complete_headers() {
        for (version in listOf("1.0", "1.1")) {
            assertEquals("{\"ip\":\"1.2.3.4\"}", ExitInfo.bodyOf("HTTP/$version 200 OK\r\nContent-Type: application/json\r\n\r\n{\"ip\":\"1.2.3.4\"}"))
        }
        assertEquals("", ExitInfo.bodyOf("HTTP/1.0 200\r\n\r\n"))
        assertEquals("a\r\n\r\nb", ExitInfo.bodyOf("HTTP/1.1 200 OK\r\n\r\na\r\n\r\nb"))
        for (response in listOf("HTTP/1.1 403 Forbidden\r\n\r\nblocked", "HTTP/1.1 2000 OK\r\n\r\n",
            "HTTP/2 200 OK\r\n\r\n", "garbage\r\n\r\n", "HTTP/1.1 200 OK\r\nHeader: value\r\n", "HTTP/1.1 200 OK\n\nbody")) {
            assertNull(response, ExitInfo.bodyOf(response))
        }
    }

    @Test fun describe_localizes_country_and_skips_absent_or_duplicate_city() {
        assertEquals("IP 1.2.3.4 · Japan · Tokyo", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "JP", "Tokyo", "Tokyo"), Locale.ENGLISH))
        assertEquals("IP 1.2.3.4 · Japan", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "JP", null, null), Locale.ENGLISH))
        assertEquals("IP 1.2.3.4 · Japan", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "JP", null, "  "), Locale.ENGLISH))
        assertEquals("IP 1.2.3.4 · 香港", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "HK", null, "香港"), Locale.CHINA))
        assertEquals("IP 1.2.3.4 · 香港", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "HK", null, null), Locale.CHINA))
        assertEquals("IP 1.2.3.4 · Hong Kong", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "HK", null, "Hong Kong"), Locale.ENGLISH))
        assertEquals("IP 1.2.3.4 · Hong Kong", ExitInfo.describe(ExitInfo.Info("1.2.3.4", "HK", null, null), Locale.ENGLISH))
        assertEquals("IP ::1", ExitInfo.describe(ExitInfo.Info("::1", null, null, null), Locale.ENGLISH))
        assertEquals("IP ::1 · Tokyo", ExitInfo.describe(ExitInfo.Info("::1", null, null, "Tokyo"), Locale.ENGLISH))
        assertEquals("IP ::1 · ZZ", ExitInfo.describe(ExitInfo.Info("::1", "ZZ", null, null), Locale.ROOT))
    }

    @Test fun fetch_returns_null_when_the_exit_refuses_both_targets() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        ServerSocket(0, 2, loopback).use { server ->
            server.soTimeout = 3000
            val accepted = AtomicReference<Socket>()
            val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "exit-info-refusal").apply { isDaemon = true } }
            val task = executor.submit {
                for (target in listOf("ipinfo.io", "one.one.one.one")) {
                    server.accept().use { socket ->
                        accepted.set(socket)
                        socket.soTimeout = 3000
                        val input = DataInputStream(socket.getInputStream())
                        val greeting = ByteArray(3).also { input.readFully(it) }
                        assertArrayEquals(byteArrayOf(5, 1, 0), greeting)
                        val output = socket.getOutputStream()
                        output.write(byteArrayOf(5, 0)); output.flush()
                        val request = ByteArray(4).also { input.readFully(it) }
                        assertArrayEquals(byteArrayOf(5, 1, 0, 3), request)
                        val name = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
                        assertEquals(target, String(name, Charsets.UTF_8))
                        assertEquals(443, input.readUnsignedShort())
                        output.write(byteArrayOf(5, 5, 0, 1) + ByteArray(6)); output.flush()
                        assertEquals(-1, input.read())
                    }
                }
            }
            try {
                assertNull(ExitInfo.fetch(Scheme.SOCKS5, "127.0.0.1", server.localPort, 1000))
                task.get(5, TimeUnit.SECONDS)
            } finally {
                server.close()
                accepted.get()?.close()
                task.cancel(true)
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
            }
        }
    }
}
