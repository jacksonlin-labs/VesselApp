/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.broadcast

/**
 * Which system broadcasts a guest's **manifest** (static) receiver gets, by the platform's own rules
 * (docs/02 §5). Vessel routes system broadcasts to guests' static receivers itself, and must not
 * deliver more than a native install would: since Android 8 an app targeting API 26+ receives at
 * its manifest receivers only the implicit-broadcast exceptions ([EXEMPT]); some broadcasts never
 * reach a manifest receiver at all ([DYNAMIC_ONLY]). Framework-free; JVM-tested.
 */
object ManifestBroadcastPolicy {

    const val BOOT_COMPLETED = "android.intent.action.BOOT_COMPLETED"
    const val LOCKED_BOOT_COMPLETED = "android.intent.action.LOCKED_BOOT_COMPLETED"
    const val TIMEZONE_CHANGED = "android.intent.action.TIMEZONE_CHANGED"
    const val TIME_SET = "android.intent.action.TIME_SET"
    const val LOCALE_CHANGED = "android.intent.action.LOCALE_CHANGED"
    const val NEXT_ALARM_CLOCK_CHANGED = "android.app.action.NEXT_ALARM_CLOCK_CHANGED"
    const val PACKAGE_ADDED = "android.intent.action.PACKAGE_ADDED"
    const val PACKAGE_REPLACED = "android.intent.action.PACKAGE_REPLACED"
    const val PACKAGE_REMOVED = "android.intent.action.PACKAGE_REMOVED"
    const val PACKAGE_FULLY_REMOVED = "android.intent.action.PACKAGE_FULLY_REMOVED"
    const val MY_PACKAGE_REPLACED = "android.intent.action.MY_PACKAGE_REPLACED"

    /** Android 8's implicit-broadcast exceptions that an app holding no special privilege can be sent. */
    val EXEMPT: Set<String> = setOf(
        BOOT_COMPLETED, LOCKED_BOOT_COMPLETED,
        TIME_SET, TIMEZONE_CHANGED, NEXT_ALARM_CLOCK_CHANGED, LOCALE_CHANGED,
        "android.hardware.usb.action.USB_ACCESSORY_ATTACHED", "android.hardware.usb.action.USB_ACCESSORY_DETACHED",
        "android.hardware.usb.action.USB_DEVICE_ATTACHED", "android.hardware.usb.action.USB_DEVICE_DETACHED",
        "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED",
        "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED",
        "android.bluetooth.device.action.ACL_CONNECTED", "android.bluetooth.device.action.ACL_DISCONNECTED",
        "android.telephony.action.CARRIER_CONFIG_CHANGED",
        "android.accounts.LOGIN_ACCOUNTS_CHANGED", "android.accounts.action.ACCOUNT_REMOVED",
        "android.intent.action.PACKAGE_DATA_CLEARED", PACKAGE_FULLY_REMOVED,
        "android.intent.action.NEW_OUTGOING_CALL",
        "android.app.action.DEVICE_OWNER_CHANGED",
        "android.intent.action.EVENT_REMINDER",
        "android.intent.action.MEDIA_MOUNTED", "android.intent.action.MEDIA_UNMOUNTED", "android.intent.action.MEDIA_CHECKING",
        "android.intent.action.MEDIA_EJECT", "android.intent.action.MEDIA_REMOVED", "android.intent.action.MEDIA_BAD_REMOVAL",
        "android.provider.Telephony.SMS_RECEIVED", "android.provider.Telephony.WAP_PUSH_RECEIVED",
    )

    /** Broadcasts the platform delivers only to context-registered receivers, at any target. */
    val DYNAMIC_ONLY: Set<String> = setOf(
        "android.intent.action.SCREEN_ON", "android.intent.action.SCREEN_OFF", "android.intent.action.TIME_TICK",
        "android.intent.action.BATTERY_CHANGED", "android.intent.action.CONFIGURATION_CHANGED",
    )

    /** CONNECTIVITY_ACTION stopped reaching manifest receivers of apps targeting API 24+. */
    private const val CONNECTIVITY_CHANGE = "android.net.conn.CONNECTIVITY_CHANGE"

    /** Whether a manifest receiver of a guest targeting [targetSdk] receives the system broadcast [action]. */
    fun deliverable(action: String, targetSdk: Int): Boolean = when {
        action in DYNAMIC_ONLY -> false
        action in EXEMPT -> true
        action == CONNECTIVITY_CHANGE -> targetSdk < 24
        else -> targetSdk < 26
    }

    /**
     * Whether [action] is a platform broadcast (sent by the system, so it is routed by Vessel's
     * broadcast router rather than registered in the guest's own process). The platform's actions
     * live under the `android.` namespace; anything else is an app's own action.
     */
    fun isSystemAction(action: String): Boolean = action.startsWith("android.")
}
