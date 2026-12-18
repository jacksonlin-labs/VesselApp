/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.profile

import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserManager

/** The relay's constants, result codes and version negotiation (docs/09 §6). */
object SpaceProtocol {
    /**
     * v1: the frozen ISpaceService / ISpaceCallback (S14). Stage A's prototype was 0. Raise this when
     * appending methods or result keys a peer must understand; keep [MIN_VERSION] one behind at most,
     * so either side of an update still serves the other (docs/09 §5.3).
     */
    const val VERSION = 1
    const val MIN_VERSION = 1

    const val EXTRA_OP = "op"
    const val EXTRA_CALLBACK = "callback"
    const val EXTRA_PROTOCOL = "protocol"
    const val EXTRA_PROTOCOL_MIN = "protocolMin"
    const val EXTRA_PACKAGE = "pkg"

    const val OP_CONNECT = "connect"
    const val OP_LAUNCH = "launch"
    const val OP_ACCOUNT = "account"
    const val OP_ACCOUNT_SETTINGS = "accountSettings"
    const val OP_PLAY = "play"
    /** The system's notification settings for one app in the space. */
    const val OP_NOTIFICATIONS = "notifications"

    const val CODE = "code"
    const val DETAIL = "detail"

    const val OK = "ok"
    const val PENDING = "pending"
    const val NOT_INSTALLED = "not_installed"
    /** A user-installed app: a work profile on a personal phone can only switch on preinstalled ones. */
    const val NOT_PREINSTALLED = "not_preinstalled"
    const val UNSUPPORTED = "unsupported"
    const val FAILED = "failed"

    /** Every result code, each with a localized message keyed [messageKey]. */
    val CODES = listOf(OK, PENDING, NOT_INSTALLED, NOT_PREINSTALLED, UNSUPPORTED, FAILED)

    /** The localizable text key for a result [code]; unknown codes (a newer peer) read as failed. */
    fun messageKey(code: String?): String = "space_result_" + (code?.takeIf { it in CODES } ?: FAILED)

    /** Carries this app's id, so a validation build and the regular build never answer each other. */
    fun relayAction(context: Context) = context.packageName + ".action.SPACE_RELAY"

    fun relayIntent(context: Context, op: String): Intent =
        Intent(relayAction(context)).addCategory(Intent.CATEGORY_DEFAULT).putExtra(EXTRA_OP, op)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun result(code: String, detail: String? = null) = Bundle().apply { putString(CODE, code); detail?.let { putString(DETAIL, it) } }

    /** One side's supported protocol range: it speaks [version] and still serves down to [min]. */
    data class Range(val version: Int, val min: Int)

    sealed interface Negotiation {
        /** Both sides use [version]: the newest both speak. */
        data class Agreed(val version: Int) : Negotiation

        /** No common version. [peerTooOld]: the other side is the one to update. */
        data class Incompatible(val peerTooOld: Boolean) : Negotiation
    }

    val OURS = Range(VERSION, MIN_VERSION)

    /**
     * The handshake's version agreement: the newer side steps down to the older one's version, as
     * long as that is within the newer side's own minimum. Symmetric, so both sides agree.
     */
    fun negotiate(ours: Range, theirs: Range): Negotiation {
        val version = minOf(ours.version, theirs.version)
        return when {
            theirs.version < ours.min -> Negotiation.Incompatible(peerTooOld = true)
            ours.version < theirs.min -> Negotiation.Incompatible(peerTooOld = false)
            else -> Negotiation.Agreed(version)
        }
    }

    /**
     * The binder caller is this same app in this device's profile group — the only peer either
     * side accepts. A uid is `userId * 100000 + appId` (AOSP `UserHandle.PER_USER_RANGE`); the SDK
     * exposes no app-id accessor, so the layout is applied as arithmetic, never through a hidden call.
     */
    fun callerIsSelf(context: Context): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return true
        if (!sameApp(uid, Process.myUid())) return false
        return Binder.getCallingUserHandle() in context.getSystemService(UserManager::class.java).userProfiles
    }

    /** Same app id: equal uids modulo the per-user range (the user part may differ). */
    fun sameApp(uid: Int, myUid: Int): Boolean = uid >= 0 && myUid >= 0 && uid % PER_USER_RANGE == myUid % PER_USER_RANGE

    private const val PER_USER_RANGE = 100_000
}
