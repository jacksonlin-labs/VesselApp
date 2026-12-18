/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server.net

import io.github.jacksonlin_labs.vessel.server.TableFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class NetTableTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun app_policies_round_trip_with_a_versioned_deterministic_table() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        assertFalse(table.readOnly)
        assertNull(table.egress())
        assertEquals(NetPolicy.DIRECT, table.policyOf(42))
        assertTrue(table.proxiedInstances().isEmpty())
        table.setPolicy(12, NetPolicy.PROXY)
        table.setPolicy(10, NetPolicy.PROXY)
        table.setPolicy(12, NetPolicy.DIRECT)
        table.setEgress(Egress.App(20, 7890, true))
        assertEquals(listOf("#net\t1", "policy\t10\tPROXY", "policy\t20\tPROVIDER",
            "egress\tAPP\t20\t127.0.0.1\t7890\t1"), File(system, "net.tsv").readLines())
        val restarted = NetTable(system)
        assertFalse(restarted.readOnly)
        assertEquals(NetPolicy.DIRECT, restarted.policyOf(12))
        assertEquals(NetPolicy.PROVIDER, restarted.policyOf(20))
        assertEquals(setOf(10), restarted.proxiedInstances())
        assertEquals(Egress.App(20, 7890, true), restarted.egress())
    }

    @Test fun both_address_schemes_and_app_autostart_false_round_trip() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        for (scheme in Scheme.entries) {
            val address = Egress.Address(scheme, "::1", 65535)
            table.setEgress(address)
            assertEquals(address, NetTable(system).egress())
            assertEquals("egress\tADDRESS\t${scheme.name.lowercase()}\t::1\t65535\t0",
                File(system, "net.tsv").readLines().last())
        }
        table.setEgress(Egress.App(1, 1, false))
        assertEquals(Egress.App(1, 1, false), NetTable(system).egress())
        table.setEgress(null)
        assertNull(NetTable(system).egress())
        assertEquals(listOf("#net\t1"), File(system, "net.tsv").readLines())
    }

    @Test fun switching_exits_restores_the_old_app_to_direct_and_promotes_the_new_app() {
        val table = NetTable(tmp.newFolder())
        table.setPolicy(1, NetPolicy.PROXY)
        table.setPolicy(2, NetPolicy.PROXY)
        table.setEgress(Egress.App(1, 7890, true))
        assertEquals(NetPolicy.PROVIDER, table.policyOf(1))
        assertEquals(setOf(2), table.proxiedInstances())
        table.setEgress(Egress.App(1, 7891, false))
        assertEquals(NetPolicy.PROVIDER, table.policyOf(1))
        table.setEgress(Egress.App(2, 7892, false))
        assertEquals(NetPolicy.DIRECT, table.policyOf(1))
        assertEquals(NetPolicy.PROVIDER, table.policyOf(2))
        table.setEgress(Egress.Address(Scheme.HTTP, "localhost", 8080))
        assertEquals(NetPolicy.DIRECT, table.policyOf(2))
        table.setEgress(Egress.App(1, 7890, true))
        table.setEgress(null)
        assertEquals(NetPolicy.DIRECT, table.policyOf(1))
    }

    @Test fun provider_can_only_be_assigned_by_selecting_an_app_exit() {
        val table = NetTable(tmp.newFolder())
        assertThrows(IllegalArgumentException::class.java) { table.setPolicy(1, NetPolicy.PROVIDER) }
        table.setEgress(Egress.App(1, 7890, true))
        for (policy in NetPolicy.entries) {
            assertThrows(IllegalArgumentException::class.java) { table.setPolicy(1, policy) }
        }
        assertEquals(NetPolicy.PROVIDER, table.policyOf(1))
        assertEquals(Egress.App(1, 7890, true), table.egress())
    }

    @Test fun removing_an_instance_drops_its_policy_and_only_clears_its_own_app_exit() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        table.setPolicy(1, NetPolicy.PROXY)
        table.setPolicy(2, NetPolicy.PROXY)
        table.setEgress(Egress.App(3, 7890, true))
        table.removeInstance(1)
        assertEquals(NetPolicy.DIRECT, table.policyOf(1))
        assertEquals(Egress.App(3, 7890, true), table.egress())
        table.removeInstance(3)
        assertNull(table.egress())
        assertEquals(NetPolicy.DIRECT, table.policyOf(3))
        assertEquals(setOf(2), NetTable(system).proxiedInstances())
        table.setEgress(Egress.Address(Scheme.SOCKS5, "exit.invalid", 1080))
        table.removeInstance(2)
        assertEquals(Egress.Address(Scheme.SOCKS5, "exit.invalid", 1080), NetTable(system).egress())
    }

    @Test fun invalid_ports_and_hosts_cannot_change_the_table() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        table.setEgress(Egress.App(1, 7890, false))
        val original = File(system, "net.tsv").readText()
        val invalid = listOf(-1, 0, 65536).flatMap { port -> listOf(
            Egress.App(2, port, true), Egress.Address(Scheme.HTTP, "host", port))
        } + listOf("", "  ", "host\tname", "host\nname", "host\rname").map {
            Egress.Address(Scheme.HTTP, it, 8080)
        }
        for (exit in invalid) {
            assertThrows(IllegalArgumentException::class.java) { table.setEgress(exit) }
            assertEquals(Egress.App(1, 7890, false), table.egress())
            assertEquals(NetPolicy.PROVIDER, table.policyOf(1))
            assertEquals(original, File(system, "net.tsv").readText())
        }
    }

    @Test fun unknown_version_preserves_parsed_records_but_rejects_every_mutation() {
        assertReadOnly("#net\t42\npolicy\t1\tPROXY\negress\tADDRESS\thttp\thost\t8080\t0")
    }

    @Test fun malformed_records_do_not_hide_valid_records_or_allow_a_rewrite() {
        val badLines = listOf("unknown", "policy\tbad\tPROXY", "policy\t2\tFUTURE", "policy\t2",
            "policy\t1\tPROXY", "egress\tAPP\t3\telsewhere\t1080\t1",
            "egress\tADDRESS\tftp\thost\t80\t0", "egress\tADDRESS\thttp\t \t80\t0",
            "egress\tADDRESS\thttp\thost\t0\t0", "egress\tADDRESS\thttp\thost\t80\t2",
            "egress\tADDRESS\thttp\thost\t80\t0\textra", "#net\t1")
        for (bad in badLines) assertReadOnly("#net\t1\npolicy\t1\tPROXY\n$bad\npolicy\t5\tPROXY")
        assertReadOnly("policy\t1\tPROXY") // missing header
        assertReadOnly("") // an existing empty file is not a new table
        assertReadOnly("#net\t1\npolicy\t1\tPROXY\npolicy\t3\tPROVIDER")
        assertReadOnly("#net\t1\npolicy\t1\tPROXY\negress\tAPP\t3\t127.0.0.1\t80\t0")
        assertReadOnly("#net\t1\npolicy\t1\tPROXY\negress\tADDRESS\thttp\thost\t80\t0\negress\tADDRESS\tsocks5\thost\t80\t0")
    }

    private fun assertReadOnly(contents: String) {
        val system = tmp.newFolder()
        val file = File(system, "net.tsv").apply { writeText(contents) }
        val table = NetTable(system) { _, _ -> fail("must not call the writer") }
        assertTrue(table.readOnly)
        if ("policy\t1\tPROXY" in contents) assertEquals(NetPolicy.PROXY, table.policyOf(1))
        if ("policy\t5\tPROXY" in contents) assertEquals(NetPolicy.PROXY, table.policyOf(5))
        assertThrows(IllegalStateException::class.java) { table.setPolicy(2, NetPolicy.DIRECT) }
        assertThrows(IllegalStateException::class.java) { table.setPolicy(2, NetPolicy.PROVIDER) }
        assertThrows(IllegalStateException::class.java) { table.setEgress(Egress.App(3, 80, false)) }
        assertThrows(IllegalStateException::class.java) { table.setEgress(null) }
        assertThrows(IllegalStateException::class.java) { table.removeInstance(1) }
        assertEquals(contents, file.readText())
    }

    @Test fun blank_lines_and_explicit_direct_policies_are_read_and_direct_is_not_written() {
        val system = tmp.newFolder()
        File(system, "net.tsv").writeText("\n#net\t1\n \npolicy\t1\tDIRECT\n\npolicy\t2\tPROXY\n")
        val table = NetTable(system)
        assertFalse(table.readOnly)
        assertEquals(NetPolicy.DIRECT, table.policyOf(1))
        table.setPolicy(2, NetPolicy.DIRECT)
        assertEquals(listOf("#net\t1"), File(system, "net.tsv").readLines())
    }

    @Test fun every_successful_mutation_including_noops_writes_the_whole_table() {
        val writes = mutableListOf<List<String>>()
        val table = NetTable(tmp.newFolder()) { file, lines ->
            assertEquals("net.tsv", file.name)
            writes += lines.toList()
        }
        table.setPolicy(1, NetPolicy.PROXY)
        table.setPolicy(1, NetPolicy.PROXY)
        table.setEgress(Egress.App(2, 1080, true))
        table.removeInstance(99)
        table.setEgress(null)
        table.removeInstance(1)
        assertEquals(6, writes.size)
        assertEquals(writes[0], writes[1])
        assertEquals(writes[2], writes[3])
        assertEquals(listOf("#net\t1", "policy\t1\tPROXY"), writes[4])
        assertEquals(listOf("#net\t1"), writes[5])
    }

    @Test fun a_throwing_writer_leaves_all_memory_and_disk_state_unchanged() {
        val system = tmp.newFolder()
        var failWrite = false
        val table = NetTable(system) { file, lines ->
            if (failWrite) throw IOException("injected write failure")
            TableFile.write(file, lines)
        }
        table.setPolicy(1, NetPolicy.PROXY)
        table.setEgress(Egress.App(2, 1080, true))
        val original = File(system, "net.tsv").readText()
        failWrite = true
        val mutations = listOf<() -> Unit>(
            { table.setPolicy(1, NetPolicy.DIRECT) }, { table.setPolicy(3, NetPolicy.PROXY) },
            { table.setEgress(Egress.App(1, 1081, false)) },
            { table.setEgress(Egress.Address(Scheme.HTTP, "host", 8080)) },
            { table.setEgress(null) }, { table.removeInstance(1) }, { table.removeInstance(2) },
        )
        for (mutation in mutations) {
            assertThrows(IOException::class.java) { mutation() }
            assertEquals(setOf(1), table.proxiedInstances())
            assertEquals(NetPolicy.PROVIDER, table.policyOf(2))
            assertEquals(NetPolicy.DIRECT, table.policyOf(3))
            assertEquals(Egress.App(2, 1080, true), table.egress())
            assertEquals(original, File(system, "net.tsv").readText())
        }
        failWrite = false
        table.setEgress(null)
        assertNull(NetTable(system).egress())
    }

    @Test fun concurrent_updates_are_not_lost_and_returned_sets_are_snapshots() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        table.setPolicy(0, NetPolicy.PROXY)
        val snapshot = table.proxiedInstances()
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (1..20).map { vuid -> executor.submit {
                assertTrue(start.await(5, TimeUnit.SECONDS))
                table.setPolicy(vuid, NetPolicy.PROXY)
                table.policyOf(vuid)
                table.egress()
                table.proxiedInstances()
            } }
            start.countDown()
            tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals((0..20).toSet(), NetTable(system).proxiedInstances())
            assertEquals(setOf(0), snapshot)
        } finally {
            executor.shutdownNow()
        }
    }
    @Test fun a_lent_exit_is_restored_after_a_restart_and_consecutive_loans_keep_the_first_previous() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        table.setEgress(Egress.App(20, 7890, true))
        table.lend(Egress.Address(Scheme.SOCKS5, "127.0.0.1", 40000))
        table.lend(Egress.Address(Scheme.SOCKS5, "127.0.0.1", 40001))
        assertEquals(NetPolicy.DIRECT, table.policyOf(20))
        // The holder died with the process group: the next start finds the loan on disk.
        val restarted = NetTable(system)
        assertEquals(Egress.Address(Scheme.SOCKS5, "127.0.0.1", 40001), restarted.egress())
        assertTrue(restarted.restoreLoan())
        assertEquals(Egress.App(20, 7890, true), restarted.egress())
        assertEquals(NetPolicy.PROVIDER, restarted.policyOf(20))
        assertFalse(File(system, "net-loan.tsv").exists())
        assertFalse(NetTable(system).restoreLoan())
    }

    @Test fun setting_the_exit_ends_a_loan_without_restoring() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        table.lend(Egress.Address(Scheme.HTTP, "127.0.0.1", 40000))
        table.setEgress(Egress.Address(Scheme.SOCKS5, "10.0.0.2", 1080))
        assertFalse(table.restoreLoan())
        assertEquals(Egress.Address(Scheme.SOCKS5, "10.0.0.2", 1080), NetTable(system).egress())
    }

    @Test fun a_loan_over_no_exit_restores_none_and_an_unavailable_previous_app_is_not_restored() {
        val system = tmp.newFolder()
        val table = NetTable(system)
        table.lend(Egress.Address(Scheme.SOCKS5, "127.0.0.1", 40000))
        assertTrue(table.restoreLoan())
        assertNull(table.egress())
        table.setEgress(Egress.App(7, 7890, true))
        table.lend(Egress.Address(Scheme.SOCKS5, "127.0.0.1", 40000))
        assertTrue(table.restoreLoan { it !is Egress.App || it.vuid != 7 })
        assertNull(NetTable(system).egress())
        assertEquals(NetPolicy.DIRECT, table.policyOf(7))
    }
}
