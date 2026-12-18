/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.Parcelable

/** What the outbound rewrite stashes and the inbound hook restores for one guest launch. */
data class LaunchRecord(
    val realIntent: Intent,
    val activityInfo: ActivityInfo,
    val vuid: Int,
    /** The guest's per-Activity themes, carried so the guest's own later launches resolve theirs. */
    val activityThemes: Map<String, Int> = emptyMap(),
)

/**
 * Carries a guest launch across the real ActivityManager (docs/02 §3). The outbound rewrite
 * replaces the guest's intent with a stub-component intent and [stash]es the guest's real
 * intent + `ActivityInfo` (and vuid) in the stub intent's extras; the real system schedules the
 * stub, and the inbound transaction hook [restore]s them before the framework builds the
 * activity record. The payload is ordinary `Parcelable` extras, so it survives the AM's IPC.
 */
object LaunchStash {
    const val EXTRA_REAL_INTENT = "vessel.launch.real_intent"
    const val EXTRA_ACTIVITY_INFO = "vessel.launch.activity_info"
    const val EXTRA_VUID = "vessel.launch.vuid"
    const val EXTRA_THEMES = "vessel.launch.activity_themes"

    /** Optional diagnostics on the stub intent only: where to report first frame ([FirstFrameProbe]). */
    const val EXTRA_FIRST_FRAME_REPORT = "vessel.launch.first_frame_report"

    fun stash(stubIntent: Intent, record: LaunchRecord) {
        stubIntent.putExtra(EXTRA_REAL_INTENT, record.realIntent)
        stubIntent.putExtra(EXTRA_ACTIVITY_INFO, record.activityInfo)
        stubIntent.putExtra(EXTRA_VUID, record.vuid)
        if (record.activityThemes.isNotEmpty()) {
            stubIntent.putExtra(EXTRA_THEMES, Bundle().apply { record.activityThemes.forEach { (k, v) -> putInt(k, v) } })
        }
    }

    /** Recover the stashed launch, or null if [stubIntent] carries no (complete) Vessel payload. */
    fun restore(stubIntent: Intent): LaunchRecord? {
        stubIntent.setExtrasClassLoader(LaunchStash::class.java.classLoader)
        val realIntent = stubIntent.parcelable<Intent>(EXTRA_REAL_INTENT) ?: return null
        val activityInfo = stubIntent.parcelable<ActivityInfo>(EXTRA_ACTIVITY_INFO) ?: return null
        val vuid = stubIntent.getIntExtra(EXTRA_VUID, -1)
        if (vuid < 0) return null
        val themes = stubIntent.getBundleExtra(EXTRA_THEMES)?.let { b -> b.keySet().associateWith { b.getInt(it) } } ?: emptyMap()
        return LaunchRecord(realIntent, activityInfo, vuid, themes)
    }

    fun isStashed(stubIntent: Intent): Boolean = stubIntent.hasExtra(EXTRA_REAL_INTENT)

    private inline fun <reified T : Parcelable> Intent.parcelable(key: String): T? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(key, T::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(key) as? T
        }
}
