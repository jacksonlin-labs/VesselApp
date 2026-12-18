/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.compat.mirror

import io.github.jacksonlin_labs.vessel.hook.HiddenApi
import io.github.jacksonlin_labs.vessel.hook.HiddenApis

/** One mirrored class or member that could not be resolved on [sdk]. */
data class MirrorDefect(
    val className: String,
    val member: String?,
    val sdk: Int,
    val reason: String,
) {
    override fun toString() = "API $sdk: $className${member?.let { ".$it" } ?: ""} — $reason"
}

/**
 * The engine behind part 3 of the adapter-layer design (README): resolve every declared
 * [Mirror] member against a framework source for **one** API level, and report what is
 * missing. A member absent on a level it is declared for becomes a [MirrorDefect]; the
 * caller fails the build on any defect.
 *
 * Single level by design: handles cache their resolved `Class`/`Field`/`Method` on first
 * use (the right behavior in a one-level production process), so each level must run in its
 * own process. The `verifyMirrors` Gradle task therefore forks an isolated worker per level,
 * each binding [hiddenApi] to a `URLClassLoader` over that level's Robolectric `android-all`
 * jar; the compat-accessor instrumented test (docs/05 §1) runs it once on the device, whose
 * single level is the device's own. The same code path guards both checks.
 *
 * Not thread-safe: it sets the process-wide [HiddenApis.current] and [SdkLevel], so it owns
 * the process for its duration — true for a forked Gradle worker and for a test.
 */
object MirrorVerifier {

    fun verify(mirrors: List<Mirror>, sdk: Int, hiddenApi: HiddenApi): List<MirrorDefect> {
        HiddenApis.install(hiddenApi)
        SdkLevel.override(sdk)
        val defects = mutableListOf<MirrorDefect>()
        for (mirror in mirrors) {
            if (sdk < mirror.sinceSdk || sdk > mirror.untilSdk) continue
            verifyMirror(mirror, sdk, defects)
        }
        return defects
    }

    private fun verifyMirror(mirror: Mirror, sdk: Int, defects: MutableList<MirrorDefect>) {
        try {
            mirror.type // force class load against this level's framework
        } catch (t: Throwable) {
            defects += MirrorDefect(mirror.className, null, sdk, t.describe())
            return
        }
        for (handle in mirror.handles()) {
            if (!handle.appliesTo(sdk)) continue
            try {
                handle.resolveMember()
            } catch (t: Throwable) {
                defects += MirrorDefect(mirror.className, handle.memberName, sdk, t.describe())
            }
        }
    }

    private fun Throwable.describe() = "${this::class.java.simpleName}: ${message ?: "(no message)"}"
}
