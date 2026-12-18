/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.CrossProfileApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserHandle
import android.os.UserManager

/**
 * Whether the system space can be set up here, and if not, why (docs/09 §5.1). The platform only
 * answers `isProvisioningAllowed` with a boolean; the reason is inferred from public signals.
 */
object SpaceAvailability {

    enum class Status { NOT_SET_UP, PRESENT, UNAVAILABLE }

    /**
     * Why setup is refused. USER_LIMIT has no public signal (the user count needs a privileged
     * permission), so a refusal no other signal explains is UNKNOWN.
     */
    enum class Reason { EXISTING_PROFILE, MANAGED_DEVICE, USER_LIMIT, FEATURE_MISSING, UNKNOWN }

    data class Probe(
        val provisioningAllowed: Boolean,
        val featureManagedUsers: Boolean,
        /** A profile in this profile group where this same package is installed (a candidate own space). */
        val ownProfileCandidate: Boolean,
        /** Other profiles in the group (company work profile, another app's space, a clone profile). */
        val otherProfiles: Int,
        val organizationOwned: Boolean,
    )

    data class Result(val status: Status, val reason: Reason? = null)

    /** The [SpaceStrings] key explaining an unavailable [reason] to the user. */
    fun textKey(reason: Reason?): String = "unavailable_" + (reason ?: Reason.UNKNOWN).name.lowercase()

    /** The pure decision (JVM-tested). A candidate own profile is confirmed by the relay handshake. */
    fun infer(p: Probe): Result = when {
        p.ownProfileCandidate -> Result(Status.PRESENT)
        !p.featureManagedUsers -> Result(Status.UNAVAILABLE, Reason.FEATURE_MISSING)
        p.provisioningAllowed -> Result(Status.NOT_SET_UP)
        p.organizationOwned -> Result(Status.UNAVAILABLE, Reason.MANAGED_DEVICE)
        p.otherProfiles > 0 -> Result(Status.UNAVAILABLE, Reason.EXISTING_PROFILE)
        else -> Result(Status.UNAVAILABLE, Reason.UNKNOWN)
    }

    fun probe(context: Context): Probe {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val users = context.getSystemService(UserManager::class.java)
        val own = spaceUser(context)
        val others = users.userProfiles.count { it != android.os.Process.myUserHandle() && it != own }
        return Probe(
            provisioningAllowed = dpm.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE),
            featureManagedUsers = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MANAGED_USERS),
            ownProfileCandidate = own != null,
            otherProfiles = others,
            organizationOwned = dpm.isOrganizationOwnedDeviceWithManagedProfile,
        )
    }

    /**
     * The managed profile where this package is also installed, as the platform reports it to the
     * app itself (CrossProfileApps, no permission). Before API 35 a target profile cannot be typed
     * and is taken as a work profile; clone profiles do not receive third-party apps by default.
     */
    fun spaceUser(context: Context): UserHandle? {
        val apps = context.getSystemService(CrossProfileApps::class.java)
        return apps.targetUserProfiles.firstOrNull { Build.VERSION.SDK_INT < 35 || apps.isManagedProfile(it) }
    }
}
