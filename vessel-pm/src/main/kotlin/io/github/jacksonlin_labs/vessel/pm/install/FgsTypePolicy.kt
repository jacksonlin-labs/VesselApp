/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import io.github.jacksonlin_labs.vessel.pm.model.ComponentType
import io.github.jacksonlin_labs.vessel.pm.model.VPackage

/**
 * What a guest's declared foreground services can actually do inside Vessel on a given device
 * (docs/02 §5, docs/03 §1–§2, P2.3), stated up front as capability limitations (docs/04 §2).
 *
 * A guest Service runs *as* a host stub, under the host's `targetSdkVersion` (36). So:
 *
 *  - only the FGS types the host stubs declare are available ([HOST_OFFERED_TYPES], kept in
 *    lockstep with the `foregroundServiceType` of the stub `<service>` grid in vessel-client);
 *  - the Android 15 rules apply to every guest regardless of the guest's own target: `dataSync`
 *    and `mediaProcessing` are budgeted (6 h per 24 h, then `onTimeout`), and a `BOOT_COMPLETED`
 *    receiver may not start the [bootRestricted] types. For a guest targeting 35+ that is native
 *    behaviour; for an older guest it is a limitation Vessel introduces, and says so.
 *
 * Pure and JVM-tested; type values are the public `ServiceInfo.FOREGROUND_SERVICE_TYPE_*` bits.
 */
object FgsTypePolicy {

    const val DATA_SYNC = 0x1
    const val MEDIA_PLAYBACK = 0x2
    const val PHONE_CALL = 0x4
    const val LOCATION = 0x8
    const val CONNECTED_DEVICE = 0x10
    const val MEDIA_PROJECTION = 0x20
    const val CAMERA = 0x40
    const val MICROPHONE = 0x80
    const val HEALTH = 0x100
    const val REMOTE_MESSAGING = 0x200
    const val SYSTEM_EXEMPTED = 0x400
    const val SHORT_SERVICE = 0x800
    const val MEDIA_PROCESSING = 0x2000
    const val SPECIAL_USE = 0x40000000

    /**
     * The FGS types the host stub Services declare (vessel-client manifest), with the matching host
     * permissions where required. Each stub declares the special-use subtype for guest foreground work.
     */
    const val HOST_OFFERED_TYPES = DATA_SYNC or MEDIA_PLAYBACK or MICROPHONE or LOCATION or CONNECTED_DEVICE or SHORT_SERVICE or SPECIAL_USE

    /**
     * The type a guest Service's `startForeground(id, notification)` — "the manifest's types" — means
     * inside Vessel: the guest Service's own declared types the host offers. The stub's manifest
     * declares the whole offered union, so passing "manifest" through would demand every type's
     * prerequisites (a microphone or location grant); a guest that declares none gets [DATA_SYNC], as
     * a target-34+ host requires some type.
     */
    fun manifestTypeFor(guestDeclared: Int): Int = (guestDeclared and HOST_OFFERED_TYPES).takeIf { it != 0 } ?: DATA_SYNC

    /** Types a `BOOT_COMPLETED` receiver may not start (microphone since 14; the rest since 15). */
    fun bootRestricted(sdk: Int): Int = when {
        sdk >= 35 -> DATA_SYNC or CAMERA or MEDIA_PLAYBACK or PHONE_CALL or MEDIA_PROJECTION or MICROPHONE
        sdk >= 34 -> MICROPHONE
        else -> 0
    }

    /** Types with the Android 15 6 h / 24 h budget. */
    fun timeBudgeted(sdk: Int): Int = if (sdk >= 35) DATA_SYNC or MEDIA_PROCESSING else 0

    private const val ACTION_BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED"

    private val NAMES = linkedMapOf(
        DATA_SYNC to "dataSync", MEDIA_PLAYBACK to "mediaPlayback", PHONE_CALL to "phoneCall",
        LOCATION to "location", CONNECTED_DEVICE to "connectedDevice", MEDIA_PROJECTION to "mediaProjection",
        CAMERA to "camera", MICROPHONE to "microphone", HEALTH to "health", REMOTE_MESSAGING to "remoteMessaging",
        SYSTEM_EXEMPTED to "systemExempted", SHORT_SERVICE to "shortService", MEDIA_PROCESSING to "mediaProcessing",
        SPECIAL_USE to "specialUse",
    )

    fun names(types: Int): List<String> = NAMES.filterKeys { types and it != 0 }.values.toList()

    /** The user-facing limitations implied by [pkg]'s declared FGS types on an API-[sdk] device. */
    fun limitations(pkg: VPackage, sdk: Int): List<String> {
        val declared = pkg.components
            .filter { it.type == ComponentType.SERVICE }
            .fold(0) { acc, c -> acc or c.foregroundServiceType }
        if (declared == 0) return emptyList()
        val out = ArrayList<String>()

        val unavailable = declared and HOST_OFFERED_TYPES.inv()
        if (unavailable != 0) {
            out += "Foreground services of type ${names(unavailable).joinToString()} are not available in Vessel " +
                "(it offers: ${names(HOST_OFFERED_TYPES).joinToString()})."
        }
        // The Android 15 rules are target-gated: natively they bind only apps targeting 35+, so they
        // are a *Vessel-induced* limitation only for a guest targeting below that.
        if (pkg.targetSdk >= 35) return out
        val budgeted = declared and HOST_OFFERED_TYPES and timeBudgeted(sdk)
        if (budgeted != 0) {
            out += "${names(budgeted).joinToString()} foreground services are limited to 6 hours per day here " +
                "(the app targets API ${pkg.targetSdk}, where it would not be)."
        }
        val hasBootReceiver = pkg.components.any { it.type == ComponentType.RECEIVER && ACTION_BOOT_COMPLETED in it.intentActions }
        val bootBlocked = declared and HOST_OFFERED_TYPES and bootRestricted(sdk)
        if (hasBootReceiver && bootBlocked != 0) {
            out += "Starting a ${names(bootBlocked).joinToString()} foreground service at boot is not allowed here " +
                "(the app targets API ${pkg.targetSdk}, where it would be)."
        }
        return out
    }
}
