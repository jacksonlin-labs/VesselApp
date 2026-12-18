#!/usr/bin/env bash
# Copyright 2026 The Vessel Authors
# SPDX-License-Identifier: Apache-2.0
# Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
#
# Download the app corpus named in corpus/manifest.tsv from F-Droid into private storage and
# verify every file's SHA-256. The APKs never enter this repository (docs/11 §2 D4).
#
#   scripts/corpus-fetch.sh <dest-dir> [abi ...]      # abi: x86_64 (emulators), arm64-v8a (devices)
#
# Layout: <dest-dir>/<abi>/<file>. Files already present with the right hash are skipped. A file
# F-Droid has moved out of its main repo is looked for in its archive.
set -eu
DEST="$1"; shift
ABIS=("$@"); [ ${#ABIS[@]} -gt 0 ] || ABIS=(x86_64 arm64-v8a)
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$ROOT/corpus/manifest.tsv"
sha() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }
ok=0; bad=0
for abi in "${ABIS[@]}"; do
  mkdir -p "$DEST/$abi"
  while IFS=$'\t' read -r pkg cat rowabi vc file size want _; do
    case "$pkg" in ''|'#'*) continue;; esac
    [ "$rowabi" = "$abi" ] || continue
    out="$DEST/$abi/$file"
    if [ -f "$out" ] && [ "$(sha "$out")" = "$want" ]; then ok=$((ok+1)); continue; fi
    got=""
    for base in https://f-droid.org/repo https://f-droid.org/archive; do
      if curl -fsSL --retry 2 -o "$out.part" "$base/$file" && [ "$(sha "$out.part")" = "$want" ]; then got=1; break; fi
    done
    if [ -n "$got" ]; then mv "$out.part" "$out"; ok=$((ok+1)); echo "fetched $abi/$file"
    else rm -f "$out.part"; bad=$((bad+1)); echo "MISSING $abi/$file (not on F-Droid any more, or hash mismatch)"; fi
  done < "$MANIFEST"
done
echo "corpus: $ok ok, $bad missing"
[ "$bad" -eq 0 ]
