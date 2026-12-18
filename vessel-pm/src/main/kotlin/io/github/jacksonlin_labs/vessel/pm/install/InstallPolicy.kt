/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VPackage

/** Which ABI a guest will run as, or that it cannot run on this device. */
sealed interface AbiSelection {
    /** No native code; the guest runs in either host bitness. */
    data object None : AbiSelection

    /** Run as [abi]. [viaHelper32] means the guest must run in the 32-bit helper APK. */
    data class Chosen(val abi: String, val viaHelper32: Boolean) : AbiSelection

    /** No device-compatible ABI (e.g. 32-bit-only code on a 64-bit-only device). */
    data object Incompatible : AbiSelection
}

enum class Verdict { SUPPORTED, PARTIAL, REFUSED }

/**
 * The install-time capability decision for one guest on one device — the honest-capability
 * contract of docs/04 §2, surfaced in the install UI (docs/01 §6). [verdict] is REFUSED if
 * [refusals] is non-empty, else PARTIAL if [limitations] is non-empty, else SUPPORTED.
 * [detectionWarning] is an orthogonal advisory ("known to detect virtual environments").
 * [googleDependencies] (docs/09 §8.1) and [recommendedSpace] never affect [verdict]: the verdict is
 * the Vessel space's; [recommendedSpace] is where Vessel would put this app if it came from the
 * phone and the system space had none yet — the add flow refines it with [SpacePlacement].
 */
data class Classification(
    val verdict: Verdict,
    val abi: AbiSelection,
    val refusals: List<String>,
    val limitations: List<String>,
    val detectionWarning: Boolean,
    val googleDependencies: List<GoogleDependency> = emptyList(),
    val recommendedSpace: Space = Space.VESSEL,
)

/**
 * The deterministic, framework-free install gate (docs/01 §6, docs/04 §2). It decides from
 * structural facts only — it never fabricates a detection result and never tries to defeat
 * one (docs/04 §2, the no-evasion stance). Softer signals that cannot be read from the
 * manifest (identity-bound GMS flows, apps known to detect virtual environments) are passed
 * in by the caller from maintained advisory data, not guessed here.
 */
object InstallPolicy {

    /** `android:permission` on a server-initiated binding → the feature it gates (docs/02 §11). */
    private val SERVER_INITIATED_BIND = mapOf(
        "android.permission.BIND_INPUT_METHOD" to "Input method (IME)",
        "android.permission.BIND_ACCESSIBILITY_SERVICE" to "Accessibility service",
        "android.permission.BIND_VPN_SERVICE" to "Always-on VPN",
        "android.permission.BIND_DEVICE_ADMIN" to "Device admin",
        "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" to "Notification listener",
        "android.permission.BIND_AUTOFILL_SERVICE" to "Autofill service",
        "android.permission.BIND_QUICK_SETTINGS_TILE" to "Quick-settings tile",
    )

    private const val ACTION_APPWIDGET_UPDATE = "android.appwidget.action.APPWIDGET_UPDATE"

    fun selectAbi(pkg: VPackage, device: DeviceProfile): AbiSelection {
        if (pkg.nativeAbis.isEmpty()) return AbiSelection.None

        device.supportedAbis.firstOrNull { it in DeviceProfile.ABIS_64 && it in pkg.nativeAbis }
            ?.let { return AbiSelection.Chosen(it, viaHelper32 = false) }

        if (device.has32BitRuntime) {
            device.supportedAbis.firstOrNull { it in DeviceProfile.ABIS_32 && it in pkg.nativeAbis }
                ?.let { return AbiSelection.Chosen(it, viaHelper32 = true) }
        }
        return AbiSelection.Incompatible
    }

