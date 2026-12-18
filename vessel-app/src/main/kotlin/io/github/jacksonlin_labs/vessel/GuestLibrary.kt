/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.system.Os
import android.system.OsConstants
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.client.bootstrap.EngineUnavailableException
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.ServerVuids
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.pm.install.AbiSelection
import io.github.jacksonlin_labs.vessel.pm.install.ApkSources
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityDisplay
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.Classification
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.KnownDetectors
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import java.io.File

/**
 * The launcher's view of the installed guests (docs/01 §6 step 9): the install pipeline, and the
 * launch path into the engine. The set itself — and each guest's vuid — is the `:core` server's
 * ([VesselServer], docs/01 §4), so every process agrees on it and it survives restarts; the
 * launcher shows the guests in its own space (this root, Vessel user 0).
 */
class GuestLibrary(private val context: Context) {

    /** One installed guest, as the launcher shows it. */
    data class Guest(
        val pkg: VPackage,
        val vuid: Vuid,
        val abi: String?,
        val apk: File,
        /** Installed split APKs (docs/02 §6), in [VPackage.installedSplits] order; empty for a single APK. */
        val splits: List<File>,
        val label: CharSequence,
        val icon: Drawable?,
        val display: CapabilityDisplay,
        val userId: Int = 0,
        val pendingDeletion: Boolean = false,
        val badge: Int = if (userId == 0) 1 else 2,
        val displayName: String = "",
        val favorite: Boolean = false,
        val maintenance: String? = null,
    )

    private val root = File(context.filesDir, "vessel")
    private val env = VEnvironment(root)

    init {
        VesselServer.init(context)
    }

    private fun installer() = PackageInstaller(ArscApkParser(), env, ServerVuids, deviceProfile())

    /**
     * Classify what the user picked without installing it (the review step before install): one APK,
     * a base APK and its splits, or an archive of them (`.apks`, `.xapk`; docs/02 §6). [apks] must be
     * the expansion from [expand].
     */
    fun selectedApks(apks: List<File>): List<File> = installer().resolve(apks).let { listOf(it.base.file) + it.splits.map { s -> s.file } }

    fun previewLabel(apks: List<File>): String {
        val set = installer().resolve(apks)
        return labelAndIcon(set.base.file, set.pkg.packageName, set.splits.map { it.file }).first.toString()
    }

    /** [knownToDetect] forces the advisory (tests); otherwise it comes from the maintained list (docs/09 §8.2). */
    fun classify(apks: List<File>, knownToDetect: Boolean = false): Result<Pair<VPackage, Classification>> = runCatching {
        val pkg = installer().resolve(apks).pkg
        val result = InstallPolicy.classify(pkg, deviceProfile(), knownToDetect || detects(pkg))
        val health = io.github.jacksonlin_labs.vessel.client.bootstrap.EngineHealth.check()
        pkg to if (health.healthy) result else result.copy(verdict = io.github.jacksonlin_labs.vessel.pm.install.Verdict.REFUSED, refusals = result.refusals + health.describe())
    }

    /** The APK files in [picked] (archives expanded into [workDir]). */
    fun expand(picked: List<File>, workDir: File): List<File> = ApkSources.expand(picked, workDir)

    fun install(apk: File): InstallResult = install(listOf(apk))

    /** Install one app from [apks] — an APK, or a base and its splits (refusals come back as [InstallResult.Refused]). */
    fun install(apks: List<File>): InstallResult {
        return try {
            val record = GuestRecord.fromBundle(VesselServer.packages { it.installPackage(apks.map { file -> file.absolutePath }) })
            val set = checkNotNull(installer().installed(record.packageName)) { "Installed files are missing" }
            InstallResult.Installed(set.pkg, Vuid(record.vuid), InstallPolicy.classify(set.pkg, deviceProfile()).abi,
                set.base.file, set.splits.map { it.file })
        } catch (failure: Exception) {
            InstallResult.Refused(listOf(failure.message ?: "Could not create this instance. Please retry."))
        }
    }

    /** Creates an empty sibling under the same installed version. The server enforces the limit. */
    fun createInstance(guest: Guest): GuestRecord {
        val requestId = java.util.UUID.randomUUID().toString()
        return GuestRecord.fromBundle(VesselServer.packages { it.createInstance(guest.vuid.value, requestId) })
    }

