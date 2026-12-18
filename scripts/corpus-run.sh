#!/usr/bin/env bash
# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
#
# Seed one device with the corpus for its ABI and run CorpusSmokeTest (docs/05 §3).
#
#   scripts/corpus-run.sh <serial> <corpus-dir>        # <corpus-dir> as written by corpus-fetch.sh
#
# Installs the current build (scripts/run-instrumented.sh does), copies the APKs into the app's
# internal files/vessel-corpus through run-as (a directory created by the shell in the app's
# external storage is not listable by a freshly installed app; any old one there is removed), runs
# the corpus, and copies the
# per-API results file to ${OUT_DIR:-build/instrumented}/corpus-<serial>-API<n>.txt. Results are read
# from that file, not logcat: a real phone's logcat ring buffer rotates before the run ends.
set -u
S="$1"; DIR="$2"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT=${OUT_DIR:-$ROOT/build/instrumented}; mkdir -p "$OUT"
PKG=io.github.jacksonlin_labs.vessel
native() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
# Device paths must not be rewritten by Git Bash.
dsh() { MSYS_NO_PATHCONV=1 adb -s "$S" shell "$@"; }

abi=$(dsh getprop ro.product.cpu.abi | tr -d '\r')
sdk=$(dsh getprop ro.build.version.sdk | tr -d '\r')
[ -d "$DIR/$abi" ] || { echo "no corpus for $abi under $DIR"; exit 2; }

# Install the build first, so run-as finds the app.
"$ROOT/scripts/run-instrumented.sh" "$S" EngineHealthTest >/dev/null 2>&1 || true

# The test reads both the internal and the external corpus directory; clear the external one so a
# run sees exactly this set (an older run may have left APKs there).
dsh "rm -rf /data/local/tmp/vc /sdcard/Android/data/$PKG/files/vessel-corpus; mkdir -p /data/local/tmp/vc"
n=0
for f in "$DIR/$abi"/*.apk; do
  MSYS_NO_PATHCONV=1 adb -s "$S" push "$(native "$f")" /data/local/tmp/vc/ >/dev/null 2>&1 && n=$((n+1)) || echo "push failed: $f"
done
seeded=$(dsh "chmod 644 /data/local/tmp/vc/*; run-as $PKG sh -c 'rm -rf files/vessel-corpus; mkdir -p files/vessel-corpus && cp /data/local/tmp/vc/*.apk files/vessel-corpus/ && ls files/vessel-corpus | wc -l'" | tr -d '\r')
echo "seeded $seeded of $n APKs ($abi, API $sdk)"

"$ROOT/scripts/run-instrumented.sh" "$S" CorpusSmokeTest | tail -1
RES="$OUT/corpus-$S-API$sdk.txt"
dsh cat "/sdcard/Android/data/$PKG/files/vessel-corpus-results-API$sdk.txt" > "$RES" 2>/dev/null \
  || dsh run-as $PKG cat "files/vessel-corpus-results-API$sdk.txt" > "$RES"
sed -n 2p "$RES"
grep -v '^PASS' "$RES" | tail -n +3 | cut -f2,4 | cut -c1-160
