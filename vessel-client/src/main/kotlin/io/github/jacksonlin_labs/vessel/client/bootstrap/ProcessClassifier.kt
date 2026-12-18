/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

package io.github.jacksonlin_labs.vessel.client.bootstrap

/**
 * What kind of Vessel participant a host process is (docs/01 §2). Classification happens at
 * `Application.attachBaseContext`, before any guest or framework-client code runs, so each
 * process installs only the hooks it needs (docs/02 §1).
 */
enum class ProcessType {
    /** The launcher / space-manager / installer UI; the host package's main process. */
    UI,

    /** The `:core` server process hosting the virtual system services. */
    SERVER,

    /** A `:pN` stub process running guest code. */
    GUEST,

    /** A process the guest itself forked (e.g. a WebView renderer); counts against the phantom cap. */
    CHILD,
}

/** The classification result; [stubSlot] is the `:pN` index, set only for [ProcessType.GUEST]. */
data class ProcessIdentity(val type: ProcessType, val stubSlot: Int? = null)

/**
 * Classifies the current process by its name relative to the host package. The stub process
 * names (`<pkg>:core`, `<pkg>:pN`) are a build-time contract declared in the host manifest, so
 * this is pure string logic and is unit-tested on the JVM; the Android layer only supplies the
 * current process name (via `Application.getProcessName()` / `ActivityThread`).
 */
object ProcessClassifier {

    private val STUB_PROCESS = Regex("""p(\d+)""")

    fun classify(processName: String, hostPackage: String): ProcessIdentity {
        if (processName == hostPackage) return ProcessIdentity(ProcessType.UI)

        val suffix = processName.substringAfter(':', missingDelimiterValue = "")
        // A private process name is "<pkg>:<suffix>"; anything else is a foreign/forked child.
        if (suffix.isEmpty() || processName.substringBefore(':') != hostPackage) {
            return ProcessIdentity(ProcessType.CHILD)
        }

        if (suffix == CORE_SUFFIX) return ProcessIdentity(ProcessType.SERVER)

        STUB_PROCESS.matchEntire(suffix)?.let { match ->
            return ProcessIdentity(ProcessType.GUEST, stubSlot = match.groupValues[1].toInt())
        }

        return ProcessIdentity(ProcessType.CHILD)
    }

    const val CORE_SUFFIX = "core"

    /** The server process name for a host package, matching the `:core` manifest declaration. */
    fun serverProcessName(hostPackage: String) = "$hostPackage:$CORE_SUFFIX"

    /** The stub process name for slot [n], matching the `:pN` manifest declarations. */
    fun stubProcessName(hostPackage: String, n: Int) = "$hostPackage:p$n"

    /**
     * The `/proc/self/cmdline` of slot [n] while it hosts [guestProcessName]: the stub's own name,
     * followed by the guest process's suffix when it has one (`<pkg>:p4:media` for
     * `org.mozilla.firefox:media`), or null to keep the stub's name (a guest's default process).
     * The host identity stays first (docs/11 §2 D1); native code that recognizes its process by
     * the cmdline's suffix (Gecko's `:media`) sees its own.
     */
    fun stubCmdline(hostPackage: String, n: Int, guestProcessName: String): String? {
        val suffix = guestProcessName.substringAfter(':', missingDelimiterValue = "")
        return if (suffix.isEmpty()) null else "${stubProcessName(hostPackage, n)}:$suffix"
    }
}
