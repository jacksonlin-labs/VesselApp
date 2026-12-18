/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import io.github.jacksonlin_labs.vessel.client.app.HostIdentityHandler
import io.github.jacksonlin_labs.vessel.client.bootstrap.VesselCore
import io.github.jacksonlin_labs.vessel.client.bootstrap.ProcessType
import io.github.jacksonlin_labs.vessel.compat.mirror.BaseParceledListSliceMirror
import java.lang.reflect.InvocationHandler

/**
 * Launcher shortcuts for guests (docs/02 §11): a shortcut is published by the launcher against the
 * real package that owns it, and a guest's `ShortcutInfo` names the guest, which the shortcut
 * service rejects ("Shortcut package name mismatch") — a guest cannot have home-screen shortcuts,
 * like widgets. A call carrying a list of shortcuts goes to the real service with the list emptied,
 * so it returns its genuine result type (a boolean, or on API 31–32 an `AndroidFuture`); a single
 * shortcut's publish is accepted and dropped; queries run under the host identity and see none.
 */
object GuestShortcuts {

    private val MUTATING = setOf(
        "setDynamicShortcuts",
        "addDynamicShortcuts",
        "updateShortcuts",
        "pushDynamicShortcut",
        "removeDynamicShortcuts",
        "removeAllDynamicShortcuts",
        "removeLongLivedShortcuts",
        "enableShortcuts",
        "disableShortcuts",
        "reportShortcutUsed",
        "requestPinShortcut",
    )

    /** The calls that carry a `ParceledListSlice` of the guest's `ShortcutInfo`s. */
    private val WITH_LIST = setOf("setDynamicShortcuts", "addDynamicShortcuts", "updateShortcuts")

    fun handler(real: Any, hostPackage: String, guestProcess: () -> Boolean = {
        VesselCore.identity.type == ProcessType.GUEST
    }): InvocationHandler {
        val identity = HostIdentityHandler(real, hostPackage)
        return InvocationHandler { proxy, method, args ->
            // The launcher installs the routing roster too. Its own instance shortcuts must reach
            // Android; only a guest process is subject to the guest-shortcut limitation.
            if (!guestProcess()) return@InvocationHandler identity.invoke(proxy, method, args)
            if (method.name in WITH_LIST && args != null) {
                args.forEach { a ->
                    if (a != null && BaseParceledListSliceMirror.type.isInstance(a)) BaseParceledListSliceMirror.mList.set(a, ArrayList<Any?>())
                }
                identity.invoke(proxy, method, args)
            } else if (method.name in MUTATING) {
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> true
                    java.lang.Void.TYPE -> null
                    else -> identity.invoke(proxy, method, args)
                }
            } else {
                identity.invoke(proxy, method, args)
            }
        }
    }
}
