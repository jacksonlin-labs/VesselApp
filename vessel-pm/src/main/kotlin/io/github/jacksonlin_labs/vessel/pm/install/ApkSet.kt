/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.pm.model.VPackage
import java.io.File

/** One APK file and its parsed manifest. */
data class ParsedApk(val file: File, val pkg: VPackage)

/**
 * A base APK and the split APKs installed with it (docs/02 §6: split APKs / App Bundles), as one
 * guest. [pkg] is the merged view the rest of the engine sees: the base manifest, with the splits'
 * native ABIs, alignment, feature-split components and permissions folded in, and
 * [VPackage.installedSplits] naming the splits.
 */
data class ApkSet(val base: ParsedApk, val splits: List<ParsedApk>) {

    val pkg: VPackage by lazy { merge(base.pkg, splits.map { it.pkg }) }

    private companion object {
        fun merge(base: VPackage, splits: List<VPackage>): VPackage {
            if (splits.isEmpty()) return base
            val all = listOf(base) + splits
            val alignment = all.mapNotNull { it.nativeLibs16kAligned }
            val names = base.components.mapTo(HashSet()) { it.type to it.className }
            return base.copy(
                nativeAbis = all.flatMapTo(LinkedHashSet()) { it.nativeAbis },
                nativeLibs16kAligned = if (alignment.isEmpty()) null else alignment.all { it },
                requestedPermissions = all.flatMap { it.requestedPermissions }.distinct(),
                // Feature-split components are normally merged into the base manifest at build time;
                // any declared only in a feature split are added, without duplicating the base's.
                components = base.components + splits.flatMap { s -> s.components.filter { names.add(it.type to it.className) } },
                installedSplits = splits.mapNotNull { it.splitName }.sorted(),
                // The split types the whole set provides, checked against the base's required ones.
                splitTypes = all.flatMapTo(LinkedHashSet()) { it.splitTypes },
            )
        }
    }
}

/**
 * Picks the guest out of a set of APK files (docs/02 §6) the way the platform installer would for
 * this device, and rejects a set the platform would reject:
 *
 *  - every APK must be the same package, with exactly one base (no `split` name) and splits of the
 *    base's version;
 *  - where an archive carries several **variants** of one APK (bundletool emits one per SDK range,
 *    e.g. `base-master.apk` for 31 and `base-master_2.apk` for 32+), the variant with the highest
 *    `minSdk` this device satisfies is taken;
 *  - native-code config splits for ABIs other than the one the guest will run as are dropped, as
 *    are config splits for a feature split that is not in the set.
 *
 * Whether the result is *complete* (the base's required split types are covered) and runnable is
 * the install policy's decision ([InstallPolicy]), so it is shown to the user with the verdict.
 */
object ApkSetResolver {

    /** @throws ApkParseException naming why the set is not one installable app. */
    fun resolve(apks: List<ParsedApk>, device: DeviceProfile): ApkSet {
        if (apks.isEmpty()) throw ApkParseException("no APK given")
        val packages = apks.map { it.pkg.packageName }.distinct()
        if (packages.size > 1) throw ApkParseException("the APKs belong to different apps: ${packages.joinToString()}")

        // One APK per split name (null = the base), choosing among SDK variants.
        val byName = apks.groupBy { it.pkg.splitName }.mapValues { (_, variants) -> pickVariant(variants, device.sdkInt) }
        val base = byName[null]
            ?: throw ApkParseException("no base APK for ${packages.single()} — only split APKs were given")
        var splits = byName.filterKeys { it != null }.values.toList()

        splits.firstOrNull { it.pkg.versionCode != base.pkg.versionCode }?.let {
            throw ApkParseException(
                "split ${it.pkg.splitName} is version ${it.pkg.versionCode}, the base is ${base.pkg.versionCode}",
            )
        }

        // Native code: keep only the splits for the ABI the whole set will run as.
        val abi = InstallPolicy.selectAbi(ApkSet(base, splits).pkg, device)
        if (abi is AbiSelection.Chosen) {
            splits = splits.filter { it.pkg.nativeAbis.isEmpty() || abi.abi in it.pkg.nativeAbis }
        }
        // A config split for a feature split that is not installed has nothing to configure.
        val features = splits.filter { it.pkg.isFeatureSplit }.mapNotNullTo(HashSet()) { it.pkg.splitName }
        splits = splits.filter { s -> configForFeature(s.pkg.splitName)?.let { it in features } ?: true }

        return ApkSet(base, splits.sortedBy { it.pkg.splitName })
    }

    private fun pickVariant(variants: List<ParsedApk>, sdk: Int): ParsedApk =
        variants.filter { it.pkg.minSdk <= sdk }.maxByOrNull { it.pkg.minSdk }
            ?: variants.minBy { it.pkg.minSdk } // none runs here: the policy refuses it on minSdk

    /** `feature.config.xxhdpi` → `feature`; a base config split (`config.xxhdpi`) or a feature → null. */
    private fun configForFeature(splitName: String?): String? {
        splitName ?: return null
        val i = splitName.indexOf(".config.")
        return if (i > 0) splitName.substring(0, i) else null
    }
}
