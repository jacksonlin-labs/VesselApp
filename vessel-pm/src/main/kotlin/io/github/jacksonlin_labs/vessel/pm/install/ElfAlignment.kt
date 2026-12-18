/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm.install

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Reads the load-segment alignment of a native library (docs/03 §5, P2.4). On a 16 KB-page device
 * the dynamic linker refuses a `.so` whose `PT_LOAD` segments are aligned below the page size, and
 * the platform's 4 KB compatibility mode is a per-*app* launch decision taken from the host APK —
 * a guest library loaded into Vessel's process never gets it (and Android 17's `fatal` mode
 * removes it altogether). So the install gate must know each guest library's real alignment.
 *
 * Parses only the ELF header and program-header table (ELF32/ELF64, either byte order) — the same
 * fields the linker checks. Pure JVM.
 */
object ElfAlignment {

    const val PAGE_16K = 16 * 1024L

    private const val PT_LOAD = 1
    private const val HEADER_LIMIT = 1 shl 20 // program headers live near the start; never read a whole .so

    /** The smallest `p_align` over the `PT_LOAD` segments, or null if [bytes] is not a usable ELF. */
    fun minLoadAlignment(bytes: ByteArray): Long? {
        if (bytes.size < 52 || bytes[0] != 0x7f.toByte() || bytes[1] != 'E'.code.toByte() ||
            bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()
        ) return null
        val is64 = when (bytes[4].toInt()) { 1 -> false; 2 -> true; else -> return null }
        val order = when (bytes[5].toInt()) { 1 -> ByteOrder.LITTLE_ENDIAN; 2 -> ByteOrder.BIG_ENDIAN; else -> return null }
        val b = ByteBuffer.wrap(bytes).order(order)

        val phoff: Long
        val phentsize: Int
        val phnum: Int
        if (is64) {
            if (bytes.size < 64) return null
            phoff = b.getLong(0x20)
            phentsize = b.getShort(0x36).toInt() and 0xffff
            phnum = b.getShort(0x38).toInt() and 0xffff
        } else {
            phoff = b.getInt(0x1c).toLong() and 0xffffffffL
            phentsize = b.getShort(0x2a).toInt() and 0xffff
            phnum = b.getShort(0x2c).toInt() and 0xffff
        }
        var min: Long? = null
        for (i in 0 until phnum) {
            val off = phoff + i.toLong() * phentsize
            val end = off + if (is64) 56 else 32
            if (off < 0 || end > bytes.size) return null
            val o = off.toInt()
            if (b.getInt(o) != PT_LOAD) continue
            val align = if (is64) b.getLong(o + 0x30) else b.getInt(o + 0x1c).toLong() and 0xffffffffL
            min = if (min == null) align else minOf(min, align)
        }
        return min
    }

    /** Read just enough of [input] for [minLoadAlignment]. */
    fun minLoadAlignment(input: InputStream): Long? = minLoadAlignment(readPrefix(input))

    /** True if every `PT_LOAD` is aligned to at least 16 KB (a non-ELF or unreadable file is false). */
    fun is16kAligned(bytes: ByteArray): Boolean = (minLoadAlignment(bytes) ?: 0L) >= PAGE_16K

    private fun readPrefix(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < HEADER_LIMIT) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
