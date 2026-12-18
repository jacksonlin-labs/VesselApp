/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.pm.install.ApkParser
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class InstanceCreationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = VPackage("com.example.app", 1, "1", null, 31, 36, false,
        emptyList(), emptyList(), emptySet(), null, false, null)
    private val parser = ApkParser { pkg }
    private val device = DeviceProfile(37, listOf("arm64-v8a"), false, 4)
    private class Crash : Error()
    private fun service(table: PackageTable, env: VEnvironment, checkpoint: (String) -> Unit = {}) =
        InstanceCreation(table, env, parser, device, checkpoint, verify = {})
    private fun input() = tmp.newFile().apply { writeText("APK") }

    @Test fun creates_empty_sibling_enforces_limit_and_never_recycles_removed_identity() {
        val env = VEnvironment(tmp.newFolder())
        val table = PackageTable(env.systemDir, env.root)
        val creator = service(table, env)
        val apk = input()
        val first = creator.install(listOf(apk))
        File(env.dataDir(first.userId, pkg.packageName), "account").writeText("private")
        val second = creator.clone(first.vuid)
        assertEquals(first.apkPath, second.apkPath)
        assertNotEquals(first.vuid, second.vuid)
        assertEquals(1, first.badge)
        assertEquals(2, second.badge)
        assertTrue(env.dataDir(second.userId, pkg.packageName).listFiles()!!.isEmpty())
        assertTrue(runCatching { creator.clone(first.vuid) }.isFailure)
        assertEquals(first, creator.install(listOf(apk)))
        assertTrue(runCatching { creator.install(listOf(input().apply { writeText("changed") })) }.isFailure)
        assertEquals("APK", File(first.apkPath).readText())
        InstanceRemoval(table) {}.remove(second.vuid)
        val replacement = creator.clone(first.vuid)
        assertNotEquals(second.vuid, replacement.vuid)
        assertEquals(2, replacement.badge)
        assertNotEquals(second.userId, replacement.userId)
        assertNull(table.byVuid(second.vuid))
        assertEquals("private", File(env.dataDir(first.userId, pkg.packageName), "account").readText())
    }

    @Test fun restart_rolls_back_each_unpublished_install_phase_and_preserves_commit() {
        for (phase in listOf("journaled", "staged", "promoted", "prepared", "published")) {
            val env = VEnvironment(tmp.newFolder())
            val table = PackageTable(env.systemDir, env.root)
            val creator = service(table, env) { if (it == phase) throw Crash() }
            try { creator.install(listOf(input())); fail("crash expected") } catch (_: Crash) { }
            val restarted = PackageTable(env.systemDir, env.root)
            service(restarted, env).recover()
            if (phase == "published") {
                assertEquals(1, restarted.list().size)
                assertEquals("APK", File(restarted.list().single().apkPath).readText())
                assertTrue(env.dataDir(restarted.list().single().userId, pkg.packageName).isDirectory)
            } else {
                assertTrue(restarted.list().isEmpty())
                assertFalse(env.appDir(pkg.packageName).exists())
                assertTrue(File(env.root, "data/user").walkTopDown().none { it.isDirectory && it.name == pkg.packageName })
                assertNotNull(service(restarted, env).install(listOf(input())))
            }
            assertTrue(File(env.systemDir, "creations").listFiles()!!.isEmpty())
        }
    }

    @Test fun failed_clone_recovery_preserves_sibling_data_and_shared_code() {
        val env = VEnvironment(tmp.newFolder())
        val table = PackageTable(env.systemDir, env.root)
        val first = service(table, env).install(listOf(input()))
        File(env.dataDir(first.userId, pkg.packageName), "account").writeText("keep")
        try { service(table, env) { if (it == "prepared") throw Crash() }.clone(first.vuid); fail() } catch (_: Crash) { }
        val restarted = PackageTable(env.systemDir, env.root)
        service(restarted, env).recover()
        assertEquals(listOf(first), restarted.list())
        assertEquals("APK", File(first.apkPath).readText())
        assertEquals("keep", File(env.dataDir(first.userId, pkg.packageName), "account").readText())
        assertNotNull(service(restarted, env).clone(first.vuid))
    }

    @Test fun metadata_commit_failure_rolls_back_files_and_allows_retry() {
        val env = VEnvironment(tmp.newFolder())
        var failCommit = true
        val table = PackageTable(env.systemDir, env.root) { file, lines ->
            if (file.name == "packages.tsv" && failCommit) throw IOException("disk full")
            TableFile.write(file, lines)
        }
        assertTrue(runCatching { service(table, env).install(listOf(input())) }.isFailure)
        assertTrue(table.list().isEmpty())
        assertFalse(env.appDir(pkg.packageName).exists())
        failCommit = false
        assertNotNull(service(table, env).install(listOf(input())))
    }

    @Test fun retry_after_commit_returns_the_same_clone_and_deleted_requests_cannot_recreate_it() {
        val env = VEnvironment(tmp.newFolder())
        val table = PackageTable(env.systemDir, env.root)
        val first = service(table, env).install(listOf(input()))
        val request = java.util.UUID.randomUUID().toString()
        try { service(table, env) { if (it == "published") throw Crash() }.clone(first.vuid, request); fail() } catch (_: Crash) { }
        val restarted = PackageTable(env.systemDir, env.root)
        val creator = service(restarted, env)
        val second = creator.clone(first.vuid, request)
        assertEquals(2, restarted.list().size)
        assertEquals(second, creator.clone(first.vuid, request))
        InstanceRemoval(restarted) {}.remove(second.vuid)
        assertTrue(runCatching { creator.clone(first.vuid, request) }.isFailure)
        assertEquals(1, restarted.list().size)
    }

    @Test fun instance_labels_round_trip_without_changing_identity_or_storage() {
        val env = VEnvironment(tmp.newFolder())
        val table = PackageTable(env.systemDir, env.root)
        val first = service(table, env).install(listOf(input()))
        val named = first.copy(displayName = "工作账号", favorite = true)
        table.put(named)
        assertEquals(named, PackageTable(env.systemDir, env.root).byVuid(first.vuid))
        assertEquals(first.apkPath, named.apkPath)
        assertTrue(runCatching { first.copy(displayName = "bad\tname") }.isFailure)
        assertTrue(runCatching { first.copy(displayName = "x".repeat(65)) }.isFailure)
    }

    @Test fun unregistered_existing_code_is_preserved_for_explicit_recovery() {
        val env = VEnvironment(tmp.newFolder())
        val old = File(env.appDir(pkg.packageName), "base.apk")
        old.parentFile.mkdirs(); old.writeText("preserve")
        val table = PackageTable(env.systemDir, env.root)
        assertTrue(runCatching { service(table, env).install(listOf(input())) }.isFailure)
        assertEquals("preserve", old.readText())
        assertTrue(table.list().isEmpty())
    }

    @Test fun unified_add_replays_first_and_second_commit_without_duplicate_instances() {
        val env = VEnvironment(tmp.newFolder()); val table = PackageTable(env.systemDir, env.root)
        val apks = listOf(input()); val id = java.util.UUID.randomUUID().toString()
        try { service(table, env) { if (it == "published") throw Crash() }.add(apks, id, "工作"); fail() } catch (_: Crash) { }
        val restarted = PackageTable(env.systemDir, env.root); val creator = service(restarted, env)
        val first = creator.add(apks, id, "工作")
        assertEquals("工作", first.displayName); assertEquals(first, creator.add(apks, id, "工作")); assertEquals(1, restarted.list().size)
        val secondId = java.util.UUID.randomUUID().toString()
        val second = creator.add(apks, secondId, "生活")
        assertEquals(second, creator.add(apks, secondId, "生活")); assertEquals(2, restarted.list().size)
        assertEquals(second, creator.add(listOf(File(env.root, "discarded.apk")), secondId, "生活"))
        assertTrue(runCatching { creator.add(apks, java.util.UUID.randomUUID().toString(), "third") }.isFailure)
        InstanceRemoval(restarted) {}.remove(first.vuid)
        assertTrue(runCatching { creator.add(apks, id, "工作") }.isFailure)
    }
}
