/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.core.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Bootstraps the private binder channel to the server (docs/01 §4). A `ContentProvider.call`
 * that returns an `IBinder` in a `Bundle` is the one legal way for an app to hand a private
 * binder to its own other processes without `ServiceManager.addService` (which an app may not
 * call). Because this provider is declared with `android:process=":core"`, the first client
 * call forces the server process to start.
 *
 * It intentionally implements only `call`; the CRUD surface is unused.
 */
class BinderProvider : ContentProvider() {

    private val fetcher by lazy { ServiceFetcher() }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == METHOD_GET_FETCHER) {
            return Bundle().apply { putBinder(KEY_FETCHER, fetcher) }
        }
        return null
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int = 0

    companion object {
        /** Appended to the host package for the provider authority: `<applicationId>.vessel.core`. */
        const val AUTHORITY_SUFFIX = ".vessel.core"

        /** `call` method name that returns the fetcher binder. A terse token, matching the design. */
        const val METHOD_GET_FETCHER = "@"

        /** Bundle key under which the fetcher binder is returned. */
        const val KEY_FETCHER = "fetcher"

        fun authority(hostPackage: String) = hostPackage + AUTHORITY_SUFFIX
    }
}
