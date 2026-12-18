/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import io.github.jacksonlin_labs.vessel.pm.model.VPackage

/**
 * The minimum a guest process needs to fabricate its `ApplicationInfo` / `ActivityInfo` (docs/02
 * §4). It is deliberately framework- and `vessel-pm`-free: the launcher assembles it from an
 * install result, so the client's Application builder never depends on the package-manager model.
 *
 * @param apkPath absolute path of the installed, read-only `base.apk` in the VEnvironment tree.
 * @param processName the guest's `android:process` (defaults to [packageName]); the clone's
 *        process identity, which maps to a `:pN` stub slot.
 * @param nativeLibraryAbi the chosen ABI's lib dir name, or null when the guest ships no native code.
 * @param applicationClassName the manifest's custom `Application` class, or null for the default.
 * @param appTheme the manifest `<application android:theme>` id in the guest's resources (0 = none).
 * @param activityThemes per-Activity `android:theme` ids (absent = inherit [appTheme]).
 * @param labelRes / [label] / [icon] the manifest application label (resource or literal) and icon.
 * @param splitNames / [splitApkPaths] the installed split APKs (docs/02 §6), parallel lists sorted by
 *        split name — the framework loads their code and resources beside [apkPath].
 * @param componentProcesses components declared to run in a process other than [processName]
 *        (`android:process`), class name → resolved process name; each such process is its own guest
 *        process-identity, so its own `:pN` slot (docs/01 §2).
 */
data class GuestAppSpec(
    val packageName: String,
    val apkPath: String,
    val processName: String,
    val targetSdk: Int,
    val minSdk: Int,
    val nativeLibraryAbi: String?,
    val applicationClassName: String? = null,
    val appTheme: Int = 0,
    val activityThemes: Map<String, Int> = emptyMap(),
    val labelRes: Int = 0,
    val label: String? = null,
    val icon: Int = 0,
    val splitNames: List<String> = emptyList(),
    val splitApkPaths: List<String> = emptyList(),
    /** The manifest `sharedUserId` (null = none), part of the guest's vuid allocation key. */
    val sharedUserId: String? = null,
    val componentProcesses: Map<String, String> = emptyMap(),
    /** Per-Activity `android:label` / `android:icon` resource ids (absent = the application's). */
    val activityLabels: Map<String, Int> = emptyMap(),
    val activityIcons: Map<String, Int> = emptyMap(),
    val codeRevision: String? = null,
) {
    /** The process [className] runs in: its declared `android:process`, else the application's. */
    fun processOf(className: String): String = componentProcesses[className] ?: processName

    companion object {
        /** Build a spec with the process name defaulting to the package name (the common case). */
        fun of(
            packageName: String,
            apkPath: String,
            targetSdk: Int,
            minSdk: Int,
            nativeLibraryAbi: String? = null,
            processName: String = packageName,
            applicationClassName: String? = null,
            appTheme: Int = 0,
            activityThemes: Map<String, Int> = emptyMap(),
        ) = GuestAppSpec(packageName, apkPath, processName, targetSdk, minSdk, nativeLibraryAbi, applicationClassName, appTheme, activityThemes)

        /**
         * The spec for an installed guest, from its parsed manifest — the one place it is assembled.
         * [splitApkPaths] are the installed split APKs, in [VPackage.installedSplits] order.
         */
        fun from(pkg: VPackage, apkPath: String, nativeLibraryAbi: String?, splitApkPaths: List<String> = emptyList()) = GuestAppSpec(
            packageName = pkg.packageName,
            apkPath = apkPath,
            processName = pkg.applicationProcess ?: pkg.packageName,
            targetSdk = pkg.targetSdk,
            minSdk = pkg.minSdk,
            nativeLibraryAbi = nativeLibraryAbi,
            applicationClassName = pkg.applicationClassName,
            appTheme = pkg.applicationTheme,
            activityThemes = pkg.components.filter { it.theme != 0 && it.targetActivity == null }.associate { it.className to it.theme },
            labelRes = pkg.applicationLabelRes,
            label = pkg.applicationLabel,
            icon = pkg.applicationIcon,
            splitNames = pkg.installedSplits,
            splitApkPaths = splitApkPaths,
            sharedUserId = pkg.sharedUserId,
            activityLabels = pkg.components.filter { it.labelRes != 0 }.associate { it.className to it.labelRes },
            activityIcons = pkg.components.filter { it.icon != 0 }.associate { it.className to it.icon },
            componentProcesses = pkg.components
                .filter { it.processName != null && it.processName != (pkg.applicationProcess ?: pkg.packageName) }
                .associate { it.runnableClassName to it.processName!! },
        )
    }
}
