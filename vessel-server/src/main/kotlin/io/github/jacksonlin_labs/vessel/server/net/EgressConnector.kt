/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

data class Target(val host: String, val port: Int)

enum class Kind { UNREACHABLE, PROTOCOL, REFUSED_BY_EXIT, TARGET_UNREACHABLE }

class EgressException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause)

/** Blocking, no-auth SOCKS5 (RFC 1928) and HTTP CONNECT clients. No target DNS lookup occurs here. */
object EgressConnector {
    fun connect(scheme: Scheme, host: String, port: Int, target: Target, timeoutMs: Int): Socket {
        require(target.port in 1..65535)
        require(target.host.isNotBlank() && target.host.none { it.isWhitespace() || it.isISOControl() })
        val socket = open(host, port, timeoutMs)
        try {
            when (scheme) {
                Scheme.SOCKS5 -> socksConnect(socket, target)
                Scheme.HTTP -> httpConnect(socket, target)
            }
            socket.soTimeout = 0
            return socket
        } catch (failure: Exception) {
            closeQuietly(socket)
            if (failure is EgressException) throw failure
            throw EgressException(Kind.PROTOCOL, "exit handshake failed", failure)
        }
    }

    fun probe(scheme: Scheme, host: String, port: Int, timeoutMs: Int): Boolean = try {
        open(host, port, timeoutMs).use { socket ->
            if (scheme == Scheme.SOCKS5) negotiate(socket)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun open(host: String, port: Int, timeoutMs: Int): Socket {
        require(host.isNotBlank() && port in 1..65535 && timeoutMs > 0)
        // Bypass any JVM-wide SOCKS configuration: this connection is already the upstream hop.
        val socket = Socket(Proxy.NO_PROXY)
        try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = timeoutMs
            return socket
        } catch (failure: Exception) {
            closeQuietly(socket)
            throw EgressException(Kind.UNREACHABLE, "cannot reach exit", failure)
        }
    }

    private fun negotiate(socket: Socket) {
        socket.getOutputStream().apply { write(byteArrayOf(5, 1, 0)); flush() }
        val input = socket.getInputStream()
        val version = input.octet()
        val method = input.octet()
        if (version != 5 || method != 0) protocol("exit did not select SOCKS5 no-auth")
    }

    private fun socksConnect(socket: Socket, target: Target) {
        // Parse literals ourselves, including IPv4-mapped IPv6. Never resolve a target name.
        val literal = literal(target.host)
        val address = literal ?: target.host.toByteArray(Charsets.UTF_8)
        if (literal == null && address.size !in 1..255) protocol("SOCKS5 target name is too long")
        val output = socket.getOutputStream()
        negotiate(socket)
        output.write(byteArrayOf(5, 1, 0, when (literal?.size) { 4 -> 1; 16 -> 4; else -> 3 }))
        if (literal == null) output.write(address.size)
        output.write(address)
        output.write(target.port ushr 8)
        output.write(target.port and 255)
        output.flush()

        val input = socket.getInputStream()
        val version = input.octet()
        val reply = input.octet()
        val reserved = input.octet()
        val type = input.octet()
        if (version != 5 || reserved != 0) protocol("invalid SOCKS5 reply")
        val length = when (type) {
            1 -> 4
            3 -> input.octet().also { if (it == 0) protocol("empty SOCKS5 bound name") }
            4 -> 16
            else -> protocol("invalid SOCKS5 bound address type")
        }
        repeat(length + 2) { input.octet() }
        if (reply != 0) throw EgressException(when (reply) {
            2 -> Kind.REFUSED_BY_EXIT
            3, 4, 5, 6 -> Kind.TARGET_UNREACHABLE
            else -> Kind.PROTOCOL
        }, "SOCKS5 CONNECT reply $reply")
    }

    private fun httpConnect(socket: Socket, target: Target) {
        val address = literal(target.host)
        val host = if (address?.size == 16) "[${target.host.removeSurrounding("[", "]")}]" else target.host
        val authority = "$host:${target.port}"
        socket.getOutputStream().apply {
            write("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n\r\n".toByteArray(Charsets.UTF_8))
            flush()
        }
        val input = socket.getInputStream()
        var remaining = 65536
        // Byte-at-a-time reads leave even an immediately following tunnel byte in the socket.
        fun line(): String {
            val result = StringBuilder()
            while (true) {
                if (--remaining < 0 || result.length >= 8192) protocol("HTTP exit headers too large")
                val c = input.octet()
                if (c == 13) {
                    if (--remaining < 0 || input.octet() != 10) protocol("invalid HTTP line ending")
                    return result.toString()
                }
                if (c == 10) protocol("invalid HTTP line ending")
                result.append(c.toChar())
            }
        }
        val status = line()
        val match = Regex("HTTP/1\\.[01] ([0-9]{3})(?: .*)?").matchEntire(status)
            ?: protocol("invalid HTTP CONNECT status")
        val code = match.groupValues[1].toInt()
        while (line().isNotEmpty()) { /* discard headers */ }
        if (code !in 200..299) throw EgressException(when (code) {
            403, 407 -> Kind.REFUSED_BY_EXIT
            502, 503, 504 -> Kind.TARGET_UNREACHABLE
            else -> Kind.PROTOCOL
        }, "HTTP CONNECT status $code")
    }

    private fun literal(host: String): ByteArray? {
        val text = host.removeSurrounding("[", "]")
        if (':' !in text) return ipv4(text)
        var expanded = text
        if ('.' in expanded) {
            val colon = expanded.lastIndexOf(':')
            val tail = ipv4(expanded.substring(colon + 1)) ?: protocol("invalid IPv6 literal")
            val high = ((tail[0].toInt() and 255) shl 8) or (tail[1].toInt() and 255)
            val low = ((tail[2].toInt() and 255) shl 8) or (tail[3].toInt() and 255)
            expanded = expanded.substring(0, colon + 1) + high.toString(16) + ":" + low.toString(16)
        }
        val halves = expanded.split("::")
        if (halves.size > 2) protocol("invalid IPv6 literal")
        fun words(part: String): List<Int> = if (part.isEmpty()) emptyList() else part.split(':').map {
            if (it.length !in 1..4 || it.any { c -> c !in "0123456789abcdefABCDEF" }) protocol("invalid IPv6 literal")
            it.toInt(16)
        }
        val left = words(halves[0])
        val right = if (halves.size == 2) words(halves[1]) else emptyList()
        val missing = 8 - left.size - right.size
        if (if (halves.size == 2) missing < 1 else missing != 0) protocol("invalid IPv6 literal")
        val words = left + List(missing) { 0 } + right
        return ByteArray(16) { i -> (words[i / 2] ushr (if (i % 2 == 0) 8 else 0)).toByte() }
    }

    private fun ipv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val numbers = parts.map {
            if (it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' }) return null
            it.toInt().also { number -> if (number > 255) return null }
        }
        return numbers.map { it.toByte() }.toByteArray()
    }

    private fun InputStream.octet(): Int = read().also { if (it < 0) throw EOFException("exit closed during handshake") }

    private fun protocol(message: String): Nothing = throw EgressException(Kind.PROTOCOL, message)
}

/** Each direction owns its counter. Closing on error wakes the other reader before reporting totals. */
object Pump {
    fun splice(a: Socket, b: Socket, name: String, onClosed: (up: Long, down: Long) -> Unit) {
        val remaining = AtomicInteger(2)
        val up = AtomicLong()
        val down = AtomicLong()
        fun copy(source: Socket, destination: Socket, count: AtomicLong) {
            try {
                val input = source.getInputStream()
                val output = destination.getOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    output.write(buffer, 0, size)
                    count.addAndGet(size.toLong())
                }
                destination.shutdownOutput()
            } catch (_: Exception) {
                closeQuietly(a)
                closeQuietly(b)
            } finally {
                if (remaining.decrementAndGet() == 0) {
                    closeQuietly(a)
                    closeQuietly(b)
                    onClosed(up.get(), down.get())
                }
            }
        }
        thread(name = "$name-up", isDaemon = true) { copy(a, b, up) }
        thread(name = "$name-down", isDaemon = true) { copy(b, a, down) }
    }
}

private fun closeQuietly(socket: Socket) {
    try { socket.close() } catch (_: IOException) { /* retain the original failure */ }
}
