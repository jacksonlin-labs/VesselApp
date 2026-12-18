/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

/** Where an instance runs: Vessel's own engine, or the system space Android provides (docs/09 §2). */
enum class Space { VESSEL, SYSTEM }

/** Where the app being added comes from. */
enum class AppOrigin {
    /** An APK file, `.apks` or `.xapk` the user picked. */
    FILE,

    /** An app installed on the phone. */
    DEVICE,
}

/**
 * How an app gets into the system space (docs/09 §7, §16 decision 6 option one). A work profile on a
 * personal phone may switch on a preinstalled app but cannot copy a user-installed one in, so those
 * are installed from the space's own Play Store.
 */
enum class SystemRoute {
    /** A preinstalled app: one tap, `enableSystemApp` (or un-hiding it after an earlier removal). */
    ENABLE_PREINSTALLED,

    /** A user-installed app: open its Play page inside the space (needs a Google account there). */
    PLAY_IN_SPACE,

    /** The system space already has this app; it holds one of each. */
    ALREADY_IN_SPACE,
}

/** The one-line reason shown under the preselected option; [key] names its localized text. */
enum class PlacementReason(val key: String) {
    FILE_SOURCE("reason_file_source"),
    SECURE_ENV("reason_secure_env"),
    SYSTEM_HAS_ONE("reason_system_has_one"),
    GOOGLE_APP("reason_google_app"),
    NEEDS_GOOGLE("reason_needs_google"),
    DETECTS("reason_detects"),
    VESSEL_CANNOT_RUN("reason_vessel_cannot_run"),
    DEFAULT("reason_default"),
}

/** What the placement rule reads. [vesselRefused]: the Vessel-space verdict is REFUSED. */
data class PlacementInput(
    val origin: AppOrigin,
    val preinstalled: Boolean,
    val requireSecureEnv: Boolean,
    val googleDependencies: List<GoogleDependency>,
    val knownToDetect: Boolean,
    val systemHasPackage: Boolean,
    val vesselRefused: Boolean,
)

/**
 * The "where to put it" card's content (docs/09 §8.3): which spaces are offered, which is
 * preselected and why, and — when the system space is offered — how the app gets there. Whether the
 * system space is set up, paused or unavailable is the card's business (the option stays, greyed);
 * it does not change the recommendation.
 */
data class Placement(
    val options: List<Space>,
    val preselected: Space,
    val reason: PlacementReason,
    val systemRoute: SystemRoute?,
)

/**
 * The deterministic space recommendation (docs/09 §8.3): rows matched in order, first match wins.
 * The Vessel space's own refusals (32-bit, 16 KB, incomplete splits) concern only that space — a
 * system-space copy is a real install — so a refused app that may go to the system space is
 * preselected there instead of the default.
 */
object SpacePlacement {

    /** `ApplicationInfo.FLAG_SYSTEM` / `FLAG_UPDATED_SYSTEM_APP` (public SDK values), kept here so the rule is JVM-tested. */
    const val FLAG_SYSTEM = 1 shl 0
    const val FLAG_UPDATED_SYSTEM_APP = 1 shl 7

    /** A preinstalled app on the personal side, updated or not: the only kind a work profile can switch on. */
    fun isPreinstalled(applicationFlags: Int): Boolean = applicationFlags and (FLAG_SYSTEM or FLAG_UPDATED_SYSTEM_APP) != 0

    fun decide(input: PlacementInput): Placement {
        val route = when {
            input.systemHasPackage -> SystemRoute.ALREADY_IN_SPACE
            input.preinstalled -> SystemRoute.ENABLE_PREINSTALLED
            else -> SystemRoute.PLAY_IN_SPACE
        }
        fun both(preselected: Space, reason: PlacementReason) = Placement(BOTH, preselected, reason, route)
        val needsGoogle = input.googleDependencies.any { it != GoogleDependency.GOOGLE_APP }
        return when {
            input.origin == AppOrigin.FILE -> Placement(listOf(Space.VESSEL), Space.VESSEL, PlacementReason.FILE_SOURCE, null)
            input.requireSecureEnv -> Placement(listOf(Space.SYSTEM), Space.SYSTEM, PlacementReason.SECURE_ENV, route)
            input.systemHasPackage -> Placement(listOf(Space.VESSEL), Space.VESSEL, PlacementReason.SYSTEM_HAS_ONE, null)
            GoogleDependency.GOOGLE_APP in input.googleDependencies -> both(Space.SYSTEM, PlacementReason.GOOGLE_APP)
            needsGoogle -> both(Space.SYSTEM, PlacementReason.NEEDS_GOOGLE)
            input.knownToDetect -> both(Space.SYSTEM, PlacementReason.DETECTS)
            input.vesselRefused -> both(Space.SYSTEM, PlacementReason.VESSEL_CANNOT_RUN)
            else -> both(Space.VESSEL, PlacementReason.DEFAULT)
        }
    }

    /** The rule's input for [classification] of an app from [origin]. */
    fun input(
        classification: Classification,
        requireSecureEnv: Boolean,
        origin: AppOrigin,
        preinstalled: Boolean,
        systemHasPackage: Boolean,
    ) = PlacementInput(
        origin = origin,
        preinstalled = preinstalled,
        requireSecureEnv = requireSecureEnv,
        googleDependencies = classification.googleDependencies,
        knownToDetect = classification.detectionWarning,
        systemHasPackage = systemHasPackage,
        vesselRefused = classification.verdict == Verdict.REFUSED,
    )

    private val BOTH = listOf(Space.VESSEL, Space.SYSTEM)
}
