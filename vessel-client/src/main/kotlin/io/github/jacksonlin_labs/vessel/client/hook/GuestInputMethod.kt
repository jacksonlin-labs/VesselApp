/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.hook

import android.os.Parcel
import android.view.inputmethod.EditorInfo
import io.github.jacksonlin_labs.vessel.client.app.GuestPackages
import io.github.jacksonlin_labs.vessel.client.app.HostIdentityHandler
import java.lang.reflect.InvocationHandler

/**
 * The input-method client (docs/02 §8). A text field starts input with an `EditorInfo` whose
 * `packageName` is its context's package — the guest's — and the service rejects a package the
 * calling UID does not own ("reported an invalid package name"), so tapping any guest text field
 * never brought up the keyboard. The call carries a copy naming the host instead; the guest's own
 * `EditorInfo` is left as it was.
 */
object GuestInputMethod {

    fun handler(real: Any, hostPackage: String): InvocationHandler {
        val identity = HostIdentityHandler(real, hostPackage)
        return InvocationHandler { proxy, method, args ->
            if (args != null) {
                for (i in args.indices) {
                    val info = args[i] as? EditorInfo ?: continue
                    if (info.packageName?.let { GuestPackages.find(it) != null } == true) args[i] = hostCopy(info, hostPackage)
                }
            }
            identity.invoke(proxy, method, args)
        }
    }

    private fun hostCopy(info: EditorInfo, hostPackage: String): EditorInfo {
        val parcel = Parcel.obtain()
        try {
            info.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            return EditorInfo.CREATOR.createFromParcel(parcel).apply { packageName = hostPackage }
        } finally {
            parcel.recycle()
        }
    }
}
