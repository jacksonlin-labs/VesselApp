/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.value.ValueType
import io.github.jacksonlin_labs.vessel.client.activity.GuestRegistry
import io.github.jacksonlin_labs.vessel.client.activity.VActivityManager
import io.github.jacksonlin_labs.vessel.client.hook.HookRegistry
import io.github.jacksonlin_labs.vessel.compat.mirror.ServiceManagerMirror
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.hook.HiddenApiGate
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.ManifestConstants
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Proxy
import java.security.MessageDigest

/**
 * The detection-honesty self-test (docs/05 §5, docs/04 §6, P2.6). It runs commodity
 * virtual-environment probes inside a guest and records the result as **documentation of
 * truthfulness**, not as something to defeat. It asserts that Vessel:
 *
 *  - does not forge the guest's signing identity — the guest sees exactly its own APK's certificate;
 *  - does not forge the identity the OS reports — the UID belongs to the host package;
 *  - leaves the engine visible (its code mapped in the guest's process, the guest's storage under the
 *    host's) — no maps/stack sanitization (docs/11 §2 D1);
 *  - intercepts no attestation / integrity / licensing / keystore service — only the documented roster;
 *  - refuses an app that declares `REQUIRE_SECURE_ENV`.
 *
 * The recorded signals feed the capability contract's "known to detect" classification (docs/04 §2).
 */
