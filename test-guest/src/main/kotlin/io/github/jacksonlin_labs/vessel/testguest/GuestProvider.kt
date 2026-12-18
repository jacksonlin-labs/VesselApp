/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.testguest

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

/**
 * A trivial guest `ContentProvider` for the P1.2/P1.3 provider-install test. The real system never
 * registered it; Vessel installs the guest's providers in its process, so reaching [onCreate]
 * before the guest `Application.onCreate` is the success condition. It records that in a static flag
 * the guest Activity reads (same process/classloader).
 */
class GuestProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        created = true
        return true
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int = 0

    companion object {
        /** Set in [onCreate]; read by the guest Activity (same process) to confirm the provider installed. */
        @JvmStatic
        var created: Boolean = false
    }
}
