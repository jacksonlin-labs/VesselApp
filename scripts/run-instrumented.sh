#!/usr/bin/env bash
# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
#
# Install the built app + androidTest APKs on one device and run the instrumented suite.
#
#   scripts/run-instrumented.sh <serial> [Class,Class,...] [extra am-instrument args...]
#
#   scripts/run-instrumented.sh emulator-5554                       # everything (incl. the corpus)
#   scripts/run-instrumented.sh emulator-5554 "" -e notClass io.github.jacksonlin_labs.vessel.CorpusSmokeTest
#   scripts/run-instrumented.sh emulator-5554 MultiProcessTest,BoundServiceTest
#   VARIANT=release scripts/run-instrumented.sh <serial>            # after ./gradlew -Pvessel.testRelease ...
#
# Build first: ./gradlew :vessel-app:assembleDebug :vessel-app:assembleDebugAndroidTest
# The raw instrumentation output goes to ${OUT_DIR:-build/instrumented}/<serial>.txt; a summary
# (FAIL/SKIP lines and the OK / FAILURES line) is printed.
set -u
S="$1"; shift
CLASSES="${1:-}"; [ $# -gt 0 ] && shift
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
V=${VARIANT:-debug}
APP=$ROOT/vessel-app/build/outputs/apk/$V/vessel-app-$V.apk
TEST=$ROOT/vessel-app/build/outputs/apk/androidTest/$V/vessel-app-$V-androidTest.apk
OUT=${OUT_DIR:-$ROOT/build/instrumented}; mkdir -p "$OUT"
# Git Bash on Windows: hand adb.exe native paths.
native() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
adb -s "$S" install -r -d -t -g "$(native "$APP")" >/dev/null || { echo "install app failed"; exit 2; }
adb -s "$S" install -r -d -t -g "$(native "$TEST")" >/dev/null || { echo "install test failed"; exit 2; }
ARGS=()
if [ -n "$CLASSES" ]; then
  Q=""
  IFS=',' read -ra CS <<< "$CLASSES"
  for c in "${CS[@]}"; do case "$c" in *.*) Q="$Q,$c";; *) Q="$Q,io.github.jacksonlin_labs.vessel.$c";; esac; done
  ARGS+=(-e class "${Q#,}")
fi
RAW="$OUT/$S.txt"
adb -s "$S" shell am instrument -w -r "${ARGS[@]}" "$@" io.github.jacksonlin_labs.vessel.test/androidx.test.runner.AndroidJUnitRunner > "$RAW" 2>&1
grep -E "^INSTRUMENTATION_STATUS: (class|test)=|INSTRUMENTATION_STATUS_CODE: -?[0-9]|^OK|^FAILURES|Tests run|INSTRUMENTATION_CODE|shortMsg" "$RAW" | awk '
/INSTRUMENTATION_STATUS: class=/ {c=substr($0, index($0,"=")+1); sub(/.*\./,"",c)}
/INSTRUMENTATION_STATUS: test=/ {t=substr($0, index($0,"=")+1)}
/INSTRUMENTATION_STATUS_CODE: -2/ {print "FAIL  " c "." t}
/INSTRUMENTATION_STATUS_CODE: -4/ {print "SKIP  " c "." t}
/INSTRUMENTATION_STATUS_CODE: -3/ {print "SKIP  " c "." t}
/^OK|^FAILURES|Tests run|shortMsg/ {print}'
