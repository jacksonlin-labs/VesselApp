/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

/**
 * What a guest's `IVpnManager` ("vpn_management") calls get (docs/10 §4.4, §12.6). No guest may
 * raise the system VPN consent screen or bring up a VPN: the system would grant it to Vessel, and
 * the whole phone would get a VPN. Answers are Vessel's own; nothing a guest sends is rewritten
 * to the host and forwarded — the generic host-identity rewrite would turn the guest's request
 * into Vessel's, which the system accepts.
 *
 * Default-deny: only read-only queries pass through to the system, unchanged.
 * Pure, so the JVM test pins every rule.
 */
object GuestVpnPolicy {

    sealed interface Decision {
        /** Forward to the system with the guest's arguments untouched. */
        data object PassThrough : Decision

        /** Answer with [value] without calling the system. */
        data class Answer(val value: Any?) : Decision

        /** Throw [SecurityException] without calling the system (what a caller without the permission gets). */
        data object Refuse : Decision
    }

    /** Read-only queries: they report state and change nothing. */
    private val READ_ONLY = setOf(
        "getVpnConfig", "getLegacyVpnInfo", "isAlwaysOnVpnPackageSupported", "getAlwaysOnVpnPackage",
        "isVpnLockdownEnabled", "getVpnLockdownAllowlist", "isCallerCurrentAlwaysOnVpnApp",
        "isCallerCurrentAlwaysOnVpnLockdownApp", "getProvisionedVpnProfileState", "getAppExclusionList",
    )

    fun decide(method: String): Decision = when (method) {
        // VpnService.prepare(): "not consented" — the guest then asks to show the consent screen,
        // which [isConsentScreen] stops.
        "prepareVpn" -> Decision.Answer(false)
        // VpnService.Builder.establish(): no interface (the documented "not prepared" result).
        "establishVpn" -> Decision.Answer(null)
        // Calls only an established VPN makes; there is none.
        "addVpnAddress", "removeVpnAddress", "setUnderlyingNetworksForVpn" -> Decision.Answer(false)
        in READ_ONLY -> Decision.PassThrough
        else -> Decision.Refuse
    }

    /** The system VPN consent screen (`VpnConfig.getIntentForConfirmation()`), which a guest must never open. */
    fun isConsentScreen(packageName: String?, className: String?): Boolean =
        packageName == CONSENT_PACKAGE && className?.endsWith(".ConfirmDialog") == true

    const val CONSENT_PACKAGE = "com.android.vpndialogs"

    /** The host Activity shown instead of the consent screen; it finishes with `RESULT_CANCELED`. */
    const val NOTICE_ACTIVITY = "io.github.jacksonlin_labs.vessel.NetworkNoticeActivity"
    const val EXTRA_NOTICE = "io.github.jacksonlin_labs.vessel.extra.NETWORK_NOTICE"
    const val NOTICE_VPN = "vpn"
}