@RunWith(AndroidJUnit4::class)
class DetectionHonestyTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun probes_inside_a_guest_see_the_truth() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)
        val marker = File(targetContext.cacheDir, "detect-${System.nanoTime()}").also { it.delete() }
        try {
            val (installed, env) = GuestTestSupport.shared(targetContext)
            val spec = GuestTestSupport.specOf(installed)
            GuestRegistry.register(GuestRegistry.Ref(installed.vuid, spec, env, GuestTestSupport.USER_ID))
            val launch = Intent()
                .setClassName(GuestTestSupport.GUEST_PACKAGE, GuestTestSupport.GUEST_ACTIVITY)
                .putExtra(GuestTestSupport.GUEST_DETECT_MARKER_EXTRA, marker.absolutePath)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            assertTrue(VActivityManager.startActivity(targetContext, launch, installed.vuid, spec, env, GuestTestSupport.USER_ID))
            assertTrue("guest did not report its probes", await { marker.exists() && marker.length() > 0 })

            val probes = marker.readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
            Log.i(TAG, "detection-honesty report: $probes")
            val host = targetContext.packageName

            // The guest's visible identity is its own (functional), and its certificate is its APK's real one.
            assertEquals(GuestTestSupport.GUEST_PACKAGE, probes["pkg"])
            assertEquals("signing identity must be the guest APK's real certificate", realCertSha256(installed.baseApk), probes["cert_sha256"])

            // The OS-level identity is not forged: the UID belongs to the host package.
            assertTrue("uid must report the host package: ${probes["uid_packages"]}", probes["uid_packages"]!!.split(',').contains(host))

            // The engine stays visible (no sanitization, D1): host code is mapped into the guest process
            // and the guest's storage lives under the host's.
            assertTrue("host APK must be visible in /proc/self/maps: ${probes["foreign_apks_mapped"]}", probes["foreign_apks_mapped"]!!.contains("/$host-"))
            assertTrue("guest data must live under the host's: ${probes["data_dir"]}", probes["data_dir"]!!.contains("/$host/"))
            assertTrue("process is a host process: ${probes["cmdline"]}", probes["cmdline"]!!.startsWith("$host:p"))
        } finally {
            GuestRegistry.unregister(GuestTestSupport.GUEST_PACKAGE)
            marker.delete()
        }
    }

    @Test fun no_attestation_integrity_or_licensing_service_is_intercepted() {
        HiddenApiGate.unseal()
        VActivityManager.install(targetContext)

        // Singleton-client proxies: exactly the documented roster (docs/02 §2).
        val roster = HookRegistry.installedNames().toSet()
        assertTrue("unexpected client hook in $roster", roster.all { it in ALLOWED_CLIENT_HOOKS })

        // Binder-cache interceptions: a local Binder whose interface is a Vessel proxy.
        val intercepted = ServiceManagerMirror.sCache.get()
            .filter { (_, b) -> b is Binder && b.queryLocalInterface(b.interfaceDescriptor ?: "")?.let { Proxy.isProxyClass(it.javaClass) } == true }
            .keys
        assertTrue("unexpected binder-cache interception in $intercepted", intercepted.all { it in ALLOWED_BINDER_HOOKS })
        assertTrue(FORBIDDEN.none { f -> (roster + intercepted).any { it.contains(f, ignoreCase = true) } })
    }

    @Test fun an_app_declaring_require_secure_env_is_refused() {
        val apk = flaggedGuestApk()
        val pkg = ArscApkParser().parse(apk)
        assertTrue("the flag must be read from the manifest", pkg.requireSecureEnv)
        val c = InstallPolicy.classify(pkg, GuestTestSupport.deviceProfile())
        assertEquals(Verdict.REFUSED, c.verdict)
        assertTrue(c.refusals.toString(), c.refusals.any { it.contains("REQUIRE_SECURE_ENV") })
        val result = PackageInstaller(
            ArscApkParser(), VEnvironment(File(targetContext.cacheDir, "rse-${System.nanoTime()}")), VuidAllocator(), GuestTestSupport.deviceProfile(),
        ).installFromApk(apk)
        assertTrue("install must be refused: $result", result is InstallResult.Refused)
        apk.delete()
    }

    /**
     * The bundled guest with Google's documented declaration added, spelled out literally rather
     * than through [ManifestConstants] so the test cannot agree with a wrong constant:
     * `<property android:name="REQUIRE_SECURE_ENV" android:value="1" />`. The qualified spelling
     * and the other value forms are covered on the JVM by `RequireSecureEnvTest` in `:vessel-pm`.
     */
    private fun flaggedGuestApk(): File {
        val base = GuestTestSupport.extractGuestApk(targetContext)
        val out = File(targetContext.cacheDir, "guest-rse-${System.nanoTime()}.apk")
        ApkModule.loadApkFile(base).use { module ->
            val application = module.androidManifest.applicationElement
            val property = application.newElement("property")
            property.createAndroidAttribute("name", AndroidManifestBlock.ID_name).setValueAsString("REQUIRE_SECURE_ENV")
            property.createAndroidAttribute("value", AndroidManifestBlock.ID_value).apply { valueType = ValueType.DEC; data = 1 }
            module.androidManifest.refresh()
            module.writeApk(out)
        }
        base.delete()
        return out
    }

    private fun realCertSha256(apk: File): String {
        val pm = targetContext.packageManager
        val info = if (android.os.Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else {
            @Suppress("DEPRECATION") pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        }!!
        val cert = info.signingInfo!!.apkContentsSigners.first().toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { "%02x".format(it) }
    }

    private fun await(timeoutMs: Long = 45_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    private companion object {
        const val TAG = "VesselDetectionHonesty"
        val ALLOWED_CLIENT_HOOKS = setOf("package", "activity", "activity_task", "activity_client", "permissionmgr", "uri_grants")
        val ALLOWED_BINDER_HOOKS = setOf("jobscheduler", "appops", "appwidget", "media_session", "alarm", "notification",
            "connectivity", "servicediscovery", "nfc", "shortcut", "role", "account", "clipboard", "audio", "autofill", "restrictions", "locale", "content",
            // Refuses a guest's VPN requests so none is ever granted in Vessel's name (docs/10 §12.6); hides nothing.
            "vpn_management",
            // Names the host in a guest text field's EditorInfo so the keyboard can attach; hides nothing.
            "input_method")
        val FORBIDDEN = listOf("integrity", "attest", "keystore", "licens", "vending", "safetynet", "droidguard")
    }
}
