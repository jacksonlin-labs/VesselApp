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

/** WebView stores suffix directories under the host's data root, outside VEnvironment. */
class WebViewStorage(private val hostData: File, private val instanceData: String) {
    private val tree = StorageTree(hostData)

    /** Clone zero owns the old single-instance namespace. Move it once, preserving sessions. */
    fun migrateLegacy(packageName: String, processName: String, userId: Int) {
        if (userId != 0) return
        val from = File(hostData, legacyDirectory(processName))
        val to = File(hostData, "app_webview_${WebViewNamespace.suffix(instanceData, processName)}")
        tree.checked(from); tree.checked(to)
        check(!Files.isSymbolicLink(from.toPath()) && !Files.isSymbolicLink(to.toPath())) { "linked WebView storage" }
        if (from.exists() && !to.exists()) Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
    }

    fun bytes(): Long {
        val prefix = "app_webview_${WebViewNamespace.prefix(instanceData)}"
        return checkNotNull(hostData.listFiles()).filter { it.name.startsWith(prefix) }.sumOf(tree::bytes)
    }

    /** All guest processes of just this instance, after they have been stopped. */
    fun clear(legacyProcesses: Set<String> = emptySet()) {
        val prefix = "app_webview_${WebViewNamespace.prefix(instanceData)}"
        val entries = checkNotNull(hostData.listFiles()) { "cannot inspect WebView storage" }
        val legacyNames = legacyProcesses.map(::legacyDirectory).toSet()
        entries.filter { it.name.startsWith(prefix) || it.name in legacyNames }.forEach(tree::deleteTree)
    }
    companion object {
        fun legacyDirectory(processName: String): String = "app_webview_vessel_" + processName.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
