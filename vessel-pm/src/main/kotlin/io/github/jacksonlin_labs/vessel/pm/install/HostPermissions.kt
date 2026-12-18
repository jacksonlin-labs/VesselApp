/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.pm.model.VPackage

/**
 * The permission union the host holds on behalf of guests (docs/02 §8), kept in lockstep with the
 * `<uses-permission>` list in vessel-client's manifest. A guest runs under the host UID, so it has
 * exactly these: a runtime one the user grants once to Vessel is granted to every guest that asks
 * (the shared-UID model, docs/04 §1 — stated in the UI).
 *
 * The union is deliberately moderate. The permissions in [WITHHELD] are not declared — SMS and call
 * logs, background location, all-files access, overlays, package installation — so a guest that
 * requests them is told up front what it will not have ([limitations]).
 */
object HostPermissions {

    /** Runtime (dangerous) permissions the host declares. */
    val RUNTIME: Set<String> = setOf(
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.CAMERA", "android.permission.RECORD_AUDIO",
        "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS", "android.permission.GET_ACCOUNTS",
        "android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR",
        "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED", "android.permission.ACCESS_MEDIA_LOCATION",
        "android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN", "android.permission.NEARBY_WIFI_DEVICES",
        "android.permission.ACTIVITY_RECOGNITION", "android.permission.READ_PHONE_STATE",
    )

    /** Sensitive permissions the host does not declare; a guest asking for one is told it will not have it. */
    val WITHHELD: Map<String, String> = linkedMapOf(
        "android.permission.SEND_SMS" to "SMS", "android.permission.READ_SMS" to "SMS", "android.permission.RECEIVE_SMS" to "SMS",
        "android.permission.RECEIVE_MMS" to "SMS", "android.permission.WRITE_SMS" to "SMS",
        "android.permission.READ_CALL_LOG" to "call log", "android.permission.WRITE_CALL_LOG" to "call log",
        "android.permission.CALL_PHONE" to "placing calls", "android.permission.MANAGE_OWN_CALLS" to "placing calls",
        "android.permission.ACCESS_BACKGROUND_LOCATION" to "background location",
        "android.permission.MANAGE_EXTERNAL_STORAGE" to "all-files access",
        "android.permission.SYSTEM_ALERT_WINDOW" to "drawing over other apps",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "installing apps", "android.permission.REQUEST_DELETE_PACKAGES" to "installing apps",
        "android.permission.WRITE_SETTINGS" to "changing system settings",
        "android.permission.BODY_SENSORS" to "body sensors",
    )

    /** "Vessel does not hold …" for the withheld permissions [pkg] requests, grouped by what they allow. */
    fun limitations(pkg: VPackage): List<String> {
        val missing = pkg.requestedPermissions.mapNotNull(WITHHELD::get).distinct()
        if (missing.isEmpty()) return emptyList()
        return listOf("Vessel does not hold the permissions for: ${missing.joinToString()}; those features will not work.")
    }
}
