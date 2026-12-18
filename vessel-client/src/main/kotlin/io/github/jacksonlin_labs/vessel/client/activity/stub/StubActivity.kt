/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.activity.stub

import android.app.Activity

/**
 * Opaque stub `Activity` host (docs/02 §3). The real system schedules one of these into a
 * `:pN` process; the engine's inbound transaction hook then restores the guest's real intent
 * and `ActivityInfo` so the guest Activity runs in its place. One concrete subclass per stub
 * process slot ([P0]…), each bound to its `:pN` process in the manifest; the names match
 * [io.github.jacksonlin_labs.vessel.client.activity.StubActivityPolicy].
 *
 * Empty until the launch rewrite/restore path is wired — a bare stub simply shows nothing.
 */
open class StubActivity : Activity() {
    class P0 : StubActivity()
    class P1 : StubActivity()
    class P2 : StubActivity()
    class P3 : StubActivity()
    class P4 : StubActivity()
    class P5 : StubActivity()
    class P6 : StubActivity()
    class P7 : StubActivity()
}
