/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * NetRelay (docs/10 §4.1, §12.2, §12.5): the :net process's loopback listener. NetShim in a PROXY
 * guest connects here instead of to the real destination and registers the connection's source
 * port; the relay takes that registration, opens the upstream connection through the configured
 * exit and splices the two. Fail-closed throughout: an unregistered connection, an unconfigured
 * exit or an exit that stays down closes the guest's connection — nothing ever goes direct.
 *
 * When the exit is an app inside Vessel (Clash Meta) and it is not listening, the relay starts it
 * in the background once ([launchExit]) and holds new connections up to [exitWaitMs] for it; if it
 * does not come up, [onExitDown] lets the user know. Framework-free and JVM-tested.
 */
class NetRelay(
    /** The current exit (the server's table; read per connection). */
    private val egress: () -> Egress?,
    /** "vuid|host|port" NetShim registered for 127.0.0.1:srcPort, waiting up to timeoutMs, or null. */
    private val takeRegistration: (srcPort: Int, timeoutMs: Int) -> String?,
    /** Start an app exit in the background; false when it cannot be started. */
    private val launchExit: (Egress.App) -> Boolean,
    /** The exit is not available: tell the user (a notification). */
    private val onExitDown: () -> Unit,
    private val registrationWaitMs: Int = 1_000,
    private val exitWaitMs: Long = 10_000,
    private val probeEveryMs: Long = 250,
    private val connectTimeoutMs: Int = 10_000,
    /** Why a guest connection was closed instead of forwarded (the first [LOG_LIMIT] only). */
    private val log: (String) -> Unit = {},
) {
    enum class State { STOPPED, PROBING, READY, LAUNCHING_EXIT, EXIT_DOWN }

    private val lock = Object()
    @Volatile var state = State.STOPPED
        private set
    /** Whether an automatic exit launch may still be tried (once per [rearm]). */
    private var launchArmed = true
    private var server: ServerSocket? = null
    private val workers = Executors.newCachedThreadPool { r -> Thread(r, "net-relay").apply { isDaemon = true } }

    val forwarded = AtomicLong()
    val unregistered = AtomicLong()
    val failed = AtomicLong()
    val bytesUp = AtomicLong()
    val bytesDown = AtomicLong()

    /** Listen on 127.0.0.1, an ephemeral port; returns it. */
    fun start(): Int = synchronized(lock) {
        server?.let { return it.localPort }
        val socket = ServerSocket()
        socket.reuseAddress = false
        socket.bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 128)
        server = socket
        state = State.PROBING
        thread(name = "net-relay-accept", isDaemon = true) { acceptLoop(socket) }
        socket.localPort
    }

    fun stop(): Unit = synchronized(lock) {
        runCatching { server?.close() }
        server = null
        state = State.STOPPED
        lock.notifyAll()
    }

    /** A PROXY instance started again: the exit may be launched automatically once more (§12.5). */
    fun rearm(): Unit = synchronized(lock) {
        launchArmed = true
        if (state == State.EXIT_DOWN) state = State.PROBING
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (_: Exception) { break }
            workers.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        val registration = takeRegistration(client.port, registrationWaitMs)
        val target = registration?.let(::parse)
        if (target == null) {
            note("reset port ${client.port}: ${if (registration == null) "no registration within ${registrationWaitMs} ms" else "malformed registration"} (#${unregistered.incrementAndGet()})")
            reset(client)
            return
        }
        val upstream = upstream(target)
        if (upstream == null) {
            note("reset ${target.host}:${target.port}: ${lastFailure.get()} (#${failed.incrementAndGet()})")
            reset(client)
            return
        }
        forwarded.incrementAndGet()
        Pump.splice(client, upstream, "net-relay-${client.port}") { up, down ->
            bytesUp.addAndGet(up); bytesDown.addAndGet(down)
        }
    }

    /** The upstream connection through the exit, waiting for (and once launching) an app exit that is down. */
    private fun upstream(target: Target): Socket? {
        repeat(2) { attempt ->
            val exit = egress() ?: return null.also { lastFailure.set("no exit configured") }
            val (scheme, host, port) = endpointOf(exit)
            try {
                val socket = EgressConnector.connect(scheme, host, port, target, connectTimeoutMs)
                synchronized(lock) { if (state != State.STOPPED) state = State.READY }
                return socket
            } catch (e: EgressException) {
                lastFailure.set("${e.kind} ${e.message}${e.cause?.let { c -> " (${c.javaClass.simpleName}: ${c.message})" } ?: ""}, state $state")
                // Only an unreachable exit is the exit's fault; a refused target is the target's.
                if (e.kind != Kind.UNREACHABLE || attempt == 1 || !awaitExit(exit)) return null
            }
        }
        return null
    }

    private val lastFailure = ThreadLocal<String>()
    private val logged = java.util.concurrent.atomic.AtomicInteger()

    private fun note(message: String) {
        if (logged.incrementAndGet() <= LOG_LIMIT) runCatching { log(message) }
    }

    /**
     * Block until the exit answers, launching an app exit once if armed. Concurrent callers share
     * one wait; returns whether the exit is up.
     */
    private fun awaitExit(exit: Egress): Boolean {
        val (scheme, host, port) = endpointOf(exit)
        val launch: Boolean
        synchronized(lock) {
            when (state) {
                State.STOPPED -> return false
                State.LAUNCHING_EXIT -> return waitForReady()
                State.EXIT_DOWN -> {
                    // Down already: one quick look, no relaunch, no wait.
                    if (EgressConnector.probe(scheme, host, port, PROBE_TIMEOUT_MS)) { state = State.READY; return true }
                    return false
                }
                else -> {}
            }
            launch = exit is Egress.App && exit.autoStart && launchArmed
            state = if (launch) State.LAUNCHING_EXIT else State.PROBING
            if (launch) launchArmed = false
        }
        if (!launch) return markDownUnless(EgressConnector.probe(scheme, host, port, PROBE_TIMEOUT_MS))
        val started = runCatching { launchExit(exit as Egress.App) }.getOrDefault(false)
        val deadline = System.currentTimeMillis() + exitWaitMs
        var up = false
        while (started && !up && System.currentTimeMillis() < deadline) {
            up = EgressConnector.probe(scheme, host, port, PROBE_TIMEOUT_MS)
            if (!up) Thread.sleep(probeEveryMs)
        }
        return markDownUnless(up)
    }

    private fun markDownUnless(up: Boolean): Boolean {
        synchronized(lock) {
            if (state == State.STOPPED) return false
            state = if (up) State.READY else State.EXIT_DOWN
            lock.notifyAll()
        }
        if (!up) runCatching(onExitDown)
        return up
    }

    /** Called holding [lock] while another connection is launching the exit. */
    private fun waitForReady(): Boolean {
        val deadline = System.currentTimeMillis() + exitWaitMs + probeEveryMs
        while (state == State.LAUNCHING_EXIT) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return false
            lock.wait(left)
        }
        return state == State.READY
    }

    private fun endpointOf(exit: Egress): Triple<Scheme, String, Int> = when (exit) {
        is Egress.App -> Triple(Scheme.SOCKS5, "127.0.0.1", exit.port)
        is Egress.Address -> Triple(exit.scheme, exit.host, exit.port)
    }

    /** Close so the guest sees a reset, not an orderly empty response. */
    private fun reset(socket: Socket) {
        runCatching { socket.setSoLinger(true, 0) }
        runCatching { socket.close() }
    }

    companion object {
        private const val PROBE_TIMEOUT_MS = 500
        private const val LOG_LIMIT = 500

        /** "vuid|host|port" -> the upstream target, or null if malformed. */
        fun parse(registration: String): Target? {
            val parts = registration.split('|')
            if (parts.size != 3) return null
            val port = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val host = parts[1].takeIf { it.isNotBlank() && it.none(Char::isWhitespace) } ?: return null
            return Target(host, port)
        }
    }
}
