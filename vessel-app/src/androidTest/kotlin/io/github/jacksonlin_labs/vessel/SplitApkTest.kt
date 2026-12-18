/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityStatus
import io.github.jacksonlin_labs.vessel.pm.install.CapabilityPresentation
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream

/**
 * Split APK / App Bundle install (docs/02 §6, the P1.5 carry-over), end to end through the launcher's
 * [GuestLibrary]. The fixture is a real bundletool `.apks`: a base, a French config split and an
 * install-time feature split whose dex and resources the base reaches at `onResume` — so the guest
 * reports `class=feature-code:res=…` only if Vessel installed every split and the guest's class
 * loader and resources span them.
 *
 *  - from an archive, as a user picks an `.apks`;
 *  - by cloning the same app after the real system installed it as split APKs (`pm install-*` from the
 *    instrumentation's shell), which is how most store-installed apps exist on a device.
 */
@RunWith(AndroidJUnit4::class)
class SplitApkTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext

    @Test fun installs_an_apks_archive_and_the_guest_runs_feature_split_code_and_resources() {
        HiddenApiGate.unseal()
        val work = newWorkDir("split-archive")
        try {
            val archive = extractAsset(SPLIT_APKS_ASSET, File(work, "fixture.apks"))
            installAndLaunch(listOf(archive), work)
        } finally {
            removeFromSpace()
            work.deleteRecursively()
        }
    }

    @Test fun clones_an_app_the_system_installed_as_split_apks() {
        HiddenApiGate.unseal()
        val work = newWorkDir("split-clone")
        try {
            // Install the device-appropriate split set system-wide, as a store would.
            val archive = extractAsset(SPLIT_APKS_ASSET, File(work, "fixture.apks"))
            val apks = GuestLibrary(targetContext).expand(listOf(archive), File(work, "x"))
            val set = PackageInstaller(ArscApkParser(), VEnvironment(File(work, "scratch")), VuidAllocator(), GuestTestSupport.deviceProfile()).resolve(apks)
            shellInstall(listOf(set.base.file) + set.splits.map { it.file })

            val info: ApplicationInfo = targetContext.packageManager.getApplicationInfo(SPLIT_PACKAGE, 0)
            assertTrue("the system installed it as splits: ${info.splitSourceDirs?.toList()}", !info.splitSourceDirs.isNullOrEmpty())

            // The launcher's clone path: copy the installed base + splits, then the ordinary install.
            val copies = GuestLibrary.installedApks(info).mapIndexed { i, f -> File(work, "clone-$i.apk").also { f.copyTo(it) } }
            installAndLaunch(copies, work)
        } finally {
            removeFromSpace()
            shell("pm uninstall $SPLIT_PACKAGE")
            work.deleteRecursively()
        }
    }

    /** Classify, install, list and launch through [GuestLibrary]; assert the guest reached its feature split. */
    private fun installAndLaunch(picked: List<File>, work: File) {
        val library = GuestLibrary(targetContext)
        val apks = library.expand(picked, File(work, "expanded"))
        val (pkg, classification) = library.classify(apks).getOrThrow()
        assertEquals(SPLIT_PACKAGE, pkg.packageName)
        assertTrue("feature split selected: ${pkg.installedSplits}", "feature" in pkg.installedSplits)
        assertEquals(CapabilityStatus.SUPPORTED, CapabilityPresentation.present(classification).status)

        // The product path: the server allocates the identity (a guest registered without it is
        // refused since instance identity checks were added).
        val record = library.add(apks, java.util.UUID.randomUUID().toString(), "")
        val guest = GuestLibrary(targetContext).list().single { it.vuid.value == record.vuid }
        assertEquals(pkg.installedSplits, guest.pkg.installedSplits)
        assertEquals(pkg.installedSplits.size, guest.splits.size)
        assertEquals("the guest's label comes from its own resources", "Vessel Split Guest", guest.label.toString())

        val marker = File(targetContext.cacheDir, "split-marker-${System.nanoTime()}").also { it.delete() }
        val ref = checkNotNull(io.github.jacksonlin_labs.vessel.client.app.GuestRecords.refOf(record))
        VActivityManager.install(targetContext)
        try {
            val launch = Intent()
                .setClassName(SPLIT_PACKAGE, "$SPLIT_PACKAGE.SplitMainActivity")
                .putExtra(MARKER_EXTRA, marker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, ref.vuid, ref.spec, ref.env, ref.userId))
            val deadline = SystemClock.uptimeMillis() + 45_000L
            while (!(marker.exists() && marker.length() > 0) && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(200)
            val report = if (marker.exists()) marker.readText() else "(no marker: the guest did not reach onResume)"
            assertTrue(
                "the guest must load code and resources from its feature split: $report",
                report.startsWith("split:$SPLIT_PACKAGE:class=feature-code:res=hello from the feature resources:"),
            )
            // The guest appends its version and account marker after the split count (R05).
            assertTrue("the guest sees its splits: $report", ":splits=${pkg.installedSplits.size}:" in "$report:")
        } finally {
            marker.delete()
        }
    }

    private fun removeFromSpace() {
        val library = GuestLibrary(targetContext)
        library.list().filter { it.pkg.packageName == SPLIT_PACKAGE }.forEach { library.uninstall(it) }
    }

    private fun newWorkDir(name: String) = File(targetContext.cacheDir, "$name-${System.nanoTime()}").apply { mkdirs() }

    private fun extractAsset(name: String, out: File): File {
        instrumentation.context.assets.open(name).use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    /** `pm install-create` / `install-write` (streamed over stdin) / `install-commit`, as the shell user. */
    private fun shellInstall(apks: List<File>) {
        val created = shell("pm install-create -r -t")
        val session = Regex("""\[(\d+)]""").find(created)?.groupValues?.get(1) ?: error("install-create: $created")
        apks.forEachIndexed { i, apk ->
            val (stdout, stdin) = instrumentation.uiAutomation.executeShellCommandRw("pm install-write -S ${apk.length()} $session $i.apk -")
            ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { out -> FileInputStream(apk).use { it.copyTo(out) } }
            val written = ParcelFileDescriptor.AutoCloseInputStream(stdout).bufferedReader().readText()
            assertTrue("install-write $i: $written", written.contains("Success"))
        }
        val committed = shell("pm install-commit $session")
        assertTrue("install-commit: $committed", committed.contains("Success"))
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().readText()

    private companion object {
        const val SPLIT_APKS_ASSET = "test-guest-split.apks"
        const val SPLIT_PACKAGE = "io.github.jacksonlin_labs.vessel.testguest.split"
        const val MARKER_EXTRA = "vessel.test.marker"
    }
}
