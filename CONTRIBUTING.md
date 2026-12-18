# Contributing to Vessel

Read [docs/04 — Security, compliance, licensing](docs/04-security-compliance-licensing.md) before writing code. The clean-room rules and the `REQUIRE_SECURE_ENV` obligation are not optional.

## Clean-room attestation

Every pull request carries this attestation (the PR template includes it), and every commit is signed off (`git commit -s`, the [Developer Certificate of Origin](https://developercertificate.org/)):

> I wrote this contribution independently. I have not copied, translated, or closely paraphrased code from VirtualApp or any GPL-3, unlicensed, or proprietary-claimed virtualization engine, and I did not consult such sources while writing it. Design references are limited to those listed in [PROVENANCE.md](PROVENANCE.md).

## Source-file header

Every non-trivial source file starts with the provenance header shown in [PROVENANCE.md](PROVENANCE.md#rules). When a change draws on a new design source or adds a module, update the "Design inputs by module" table there in the same PR.

## Project rules that CI enforces

- **No reflection outside `vessel-compat`.** Any hidden framework member is reached through a `vessel-compat` accessor ([docs/03 §7](docs/03-android-compatibility.md)).
- **No evasion features.** Vessel does not hide itself from detection, forge identity or integrity verdicts, or defeat DRM / anti-cheat / RASP protections ([docs/04 §2](docs/04-security-compliance-licensing.md), [docs/11 §2](docs/11-status-and-compatibility.md) D1).
- **Native code is 16 KB-aligned** ([docs/03 §5](docs/03-android-compatibility.md)).

## Adding a dependency

1. Confirm the license is in [`licenses/allowed.txt`](licenses/allowed.txt). Anything else (notably LGPL-3, which is only acceptable as a separately linked `.so`) needs a reviewed exception under [docs/04 §3.2](docs/04-security-compliance-licensing.md).
2. Add a row to [`licenses/dependencies.tsv`](licenses/dependencies.tsv) for the dependency and any new transitive groups.
3. Add the version to [`gradle/libs.versions.toml`](gradle/libs.versions.toml) and pin it exactly.

`./gradlew :vessel-app:generateReleaseNotice` fails if a resolved dependency is unregistered or carries a license that is not allowed.

## Work tracking

Use descriptive PR titles. For compatibility work, refer to [docs/11 — Status, compatibility and decisions](docs/11-status-and-compatibility.md) and follow the verification guidance in [docs/05](docs/05-testing-ci.md).
