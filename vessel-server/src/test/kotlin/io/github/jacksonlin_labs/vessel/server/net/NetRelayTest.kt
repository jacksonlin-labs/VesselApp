/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class NetRelayTest {

    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val closeables = CopyOnWriteArrayList<AutoCloseable>()

    @After fun tearDown() { closeables.forEach { runCatching { it.close() } } }

    /** A SOCKS5 exit on [port] (0 = any) that records CONNECT targets and echoes the tunnel. */
    private inner class FakeExit(port: Int = 0) {
        val targets = CopyOnWriteArrayList<String>()
        val server = ServerSocket(port, 50, loopback).also { closeables += it }
        val port get() = server.localPort
        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    closeables += s
                    thread(isDaemon = true) { serve(s) }
                }
            }
        }
        private fun serve(s: Socket) = runCatching {
            val input = DataInputStream(s.getInputStream()); val out = s.getOutputStream()
            val n = input.readUnsignedByte().let { input.readUnsignedByte() }
            repeat(n) { input.readUnsignedByte() }
            out.write(byteArrayOf(5, 0))
            input.readUnsignedByte(); input.readUnsignedByte(); input.readUnsignedByte()
            val host = when (input.readUnsignedByte()) {
                3 -> ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString()
                1 -> ByteArray(4).also(input::readFully).joinToString(".") { (it.toInt() and 255).toString() }
                else -> "?"
            }
            val port = input.readUnsignedShort()
            if (probeOnly(n)) return@runCatching
            targets += "$host:$port"
            out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            val buf = ByteArray(1024)
            while (true) { val r = input.read(buf); if (r < 0) break; out.write(buf, 0, r) }
        }
        private fun probeOnly(@Suppress("UNUSED_PARAMETER") n: Int) = false
    }

    private fun relay(egress: () -> Egress?, registrations: Map<Int, String>? = null, launch: (Egress.App) -> Boolean = { false },
                      down: () -> Unit = {}, register: ((Int) -> String?)? = null): Pair<NetRelay, Int> {
        val r = NetRelay(egress, { port, _ -> register?.invoke(port) ?: registrations?.get(port) }, launch, down,
            registrationWaitMs = 200, exitWaitMs = 3_000, probeEveryMs = 50, connectTimeoutMs = 2_000)
        closeables += AutoCloseable { r.stop() }
        return r to r.start()
    }

    private fun roundTrip(relayPort: Int, registerAs: (Int) -> Unit): String? {
        val s = Socket()
        closeables += s
        s.bind(java.net.InetSocketAddress(loopback, 0))
        registerAs(s.localPort)
        return runCatching {
            // Inside: a relay that fails fast resets the connection within microseconds on loopback,
            // which can reach the client before connect() has completed ("connect failed").
            s.connect(java.net.InetSocketAddress(loopback, relayPort), 2_000)
            s.soTimeout = 5_000
            s.getOutputStream().write("ping".toByteArray())
            val buf = ByteArray(4); DataInputStream(s.getInputStream()).readFully(buf); buf.decodeToString()
        }.getOrNull()
    }

    @Test fun a_registered_connection_goes_through_the_exit_by_name() {
        val exit = FakeExit()
        val regs = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val (relay, port) = relay({ Egress.App(1, exit.port, autoStart = false) }, register = { regs[it] })
        assertEquals("ping", roundTrip(port) { regs[it] = "7|www.example.com|443" })
        assertEquals(listOf("www.example.com:443"), exit.targets.toList())
        assertEquals(NetRelay.State.READY, relay.state)
        assertEquals(1L, relay.forwarded.get())
    }

    @Test fun an_unregistered_connection_is_closed_never_forwarded() {
        val exit = FakeExit()
        val (relay, port) = relay({ Egress.App(1, exit.port, autoStart = false) }, registrations = emptyMap())
        assertNull(roundTrip(port) {})
        assertTrue(exit.targets.isEmpty())
        assertEquals(1L, relay.unregistered.get())
    }

    @Test fun no_exit_configured_fails_closed() {
        val regs = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val (relay, port) = relay({ null }, register = { regs[it] })
        assertNull(roundTrip(port) { regs[it] = "7|example.com|80" })
        assertEquals(1L, relay.failed.get())
    }

    @Test fun a_down_app_exit_is_launched_once_and_the_connection_waits_for_it() {
        val reserved = ServerSocket(0, 1, loopback); val exitPort = reserved.localPort; reserved.close()
        val launches = AtomicInteger()
        var exit: FakeExit? = null
        val regs = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val (relay, port) = relay({ Egress.App(1, exitPort, autoStart = true) }, register = { regs[it] },
            launch = { launches.incrementAndGet(); thread(isDaemon = true) { Thread.sleep(300); exit = FakeExit(exitPort) }; true })
        assertEquals("ping", roundTrip(port) { regs[it] = "7|example.org|80" })
        assertEquals(1, launches.get())
        assertEquals(listOf("example.org:80"), exit!!.targets.toList())
        assertEquals(NetRelay.State.READY, relay.state)
    }

    @Test fun an_exit_that_stays_down_reports_once_then_fails_fast_without_relaunching() {
        val reserved = ServerSocket(0, 1, loopback); val exitPort = reserved.localPort; reserved.close()
        val launches = AtomicInteger(); val downs = AtomicInteger()
        val regs = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val (relay, port) = relay({ Egress.App(1, exitPort, autoStart = true) }, register = { regs[it] },
            launch = { launches.incrementAndGet(); true }, down = { downs.incrementAndGet() })
        assertNull(roundTrip(port) { regs[it] = "7|example.org|80" })
        assertEquals(NetRelay.State.EXIT_DOWN, relay.state)
        val start = System.currentTimeMillis()
        assertNull(roundTrip(port) { regs[it] = "7|example.org|80" })
        assertTrue("second attempt fails fast", System.currentTimeMillis() - start < 2_000)
        assertEquals(1, launches.get())
        assertEquals(1, downs.get())
        relay.rearm()
        assertEquals(NetRelay.State.PROBING, relay.state)
    }

    @Test fun registrations_parse_strictly() {
        assertEquals(Target("example.com", 443), NetRelay.parse("1|example.com|443"))
        assertEquals(Target("2001:db8::1", 443), NetRelay.parse("1|2001:db8::1|443"))
        assertNull(NetRelay.parse("1|example.com|0"))
        assertNull(NetRelay.parse("1||443"))
        assertNull(NetRelay.parse("garbage"))
    }
}