    fun updateProfile(guest: Guest, name: String = guest.displayName, favorite: Boolean = guest.favorite) {
        VesselServer.packages { it.updateProfile(guest.vuid.value, name, favorite) }
    }

    fun maintain(guest: Guest, operation: String) {
        val record = GuestRecord.fromBundle(checkNotNull(VesselServer.packages { it.getByVuid(guest.vuid.value) }))
        val request = if (record.maintenance == operation) record.maintenanceId!! else java.util.UUID.randomUUID().toString()
        VesselServer.packages { it.maintainInstance(guest.vuid.value, operation, request) }
    }

    fun add(apks: List<File>, requestId: String, name: String): GuestRecord = GuestRecord.fromBundle(
        VesselServer.packages { it.addInstance(apks.map { file -> file.absolutePath }, requestId, name) })

    fun previewUpdate(packageName: String, apks: List<File>): android.os.Bundle =
        VesselServer.packages { it.previewUpdate(packageName, apks.map { f -> f.path }) }

    fun update(packageName: String, apks: List<File>, requestId: String, expected: String): GuestRecord =
        GuestRecord.fromBundle(VesselServer.packages { it.updatePackage(packageName, apks.map { f -> f.path }, requestId, expected) })

    fun storage(guest: Guest): android.os.Bundle = VesselServer.packages { it.instanceStorage(guest.vuid.value) }

    /** Every guest installed in this space, from the server's set and each guest's own APKs. */
    fun list(): List<Guest> = records().mapNotNull { record ->
        if (record.pendingDeletion) return@mapNotNull pendingGuest(record)
        val set = installer().installed(record.packageName) ?: return@mapNotNull null
        val pkg = set.pkg
        val apk = set.base.file
        val (label, icon) = labelAndIcon(apk, record.packageName, set.splits.map { it.file })
        Guest(
            pkg, Vuid(record.vuid), record.abi, apk, set.splits.map { it.file }, label, icon,
            CapabilityPresentation.present(InstallPolicy.classify(pkg, deviceProfile(), detects(pkg))),
            record.userId, maintenance = record.maintenance, badge = record.badge, displayName = record.displayName, favorite = record.favorite,
        )
    }

    // A partial code cleanup may have removed base.apk. Keep a retryable row from the durable
    // record instead of hiding it or claiming that the missing package is supported.
    private fun pendingGuest(record: GuestRecord): Guest = Guest(
        VPackage(record.packageName, 0, null, null, 31, 36, false, emptyList(), emptyList(), emptySet(), null, false, null),
        Vuid(record.vuid), record.abi, File(record.apkPath), record.splitPaths.map(::File),
        record.packageName, null,
        CapabilityDisplay(CapabilityStatus.REFUSED, "Removal incomplete", listOf("Retry removing this instance.")),
        record.userId, pendingDeletion = true, badge = record.badge, displayName = record.displayName, favorite = record.favorite,
    )

    private fun records(): List<GuestRecord> = VesselServer.packages { it.list() }
        .map(GuestRecord::fromBundle)
        .filter { it.envRoot == root.absolutePath }

    /** Server-owned, resumable deletion; failures keep the record available for a retry. */
    fun uninstall(guest: Guest) {
        VesselServer.packages { it.remove(guest.vuid.value) }
        GuestRegistry.unregister(guest.pkg.packageName)
    }

