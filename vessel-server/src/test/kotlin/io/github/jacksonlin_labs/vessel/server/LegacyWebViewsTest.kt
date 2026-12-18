/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.server

import io.github.jacksonlin_labs.vessel.core.env.*
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.pm.install.ApkParser
import io.github.jacksonlin_labs.vessel.pm.model.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LegacyWebViewsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = VPackage("com.example.app", 1, "1", null, 31, 36, false, emptyList(), emptyList(), emptySet(), null, false, null)
    @Test fun never_launched_legacy_processes_clear_without_touching_sibling_or_link_target() {
        val host = tmp.newFolder(); val env = VEnvironment(File(host, "files/vessel")); val table = PackageTable(env.systemDir, env.root)
        val apk = File(env.appDir(pkg.packageName), "base.apk").apply { parentFile!!.mkdirs(); writeText("old") }
        val r = GuestRecord(10000, "legacy", pkg.packageName, 0, null, env.root.path, apk.path)
        table.put(r)
        val other = File(host, "app_webview_other").apply { mkdirs() }; File(other, "cookie").writeText("keep")
        val names = listOf(pkg.packageName, pkg.packageName + ":remote")
        names.forEach { File(host, WebViewStorage.legacyDirectory(it)).mkdirs() }
        // Windows hosts without Developer Mode cannot create symlinks; there only the link-free part runs.
        runCatching { java.nio.file.Files.createSymbolicLink(File(host, WebViewStorage.legacyDirectory(names[1]) + "/link").toPath(), other.toPath()) }
        val parser = ApkParser { pkg.copy(applicationProcess = names[1]) }
        val legacy = LegacyWebViews(host, table, File(env.systemDir, "legacy.tsv"), parser)
        legacy.remember(r)
        // Removal may have reclaimed code and then failed to publish metadata. Retrying still knows the old processes.
        apk.delete()
        legacy.clear(r)
        names.forEach { assertFalse(File(host, WebViewStorage.legacyDirectory(it)).exists()) }
        assertEquals("keep", File(other, "cookie").readText())
    }
    @Test fun sanitized_process_collision_fails_before_any_cleanup_and_old_inventory_survives_update() {
        val host = tmp.newFolder(); val env = VEnvironment(File(host, "files/vessel")); val table = PackageTable(env.systemDir, env.root)
        fun add(id: Int, name: String): GuestRecord {
            val apk = File(env.appDir(name), "base.apk").apply { parentFile!!.mkdirs(); writeText(name) }
            return GuestRecord(id, name, name, 0, null, env.root.path, apk.path).also(table::put)
        }
        val a = add(10000, "com.a"); val b = add(10001, "com.b")
        var version = 1
        val parser = ApkParser { f -> pkg.copy(packageName = f.readText(), applicationProcess = if (version == 2) "changed" else if (f.readText() == "com.a") "shared:process" else "shared_process") }
        val legacy = LegacyWebViews(host, table, File(env.systemDir, "legacy.tsv"), parser)
        legacy.remember(a)
        val directory = File(host, WebViewStorage.legacyDirectory("shared:process")).apply { mkdirs() }
        File(directory, "cookie").writeText("keep")
        assertTrue(runCatching { legacy.clear(a) }.isFailure)
        assertTrue(runCatching { legacy.migrate(b, "shared_process") }.isFailure)
        version = 2
        assertTrue(runCatching { legacy.clear(a) }.isFailure)
        assertEquals("keep", File(directory, "cookie").readText())
    }
}
