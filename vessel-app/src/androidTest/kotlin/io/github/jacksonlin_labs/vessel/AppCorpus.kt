/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import java.io.File

/**
 * The app-corpus manifest for the regression smoke suite (docs/05 §3). Each entry asserts an app
 * installs, classifies to its expected capability, and (when launchable) reaches first frame.
 *
 * Per decision D4 (docs/11 §2), third-party corpus APKs are never committed to the repo: the only
 * committed entry is the bundled test guest; additional entries are discovered at runtime from a
 * private, legitimately-sourced store dropped on the device at [EXTERNAL_DIR]
 * (`vessel-corpus` under the host's external — or internal — files dir, one APK per app). On CI
 * without that store, the suite still runs the bundled entry.
 */
object AppCorpus {

    /**
     * One corpus app. [apkFile] resolves the APK (from the androidTest assets for the bundled entry,
     * or a file for a discovered one). [launcherActivity] + first-frame marker support let the suite
     * launch it; discovered real apps are install-and-classify only (no injected first-frame signal).
     */
    data class Entry(
        val name: String,
        /** The expected capability, or null for a discovered app (recorded, not prescribed). */
        val expected: CapabilityStatus?,
        val launcherActivity: String?,
        val apkFile: (Context) -> File,
        /** True for the bundled guest, which signals first frame itself via its marker extra. */
        val bundled: Boolean = false,
    )

    /** Dropped-APK store for the private corpus (D4): the `vessel-corpus` dir under externalFilesDir. */
    const val EXTERNAL_DIR = "vessel-corpus"

    /** The committed entry: the bundled test guest — plain, Supported, launchable to first frame. */
    val bundled: List<Entry> = listOf(
        Entry(
            name = GuestTestSupport.GUEST_PACKAGE,
            expected = CapabilityStatus.SUPPORTED,
            launcherActivity = GuestTestSupport.GUEST_ACTIVITY,
            apkFile = { ctx -> GuestTestSupport.extractGuestApk(ctx) },
            bundled = true,
        ),
    )

    /** Entries discovered from the private store on the device, or empty if it is absent. */
    fun discovered(context: Context): List<Entry> {
        // The external dir is the easy drop (adb push); some builds hide files another UID created
        // there, so the internal dir (populated with `run-as` on a debug build) is read too.
        val dirs = listOfNotNull(context.getExternalFilesDir(null), context.filesDir).map { File(it, EXTERNAL_DIR) }
        val apks = dirs.flatMap { dir -> dir.listFiles { f -> f.isFile && f.name.endsWith(".apk") }?.toList().orEmpty() }
            .distinctBy { it.name }
            .sortedBy { it.name }
        return apks.map { apk ->
            // A real app: its capability is recorded, its launcher is found from its manifest, and
            // first frame is reported by the engine itself (FirstFrameProbe).
            Entry(apk.nameWithoutExtension, expected = null, launcherActivity = null, apkFile = { apk })
        }
    }

    fun all(context: Context): List<Entry> = bundled + discovered(context)
}
