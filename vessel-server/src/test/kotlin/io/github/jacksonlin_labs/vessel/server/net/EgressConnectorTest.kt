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
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class EgressConnectorTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Test fun socks5_sends_exact_domain_request_and_preserves_tunnel_data() {
        val domain = "vessel.invalid".toByteArray(Charsets.UTF_8)
        val request = byteArrayOf(5, 1, 0, 3, domain.size.toByte()) + domain + byteArrayOf(1, -69)
        socksSuccess(Target("vessel.invalid", 443), request, byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 31, -112))
    }

    @Test fun socks5_encodes_ipv4_and_consumes_a_bound_domain() {
        socksSuccess(Target("192.0.2.7", 80), byteArrayOf(5, 1, 0, 1, -64, 0, 2, 7, 0, 80),
            byteArrayOf(5, 0, 0, 3, 3, 97, 98, 99, 0, 80))
    }

    @Test fun socks5_encodes_ipv6_and_consumes_a_bound_ipv6_address() {
        val address = byteArrayOf(0x20, 1, 0x0d, -72, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        for (host in listOf("2001:db8::1", "[2001:db8::1]", "2001:0db8:0:0:0:0:0:1")) {
            socksSuccess(Target(host, 8443), byteArrayOf(5, 1, 0, 4) + address + byteArrayOf(32, -5),
                byteArrayOf(5, 0, 0, 4) + ByteArray(16) + byteArrayOf(0, 80))
        }
    }

    @Test fun ipv4_mapped_ipv6_is_still_a_sixteen_byte_literal() {
        val address = ByteArray(10) + byteArrayOf(-1, -1, -64, 0, 2, 1)
        socksSuccess(Target("::ffff:192.0.2.1", 80), byteArrayOf(5, 1, 0, 4) + address + byteArrayOf(0, 80),
            byteArrayOf(5, 0, 0, 1) + ByteArray(6))
    }

    private fun socksSuccess(target: Target, request: ByteArray, reply: ByteArray) {
        withExit({ socket ->
            negotiate(socket)
            assertArrayEquals(request, socket.getInputStream().exact(request.size))
            // Coalesce handshake and data, exposing any accidental buffering past the reply.
            socket.getOutputStream().apply { write(reply + "hello".toByteArray()); flush() }
            assertArrayEquals("request".toByteArray(), socket.getInputStream().exact(7))
            socket.getOutputStream().apply { write("response".toByteArray()); flush() }
        }) { port ->
            EgressConnector.connect(Scheme.SOCKS5, "127.0.0.1", port, target, 1000).use { socket ->
                assertEquals(0, socket.soTimeout)
                socket.soTimeout = 2000
                assertArrayEquals("hello".toByteArray(), socket.getInputStream().exact(5))
                socket.getOutputStream().apply { write("request".toByteArray()); flush() }
                assertArrayEquals("response".toByteArray(), socket.getInputStream().exact(8))
            }
        }
    }

    @Test fun every_socks5_failure_reply_is_mapped_and_closes_the_socket() {
        val replies = mapOf(1 to Kind.PROTOCOL, 2 to Kind.REFUSED_BY_EXIT,
            3 to Kind.TARGET_UNREACHABLE, 4 to Kind.TARGET_UNREACHABLE,
            5 to Kind.TARGET_UNREACHABLE, 6 to Kind.TARGET_UNREACHABLE,
            7 to Kind.PROTOCOL, 8 to Kind.PROTOCOL, 127 to Kind.PROTOCOL)
        for ((reply, kind) in replies) {
            withExit({ socket ->
                negotiate(socket)
                assertArrayEquals(byteArrayOf(5, 1, 0, 1, 1, 2, 3, 4, 0, 80), socket.getInputStream().exact(10))
                socket.getOutputStream().apply { write(byteArrayOf(5, reply.toByte(), 0, 1) + ByteArray(6)); flush() }
                assertEquals(-1, socket.getInputStream().read())
            }) { port -> assertFailure(kind) {
                EgressConnector.connect(Scheme.SOCKS5, "127.0.0.1", port, Target("1.2.3.4", 80), 1000)
            } }
        }
    }

    @Test fun socks5_rejects_unacceptable_methods_and_wrong_versions() {
        for (response in listOf(byteArrayOf(5, -1), byteArrayOf(5, 2), byteArrayOf(4, 0))) {
            withExit({ socket ->
                assertArrayEquals(byteArrayOf(5, 1, 0), socket.getInputStream().exact(3))
                socket.getOutputStream().apply { write(response); flush() }
                assertEquals(-1, socket.getInputStream().read())
            }) { port -> assertFailure(Kind.PROTOCOL) {
                EgressConnector.connect(Scheme.SOCKS5, "127.0.0.1", port, Target("name.invalid", 80), 1000)
            } }
        }
    }

    @Test fun malformed_and_truncated_socks5_replies_are_protocol_failures() {
        val replies = listOf(byteArrayOf(4, 0, 0, 1), byteArrayOf(5, 0, 1, 1), byteArrayOf(5, 0, 0, 9),
            byteArrayOf(5, 0, 0, 3, 0), byteArrayOf(5, 0, 0, 4, 0, 0))
        for (reply in replies) {
            withExit({ socket ->
                negotiate(socket)
                socket.getInputStream().exact(10)
                socket.getOutputStream().apply { write(reply); flush() }
                socket.shutdownOutput()
                assertEquals(-1, socket.getInputStream().read())
            }) { port -> assertFailure(Kind.PROTOCOL) {
                EgressConnector.connect(Scheme.SOCKS5, "127.0.0.1", port, Target("1.2.3.4", 80), 1000)
            } }
        }
    }

    @Test fun http_connect_discards_all_headers_without_consuming_tunnel_bytes() {
        for ((host, authority) in listOf("name.invalid" to "name.invalid:443",
            "192.0.2.1" to "192.0.2.1:443", "2001:db8::1" to "[2001:db8::1]:443",
            "[::1]" to "[::1]:443")) {
            withExit({ socket ->
                assertEquals("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n\r\n", headers(socket.getInputStream()))
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 Connection established\r\nX-Exit: test\r\nContent-Length: 123\r\n\r\nhello".toByteArray())
                    flush()
                }
                assertArrayEquals("request".toByteArray(), socket.getInputStream().exact(7))
                socket.getOutputStream().apply { write("response".toByteArray()); flush() }
            }) { port ->
                EgressConnector.connect(Scheme.HTTP, "127.0.0.1", port, Target(host, 443), 1000).use { socket ->
                    assertEquals(0, socket.soTimeout)
                    socket.soTimeout = 2000
                    assertArrayEquals("hello".toByteArray(), socket.getInputStream().exact(5))
                    socket.getOutputStream().apply { write("request".toByteArray()); flush() }
                    assertArrayEquals("response".toByteArray(), socket.getInputStream().exact(8))
                }
            }
        }
    }

    @Test fun http_accepts_other_2xx_codes_and_http_10() {
        for (status in listOf("HTTP/1.0 204 No content", "HTTP/1.1 299")) {
            withExit({ socket ->
                headers(socket.getInputStream())
                socket.getOutputStream().apply { write("$status\r\n\r\nZ".toByteArray()); flush() }
            }) { port ->
                EgressConnector.connect(Scheme.HTTP, "127.0.0.1", port, Target("name.invalid", 80), 1000).use {
                    assertEquals('Z'.code, it.getInputStream().read())
                }
            }
        }
    }

    @Test fun http_failure_codes_are_mapped_and_close_the_socket() {
        val codes = mapOf(403 to Kind.REFUSED_BY_EXIT, 407 to Kind.REFUSED_BY_EXIT,
            502 to Kind.TARGET_UNREACHABLE, 503 to Kind.TARGET_UNREACHABLE,
            504 to Kind.TARGET_UNREACHABLE, 500 to Kind.PROTOCOL, 301 to Kind.PROTOCOL)
        for ((code, kind) in codes) {
            withExit({ socket ->
                headers(socket.getInputStream())
                socket.getOutputStream().apply { write("HTTP/1.1 $code Failure\r\nX-Test: value\r\n\r\n".toByteArray()); flush() }
                assertEquals(-1, socket.getInputStream().read())
            }) { port -> assertFailure(kind) {
                EgressConnector.connect(Scheme.HTTP, "127.0.0.1", port, Target("name.invalid", 80), 1000)
            } }
        }
    }

    @Test fun invalid_http_status_line_endings_and_oversized_headers_are_protocol_failures() {
        for (reply in listOf("garbage\r\n\r\n", "HTTP/1.1 200 OK\n\n",
            "HTTP/1.1 200 OK\r\nX-Large: " + "a".repeat(8192) + "\r\n\r\n")) {
            withExit({ socket ->
                headers(socket.getInputStream())
                socket.getOutputStream().apply { write(reply.toByteArray()); flush() }
            }) { port -> assertFailure(Kind.PROTOCOL) {
                EgressConnector.connect(Scheme.HTTP, "127.0.0.1", port, Target("name.invalid", 80), 1000)
            } }
        }
    }

    @Test fun an_exit_that_is_not_listening_is_unreachable_for_both_schemes() {
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        for (scheme in Scheme.entries) {
            assertFailure(Kind.UNREACHABLE) {
                EgressConnector.connect(scheme, "127.0.0.1", port, Target("name.invalid", 80), 300)
            }
            assertFalse(EgressConnector.probe(scheme, "127.0.0.1", port, 300))
        }
    }

    @Test fun silent_exits_time_out_during_the_handshake_and_are_closed() {
        for (scheme in Scheme.entries) {
            withExit({ socket ->
                if (scheme == Scheme.SOCKS5) socket.getInputStream().exact(3) else headers(socket.getInputStream())
                assertEquals(-1, socket.getInputStream().read())
            }) { port ->
                val started = System.nanoTime()
                val failure = assertFailure(Kind.PROTOCOL) {
                    EgressConnector.connect(scheme, "127.0.0.1", port, Target("name.invalid", 80), 300)
                }
                val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                assertTrue("timed out too early: $elapsed ms", elapsed >= 200)
                assertTrue("handshake did not time out promptly: $elapsed ms", elapsed < 2000)
                assertTrue(failure.cause is SocketTimeoutException)
            }
        }
    }

    @Test fun probes_only_negotiate_socks5_or_establish_http_tcp_and_never_throw() {
        withExit({ socket -> negotiate(socket); assertEquals(-1, socket.getInputStream().read()) }) { port ->
            assertTrue(EgressConnector.probe(Scheme.SOCKS5, "127.0.0.1", port, 1000))
        }
        withExit({ socket -> assertEquals(-1, socket.getInputStream().read()) }) { port ->
            assertTrue(EgressConnector.probe(Scheme.HTTP, "127.0.0.1", port, 1000))
        }
        withExit({ socket ->
            socket.getInputStream().exact(3)
            socket.getOutputStream().apply { write(byteArrayOf(5, -1)); flush() }
            assertEquals(-1, socket.getInputStream().read())
        }) { port -> assertFalse(EgressConnector.probe(Scheme.SOCKS5, "127.0.0.1", port, 1000)) }
        withExit({ socket -> socket.getInputStream().exact(3); assertEquals(-1, socket.getInputStream().read()) }) { port ->
            assertFalse(EgressConnector.probe(Scheme.SOCKS5, "127.0.0.1", port, 300))
        }
        for (scheme in Scheme.entries) {
            assertFalse(EgressConnector.probe(scheme, "", 0, -1))
        }
    }

    @Test fun pump_preserves_half_close_in_either_direction_and_reports_both_counts_once() {
        for (reverse in listOf(false, true)) {
            socketPair { client, a -> socketPair { exit, b ->
                val calls = AtomicInteger()
                val counts = AtomicReference<Pair<Long, Long>>()
                val closed = CountDownLatch(1)
                val callbackThread = AtomicReference<Thread>()
                val prefix = "half-close-$reverse"
                Pump.splice(a, b, prefix) { up, down ->
                    counts.set(up to down)
                    calls.incrementAndGet()
                    callbackThread.set(Thread.currentThread())
                    closed.countDown()
                }
                val sender = if (reverse) exit else client
                val receiver = if (reverse) client else exit
                val request = ByteArray(25000) { (it % 251).toByte() }
                val response = ByteArray(19000) { (it % 127).toByte() }
                sender.getOutputStream().write(request)
                sender.shutdownOutput()
                assertArrayEquals(request, receiver.getInputStream().exact(request.size))
                assertEquals(-1, receiver.getInputStream().read())
                assertEquals(0, calls.get()) // EOF on one side must not close the response direction.
                receiver.getOutputStream().write(response)
                receiver.shutdownOutput()
                assertArrayEquals(response, sender.getInputStream().exact(response.size))
                assertEquals(-1, sender.getInputStream().read())
                assertTrue(closed.await(3, TimeUnit.SECONDS))
                // The callback runs on the last worker; joining it makes the exactly-once check stable.
                callbackThread.get().join(3000)
                assertFalse(callbackThread.get().isAlive)
                assertTrue(callbackThread.get().isDaemon)
                assertTrue(callbackThread.get().name.startsWith(prefix))
                assertTrue(a.isClosed && b.isClosed)
                assertEquals(if (reverse) response.size.toLong() to request.size.toLong()
                    else request.size.toLong() to response.size.toLong(), counts.get())
                assertEquals(1, calls.get())
            } }
        }
    }

    @Test fun pump_error_closes_both_sockets_and_reports_once() {
        socketPair { client, a -> socketPair { exit, b ->
            val calls = AtomicInteger()
            val closed = CountDownLatch(1)
            val callbackThread = AtomicReference<Thread>()
            Pump.splice(a, b, "pump-error") { up, down ->
                assertEquals(0L, up)
                assertEquals(0L, down)
                calls.incrementAndGet()
                callbackThread.set(Thread.currentThread())
                closed.countDown()
            }
            // Closing an input socket forces a worker error even if its read has not started yet.
            a.close()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            callbackThread.get().join(3000)
            assertFalse(callbackThread.get().isAlive)
            assertTrue(a.isClosed && b.isClosed)
            assertEquals(-1, client.getInputStream().read())
            assertEquals(-1, exit.getInputStream().read())
            assertEquals(1, calls.get())
        } }
    }

    private fun assertFailure(kind: Kind, connect: () -> Socket): EgressException {
        val failure = assertThrows(EgressException::class.java) { connect().use { fail("unexpected connection") } }
        assertEquals(kind, failure.kind)
        return failure
    }

    private fun negotiate(socket: Socket) {
        assertArrayEquals(byteArrayOf(5, 1, 0), socket.getInputStream().exact(3))
        socket.getOutputStream().apply { write(byteArrayOf(5, 0)); flush() }
    }

    private fun InputStream.exact(size: Int): ByteArray = ByteArray(size).also { DataInputStream(this).readFully(it) }

    private fun headers(input: InputStream): String {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val byte = input.read()
            check(byte >= 0 && text.length < 65536) { "incomplete request headers" }
            text.append(byte.toChar())
        }
        return text.toString()
    }

    /** Propagate fake-server assertions to JUnit; bound every read, wait, and worker lifetime. */
    private fun withExit(serverAction: (Socket) -> Unit, clientAction: (Int) -> Unit) {
        ServerSocket(0, 1, loopback).use { server ->
            server.soTimeout = 3000
            val accepted = AtomicReference<Socket>()
            val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "fake-exit").apply { isDaemon = true } }
            val task = executor.submit {
                server.accept().use { socket ->
                    accepted.set(socket)
                    socket.soTimeout = 3000
                    serverAction(socket)
                }
            }
            try {
                clientAction(server.localPort)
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

    private fun socketPair(action: (Socket, Socket) -> Unit) {
        ServerSocket(0, 1, loopback).use { server ->
            Socket().use { client ->
                client.connect(InetSocketAddress(loopback, server.localPort), 1000)
                client.soTimeout = 3000
                server.accept().use { relay ->
                    relay.soTimeout = 3000
                    action(client, relay)
                }
            }
        }
    }
}