    /**
     * Launch [selectedGuest]'s launcher Activity inside Vessel. Returns null on success, or the reason it
     * could not be launched (no launcher Activity, no free process slot, or an engine that cannot
     * run on this device build — risk R1). [firstFrameReport] is the engine's first-frame report
     * path (tests).
     */
    fun launch(selectedGuest: Guest, firstFrameReport: String? = null): String? {
        // Capture the revision before parsing; a concurrent update then makes the bind reject this request.
        val current = VesselServer.packages { it.getByVuid(selectedGuest.vuid.value) }?.let(GuestRecord::fromBundle)
            ?: return "This instance was removed. Refresh the library."
        if (!current.available) return L.text("这个副本有未完成的操作，请先在详情中重试。", "This instance has an unfinished operation. Retry from its details first.")
        val guest = list().firstOrNull { it.vuid == selectedGuest.vuid } ?: return L.text("副本已移除，请刷新应用库。", "Instance removed. Refresh the library.")
        val launcher = guest.pkg.components.firstOrNull { it.isLauncher }?.runnableClassName
            ?: return "This app has no launcher Activity."
        val spec = specOf(guest).copy(codeRevision = current.codeRevision)
        VActivityManager.install(context)
        GuestRegistry.remember(GuestRegistry.Ref(guest.vuid, spec, env, guest.userId))
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(guest.pkg.packageName, launcher)
            // One task per guest, as a real app has: relaunching brings it back as the user left it.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        return try {
            if (VActivityManager.startActivity(context, intent, guest.vuid, spec, env, guest.userId, firstFrameReport)) null
            else "No free guest process slot."
        } catch (e: EngineUnavailableException) {
            e.message
        }
    }

    /**
     * Start one of [vuid]'s own Activities with [intent] (its component names the guest class), the
     * way [launch] starts the launcher Activity. Network isolation uses it to start an exit app's
     * engine in the background (docs/10 §12.5). Returns null on success, or why it could not start.
     */
    fun startGuestActivity(vuid: Int, intent: Intent): String? {
        // Only this instance's record and APK: the full list() parses every guest (seconds for a browser).
        val record = records().firstOrNull { it.vuid == vuid && it.available } ?: return "instance removed"
        val set = installer().installed(record.packageName) ?: return "instance removed"
        val spec = GuestAppSpec.from(set.pkg, set.base.file.absolutePath, record.abi, set.splits.map { it.file.absolutePath })
            .copy(codeRevision = record.codeRevision)
        VActivityManager.install(context)
        GuestRegistry.remember(GuestRegistry.Ref(Vuid(vuid), spec, env, record.userId))
        return try {
            if (VActivityManager.startActivity(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), Vuid(vuid), spec, env, record.userId)) null
            else "No free guest process slot."
        } catch (e: EngineUnavailableException) {
            e.message
        }
    }

    /** The package an instance runs, from the server's record alone (no APK parsing). */
    fun packageOf(vuid: Int): String? = records().firstOrNull { it.vuid == vuid }?.packageName

    private fun specOf(guest: Guest) = GuestAppSpec.from(guest.pkg, guest.apk.absolutePath, guest.abi, guest.splits.map { it.absolutePath })

    /** The guest's own label and icon, read from its APK (and splits, which may hold the resources) by the public archive API. */
    private fun labelAndIcon(apk: File, packageName: String, splits: List<File>): Pair<CharSequence, Drawable?> {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = runCatching { pm.getPackageArchiveInfo(apk.absolutePath, 0) }.getOrNull()?.applicationInfo
            ?: return packageName to null
        info.sourceDir = apk.absolutePath
        info.publicSourceDir = apk.absolutePath
        if (splits.isNotEmpty()) {
            info.splitSourceDirs = splits.map { it.absolutePath }.toTypedArray()
            info.splitPublicSourceDirs = info.splitSourceDirs
        }
        val label = runCatching { pm.getApplicationLabel(info) }.getOrDefault(packageName)
        val icon = runCatching { pm.getApplicationIcon(info) }.getOrNull()
        return label to icon
    }

    private fun detects(pkg: VPackage) = knownDetectors(context).knownToDetect(pkg.packageName, pkg.versionCode)

    companion object {
        const val USER_ID = 0

        @Volatile private var detectors: KnownDetectors? = null

        /** The shipped detector list, read once; a missing or unreadable asset is an empty list (today's behavior). */
        fun knownDetectors(context: Context): KnownDetectors = detectors ?: synchronized(this) {
            detectors ?: runCatching { context.assets.open(KnownDetectors.ASSET).bufferedReader().use { it.readText() } }
                .fold(KnownDetectors::parse) { KnownDetectors.EMPTY }.also { detectors = it }
        }

        /** An installed app's APK files: its base and, for a split (App Bundle) install, each split (docs/02 §6). */
        fun installedApks(info: android.content.pm.ApplicationInfo): List<File> =
            listOf(File(info.sourceDir)) + info.splitSourceDirs.orEmpty().map(::File)

        fun deviceProfile() = DeviceProfile(
            sdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            has32BitRuntime = Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
            pageSizeKb = (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024).toInt(),
        )
    }
}
