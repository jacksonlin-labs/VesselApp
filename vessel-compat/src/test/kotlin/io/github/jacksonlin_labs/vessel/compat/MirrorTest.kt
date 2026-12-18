/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat

import io.github.jacksonlin_labs.vessel.compat.mirror.Mirror
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorClass
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorUnavailableException
import io.github.jacksonlin_labs.vessel.compat.mirror.MirrorVerifier
import io.github.jacksonlin_labs.vessel.compat.mirror.SdkLevel
import io.github.jacksonlin_labs.vessel.hook.DefaultHiddenApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A stand-in for a hidden framework class, reached only by name — exactly as a real one is. */
@Suppress("unused")
class FakeTarget {
    @JvmField var instanceField: Int = 7
    companion object {
        @JvmField var staticField: String = "s0"
        @JvmStatic fun echo(x: Int): Int = x * 2
    }
}

@MirrorClass("io.github.jacksonlin_labs.vessel.compat.FakeTarget")
object FakeMirror : Mirror() {
    val instanceField = instanceField<Int>("instanceField")
    val staticField = staticField<String>("staticField")
    val echo = staticMethod("echo", Int::class.javaPrimitiveType!!)
    val tooNew = instanceField<Int>("instanceField", sinceSdk = 99)
    val missing = instanceField<Int>("doesNotExist")
}

/**
 * Exercises the handle machinery and the verifier over [DefaultHiddenApi] (plain reflection),
 * which is enough for a non-hidden fake. The bypass-backed path (blocked members) and the
 * real framework accessors are covered by the compat-accessor instrumented test (docs/05 §1).
 */
class MirrorTest {

    @Test fun instance_and_static_members_resolve_and_round_trip() {
        SdkLevel.override(34)
        val t = FakeTarget()
        assertEquals(7, FakeMirror.instanceField.get(t))
        FakeMirror.instanceField.set(t, 9)
        assertEquals(9, t.instanceField)

        FakeMirror.staticField.set("s1")
        assertEquals("s1", FakeMirror.staticField.get())

        assertEquals(42, FakeMirror.echo.invoke(null, 21))
    }

    @Test fun a_member_used_outside_its_sdk_range_throws() {
        SdkLevel.override(34)
        var threw = false
        try {
            FakeMirror.tooNew.get(FakeTarget())
        } catch (_: MirrorUnavailableException) {
            threw = true
        }
        assertTrue("expected MirrorUnavailableException on an out-of-range member", threw)
    }

    @Test fun verifier_reports_a_missing_member_and_nothing_else() {
        val defects = MirrorVerifier.verify(listOf(FakeMirror), sdk = 34, hiddenApi = DefaultHiddenApi)
        assertEquals(1, defects.size)
        assertEquals("doesNotExist", defects[0].member)
    }
}
