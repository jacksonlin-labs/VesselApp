/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.client.app.GuestAppSpec
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.server.ServerVuids
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.DeviceProfile
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import java.io.File

/** Shared helpers for the guest-launch instrumented tests: extract, install, and describe the guest. */
object GuestTestSupport {

    const val GUEST_APK_ASSET = "test-guest.apk"
    const val GUEST_PACKAGE = "io.github.jacksonlin_labs.vessel.testguest"
    const val GUEST_ACTIVITY = "$GUEST_PACKAGE.GuestMainActivity"

    /** Launch-intent extra the guest reads to write its first-frame marker (mirrors GuestMainActivity). */
    const val GUEST_MARKER_EXTRA = "vessel.test.marker"

    /** Extra the guest Activity forwards to its Service, which writes it on onStartCommand. */
    const val GUEST_SERVICE_MARKER_EXTRA = "vessel.test.svc_marker"

    /** Extra the guest Activity forwards in a broadcast to its static receiver, which writes it. */
    const val GUEST_RECEIVER_MARKER_EXTRA = "vessel.test.rcv_marker"

    /** Extra the guest Activity uses to bind its own Service; the ServiceConnection writes it. */
    const val GUEST_BIND_MARKER_EXTRA = "vessel.test.bind_marker"

    /** Extra the guest Activity forwards to its Service, which writes it after startForeground. */
    const val GUEST_FGS_MARKER_EXTRA = "vessel.test.fgs_marker"

    /** Extra the guest Activity forwards to its Service: hold a dataSync FGS, never handling onTimeout. */
    const val GUEST_FGS_HOLD_MARKER_EXTRA = "vessel.test.fgs_hold_marker"

    /** Extra the guest Activity forwards to its Service: stay started in the background, then finish. */
    const val GUEST_BG_MARKER_EXTRA = "vessel.test.bg_marker"

    /** Extra the guest Activity uses to write its detection-honesty probe results. */
    const val GUEST_DETECT_MARKER_EXTRA = "vessel.test.detect_marker"

    /** Extra the guest Service writes from onDestroy. */
    const val GUEST_DESTROY_MARKER_EXTRA = "vessel.test.destroy_marker"

    /** Extra the guest Activity uses to report whether the guest's content providers installed + ran. */
    const val GUEST_PROVIDER_MARKER_EXTRA = "vessel.test.provider_marker"

    /** Extra the guest Activity uses to report its permission + AppOps check results. */
    const val GUEST_PERM_MARKER_EXTRA = "vessel.test.perm_marker"

    /** Vessel's own clone index for the test guest (OS user is always 0 inside a guest). */
    const val USER_ID = 0

    fun deviceProfile() = DeviceProfile(
        sdkInt = Build.VERSION.SDK_INT,
        supportedAbis = Build.SUPPORTED_ABIS.toList(),
        has32BitRuntime = Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
        pageSizeKb = (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024).toInt(),
    )

    /** The bundled guest APK lives in the androidTest APK, so read it from the instrumentation context. */
    fun extractGuestApk(targetContext: Context): File {
        val instrContext = InstrumentationRegistry.getInstrumentation().context
        val out = File(targetContext.cacheDir, "test-guest-${System.nanoTime()}.apk")
        instrContext.assets.open(GUEST_APK_ASSET).use { input ->
            out.outputStream().use { input.copyTo(it) }
        }
        return out
    }

    /** Install the bundled guest into a fresh VEnvironment under [root]. */
    fun install(targetContext: Context, root: File): InstallResult.Installed {
        val apk = extractGuestApk(targetContext)
        val installer = PackageInstaller(
            parser = ArscApkParser(),
            env = VEnvironment(root),
            vuids = ServerVuids,
            device = deviceProfile(),
        )
        val result = installer.installFromApk(apk)
        apk.delete()
        val installed = result as InstallResult.Installed
        io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry.register(
            io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry.Ref(installed.vuid, specOf(installed), VEnvironment(root), USER_ID),
        )
        return installed
    }

    @Volatile
    private var shared: Pair<InstallResult.Installed, VEnvironment>? = null

    /**
     * A single guest installed into a stable root, shared across the launch tests and installed
     * once per process. A `:pN` guest process survives between tests, so each test must not install
     * into a fresh root and delete it (that would strand the running guest on a deleted APK); they
     * share this one install instead. The root is wiped on first use to clear any leftover.
     */
    fun shared(targetContext: Context): Pair<InstallResult.Installed, VEnvironment> {
        shared?.let { return it }
        synchronized(this) {
            shared?.let { return it }
            val root = File(targetContext.filesDir, "vessel-guest-shared")
            root.deleteRecursively()
            return (install(targetContext, root) to VEnvironment(root)).also { shared = it }
        }
    }

    /**
     * End every guest process of [context]'s host: remove their stub tasks first (a killed process with
     * a live top Activity is restarted by the system), then kill the `:pN` processes and wait for them
     * to be gone — so a test starts from fresh slots, not from guest work an earlier test left bound.
     */
    fun stopGuests(context: Context) {
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        am.appTasks.filter { it.taskInfo?.baseIntent?.component?.className?.contains(".stub.Stub") == true }
            .forEach { runCatching { it.finishAndRemoveTask() } }
        fun guests() = am.runningAppProcesses.orEmpty().filter { it.processName.startsWith("${context.packageName}:p") }
        guests().forEach { android.os.Process.killProcess(it.pid) }
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000L
        while (guests().isNotEmpty() && android.os.SystemClock.uptimeMillis() < deadline) android.os.SystemClock.sleep(100)
    }

    /** The [GuestAppSpec] describing an installed guest — its ABI and splits as installed — from its manifest. */
    fun specOf(installed: InstallResult.Installed) = GuestAppSpec.from(
        installed.pkg, installed.baseApk.absolutePath,
        nativeLibraryAbi = (installed.abi as? io.github.jacksonlin_labs.vessel.pm.install.AbiSelection.Chosen)?.abi,
        splitApkPaths = installed.splitApks.map { it.absolutePath },
    )
}
