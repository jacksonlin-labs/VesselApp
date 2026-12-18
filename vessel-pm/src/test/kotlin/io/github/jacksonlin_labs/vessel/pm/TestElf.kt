/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.pm

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builds the header + program-header table of a synthetic ELF, enough for the alignment reader. */
object TestElf {
    fun build(is64: Boolean, loadAligns: List<Int>, bigEndian: Boolean = false, extraNonLoad: Int = 0): ByteArray {
        val ehsize = if (is64) 64 else 52
        val phentsize = if (is64) 56 else 32
        val phnum = loadAligns.size + extraNonLoad
        val b = ByteBuffer.allocate(ehsize + phentsize * phnum)
            .order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        b.put(0, 0x7f).put(1, 'E'.code.toByte()).put(2, 'L'.code.toByte()).put(3, 'F'.code.toByte())
        b.put(4, if (is64) 2 else 1).put(5, if (bigEndian) 2 else 1).put(6, 1)
        if (is64) {
            b.putLong(0x20, ehsize.toLong())
            b.putShort(0x36, phentsize.toShort())
            b.putShort(0x38, phnum.toShort())
        } else {
            b.putInt(0x1c, ehsize)
            b.putShort(0x2a, phentsize.toShort())
            b.putShort(0x2c, phnum.toShort())
        }
        var i = 0
        repeat(extraNonLoad) {
            b.putInt(ehsize + phentsize * i, 6) // PT_PHDR
            if (is64) b.putLong(ehsize + phentsize * i + 0x30, 8) else b.putInt(ehsize + phentsize * i + 0x1c, 4)
            i++
        }
        for (align in loadAligns) {
            val o = ehsize + phentsize * i
            b.putInt(o, 1) // PT_LOAD
            if (is64) b.putLong(o + 0x30, align.toLong()) else b.putInt(o + 0x1c, align)
            i++
        }
        return b.array()
    }
}
