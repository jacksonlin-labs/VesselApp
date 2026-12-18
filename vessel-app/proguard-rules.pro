# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
#
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
#
# R8 rules for the release build (P2.7). R8 shrinks and optimizes the dependencies; the engine's own
# code is kept as written, because its surface is reached by name:
#  - vessel-compat @MirrorClass accessors: the class annotation names the framework class, and the
#    verifier discovers each accessor's member handles from its declared fields;
#  - stub Activities/Services/Receivers named by string (StubActivityPolicy, StubServicePolicy,
#    GuestBroadcast) beside their manifest entries;
#  - invocation handlers matching framework interface methods by name.
# Not obfuscated: an open-source engine gains nothing from renaming, and readable stack traces keep
# corpus triage possible on release builds.

-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

-keep class io.github.jacksonlin_labs.vessel.** { *; }

# ARSCLib (APK/resource parsing) builds its block model reflectively in places; keep it whole.
-keep class com.reandroid.** { *; }
-dontwarn com.reandroid.**
