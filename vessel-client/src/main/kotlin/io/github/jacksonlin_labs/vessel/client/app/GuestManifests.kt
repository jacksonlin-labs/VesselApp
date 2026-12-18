/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.pm.ApplicationInfo
import android.util.Log
import io.github.jacksonlin_labs.vessel.pm.install.ApkSet
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.ParsedApk
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The parsed manifest of each guest bound in this process, read once from its installed APK
 * (docs/02 §6). Serves the in-process answers that need the guest's declared components — static
 * receivers, and `PackageManager` intent queries for the guest's own components. (A server-side
 * VPackageManager query replaces this when the server owns the package set.)
 */
object GuestManifests {

    /** Typed `<meta-data>` as the `Bundle` the platform fills `metaData` with, or null when there is none. */
    fun bundleOf(meta: Map<String, Any>): android.os.Bundle? = if (meta.isEmpty()) null else android.os.Bundle().apply {
        for ((k, v) in meta) when (v) {
            is Boolean -> putBoolean(k, v)
            is Int -> putInt(k, v)
            is Float -> putFloat(k, v)
            else -> putString(k, v.toString())
        }
    }

    private val cache = ConcurrentHashMap<String, VPackage>()

    fun of(appInfo: ApplicationInfo): VPackage? {
        cache[appInfo.packageName]?.let { return it }
        val sourceDir = appInfo.sourceDir ?: return null
        // A split install's components can also be declared in its feature splits (docs/02 §6).
        val pkg = runCatching {
            val parser = ArscApkParser()
            val base = ParsedApk(File(sourceDir), parser.parse(File(sourceDir)))
            ApkSet(base, appInfo.splitSourceDirs.orEmpty().map { ParsedApk(File(it), parser.parse(File(it))) }).pkg
        }
            .onFailure { Log.e("VesselManifests", "parse failed for $sourceDir", it) }
            .getOrNull() ?: return null
        cache[appInfo.packageName] = pkg
        return pkg
    }
}
