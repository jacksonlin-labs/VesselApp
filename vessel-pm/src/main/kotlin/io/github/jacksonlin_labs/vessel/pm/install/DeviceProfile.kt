/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

/**
 * The host-device facts the install policy needs (docs/03 §5). Built at runtime from
 * `Build.VERSION.SDK_INT`, `Build.SUPPORTED_ABIS`, the presence of a 32-bit zygote, and the
 * kernel page size; framework-free here so the policy is unit-tested on the JVM.
 *
 * @param supportedAbis the device ABIs in preference order (as `Build.SUPPORTED_ABIS`).
 * @param has32BitRuntime false on 64-bit-only devices (Pixel 7+, `ro.zygote=zygote64`),
 *        where no 32-bit code can run at all.
 * @param pageSizeKb kernel page size in KB (4 or 16).
 */
data class DeviceProfile(
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val has32BitRuntime: Boolean,
    val pageSizeKb: Int,
) {
    companion object {
        val ABIS_64 = setOf("arm64-v8a", "x86_64", "riscv64")
        val ABIS_32 = setOf("armeabi-v7a", "armeabi", "x86")
    }
}
