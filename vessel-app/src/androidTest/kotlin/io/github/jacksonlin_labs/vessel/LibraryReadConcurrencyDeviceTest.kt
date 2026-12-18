/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LibraryReadConcurrencyDeviceTest {
    @Test fun overlapping_library_refreshes_and_profile_updates_keep_the_instance_visible() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        val library = GuestLibrary(context); assertTrue(library.list().isEmpty())
        val apk = GuestTestSupport.extractGuestApk(context)
        library.add(listOf(apk), UUID.randomUUID().toString(), "并发读取")
        val guest = library.list().single(); val pool = Executors.newFixedThreadPool(5)
        try {
            val reads = (1..4).map { pool.submit {
                repeat(30) { assertEquals(listOf(guest.vuid), GuestLibrary(context).list().map { it.vuid }) }
            } }
            val updates = pool.submit { repeat(30) { library.updateProfile(guest, favorite = it % 2 == 0) } }
            (reads + updates).forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdown(); pool.awaitTermination(60, TimeUnit.SECONDS)
            library.uninstall(guest); apk.delete()
        }
    }
}
