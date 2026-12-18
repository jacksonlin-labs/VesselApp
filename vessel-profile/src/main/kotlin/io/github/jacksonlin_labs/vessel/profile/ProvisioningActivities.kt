/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Bundle

/**
 * Android 12+ asks the admin app which setup it wants (docs/09 §4.1). Called on the personal side
 * while the system's setup runs. Vessel only ever asks for a work profile; the admin extras (the
 * personal side's session id) are passed back unchanged.
 */
class GetProvisioningModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val allowed = intent.getIntegerArrayListExtra(DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES).orEmpty()
        val mode = PREFERRED.firstOrNull { allowed.isEmpty() || it in allowed }
        SpaceTrace.event(this, "get_provisioning_mode", "allowed=$allowed chosen=$mode session=${SpaceAdminReceiver.sessionId(intent)}")
        if (mode == null) {
            setResult(RESULT_CANCELED)
        } else {
            val result = Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, mode)
            SpaceAdminReceiver.adminExtras(intent)?.let { result.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, it) }
            setResult(RESULT_OK, result)
        }
        finish()
    }

    private companion object {
        val PREFERRED = listOf(
            DevicePolicyManager.PROVISIONING_MODE_MANAGED_PROFILE,
            DevicePolicyManager.PROVISIONING_MODE_MANAGED_PROFILE_ON_PERSONAL_DEVICE,
        )
    }
}

/**
 * Android 12+ asks the admin to bring the new profile into compliance with its policy (docs/09
 * §4.1). Vessel sets no policy; it finishes the space's own setup and reports success at once.
 */
class AdminPolicyComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = SpaceAdminReceiver.sessionId(intent)
        SpaceTrace.event(this, "admin_policy_compliance", "session=$session")
        SpaceOwner.completeSetup(this, "compliance", session, SpaceAdminReceiver.english(intent))
        setResult(RESULT_OK)
        finish()
    }
}
