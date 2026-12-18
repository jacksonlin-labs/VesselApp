/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import java.io.File
import java.security.MessageDigest

/**
 * The commodity virtual-environment probes a guest (or a detection SDK it embeds) can run, using
 * only public API — the inputs to Vessel's detection-honesty self-test (docs/05 §5). Vessel's
 * stance is to leave every one of these truthful (docs/04 §2, docs/11 §2 D1); the test records them.
 */
object DetectionProbes {

    fun collect(context: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val pm = context.packageManager
        out["pkg"] = context.packageName
        // Who the OS says this UID is (a real install answers with its own package).
        out["uid_packages"] = pm.getPackagesForUid(Process.myUid())?.joinToString(",").orEmpty()
        // The app's own signing certificate as the PackageManager reports it.
        out["cert_sha256"] = runCatching {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()?.let(::sha256) ?: "none"
        }.getOrElse { "error:${it.javaClass.simpleName}" }
        out["cmdline"] = runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000') }.getOrDefault("")
        out["data_dir"] = context.applicationInfo.dataDir.orEmpty()
        out["source_dir"] = context.applicationInfo.sourceDir.orEmpty()
        // Code mapped into this process that is not the app's own APK (an engine is visible here).
        val own = context.applicationInfo.sourceDir
        out["foreign_apks_mapped"] = runCatching {
            File("/proc/self/maps").readLines()
                .mapNotNull { line -> line.substringAfterLast(' ').takeIf { it.endsWith(".apk") && it != own } }
                .filter { "/data/app/" in it }
                .toSortedSet().joinToString(",")
        }.getOrDefault("")
        return out
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
