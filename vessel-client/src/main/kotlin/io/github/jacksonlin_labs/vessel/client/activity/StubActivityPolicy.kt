/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessClassifier

/** The host stub component a guest launch is rewritten onto: its class and `:pN` process. */
data class StubTarget(
    val processSlot: Int,
    val activityClassName: String,
    val processName: String,
)

/**
 * Chooses the host-declared stub `Activity` a guest launch is rewritten onto (docs/02 §3).
 * The host manifest pre-declares a pool of stub Activities per `:pN` process in two theme
 * flavours — opaque ([STUB_ACTIVITY]) and translucent/dialog ([STUB_DIALOG]) — so the engine
 * can host a guest Activity of either kind without the real system knowing the guest class.
 *
 * Framework-free naming/selection logic (the contract between the outbound launch rewrite in
 * `VActivityManager` and the manifest declarations), unit-tested on the JVM. The stub classes
 * and their manifest entries are generated to match this scheme.
 */
class StubActivityPolicy(
    private val hostPackage: String,
    private val processCount: Int = DECLARED_STUB_PROCESSES,
) {
    fun choose(processSlot: Int, translucent: Boolean): StubTarget {
        require(processSlot in 0 until processCount) {
            "stub slot $processSlot out of range 0..${processCount - 1}"
        }
        val simpleName = (if (translucent) STUB_DIALOG else STUB_ACTIVITY) + "\$P" + processSlot
        return StubTarget(
            processSlot = processSlot,
            activityClassName = "$STUB_PACKAGE.$simpleName",
            processName = ProcessClassifier.stubProcessName(hostPackage, processSlot),
        )
    }

    companion object {
        const val STUB_PACKAGE = "io.github.jacksonlin_labs.vessel.client.activity.stub"
        const val STUB_ACTIVITY = "StubActivity"
        const val STUB_DIALOG = "StubDialogActivity"

        /**
         * The framework themes whose window shows nothing opaque of its own — no-display, translucent
         * and dialog — so the launch takes the translucent stub; an opaque stub would flash a blank
         * screen (Clash Meta's `START_CLASH` entry, docs/10 §12.1). App themes that inherit
         * translucency are not resolved here.
         */
        @Suppress("DEPRECATION")
        private val TRANSLUCENT_THEMES = setOf(
            android.R.style.Theme_NoDisplay, android.R.style.Theme_Translucent, android.R.style.Theme_Translucent_NoTitleBar,
            android.R.style.Theme_Translucent_NoTitleBar_Fullscreen, android.R.style.Theme_Dialog,
            android.R.style.Theme_DeviceDefault_Dialog, android.R.style.Theme_Material_Dialog, android.R.style.Theme_Holo_Dialog,
        )

        fun isTranslucentTheme(theme: Int): Boolean = theme != 0 && theme in TRANSLUCENT_THEMES

        /**
         * Stub process slots declared in the manifest (`:p0`…`:p{N-1}`). Kept in lockstep with
         * the `<activity>` grid in vessel-client's manifest; expand both together. This policy
         * maps server-granted slots to class names; the server controls runtime concurrency.
         */
        const val DECLARED_STUB_PROCESSES = io.github.jacksonlin_labs.vessel.core.process.StubProcessPool.DECLARED_SLOTS
    }
}
