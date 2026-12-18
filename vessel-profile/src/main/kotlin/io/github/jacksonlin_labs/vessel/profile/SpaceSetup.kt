/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import java.util.UUID

/**
 * Hands over to the system's own setup (docs/09 §5.2 steps 1–2). The caller starts [intent] for a
 * result and reports it with [returned]; the state machine takes it from there.
 */
object SpaceSetup {

    /** Whether the system will run its setup now (false also while a space exists). */
    fun allowed(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java).isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)

    /** The setup intent for a new session, recorded as SETTING_UP. */
    fun intent(context: Context): Intent {
        val session = UUID.randomUUID().toString()
        SpaceStore(context).apply(SpaceEvent.SetupStarted(session))
        SpaceTrace.event(context, "provision_start", "session=$session allowed=${allowed(context)}")
        return Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, SpaceOwner.admin(context))
            .putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, PersistableBundle().apply {
                putString(SpaceAdminReceiver.SESSION, session)
                // The space side names itself in the language the user set Vessel to (it has no settings of its own).
                putString(SpaceAdminReceiver.LANGUAGE, if (SpaceText.english()) "en" else "zh")
            })
    }

    /** The system setup's result; RESULT_OK arrives before the space is visible (FINISHING, docs/09 §5.2 step 5). */
    fun returned(context: Context, ok: Boolean, elapsedMs: Long = -1): SpaceStatus {
        SpaceTrace.event(context, "provision_result", "ok=$ok ms=$elapsedMs space=${SpaceAvailability.spaceUser(context)}")
        return SpaceStore(context).apply(SpaceEvent.SetupReturned(ok))
    }
}
