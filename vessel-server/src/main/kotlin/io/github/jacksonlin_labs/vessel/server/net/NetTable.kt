/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import io.github.jacksonlin_labs.vessel.server.TableFile
import java.io.File

enum class NetPolicy { DIRECT, PROXY, PROVIDER }

enum class Scheme { SOCKS5, HTTP }

sealed interface Egress {
    data class App(val vuid: Int, val port: Int, val autoStart: Boolean) : Egress
    data class Address(val scheme: Scheme, val host: String, val port: Int) : Egress
}

/** Framework-free network policy store. Publish changes only after the atomic write succeeds. */
class NetTable(
    systemDir: File,
    private val writeTable: (File, List<String>) -> Unit = TableFile::write,
) {
    private val lock = Any()
    private val file = File(systemDir, "net.tsv")
    private val loanFile = File(systemDir, "net-loan.tsv")
    private var policies: Map<Int, NetPolicy> = emptyMap()
    private var exit: Egress? = null
    val readOnly: Boolean

    init {
        val lines = TableFile.read(file)
        var invalid = file.exists() && lines.firstOrNull() != "#net\t1"
        val parsed = sortedMapOf<Int, NetPolicy>()
        val seen = mutableSetOf<Int>()
        for ((index, line) in lines.withIndex()) {
            if (index == 0 && line.startsWith("#net\t")) continue
            try {
                val fields = line.split('\t')
                when (fields[0]) {
                    "policy" -> {
                        require(fields.size == 3)
                        val vuid = fields[1].toInt()
                        val policy = NetPolicy.valueOf(fields[2])
                        require(seen.add(vuid))
                        if (policy != NetPolicy.DIRECT) parsed[vuid] = policy
                    }
                    "egress" -> {
                        require(exit == null)
                        exit = decode(fields)
                    }
                    else -> throw IllegalArgumentException("unknown network record")
                }
            } catch (_: IllegalArgumentException) {
                invalid = true
            }
        }
        // A provider is meaningful only as the selected App exit. Do not repair inconsistent files.
        val app = exit as? Egress.App
        if (parsed.filterValues { it == NetPolicy.PROVIDER }.keys != setOfNotNull(app?.vuid)) invalid = true
        policies = parsed.toMap()
        readOnly = invalid
    }

    fun policyOf(vuid: Int): NetPolicy = synchronized(lock) { policies[vuid] ?: NetPolicy.DIRECT }

    fun egress(): Egress? = synchronized(lock) { exit }

    fun proxiedInstances(): Set<Int> = synchronized(lock) {
        policies.filterValues { it == NetPolicy.PROXY }.keys.toSet()
    }

    fun setPolicy(vuid: Int, policy: NetPolicy): Unit = synchronized(lock) {
        checkWritable()
        require(policy != NetPolicy.PROVIDER) { "select an App exit to assign PROVIDER" }
        require((exit as? Egress.App)?.vuid != vuid) { "the selected App exit must remain PROVIDER" }
        val next = policies.toMutableMap()
        if (policy == NetPolicy.DIRECT) next.remove(vuid) else next[vuid] = policy
        persist(next, exit)
    }

    /** Select [egress] (null clears it); ends a loan ([lend]) without restoring. */
    fun setEgress(egress: Egress?): Unit = synchronized(lock) {
        select(egress)
        loanFile.delete()
    }

    /**
     * Select [egress] on loan (a device test's temporary exit): the exit selected before the first of
     * consecutive loans is kept in `net-loan.tsv` until [restoreLoan] puts it back or [setEgress] ends
     * the loan. Kept on disk so a loan whose holder died with the whole process group (a force-stop, a
     * new instrumentation run) is still restored, at the next start.
     */
    fun lend(egress: Egress): Unit = synchronized(lock) {
        checkWritable()
        validate(egress)
        if (!loanFile.exists()) writeTable(loanFile, listOf("#net-loan\t1") + (exit?.let(::encode) ?: "none"))
        select(egress)
    }

    /**
     * End an outstanding loan by selecting the exit from before it — or none, if [available] says that
     * exit is gone. Returns whether there was a loan.
     */
    fun restoreLoan(available: (Egress) -> Boolean = { true }): Boolean = synchronized(lock) {
        if (!loanFile.exists()) return false
        checkWritable()
        val lines = TableFile.read(loanFile)
        val previous = runCatching {
            require(lines.firstOrNull() == "#net-loan\t1" && lines.size == 2)
            if (lines[1] == "none") null else decode(lines[1].split('\t'))
        }.getOrNull()
        select(previous?.takeIf(available))
        loanFile.delete()
        true
    }

    fun removeInstance(vuid: Int): Unit = synchronized(lock) {
        checkWritable()
        persist(policies.filterKeys { it != vuid }, exit.takeUnless { (it as? Egress.App)?.vuid == vuid })
    }

    private fun select(egress: Egress?) {
        checkWritable()
        if (egress != null) validate(egress)
        val next = policies.toMutableMap()
        (exit as? Egress.App)?.let { next.remove(it.vuid) }
        (egress as? Egress.App)?.let { next[it.vuid] = NetPolicy.PROVIDER }
        persist(next, egress)
    }

    private fun decode(fields: List<String>): Egress {
        require(fields.size == 6 && fields[0] == "egress")
        val port = fields[4].toInt()
        require(fields[5] == "0" || fields[5] == "1")
        val value = when (fields[1]) {
            "APP" -> {
                require(fields[3] == "127.0.0.1")
                Egress.App(fields[2].toInt(), port, fields[5] == "1")
            }
            "ADDRESS" -> Egress.Address(when (fields[2]) {
                "socks5" -> Scheme.SOCKS5
                "http" -> Scheme.HTTP
                else -> throw IllegalArgumentException("unknown exit scheme")
            }, fields[3], port)
            else -> throw IllegalArgumentException("unknown exit type")
        }
        validate(value)
        return value
    }

    private fun encode(egress: Egress): String = when (egress) {
        is Egress.App -> "egress\tAPP\t${egress.vuid}\t127.0.0.1\t${egress.port}\t${if (egress.autoStart) 1 else 0}"
        is Egress.Address -> "egress\tADDRESS\t${egress.scheme.name.lowercase()}\t${egress.host}\t${egress.port}\t0"
    }

    private fun checkWritable() = check(!readOnly) { "network table is read-only" }

    private fun validate(egress: Egress) {
        val port = when (egress) {
            is Egress.App -> egress.port
            is Egress.Address -> {
                require(egress.host.isNotBlank() && egress.host.none { it == '\t' || it == '\n' || it == '\r' }) {
                    "invalid exit host"
                }
                egress.port
            }
        }
        require(port in 1..65535) { "invalid exit port" }
    }

    private fun persist(next: Map<Int, NetPolicy>, nextExit: Egress?) {
        val lines = mutableListOf("#net\t1")
        next.toSortedMap().forEach { (vuid, policy) -> lines += "policy\t$vuid\t${policy.name}" }
        nextExit?.let { lines += encode(it) }
        writeTable(file, lines)
        policies = next.toMap()
        exit = nextExit
    }
}
