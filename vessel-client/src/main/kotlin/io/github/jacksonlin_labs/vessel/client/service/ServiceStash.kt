/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.service

import android.content.Intent
import android.os.Build

/**
 * Carries a guest `startService`'s real intent across the real ActivityManager (docs/02 §5),
 * stashed in the stub-service intent's extras. The outbound rewrite stashes it; the inbound
 * `SERVICE_ARGS` hook restores it so the guest Service's `onStartCommand` sees its real intent.
 */
object ServiceStash {
    private const val EXTRA_REAL_INTENT = "vessel.service.real_intent"

    fun stash(stubIntent: Intent, realIntent: Intent) {
        stubIntent.putExtra(EXTRA_REAL_INTENT, realIntent)
    }

    fun isStashed(intent: Intent): Boolean = intent.hasExtra(EXTRA_REAL_INTENT)

    fun restore(stubIntent: Intent): Intent? {
        stubIntent.setExtrasClassLoader(ServiceStash::class.java.classLoader)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            stubIntent.getParcelableExtra(EXTRA_REAL_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            stubIntent.getParcelableExtra(EXTRA_REAL_INTENT)
        }
    }
}
