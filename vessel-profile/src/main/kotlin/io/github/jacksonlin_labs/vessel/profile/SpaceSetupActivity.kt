/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jacksonlin_labs.vessel.core.env.RuntimeMode

/**
 * The minimal setup page (stage A, S02), kept for the debug lab: the availability check and one
 * button that hands over to the system's own setup. The product's guide, closing page and
 * unavailable page are in the library (vessel-app), built on the same [SpaceSetup].
 */
class SpaceSetupActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var start: Button
    private var startedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (RuntimeMode.of(this) != RuntimeMode.Mode.PERSONAL) return finish()
        startedAt = savedInstanceState?.getLong("startedAt") ?: 0L
        val pad = (16 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 16f; setPadding(0, 0, 0, pad) }
        start = Button(this).apply { text = SpaceText.t("setup_start"); setOnClickListener { begin() } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(pad, pad * 3, pad, pad)
            addView(status); addView(start)
        })
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putLong("startedAt", startedAt) }

    /**
     * Shows the state machine's view, never the raw signals: right after the system reports success
     * they say "not allowed, no space" for up to a second (docs/09 §5.2 step 5), which is FINISHING.
     */
    private fun render() {
        if (isDestroyed) return
        val users = getSystemService(UserManager::class.java)
        val space = SpaceAvailability.spaceUser(this)
        val seen = SpaceStore(this).apply(SpaceEvent.Observed(SpaceAvailability.infer(SpaceAvailability.probe(this)),
            quiet = space?.let(users::isQuietModeEnabled) ?: false, serial = space?.let(users::getSerialNumberForUser)))
        status.text = when (seen.phase) {
            SpacePhase.READY, SpacePhase.PAUSED -> SpaceText.t("setup_ready_title")
            SpacePhase.SETTING_UP, SpacePhase.FINISHING -> SpaceText.t("setup_finishing")
            SpacePhase.NOT_SET_UP -> (if (seen.setupCanceled) SpaceText.t("setup_canceled") + "\n\n" else "") +
                SpaceText.t("setup_1_body") + "\n\n" + SpaceText.t("work_profile_note")
            SpacePhase.UNAVAILABLE -> SpaceText.t(SpaceAvailability.textKey(seen.unavailableReason)) + "\n\n" + SpaceText.t("vessel_unaffected")
        }
        start.isEnabled = seen.phase == SpacePhase.NOT_SET_UP
        if (seen.phase == SpacePhase.FINISHING) status.postDelayed(::render, 500)
    }

    private fun begin() {
        startedAt = SystemClock.elapsedRealtime()
        val sent = runCatching { startActivityForResult(SpaceSetup.intent(this), REQUEST) }
        sent.exceptionOrNull()?.let { SpaceTrace.event(this, "provision_start_failed", SpaceTrace.failure(it)); SpaceSetup.returned(this, false) }
    }

    @Deprecated("Activity result API; the platform one is enough here.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST) return
        SpaceSetup.returned(this, resultCode == RESULT_OK, if (startedAt > 0) SystemClock.elapsedRealtime() - startedAt else -1)
        render()
    }

    private companion object { const val REQUEST = 41 }
}
