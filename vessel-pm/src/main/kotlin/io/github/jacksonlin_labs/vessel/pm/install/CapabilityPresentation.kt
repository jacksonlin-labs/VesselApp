/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

/**
 * The four user-facing capability buckets of the honest-capability contract (docs/04 §2), surfaced
 * in the install UI (docs/01 §6). [KNOWN_TO_DETECT] is reported even when the app would otherwise be
 * supported/partial, since Vessel states the detection risk honestly rather than evading it.
 */
enum class CapabilityStatus { SUPPORTED, PARTIAL, REFUSED, KNOWN_TO_DETECT }

/** What the UI shows for one app: a [status], a short [headline], and specific [details] lines. */
data class CapabilityDisplay(
    val status: CapabilityStatus,
    val headline: String,
    val details: List<String>,
)

/**
 * Maps an [InstallPolicy] [Classification] to the user-facing [CapabilityDisplay] (docs/04 §2),
 * framework-free so it is unit-tested on the JVM. A refusal always wins; otherwise an app known to
 * detect virtual environments is reported as such (with any partial limitations); otherwise the
 * verdict's partial/supported state is shown.
 */
object CapabilityPresentation {

    private const val DETECTION_ADVISORY =
        "This app is likely to detect a virtual environment and may refuse to run or penalize the account. Vessel does not hide itself."

    fun present(classification: Classification): CapabilityDisplay = when {
        classification.verdict == Verdict.REFUSED ->
            CapabilityDisplay(CapabilityStatus.REFUSED, "Can't run this app", classification.refusals)

        classification.detectionWarning ->
            CapabilityDisplay(
                CapabilityStatus.KNOWN_TO_DETECT,
                "Known to detect virtual environments",
                listOf(DETECTION_ADVISORY) + classification.limitations,
            )

        classification.verdict == Verdict.PARTIAL ->
            CapabilityDisplay(CapabilityStatus.PARTIAL, "Runs, with limits", classification.limitations)

        else ->
            CapabilityDisplay(CapabilityStatus.SUPPORTED, "Supported", emptyList())
    }
}
