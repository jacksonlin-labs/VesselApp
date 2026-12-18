/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core

import io.github.jacksonlin_labs.vessel.core.env.InstanceStorage
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.env.WebViewNamespace
import io.github.jacksonlin_labs.vessel.core.env.WebViewStorage
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class InstanceStorageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = "com.example.guest"
    private fun write(dir: File, path: String, value: String = "kept"): File =
        File(dir, path).apply { parentFile.mkdirs(); writeText(value) }
    /** Windows hosts without Developer Mode cannot create symlinks; the guarded behavior is Linux (Android) only. */
    private fun link(link: File, target: File) {
        val made = runCatching { Files.createSymbolicLink(link.toPath(), target.toPath()) }
        Assume.assumeTrue("symlinks unavailable on this host: ${made.exceptionOrNull()?.message}", made.isSuccess)
    }

    @Test fun cleanup_is_scoped_to_one_instance_including_all_external_areas() {
        val env = VEnvironment(tmp.newFolder("vessel"))
        val first = InstanceStorage(env, 0, pkg)
        val second = InstanceStorage(env, 1, pkg)
        first.prepare(); second.prepare()
        first.dataRoots.forEach { write(it, "files/data") }
        val kept = second.dataRoots.map { write(it, "files/data") }
        val apk = write(env.appDir(pkg), "base.apk")
        first.clearData()
        first.clearData() // retry after an interrupted deletion is safe
        assertTrue(first.dataRoots.none { it.exists() })
        assertTrue((kept + apk).all { it.readText() == "kept" })
    }

    @Test fun clearing_cache_preserves_databases_preferences_and_user_files() {
        val env = VEnvironment(tmp.newFolder("vessel"))
        val storage = InstanceStorage(env, 1, pkg)
        storage.prepare()
        storage.cacheRoots.forEach { write(it, "nested/cache", "123") }
        val data = listOf("databases/account.db", "shared_prefs/account.xml", "files/cache")
            .map { write(env.dataDir(1, pkg), it) }
        val external = write(env.externalDir(1, pkg), "files/photo.jpg")
        assertEquals(15L, storage.cacheBytes())
        storage.clearCache()
        assertEquals(0L, storage.cacheBytes())
        assertTrue((data + external).all { it.readText() == "kept" })
    }

    @Test fun cleanup_does_not_follow_links_to_another_instance() {
        val env = VEnvironment(tmp.newFolder("vessel"))
        val storage = InstanceStorage(env, 0, pkg)
        storage.prepare()
        val target = write(env.dataDir(1, pkg), "files/account")
        link(File(env.dataDir(0, pkg), "other"), target.parentFile)
        assertEquals(0L, storage.dataBytes())
        storage.clearData()
        assertEquals("kept", target.readText())
    }

    @Test fun linked_parent_is_rejected_before_cache_cleanup() {
        val env = VEnvironment(tmp.newFolder("vessel"))
        val other = write(env.dataDir(1, pkg), "cache/value")
        env.dataDir(0, pkg).parentFile.mkdirs()
        link(env.dataDir(0, pkg), env.dataDir(1, pkg))
        assertTrue(runCatching { InstanceStorage(env, 0, pkg).clearCache() }.isFailure)
        assertTrue(runCatching { InstanceStorage(env, 0, pkg).prepare() }.isFailure)
        assertEquals("kept", other.readText())
    }

    @Test fun invalid_identity_cannot_select_a_path_outside_its_instance() {
        val env = VEnvironment(tmp.root)
        for (bad in listOf("../other", "..", "/absolute", "a/b", "a\tbad")) {
            assertTrue(runCatching { env.dataDir(0, bad) }.isFailure)
            assertTrue(runCatching { env.appDir(bad) }.isFailure)
        }
        assertTrue(runCatching { env.dataDir(-1, pkg) }.isFailure)
        assertTrue(runCatching { env.nativeLibDir(pkg, "../../other") }.isFailure)
    }

    @Test fun redirect_normalizes_before_matching_and_respects_package_boundaries() {
        val env = VEnvironment(tmp.root)
        assertEquals(File(env.dataDir(1, pkg), "files/b"), env.redirect("/data/data/$pkg//files/a/../b", 1, pkg))
        assertNull(env.redirect("/data/data/$pkg/../other/files", 1, pkg))
        assertNull(env.redirect("/data/data/${pkg}2/files", 1, pkg))
        // The early return for unrelated paths must not skip a path that normalizes onto a rule.
        assertNull(env.redirect("/proc/self/maps", 1, pkg))
        assertEquals(File(env.dataDir(1, pkg), "files"), env.redirect("/system/../data/data/$pkg/files", 1, pkg))
        val rules = env.redirectRules(1, pkg)
        assertEquals(File(env.externalDir(1, pkg), "x"), env.redirect("/sdcard/Android/data/$pkg/x", rules))
        assertNull(env.redirect("/data/data/$pkg/\u0000", 1, pkg))
        assertEquals(File(env.mediaDir(1, pkg), "photo"), env.redirect("/sdcard/Android/media/$pkg/photo", 1, pkg))
        assertEquals(env.obbDir(1, pkg), env.redirect("/storage/emulated/0/Android/obb/$pkg/", 1, pkg))
    }

    @Test fun webview_namespace_distinguishes_instances_processes_and_sanitization_collisions() {
        val env = VEnvironment(tmp.root)
        val a = env.dataDir(0, pkg).path
        val b = env.dataDir(1, pkg).path
        val suffix = WebViewNamespace.suffix(a, pkg)
        assertEquals(suffix, WebViewNamespace.suffix(a, pkg))
        assertNotEquals(suffix, WebViewNamespace.suffix(b, pkg))
        assertNotEquals(WebViewNamespace.suffix(a, "$pkg:remote"), WebViewNamespace.suffix(a, "${pkg}_remote"))
        assertTrue(suffix.matches(Regex("[A-Za-z0-9_]+")))
    }

    @Test fun webview_migration_preserves_the_original_instances_session_and_cleanup_is_scoped() {
        val host = tmp.newFolder("host")
        val a = File(host, "files/vessel/data/user/0/$pkg").path
        val b = File(host, "files/vessel/data/user/1/$pkg").path
        val legacy = File(host, "app_webview_vessel_$pkg")
        write(legacy, "Default/Cookies", "original-session")
        WebViewStorage(host, b).migrateLegacy(pkg, pkg, 1)
        assertTrue(legacy.exists()) // a new clone must never take the original session
        val storage = WebViewStorage(host, a)
        storage.migrateLegacy(pkg, pkg, 0)
        storage.migrateLegacy(pkg, pkg, 0)
        assertFalse(legacy.exists())
        val migrated = File(host, "app_webview_${WebViewNamespace.suffix(a, pkg)}")
        assertEquals("original-session", File(migrated, "Default/Cookies").readText())
        val sibling = write(File(host, "app_webview_${WebViewNamespace.suffix(b, pkg)}"), "Default/Cookies", "other-session")
        val remote = write(File(host, "app_webview_${WebViewNamespace.suffix(a, "$pkg:remote")}"), "Default/Cookies")
        storage.clear()
        assertFalse(migrated.exists())
        assertFalse(remote.exists())
        assertEquals("other-session", sibling.readText())
    }
}
