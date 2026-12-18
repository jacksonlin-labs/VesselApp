# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
#
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
#
# Applied to the app only for -Pvessel.testRelease (the instrumented suite against the minified
# build): the test APK resolves the Kotlin stdlib from the app under test, so none of it may be
# shrunk away. Never part of a shipped release.

-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
