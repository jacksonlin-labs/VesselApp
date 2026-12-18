/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.Vuid
import io.github.jacksonlin_labs.vessel.core.server.GuestRecord
import io.github.jacksonlin_labs.vessel.core.server.VesselServer
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StorageCreationDeviceTest {
    @Test fun transactional_creation_and_real_java_native_io_stay_in_the_selected_instance() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".validation"))
        HiddenApiGate.unseal(); VesselServer.init(context)
        val pkg = GuestTestSupport.GUEST_PACKAGE
        assertTrue("requires clean validation fixture", VesselServer.packages { it.getByPackage(pkg) }.isEmpty())
        val apk = File(context.cacheDir, "storage-probe.apk")
        instrumentation.context.assets.open("test-guest.apk").use { input -> apk.outputStream().use { input.copyTo(it) } }
        val library = GuestLibrary(context)
        assertTrue(library.install(apk) is io.github.jacksonlin_labs.vessel.pm.install.InstallResult.Installed)
        val first = GuestRecord.fromBundle(VesselServer.packages { it.getByPackage(pkg).single() })
        assertTrue("identical import is idempotent", library.install(apk) is io.github.jacksonlin_labs.vessel.pm.install.InstallResult.Installed)
        assertEquals(1, VesselServer.packages { it.getByPackage(pkg) }.size)
        val second = GuestRecord.fromBundle(VesselServer.packages { it.createInstance(first.vuid, java.util.UUID.randomUUID().toString()) })
        val env = VEnvironment(File(context.filesDir, "vessel"))
        val guest = library.list().first { it.vuid.value == first.vuid }
        val spec = GuestAppSpec.from(guest.pkg, guest.apk.path, guest.abi, guest.splits.map { it.path })
        VActivityManager.install(context)
        fun launch(record: GuestRecord, value: String) {
            val marker = File(context.cacheDir, "storage-result-${record.vuid}-${System.nanoTime()}")
            val intent = Intent(Intent.ACTION_MAIN).setClassName(pkg, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra("vessel.test.storage_marker", marker.path).putExtra("vessel.test.storage_value", value)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
            assertTrue(VActivityManager.startActivity(context, intent, Vuid(record.vuid), spec, env, record.userId))
            val deadline = SystemClock.uptimeMillis() + 30_000
            while ((!marker.exists() || marker.length() == 0L) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
            assertTrue("guest did not report I/O result", marker.exists())
            assertEquals("ok:$value", marker.readText())
            marker.delete()
        }
        try {
            assertNotEquals(first.vuid, second.vuid)
            assertTrue(runCatching { VesselServer.packages { it.createInstance(first.vuid, java.util.UUID.randomUUID().toString()) } }.isFailure)
            launch(first, "account-a")
            launch(second, "account-b")
            for ((record, value) in listOf(first to "account-a", second to "account-b")) {
                val roots = listOf(env.dataDir(record.userId, pkg), env.deDataDir(record.userId, pkg),
                    env.externalDir(record.userId, pkg), env.mediaDir(record.userId, pkg), env.obbDir(record.userId, pkg))
                for (root in roots) assertEquals(value, File(root, "probe/native-moved").readText())
                assertEquals(value, File(env.externalDir(record.userId, pkg), "files/context").readText())
                assertEquals(value, File(env.externalDir(record.userId, pkg), "cache/context").readText())
                assertEquals(value, File(env.dataDir(record.userId, pkg), "files/context").readText())
                assertEquals(value, File(env.deDataDir(record.userId, pkg), "files/context").readText())
            }
            VesselServer.packages { it.remove(second.vuid) }
            val recreated = GuestRecord.fromBundle(VesselServer.packages { it.createInstance(first.vuid, java.util.UUID.randomUUID().toString()) })
            assertNotEquals(second.vuid, recreated.vuid)
            assertTrue(env.dataDir(recreated.userId, pkg).listFiles()!!.isEmpty())
            assertEquals(-1, VesselServer.activities { it.acquireSlot(second.vuid, pkg) }[0])
        } finally {
            VesselServer.packages { it.getByPackage(pkg) }.map(GuestRecord::fromBundle).forEach { record ->
                VesselServer.packages { it.remove(record.vuid) }
            }
            apk.delete()
        }
    }
}
