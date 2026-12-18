/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle

/** The work profile's admin receiver (docs/09 §4.1). Policy-free: its device-admin XML is empty. */
class SpaceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) = SpaceTrace.event(context, "admin_enabled")

    override fun onDisabled(context: Context, intent: Intent) = SpaceTrace.event(context, "admin_disabled")

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        val session = sessionId(intent)
        SpaceTrace.event(context, "provisioning_complete", "session=$session")
        SpaceOwner.completeSetup(context, "receiver", session, english(intent))
    }

    companion object {
        const val SESSION = "sessionId"
        const val LANGUAGE = "language"

        /** The session id the personal side put in the admin extras, as the setup flow hands it back. */
        fun sessionId(intent: Intent): String? = adminExtras(intent)?.getString(SESSION)

        /** The personal side's product language at setup, if it sent one. */
        fun english(intent: Intent): Boolean? = adminExtras(intent)?.getString(LANGUAGE)?.let { it == "en" }

        fun adminExtras(intent: Intent): PersistableBundle? =
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, PersistableBundle::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
    }
}

/** After a Vessel update the space side re-asserts its relay (docs/09 §5.3, upgrade). */
class SpaceUpdateReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (io.github.jacksonlin_labs.vessel.core.env.RuntimeMode.of(context) != io.github.jacksonlin_labs.vessel.core.env.RuntimeMode.Mode.SPACE_OWNER) return
        SpaceTrace.event(context, "package_replaced")
        SpaceOwner.ensureRelay(context, "update")
    }
}
