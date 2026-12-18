# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
#
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
#
# R8 rules for the instrumented-test APK when it runs against the minified release build
# (-Pvessel.testRelease, P2.7): the tests are kept whole and readable.

-dontobfuscate
-keep class io.github.jacksonlin_labs.vessel.** { *; }
-keep class androidx.test.** { *; }
-keep class org.junit.** { *; }
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.junit.**
-dontwarn javax.lang.model.**
