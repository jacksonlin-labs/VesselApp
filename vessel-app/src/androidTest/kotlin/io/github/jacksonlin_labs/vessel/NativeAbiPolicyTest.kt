/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jacksonlin_labs.vessel.core.env.VEnvironment
import io.github.jacksonlin_labs.vessel.core.identity.VuidAllocator
import io.github.jacksonlin_labs.vessel.pm.install.AbiSelection
import io.github.jacksonlin_labs.vessel.pm.install.ArscApkParser
import io.github.jacksonlin_labs.vessel.pm.install.ElfAlignment
import io.github.jacksonlin_labs.vessel.pm.install.InstallPolicy
import io.github.jacksonlin_labs.vessel.pm.install.InstallResult
import io.github.jacksonlin_labs.vessel.pm.install.PackageInstaller
import io.github.jacksonlin_labs.vessel.pm.install.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * P2.4 — native code vs. the device (docs/03 §5, docs/01 §6 steps 3–4), on real hardware facts:
 *
 *  - Vessel's own native library is 16 KB-aligned (required under Android 17's `fatal` 16 KB mode);
 *  - a guest shipping only 32-bit code is **refused** on a 64-bit-only device (the Pixel 7 path) and
 *    routed to the 32-bit helper where a 32-bit runtime exists (refused while the helper is unbuilt);
 *  - a guest whose 64-bit libraries are only 4 KB-aligned is refused on a 16 KB-page device and
 *    accepted on a 4 KB one; a 16 KB-aligned one is accepted everywhere.
 *
 * The guest variants are the bundled test guest with synthetic library entries added (ELF headers
 * only — classification reads the headers; nothing is loaded).
 */
@RunWith(AndroidJUnit4::class)
class NativeAbiPolicyTest {

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device = GuestTestSupport.deviceProfile()
    private val primary64 = Build.SUPPORTED_64_BIT_ABIS.first()
    private val family32 = if (primary64.startsWith("arm")) "armeabi-v7a" else "x86"

    @Test fun vessels_own_native_library_is_16k_aligned() {
        val apk = File(targetContext.applicationInfo.sourceDir)
        val bytes = ZipFile(apk).use { zip ->
            val entry = zip.getEntry("lib/$primary64/libvessel.so")
            if (entry != null) zip.getInputStream(entry).use { it.readBytes() }
            else File(targetContext.applicationInfo.nativeLibraryDir, "libvessel.so").readBytes()
        }
        assertTrue("libvessel.so ($primary64) must be 16 KB-aligned", ElfAlignment.is16kAligned(bytes))
    }

    @Test fun a_32bit_only_guest_is_refused_on_a_64bit_only_device_and_helper_routed_elsewhere() {
        val apk = guestWith(mapOf("lib/$family32/libguest.so" to elf(is64 = false, align = 0x1000)))
        val c = InstallPolicy.classify(ArscApkParser().parse(apk), device)
        if (!device.has32BitRuntime) {
            assertEquals(Verdict.REFUSED, c.verdict)
            assertTrue(c.refusals.toString(), c.refusals.any { it.contains("32-bit") && it.contains("64-bit-only") })
            // The install pipeline honors the same gate.
            val result = installer().installFromApk(apk)
            assertTrue("install must be refused: $result", result is InstallResult.Refused)
        } else {
            // Routed to the 32-bit helper, which is not built yet — so honestly refused, saying why.
            assertEquals(AbiSelection.Chosen(family32, viaHelper32 = true), c.abi)
            assertEquals(Verdict.REFUSED, c.verdict)
            assertTrue(c.refusals.toString(), c.refusals.any { it.contains("32-bit helper") })
        }
        apk.delete()
    }

    @Test fun a_4k_aligned_64bit_guest_is_refused_only_on_a_16k_page_device() {
        val apk = guestWith(mapOf("lib/$primary64/libguest.so" to elf(is64 = true, align = 0x1000)))
        val pkg = ArscApkParser().parse(apk)
        assertEquals(false, pkg.nativeLibs16kAligned)
        val c = InstallPolicy.classify(pkg, device)
        if (device.pageSizeKb == 16) {
            assertEquals(Verdict.REFUSED, c.verdict)
            assertTrue(c.refusals.toString(), c.refusals.any { it.contains("16 KB") })
        } else {
            assertEquals(c.refusals.toString(), Verdict.SUPPORTED, c.verdict)
        }
        apk.delete()
    }

    @Test fun a_16k_aligned_64bit_guest_is_accepted() {
        val apk = guestWith(mapOf("lib/$primary64/libguest.so" to elf(is64 = true, align = 0x4000)))
        val pkg = ArscApkParser().parse(apk)
        assertEquals(true, pkg.nativeLibs16kAligned)
        val c = InstallPolicy.classify(pkg, device)
        assertEquals(c.refusals.toString(), Verdict.SUPPORTED, c.verdict)
        assertEquals(AbiSelection.Chosen(primary64, viaHelper32 = false), c.abi)
        apk.delete()
    }

    private fun installer() = PackageInstaller(
        parser = ArscApkParser(),
        env = VEnvironment(File(targetContext.cacheDir, "abi-policy-${System.nanoTime()}")),
        vuids = VuidAllocator(),
        device = device,
    )

    /** The bundled test guest with [extra] zip entries added. */
    private fun guestWith(extra: Map<String, ByteArray>): File {
        val base = GuestTestSupport.extractGuestApk(targetContext)
        val out = File(targetContext.cacheDir, "guest-abi-${System.nanoTime()}.apk")
        ZipInputStream(base.inputStream()).use { zin ->
            ZipOutputStream(out.outputStream()).use { zout ->
                val seen = HashSet<String>()
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (e.name.isEmpty() || !seen.add(e.name)) continue // signing-block artifacts / duplicates
                    zout.putNextEntry(ZipEntry(e.name))
                    zin.copyTo(zout)
                    zout.closeEntry()
                }
                for ((name, bytes) in extra) {
                    zout.putNextEntry(ZipEntry(name))
                    zout.write(bytes)
                    zout.closeEntry()
                }
            }
        }
        base.delete()
        return out
    }

    /** ELF header + one `PT_LOAD` program header aligned to [align]. */
    private fun elf(is64: Boolean, align: Int): ByteArray {
        val ehsize = if (is64) 64 else 52
        val phentsize = if (is64) 56 else 32
        val b = ByteBuffer.allocate(ehsize + phentsize).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0, 0x7f).put(1, 'E'.code.toByte()).put(2, 'L'.code.toByte()).put(3, 'F'.code.toByte())
        b.put(4, if (is64) 2 else 1).put(5, 1).put(6, 1)
        if (is64) {
            b.putLong(0x20, ehsize.toLong()); b.putShort(0x36, phentsize.toShort()); b.putShort(0x38, 1)
            b.putInt(ehsize, 1); b.putLong(ehsize + 0x30, align.toLong())
        } else {
            b.putInt(0x1c, ehsize); b.putShort(0x2a, phentsize.toShort()); b.putShort(0x2c, 1)
            b.putInt(ehsize, 1); b.putInt(ehsize + 0x1c, align)
        }
        return b.array()
    }
}