    /**
     * [helper32Available]: whether the 32-bit helper APK (docs/03 §5.1) is installed. It is not built
     * yet, so a guest that can only run through it is refused rather than shown as Supported.
     */
    fun classify(
        pkg: VPackage,
        device: DeviceProfile,
        knownToDetect: Boolean = false,
        helper32Available: Boolean = false,
    ): Classification {
        val refusals = mutableListOf<String>()
        val abi = selectAbi(pkg, device)

        if (pkg.requireSecureEnv) {
            refusals += "App declares REQUIRE_SECURE_ENV; Vessel honors it and will not load the app."
        }
        if (abi is AbiSelection.Incompatible) {
            refusals += if (!device.has32BitRuntime && pkg.nativeAbis.all { it in DeviceProfile.ABIS_32 }) {
                "App has only 32-bit native code, which cannot run on this 64-bit-only device."
            } else {
                "App ships no native code for an ABI this device supports."
            }
        }
        if (abi is AbiSelection.Chosen && abi.viaHelper32 && !helper32Available) {
            refusals += "App has only 32-bit native code; it needs the Vessel 32-bit helper, which is not available yet."
        }
        if (device.pageSizeKb == 16 && pkg.nativeAbis.isNotEmpty() && pkg.nativeLibs16kAligned == false) {
            refusals += "Native libraries are not 16 KB-aligned, required on this 16 KB-page device."
        }
        if (pkg.minSdk > device.sdkInt) {
            refusals += "App requires Android API ${pkg.minSdk}; this device runs API ${device.sdkInt}."
        }
        splitRefusal(pkg)?.let { refusals += it }

        val limitations = serverInitiatedLimitations(pkg) + FgsTypePolicy.limitations(pkg, device.sdkInt) + HostPermissions.limitations(pkg)

        val verdict = when {
            refusals.isNotEmpty() -> Verdict.REFUSED
            limitations.isNotEmpty() -> Verdict.PARTIAL
            else -> Verdict.SUPPORTED
        }
        val google = GoogleDependencies.of(pkg)
        val recommended = SpacePlacement.decide(PlacementInput(
            origin = AppOrigin.DEVICE, preinstalled = false, requireSecureEnv = pkg.requireSecureEnv,
            googleDependencies = google, knownToDetect = knownToDetect, systemHasPackage = false,
            vesselRefused = verdict == Verdict.REFUSED,
        )).preselected
        return Classification(
            verdict = verdict,
            abi = abi,
            refusals = refusals,
            limitations = limitations,
            detectionWarning = knownToDetect,
            googleDependencies = google,
            recommendedSpace = recommended,
        )
    }

    /**
     * An App Bundle's base APK alone is incomplete (docs/02 §6): its code or resources live in split
     * APKs. The platform installer refuses such a base unless its required split types are covered,
     * and so does Vessel — an incomplete install would only crash at launch.
     */
    private fun splitRefusal(pkg: VPackage): String? {
        val provided = pkg.installedSplits.isNotEmpty()
        if (pkg.isSplitRequired && !provided) {
            return "App is distributed as split APKs (an App Bundle) and its base APK alone is incomplete. " +
                "Install the whole set (an .apks/.xapk archive, or the base and its split APKs together), or clone the installed app."
        }
        // Split types (API 33+ bundle metadata): what the base requires must be provided by the set.
        val missing = pkg.requiredSplitTypes - pkg.splitTypes
        if (missing.isNotEmpty()) {
            return "The split APKs given do not complete this app: missing ${missing.sorted().joinToString()}. " +
                "Install the whole set, or clone the installed app."
        }
        return null
    }

    private fun serverInitiatedLimitations(pkg: VPackage): List<String> {
        val found = linkedSetOf<String>()
        for (component in pkg.components) {
            SERVER_INITIATED_BIND[component.permission]?.let { found += "$it will not work in a virtual space." }
            if (component.type == ComponentType.RECEIVER && ACTION_APPWIDGET_UPDATE in component.intentActions) {
                found += "Home-screen widgets will not work in a virtual space."
            }
        }
        return found.toList()
    }
}
