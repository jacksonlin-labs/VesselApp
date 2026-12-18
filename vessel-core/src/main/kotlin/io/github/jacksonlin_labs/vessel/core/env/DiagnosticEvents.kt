/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.core.env

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/** Bounded multi-process journal of allowlisted codes. Never stores exception messages or identifiers. */
class DiagnosticEvents(private val directory: File) {
    data class Event(val time: Long, val operation: String, val result: String)
    fun record(operation: String, result: String) {
        require(operation in OPERATIONS && result in RESULTS)
        directory.mkdirs()
        val tmp = File(directory, ".${UUID.randomUUID()}.tmp")
        tmp.outputStream().use { it.write("${System.currentTimeMillis()}\t$operation\t$result".toByteArray()); it.fd.sync() }
        Files.move(tmp.toPath(), File(directory, "${System.currentTimeMillis()}-${UUID.randomUUID()}.event").toPath(), ATOMIC_MOVE)
        directory.listFiles().orEmpty().filter { it.name.endsWith(".event") }.sortedByDescending { it.name }.drop(50).forEach { it.delete() }
    }
    fun read(): List<Event> = directory.listFiles().orEmpty().filter { it.name.endsWith(".event") }
        .sortedByDescending { it.name }.take(50).mapNotNull { file -> runCatching {
            val p = file.readText().split('\t')
            require(p.size == 3 && p[1] in OPERATIONS && p[2] in RESULTS)
            Event(p[0].toLong(), p[1], p[2])
        }.getOrNull() }
    companion object {
        val OPERATIONS = setOf("add", "update", "check", "stop", "cache", "reset", "remove", "launch", "profile", "notification", "host_crash", "guest_crash", "server_crash")
        val RESULTS = setOf("ok", "signature", "downgrade", "legacy", "storage", "engine", "permission", "other", "java_crash")
        fun failure(error: Throwable): String {
            val message = error.message.orEmpty()
            return when {
                "签名" in message -> "signature"
                "降级" in message -> "downgrade"
                "WebView" in message -> "legacy"
                error is java.io.IOException -> "storage"
                error is SecurityException -> "permission"
                "engine" in message.lowercase() -> "engine"
                else -> "other"
            }
        }
    }
}
