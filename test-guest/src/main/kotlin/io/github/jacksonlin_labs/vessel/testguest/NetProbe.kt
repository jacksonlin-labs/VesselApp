/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/** Reports guest network observations through an atomically published marker. */
object NetProbe {
    fun run(context: Context, intent: Intent) {
        val marker = File(requireNotNull(intent.getStringExtra("vessel.test.net_probe")))
        val host = intent.getStringExtra("vessel.test.net_host").orEmpty()
        val port = intent.getIntExtra("vessel.test.net_port", 0)
        val mode = intent.getStringExtra("vessel.test.net_mode")
        thread(name = "net-probe", isDaemon = true) {
            val fields = when (mode) {
                "tcp" -> tcp(host, port)
                "udp" -> linkedMapOf("udp" to observation {
                    DatagramSocket().use { socket ->
                        val bytes = "ping".toByteArray()
                        socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(host), port))
                    }
                    "sent"
                })
                "vpn" -> linkedMapOf(
                    "prepare" to observation {
                        val prepared = VpnService.prepare(context)
                        if (prepared == null) "null"
                        else "intent:${prepared.component?.flattenToShortString() ?: prepared.action.orEmpty()}"
                    },
                    "vpnNetworks" to observation {
                        val manager = context.getSystemService(ConnectivityManager::class.java)
                        manager.allNetworks.count {
                            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                        }.toString()
                    },
                )
                else -> linkedMapOf("mode" to "error:unknown mode")
            }
            runCatching {
                val temp = File.createTempFile("net-probe-", ".tmp", marker.parentFile)
                try {
                    temp.writeText(fields.entries.joinToString("|") { (key, value) ->
                        "$key=${value.replace('|', ' ').replace('\r', ' ').replace('\n', ' ')}"
                    } + "\n")
                    check(temp.renameTo(marker)) { "cannot publish $marker" }
                } finally {
                    temp.delete()
                }
            }.onFailure { android.util.Log.e("VesselTestGuest", "net marker write failed", it) }
        }
    }

    private fun tcp(host: String, port: Int): Map<String, String> {
        val fields = linkedMapOf<String, String>()
        val address = runCatching { InetAddress.getByName(host) }
        fields["resolved"] = address.fold({ it.hostAddress.orEmpty() }, ::error)
        val unavailable = address.exceptionOrNull()?.let(::error) ?: "error:not connected"
        fields["connect"] = unavailable
        fields["echo"] = unavailable
        fields["peer"] = unavailable
        if (address.isFailure) return fields
        Socket().use { socket ->
            fields["connect"] = observation {
                socket.connect(InetSocketAddress(address.getOrThrow(), port), 10_000)
                socket.soTimeout = 10_000
                "ok"
            }
            if (fields["connect"] != "ok") {
                fields["echo"] = fields.getValue("connect")
                fields["peer"] = fields.getValue("connect")
                return fields
            }
            fields["peer"] = "${socket.inetAddress.hostAddress}:${socket.port}"
            fields["echo"] = observation {
                socket.getOutputStream().write("ping".toByteArray())
                val bytes = ByteArray(4)
                DataInputStream(socket.getInputStream()).readFully(bytes)
                bytes.decodeToString()
            }
        }
        return fields
    }

    private fun observation(block: () -> String): String = runCatching(block).getOrElse(::error)
    private fun error(error: Throwable): String = "error:${error.javaClass.simpleName}:${error.message.orEmpty()}"
}
