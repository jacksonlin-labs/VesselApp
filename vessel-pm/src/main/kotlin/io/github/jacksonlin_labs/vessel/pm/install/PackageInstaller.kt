/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.identity.VuidSource
import io.github.jacksonlin_labs.vessel.core.identity.getOrAllocate
import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import java.io.File
import java.util.zip.ZipFile

/** Outcome of an install attempt. */
sealed interface InstallResult {
    data class Installed(
        val pkg: VPackage,
        val vuid: Vuid,
        val abi: AbiSelection,
        val baseApk: File,
        /** The installed split APKs (`split_<name>.apk`), in [VPackage.installedSplits] order. */
        val splitApks: List<File> = emptyList(),
    ) : InstallResult

    /** The capability gate ([InstallPolicy]) refused the app; [reasons] is shown to the user. */
    data class Refused(val reasons: List<String>) : InstallResult

    /** The APK could not be parsed. */
    data class ParseFailed(val message: String) : InstallResult
}

/**
 * Install-by-path (docs/01 §6): parse the APK — or a base APK and its split APKs (docs/02 §6) — run
 * the capability gate, and on success copy the APKs into the guest's private [VEnvironment] tree
 * read-only (`base.apk`, `split_<name>.apk`; docs/02 §4's Android-14 requirement), extract the
 * chosen ABI's native libraries from all of them (step 6), and allocate its [Vuid]. Persistence of
 * the installed set (step 9) is the caller's (the launcher's guest library).
 *
 * Framework-free (parsing is delegated to [ApkParser]; everything else is `java.io` + the
 * already-tested policy/identity/env logic), so it is unit-tested on the JVM.
 */
class PackageInstaller(
    private val parser: ApkParser,
    private val env: VEnvironment,
    private val vuids: VuidSource,
    private val device: DeviceProfile,
) {
    fun installFromApk(apk: File, knownToDetect: Boolean = false): InstallResult = installFromApks(listOf(apk), knownToDetect)

    /** Install one app from [apks]: a single APK, or a base APK plus its split APKs in any order. */
    fun installFromApks(apks: List<File>, knownToDetect: Boolean = false): InstallResult {
        val set = try {
            resolve(apks)
        } catch (e: ApkParseException) {
            return InstallResult.ParseFailed(e.message ?: "APK could not be parsed")
        }
        val pkg = set.pkg

        val classification = InstallPolicy.classify(pkg, device, knownToDetect)
        if (classification.verdict == Verdict.REFUSED) {
            return InstallResult.Refused(classification.refusals)
        }

        // Preflight staging before changing any files; update staging retains the previous version.
        val selected = listOf(set.base.file) + set.splits.map { it.file }
        val nativeAbi = (classification.abi as? AbiSelection.Chosen)?.abi
        val needed = selected.sumOf { apk ->
            apk.length() + if (nativeAbi == null) 0L else ZipFile(apk).use { zip -> zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.startsWith("lib/$nativeAbi/") && it.name.endsWith(".so") }
                .sumOf { it.size.coerceAtLeast(0) } }
        }
        ImportStorage.requireSpace(env.root, needed)
        val appDir = env.appDir(pkg.packageName).apply { mkdirs() }
        // A reinstall replaces the whole set: splits of the previous version must not linger.
        appDir.listFiles { f -> f.isFile && f.name.startsWith(SPLIT_PREFIX) && f.name.endsWith(".apk") }?.forEach { it.delete() }
        val baseApk = copyReadOnly(set.base.file, File(appDir, BASE_APK))
        val splitApks = set.splits.map { copyReadOnly(it.file, File(appDir, splitFileName(it.pkg.splitName!!))) }

        // Step 6: extract the chosen ABI's native libraries, read-only, beside the APKs.
        (classification.abi as? AbiSelection.Chosen)?.let { extractNativeLibs(listOf(baseApk) + splitApks, pkg.packageName, it.abi) }

        val vuid = vuids.getOrAllocate(pkg.packageName, pkg.sharedUserId)
        return InstallResult.Installed(pkg, vuid, classification.abi, baseApk, splitApks)
    }

    /** Parse and resolve [apks] into one app for this device, without installing (the review step). */
    fun resolve(apks: List<File>): ApkSet {
        if (apks.isEmpty()) throw ApkParseException("no APK given")
        return ApkSetResolver.resolve(apks.map { ParsedApk(it, parser.parse(it)) }, device)
    }

    /** The installed APKs of [packageName] (base + splits), re-read from the space, or null if not installed. */
    fun installed(packageName: String): ApkSet? {
        val dir = env.appDir(packageName)
        val base = File(dir, BASE_APK).takeIf { it.isFile } ?: return null
        val splits = dir.listFiles { f -> f.isFile && f.name.startsWith(SPLIT_PREFIX) && f.name.endsWith(".apk") }.orEmpty()
        return runCatching { resolve(listOf(base) + splits.sortedBy { it.name }) }.getOrNull()
    }

    private fun copyReadOnly(from: File, to: File): File {
        val temporary = File.createTempFile(".apk-", ".tmp", to.parentFile)
        try {
            from.inputStream().use { input ->
                java.io.FileOutputStream(temporary).use { output -> input.copyTo(output); output.fd.sync() }
            }
            check(temporary.setReadOnly()) { "Cannot make installed code read-only: $to" }
            val move = { java.nio.file.Files.move(temporary.toPath(), to.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
            // Linux replaces a read-only target directly; Windows test hosts need the attribute cleared first.
            try { move() } catch (_: java.nio.file.AccessDeniedException) { to.setWritable(true); move() }
        } finally { temporary.delete() }
        return to
    }

    /**
     * Extract the `.so` files under `lib/<abi>` in [apks] into the guest's native-lib dir (docs/01 §5), replacing
     * any previous set, each read-only (natively-loaded code is immutable, as on Android 17 targets). With split
     * APKs the libraries usually sit in an ABI config split, not the base.
     */
    private fun extractNativeLibs(apks: List<File>, packageName: String, abi: String) {
        val dir = env.nativeLibDir(packageName, abi)
        dir.deleteRecursively()
        dir.mkdirs()
        val prefix = "lib/$abi/"
        for (apk in apks) ZipFile(apk).use { zip ->
            for (entry in zip.entries()) {
                val name = entry.name
                if (entry.isDirectory || !name.startsWith(prefix) || !name.endsWith(".so")) continue
                val fileName = name.removePrefix(prefix)
                if ('/' in fileName || fileName.startsWith(".")) continue // no nested paths or traversal
                val out = File(dir, fileName)
                if (out.exists()) out.delete()
                zip.getInputStream(entry).use { input ->
                    java.io.FileOutputStream(out).use { output -> input.copyTo(output); output.fd.sync() }
                }
                check(out.setReadOnly()) { "Cannot make native library read-only: $out" }
            }
        }
    }

    companion object {
        const val BASE_APK = "base.apk"
        private const val SPLIT_PREFIX = "split_"

        /** `split_<name>.apk`, with the split name reduced to file-safe characters. */
        fun splitFileName(splitName: String): String = SPLIT_PREFIX + splitName.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".apk"
    }
}
