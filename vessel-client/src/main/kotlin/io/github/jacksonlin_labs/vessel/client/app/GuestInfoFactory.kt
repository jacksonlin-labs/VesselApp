/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.os.Process
import io.github.jacksonlin_labs.vessel.compat.mirror.ApplicationInfoMirror
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment

/**
 * Fabricates the `ApplicationInfo` and `ActivityInfo` that make a host process behave as the guest
 * (docs/02 §4). The source/code dirs point at the installed read-only guest APK; the data dirs
 * point into the guest's private [VEnvironment] tree (docs/01 §5); the uid is the **host's**, so
 * OS-level permission and app-ops checks succeed under the borrowed UID while `getPackageName()`
 * still reports the guest (the deliberate asymmetry of docs/02 §4).
 *
 * Framework objects only (no `vessel-pm`), so the launcher assembles the [GuestAppSpec] from an
 * install result and the client stays decoupled from the package model.
 */
object GuestInfoFactory {

    fun applicationInfo(spec: GuestAppSpec, env: VEnvironment, userId: Int): ApplicationInfo {
        val data = env.dataDir(userId, spec.packageName).apply { mkdirs() }
        val de = env.deDataDir(userId, spec.packageName).apply { mkdirs() }
        val libDir = spec.nativeLibraryAbi
            ?.let { env.nativeLibDir(spec.packageName, it).apply { mkdirs() } }
            ?: data

        return ApplicationInfo().apply {
            packageName = spec.packageName
            metaData = android.os.Bundle().apply { putString("vessel.internal.codeRevision", spec.codeRevision) }
            sourceDir = spec.apkPath
            publicSourceDir = spec.apkPath
            // Split APKs (docs/02 §6): LoadedApk puts every split on the class path and ResourcesManager
            // adds each as a resource dir (non-isolated split loading), so the guest's feature code and
            // its config/feature resources resolve as on a native install.
            if (spec.splitApkPaths.isNotEmpty()) {
                splitNames = spec.splitNames.toTypedArray()
                splitSourceDirs = spec.splitApkPaths.toTypedArray()
                splitPublicSourceDirs = spec.splitApkPaths.toTypedArray()
            }
            dataDir = data.absolutePath
            deviceProtectedDataDir = de.absolutePath
            nativeLibraryDir = libDir.absolutePath
            processName = spec.processName
            targetSdkVersion = spec.targetSdk
            minSdkVersion = spec.minSdk
            // The guest's own Application subclass and theme, so its init and styling run as natively.
            className = spec.applicationClassName
            theme = spec.appTheme
            labelRes = spec.labelRes
            nonLocalizedLabel = spec.label
            icon = spec.icon
            // Host UID: OS permission / app-ops checks run under the host identity (docs/02 §4).
            uid = Process.myUid()
            enabled = true
            flags = flags or ApplicationInfo.FLAG_HAS_CODE or ApplicationInfo.FLAG_INSTALLED
            // ContextImpl defaults to credential-protected storage; keep it non-null (docs/02 §4).
            ApplicationInfoMirror.credentialProtectedDataDir.set(this, data.absolutePath)
        }
    }

    /** The guest `ServiceInfo` for [serviceClassName], in its declared process (docs/02 §5). */
    fun serviceInfo(spec: GuestAppSpec, serviceClassName: String, env: VEnvironment, userId: Int): ServiceInfo = ServiceInfo().apply {
        packageName = spec.packageName
        name = serviceClassName
        processName = spec.processOf(serviceClassName)
        applicationInfo = applicationInfo(spec, env, userId)
        exported = false
        enabled = true
    }

    fun activityInfo(
        spec: GuestAppSpec,
        activityClassName: String,
        env: VEnvironment,
        userId: Int,
    ): ActivityInfo = ActivityInfo().apply {
        packageName = spec.packageName
        name = activityClassName
        // Its declared android:process: a different process is a different guest process-identity.
        processName = spec.processOf(activityClassName)
        applicationInfo = applicationInfo(spec, env, userId)
        exported = true
        // 0 = inherit the application theme (ActivityInfo.getThemeResource).
        theme = spec.activityThemes[activityClassName] ?: 0
        // Its own label and icon (the title an Activity shows; apps read them back too).
        labelRes = spec.activityLabels[activityClassName] ?: 0
        icon = spec.activityIcons[activityClassName] ?: 0
        launchMode = ActivityInfo.LAUNCH_MULTIPLE
    }
}
