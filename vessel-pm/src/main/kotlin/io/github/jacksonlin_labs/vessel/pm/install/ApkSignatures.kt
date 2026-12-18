/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */
package io.github.jacksonlin_labs.vessel.pm.install

import com.android.apksig.ApkVerifier
import java.io.File
import java.security.MessageDigest

/** Verify bytes, not just the certificate exposed by the archive metadata API. */
object ApkSignatures {
    fun verify(apks: List<File>, sdk: Int): Set<String> {
        require(apks.isNotEmpty())
        val certificates = apks.map { apk ->
            val result = ApkVerifier.Builder(apk).setMinCheckedPlatformVersion(sdk)
                .setMaxCheckedPlatformVersion(sdk).build().verify()
            check(result.isVerified && result.signerCertificates.isNotEmpty()) { "安装包签名无效或文件已损坏，请从可信来源重新获取。" }
            result.signerCertificates.map { hex(MessageDigest.getInstance("SHA-256").digest(it.encoded)) }.toSet()
        }
        check(certificates.distinct().size == 1) { "主安装包与拆分包签名不一致。" }
        return certificates.first()
    }
    fun fingerprint(apks: List<File>): String = hex(MessageDigest.getInstance("SHA-256").run {
        for (file in apks) {
            val part = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val bytes = ByteArray(65536)
                while (true) { val n = input.read(bytes); if (n < 0) break; part.update(bytes, 0, n) }
            }
            update(part.digest())
        }
        digest()
    })
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
