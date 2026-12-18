/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.pm.ApplicationInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * The guest `ApplicationInfo`s known to this process, keyed by package name (docs/02 §4). The
 * PackageManager-client proxy ([VPackageManagerProxy]) answers the framework's own
 * `getPackageInfo`/`getApplicationInfo` queries for a guest from this table, since the guest is
 * not in the real system's PackageManager. Populated by [VClient.bindApplication] before the
 * framework's `LoadedApk.makeApplication` runs (which validates the package against the PM).
 */
object GuestPackages {

    private val byPackage = ConcurrentHashMap<String, ApplicationInfo>()

    fun register(appInfo: ApplicationInfo) {
        byPackage[appInfo.packageName] = appInfo
    }

    fun find(packageName: String): ApplicationInfo? = byPackage[packageName]

    /** Every guest registered in this process. */
    fun all(): Collection<ApplicationInfo> = byPackage.values
}
