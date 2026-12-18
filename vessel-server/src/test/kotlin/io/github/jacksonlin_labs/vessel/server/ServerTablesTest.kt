/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.process.ProcessKey
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The server-owned state (docs/01 §4): package set, slot table, job table — persistence and agreement. */
class ServerTablesTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A record whose base APK exists (a record whose APK is gone is dropped on load). */
    private fun record(vuid: Int, pkg: String, root: File, splits: List<String> = emptyList()) = GuestRecord(
        vuid = vuid, key = Vuid.key(pkg, null), packageName = pkg, userId = 0, abi = "x86_64",
        envRoot = root.absolutePath, apkPath = File(root, "app/$pkg/base.apk").apply { parentFile.mkdirs(); writeText("apk") }.absolutePath,
        splitNames = splits, splitPaths = splits.map { File(root, "app/$pkg/split_$it.apk").absolutePath },
    )

    @Test fun the_package_set_and_vuids_survive_a_server_restart() {
        val system = tmp.newFolder("system")
        val root = tmp.newFolder("vessel")
        val first = PackageTable(system, root)
        val a = first.allocateVuid(Vuid.key("com.a", null))
        val b = first.allocateVuid(Vuid.key("com.b", null))
        first.put(record(a, "com.a", root, splits = listOf("config.fr", "feature")))
        first.put(record(b, "com.b", root))
        first.remove(b)

        val restarted = PackageTable(system, root)
        assertEquals(listOf("com.a"), restarted.list().map { it.packageName })
        assertEquals(listOf("config.fr", "feature"), restarted.byVuid(a)!!.splitNames)
        // An uninstalled package keeps its vuid for a reinstall; a new package gets a fresh one.
        assertEquals(b, restarted.allocateVuid(Vuid.key("com.b", null)))
        assertEquals(b + 1, restarted.allocateVuid(Vuid.key("com.c", null)))
    }

    @Test fun a_record_whose_apk_is_gone_is_dropped_on_load_keeping_its_vuid() {
        val system = tmp.newFolder("system")
        val root = tmp.newFolder("vessel")
        val table = PackageTable(system, root)
        val a = table.allocateVuid(Vuid.key("com.a", null))
        val rec = record(a, "com.a", root)
        table.put(rec)
        File(rec.apkPath).delete()
        val restarted = PackageTable(system, root)
        assertTrue(restarted.list().isEmpty())
        assertEquals(a, restarted.allocateVuid(Vuid.key("com.a", null)))
    }

    @Test fun a_record_must_carry_the_vuid_allocated_to_its_key() {
        val table = PackageTable(tmp.newFolder("system"), tmp.newFolder("vessel"))
        table.allocateVuid(Vuid.key("com.a", null))
        val wrong = runCatching { table.put(record(Vuid.FIRST_VUID + 5, "com.a", tmp.root)) }
        assertTrue(wrong.isFailure)
    }

    @Test fun migrates_the_launchers_legacy_index() {
        val root = tmp.newFolder("vessel")
        val system = File(root, "system").apply { mkdirs() }
        File(system, "guests.tsv").writeText("pkg:org.fossify.math\t10003\torg.fossify.math\t-")
        File(root, "app/org.fossify.math").mkdirs()
        File(root, "app/org.fossify.math/base.apk").writeText("apk")
        val table = PackageTable(system, root)
        val migrated = table.byPackage("org.fossify.math").single()
        assertEquals(10003, migrated.vuid)
        assertEquals(File(root, "app/org.fossify.math/base.apk").absolutePath, migrated.apkPath)
        assertEquals(10004, table.allocateVuid(Vuid.key("com.next", null)))
    }

    @Test fun every_process_sees_one_slot_table_and_a_dead_process_frees_its_slot() {
        val slots = SlotTable(2)
        val a = ProcessKey(Vuid(10000), "com.a")
        val b = ProcessKey(Vuid(10001), "com.b")
        val c = ProcessKey(Vuid(10002), "com.c")

        val ga = slots.acquire(a)
        assertTrue(ga.started)
        assertEquals(ga.slot, slots.acquire(a).slot)
        val gb = slots.acquire(b)
        assertNotEquals(ga.slot, gb.slot)

        val gen = slots.attach(ga.slot, a)
        slots.processDied(ga.slot, gen)
        assertEquals(-1, slots.slotOf(a))
        val gc = slots.acquire(c)
        assertEquals("the freed slot is reused", ga.slot, gc.slot)
    }

    @Test fun the_runtime_grid_holds_eight_guest_processes_before_evicting() {
        val slots = SlotTable(VServerBootstrap.slotCount)
        for (slot in 0 until 8) {
            val grant = slots.acquire(ProcessKey(Vuid(10000 + slot), "com.guest$slot"))
            assertEquals(slot, grant.slot)
            assertTrue(grant.started)
            assertNull(grant.evicted)
        }
        val next = slots.acquire(ProcessKey(Vuid(10008), "com.next"))
        assertEquals(0, next.slot)
        assertEquals(ProcessKey(Vuid(10000), "com.guest0"), next.evicted)
    }

    @Test fun a_late_death_notice_does_not_free_a_slot_a_newer_process_holds() {
        val slots = SlotTable(1)
        val a = ProcessKey(Vuid(10000), "com.a")
        val b = ProcessKey(Vuid(10001), "com.b")
        val slot = slots.acquire(a).slot
        val oldGen = slots.attach(slot, a)
        val gb = slots.acquire(b) // evicts a
        assertEquals(slot, gb.slot)
        assertEquals(a, gb.evicted)
        slots.processDied(slot, oldGen) // a's process dies after b took the slot
        assertEquals(b, slots.identityOf(slot))
    }

    @Test fun an_attach_adopts_what_really_runs_in_a_slot() {
        val slots = SlotTable(2)
        val a = ProcessKey(Vuid(10000), "com.a")
        val b = ProcessKey(Vuid(10001), "com.b")
        val slot = slots.acquire(a).slot
        slots.attach(slot, b) // the system restarted b's task in a's slot
        assertEquals(b, slots.identityOf(slot))
        assertEquals(-1, slots.slotOf(a))
    }

    @Test fun a_slot_hands_out_stub_services_per_guest_service_and_clears_them_for_a_new_guest() {
        val slots = SlotTable(2, serviceStubs = 2)
        val a = ProcessKey(Vuid(10000), "com.a:remote")
        val b = ProcessKey(Vuid(10001), "com.b")
        val slot = slots.acquire(a).slot
        assertEquals(0, slots.assignServiceStub(slot, a, "com.a.Sync"))
        assertEquals(1, slots.assignServiceStub(slot, a, "com.a.Play"))
        assertEquals("the same Service keeps its stub", 0, slots.assignServiceStub(slot, a, "com.a.Sync"))
        assertEquals("the pool is full", -1, slots.assignServiceStub(slot, a, "com.a.Third"))
        assertEquals(a to "com.a.Play", slots.serviceStubOf(slot, 1))

        // The process dies: its assignments stay (a sticky Service may be restarted into the slot).
        val gen = slots.attach(slot, a)
        slots.processDied(slot, gen)
        assertEquals(a to "com.a.Sync", slots.serviceStubOf(slot, 0))
        // The slot goes to someone else: they are dropped.
        slots.attach(slot, b)
        assertNull(slots.serviceStubOf(slot, 0))
    }

    @Test fun guest_job_ids_never_collide_and_survive_a_restart() {
        val system = tmp.newFolder("system")
        val jobs = JobTable(system)
        val g1 = jobs.toGlobal(10000, 1, "com.a", "com.a.Sync")
        val g2 = jobs.toGlobal(10001, 1, "com.b", "com.b.Sync")
        assertNotEquals(g1, g2)
        assertEquals(g1, jobs.toGlobal(10000, 1, "com.a", "com.a.Sync"))

        val restarted = JobTable(system)
        assertEquals(JobTable.Entry(10001, 1, "com.b", "com.b.Sync"), restarted.fromGlobal(g2))
        assertEquals(g2, restarted.forget(10001, 1))
        assertNull(JobTable(system).fromGlobal(g2))
        restarted.forgetAll(10000)
        assertNull(JobTable(system).fromGlobal(g1))
    }

    /** A table file the device lost power over (seen after an emulator was killed): the server still starts. */
    @Test fun damaged_table_files_cost_records_not_the_server() {
        val system = tmp.newFolder("system")
        val root = tmp.newFolder("vessel")
        val first = PackageTable(system, root)
        val a = first.allocateVuid(Vuid.key("com.a", null))
        first.put(record(a, "com.a", root))
        val garbage = byteArrayOf(0x0a, 0x20, 0xfc.toByte(), 0xe3.toByte(), 0x0a, 0x09, 0x75, 0x78, 0x09, 0x0a)
        File(system, "uids.tsv").appendBytes(garbage + "com.x\tnot-a-number\n".toByteArray())
        File(system, "packages.tsv").appendBytes(garbage)
        File(system, "jobs.tsv").writeBytes(garbage + "1\t2\n".toByteArray())

        val restarted = PackageTable(system, root)
        assertEquals(listOf("com.a"), restarted.list().map { it.packageName })
        assertEquals(a, restarted.allocateVuid(Vuid.key("com.a", null)))
        assertEquals(a + 1, restarted.allocateVuid(Vuid.key("com.b", null)))
        assertNull(JobTable(system).fromGlobal(1))
        // The next write replaces the damaged file with a clean one.
        assertTrue(File(system, "uids.tsv").readLines().all { it.split('\t').size == 2 && it.split('\t')[1].toIntOrNull() != null })
    }
}
