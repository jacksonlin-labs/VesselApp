/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.env

import java.io.File

/**
 * The on-disk layout of a Vessel installation (docs/01 §5) and the map from a guest's
 * canonical Android paths to this private tree (docs/02 §7). Everything lives under [root]
 * (`<hostDataDir>/vessel`); nothing is mounted — apps have no mount capability (docs/03 §6).
 *
 * `userId` is Vessel's own clone index, unrelated to the OS's multi-user id. A guest always
 * believes it is OS user 0, so the guest-side canonical paths use `0` while the host tree
 * keys on the clone's `userId`.
 *
 * Framework-independent (only `java.io.File`), so it is unit-tested on the JVM. Guest paths
 * are Android (Linux, `/`-separated) strings; host paths are real [File]s under [root].
 */
class VEnvironment(val root: File) {

    fun dataDir(userId: Int, pkg: String): File = instance("data/user", userId, pkg)
    fun deDataDir(userId: Int, pkg: String): File = instance("data/user_de", userId, pkg)
    fun externalDir(userId: Int, pkg: String): File = instance("external", userId, pkg)

    fun mediaDir(userId: Int, pkg: String): File = instance("media", userId, pkg)
    fun obbDir(userId: Int, pkg: String): File = instance("obb", userId, pkg)

    fun appDir(pkg: String): File = sub("app/${component(pkg)}")
    fun nativeLibDir(pkg: String, abi: String): File = File(appDir(pkg), "lib/${component(abi)}")
    fun oatDir(pkg: String, abi: String): File = File(appDir(pkg), "oat/${component(abi)}")

    val optDir: File get() = sub("opt")
    val systemDir: File get() = sub("system")

    /** A guest canonical path prefix and the host directory it resolves into. */
    data class Redirect(val guestPrefix: String, val hostDir: File)

    /**
     * The redirection rules for one guest clone, longest guest prefix first so the native
     * and Java redirectors match the most specific rule. Both the private-data aliases
     * (`/data/data/<pkg>` and `/data/user/0/<pkg>` are the same directory on-device) and the
     * external-storage aliases (`/sdcard` and `/storage/emulated/0`) are covered.
     */
    fun redirectRules(userId: Int, pkg: String): List<Redirect> {
        val data = dataDir(userId, pkg)
        val de = deDataDir(userId, pkg)
        val external = externalDir(userId, pkg)
        return listOf(
            Redirect("/data/user_de/0/$pkg", de),
            Redirect("/data/data/$pkg", data),
            Redirect("/data/user/0/$pkg", data),
            Redirect("/storage/emulated/0/Android/data/$pkg", external),
            Redirect("/sdcard/Android/data/$pkg", external),
            Redirect("/storage/emulated/0/Android/media/$pkg", mediaDir(userId, pkg)),
            Redirect("/sdcard/Android/media/$pkg", mediaDir(userId, pkg)),
            Redirect("/storage/emulated/0/Android/obb/$pkg", obbDir(userId, pkg)),
            Redirect("/sdcard/Android/obb/$pkg", obbDir(userId, pkg)),
        ).sortedByDescending { it.guestPrefix.length }
    }

    /**
     * Resolve a single guest canonical [guestPath] to its host [File], or null if the path
     * is not under any redirected root (the caller leaves such paths untouched).
     */
    fun redirect(guestPath: String, userId: Int, pkg: String): File? = redirect(guestPath, redirectRules(userId, pkg))

    /**
     * [redirect] against precomputed [rules]: it runs on every guest file operation, so the rules
     * are built once per process and paths that cannot match return before any allocation
     * (rebuilding them per call churned the heap of file-heavy apps such as Fennec).
     */
    fun redirect(guestPath: String, rules: List<Redirect>): File? {
        if (!guestPath.startsWith('/') || '\u0000' in guestPath) return null
        // Every rule's root starts with one of these; a path normalizing onto a rule must contain it.
        if ("/data" !in guestPath && "/sdcard" !in guestPath && "/storage" !in guestPath) return null
        // Normalize before matching, so '..' cannot escape a selected instance's root.
        // This is lexical Android path handling; do not resolve host symlinks here.
        val segments = ArrayList<String>()
        for (part in guestPath.split('/')) when (part) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(part)
        }
        val normalized = "/" + segments.joinToString("/")
        for (rule in rules) {
            when {
                normalized == rule.guestPrefix -> return rule.hostDir
                normalized.startsWith(rule.guestPrefix + "/") ->
                    return File(rule.hostDir, normalized.substring(rule.guestPrefix.length + 1))
            }
        }
        return null
    }

    private fun instance(area: String, userId: Int, pkg: String): File {
        require(userId >= 0) { "negative instance index" }
        return sub("$area/$userId/${component(pkg)}")
    }

    private fun component(value: String): String {
        require(value.matches(COMPONENT)) { "invalid path component" }
        return value
    }

    private fun sub(relative: String) = File(root, relative)

    private companion object {
        val COMPONENT = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")
    }
}
