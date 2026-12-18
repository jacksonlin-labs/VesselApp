/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.app

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAppVisibilityTest {
    private fun hides(
        pkg: String = "phone.app",
        flags: Int = 0,
        show: Boolean = false,
        inGuest: Boolean = true,
        isGuest: Boolean = false,
        webView: String? = "webview.app",
    ) = PhoneAppVisibility.hides(pkg, flags, show, inGuest, "vessel.host", isGuest, webView)

    @Test fun user_apps_are_hidden_by_default() {
        assertTrue(hides())
        assertTrue(hides(flags = ApplicationInfo.FLAG_DEBUGGABLE, webView = null))
    }

    @Test fun the_setting_shows_phone_apps() { assertFalse(hides(show = true)) }

    @Test fun host_processes_keep_their_phone_app_view() { assertFalse(hides(inGuest = false)) }

    @Test fun vessel_stays_visible() { assertFalse(hides(pkg = "vessel.host")) }

    @Test fun other_guests_stay_visible() { assertFalse(hides(isGuest = true)) }

    @Test fun the_current_webview_provider_stays_visible() { assertFalse(hides(pkg = "webview.app")) }

    @Test fun android_stays_visible_even_without_system_flags() { assertFalse(hides(pkg = "android")) }

    @Test fun system_apps_stay_visible() { assertFalse(hides(flags = ApplicationInfo.FLAG_SYSTEM)) }

    @Test fun updated_system_apps_stay_visible() { assertFalse(hides(flags = ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) }
}
