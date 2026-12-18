/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorCatalog
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorVerifier
import io.github.jacksonlin_labs.vessel.hook.DefaultHiddenApi
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The compat-accessor test level (docs/05 §1): every `@Mirror` reference accessor must resolve
 * on this device's framework. After unsealing hidden-API access, it runs [MirrorVerifier] over
 * the whole [MirrorCatalog] at the device's API level and fails with the exact unresolved
 * members if any hidden field/method name has drifted — the early-warning signal for a port,
 * and the on-device half of the adapter-layer guarantee (the build-time half is `verifyMirrors`).
 */
@BetaWatch
@RunWith(AndroidJUnit4::class)
class CompatAccessorTest {

    @Test fun every_reference_accessor_resolves_on_this_framework() {
        HiddenApiGate.unseal()
        val defects = MirrorVerifier.verify(MirrorCatalog.all, Build.VERSION.SDK_INT, DefaultHiddenApi)
        assertTrue("unresolved mirror members on API ${Build.VERSION.SDK_INT}: $defects", defects.isEmpty())
    }
}
