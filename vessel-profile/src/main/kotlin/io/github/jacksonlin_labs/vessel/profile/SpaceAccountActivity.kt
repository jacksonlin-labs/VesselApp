/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.accounts.AccountManager
import android.app.Activity
import android.os.Bundle

/**
 * Starts Google's own add-account flow inside the space (docs/09 §7). Vessel never sees the
 * credentials; the trace records only whether an account was added or the failure's class.
 */
class SpaceAccountActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // the flow is already running; its callback finishes us
        val started = System.currentTimeMillis()
        SpaceTrace.event(this, "account_add_start")
        AccountManager.get(this).addAccount(SpaceOwner.GOOGLE_ACCOUNT_TYPE, null, null, null, this, { future ->
            val outcome = runCatching { future.result }.fold(
                { "added=${it.containsKey(AccountManager.KEY_ACCOUNT_NAME)}" }, SpaceTrace::failure)
            SpaceTrace.event(this, "account_add_result", "$outcome ms=${System.currentTimeMillis() - started}")
            finish()
        }, null)
    }
}
