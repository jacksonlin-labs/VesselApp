/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.Bundle

/** UI-side validation and the IVNetService exit wire format. Fields stay pure for JVM tests. */
internal object NetworkSettings {
    sealed interface Exit {
        val port: Int
        data class App(val vuid: Int, override val port: Int, val autoStart: Boolean = true) : Exit
        data class Address(val scheme: String, val host: String, override val port: Int) : Exit
    }

    fun port(value: String): Int? = value.trim().takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1..65535 }

    fun app(vuid: Int, port: String, autoStart: Boolean = true): Exit.App? =
        port(port)?.takeIf { vuid >= 0 }?.let { Exit.App(vuid, it, autoStart) }

    fun address(scheme: String, host: String, port: String): Exit.Address? {
        val cleanHost = host.trim()
        if (scheme !in setOf("socks5", "http") || cleanHost.isBlank() ||
            cleanHost.any { it.isWhitespace() || it.isISOControl() }) return null
        return port(port)?.let { Exit.Address(scheme, cleanHost, it) }
    }

    fun fields(exit: Exit): Map<String, Any> = when (exit) {
        is Exit.App -> mapOf("kind" to "app", "vuid" to exit.vuid, "port" to exit.port, "autoStart" to exit.autoStart)
        is Exit.Address -> mapOf("kind" to "address", "scheme" to exit.scheme, "host" to exit.host, "port" to exit.port)
    }

    fun parse(fields: Map<String, Any?>): Exit? {
        val port = (fields["port"] as? Int)?.toString() ?: return null
        return when (fields["kind"]) {
            "app" -> app(fields["vuid"] as? Int ?: return null, port, fields["autoStart"] as? Boolean ?: true)
            "address" -> address(fields["scheme"] as? String ?: return null, fields["host"] as? String ?: return null, port)
            else -> null
        }
    }

    fun toBundle(exit: Exit?): Bundle? = exit?.let { value ->
        Bundle().apply {
            fields(value).forEach { (key, field) ->
                when (field) {
                    is String -> putString(key, field)
                    is Int -> putInt(key, field)
                    is Boolean -> putBoolean(key, field)
                }
            }
        }
    }

    fun fromBundle(bundle: Bundle?): Exit? = bundle?.let {
        parse(mapOf("kind" to it.getString("kind"), "vuid" to it.getInt("vuid", -1),
            "port" to it.getInt("port"), "autoStart" to it.getBoolean("autoStart", true),
            "scheme" to it.getString("scheme"), "host" to it.getString("host")))
    }
}
