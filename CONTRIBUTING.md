# Contributing to Goldenage Retro

Thank you for helping. I maintain Goldenage on my own, so small, focused changes with their tests are the easiest
for me to review and merge.

## Before you start

- Read [ARCHITECTURE.md](ARCHITECTURE.md) for where things live, [docs/DESIGN-RULES.md](docs/DESIGN-RULES.md)
  for the guarantees every change must keep, and [docs/INVARIANTS.md](docs/INVARIANTS.md) for the public index of
  inline `INV-xxx` references. A change that would break a design rule is a design question: open an issue first.
- For anything larger than a fix, open an issue describing the change before writing code, so we can agree on the
  approach.
- Security problems are reported privately, never in an issue: see [SECURITY.md](SECURITY.md).

## Making a change

1. Set up the build as in [docs/BUILDING.md](docs/BUILDING.md).
2. Follow the patterns already used in the area you are changing. Kotlin and Compose; no new library without
   discussing it first (the project builds what it needs on Android's own APIs).
3. Every source file starts with the project's licence header ([docs/SOURCE-HEADER.txt](docs/SOURCE-HEADER.txt);
   files under `bbs/` use [docs/SOURCE-HEADER-MPL.txt](docs/SOURCE-HEADER-MPL.txt)).
   Use plain, descriptive names for new files, classes, and tests — place invariant or baseline IDs in KDoc
   (for example, `INV-xxxx`) rather than appending numeric suffixes to new identifiers. Existing files with numeric
   suffixes (such as `SettingsCategory882`) correspond to historical engineering baseline IDs and are kept for stable
   git history.
4. Include relevant tests for a behavior change: a JVM test in `src/test` where possible, a device test in
   `src/androidTest` when the behavior needs Android. A fix needs a regression that fails without the fix and passes
   with it. **That proof is required before acceptance.** If you cannot run its environment, submit the test and
   explain the missing setup; the maintainer obtains the missing proof before accepting the change.
5. Run the relevant tests first and record the exact commands and results. A documentation-only change does not
   need you to install the Android toolchain. List anything you could not run and why. The maintainer must obtain
   all required evidence before acceptance; an unrun test is never a pass.
6. Update documentation affected by your change. Explain any intentional limit or remaining work. Do not hand-edit
   generated metrics, qualification receipts or review stamps to make a check pass.
7. Keep the change focused: you do not need to repair unrelated existing quality findings. New and modified code
   must meet the project's standards, and existing findings remain tracked. Never remove an assertion, weaken a
   threshold or change a gate merely to obtain a passing result.

8. Never commit personal information: no device serials, local addresses, user paths or your e-mail. Use GitHub's
   private "noreply" address for your commits.

## Pull requests

Describe what changed and why, the affected behavior and documentation, the tests you ran and their results,
and anything you could not test. Screenshots help for visible changes. A draft with a clear reproduction or a
known failing check is welcome; it cannot be accepted until every applicable requirement is satisfied.
Keep unrelated cleanups out of the same pull request.

You do not need every supported handheld, provider credentials, release signing material or access to the
maintainer's private test fixtures. You may author commits in your own fork; integration commits in the canonical
repository, gate amendments, acceptance and release promotion retain their existing maintainer authorization.

## Qualification and acceptance

Submitting a change and accepting it are separate steps. Contributors provide focused, maintainable changes,
relevant tests, affected documentation and honest results. The maintainer maps the change to its invariant IDs,
reviews the risk and supplies any missing environment-dependent evidence. Ask for help when a failure is unclear.

GitHub Actions runs two jobs on pull requests and pushes to `main`: `checks` (source checks, JVM tests, `:app:pomXmlSelfTest`, Android lint, debug & unsigned release builds, manifest/package surface checks, and SBOM verification) and `android-emulator-smoke` (headless API 34 x86_64 instrumentation smoke tests across `:core:sqlite`, `:bbs:android`, `:core:security`, `:core:persistence`, and `:app`). Pull requests also receive a style check on changed Kotlin lines. Contributors can run the host checks locally before submitting a change.

Run the checks:

```
./gradlew test :app:pomXmlSelfTest lintDebug lintVitalRelease assembleDebug assembleRelease :app:sbomInputs :app:sbomNativeLibraries :app:sbomLicences
python -B -X utf8 -m unittest scripts/test_check_style.py scripts/test_check_sbom.py scripts/test_build_docs.py
python -B -X utf8 scripts/verify_source.py --include-untracked
python -B -X utf8 scripts/check_style.py --production-guards
python -B -X utf8 scripts/check_sbom.py             # use --cross-host-native on Linux/macOS
python -B -X utf8 scripts/check_manifest_surface.py
python -B -X utf8 scripts/check_package_surface.py  # use --cross-host-native on Linux/macOS
python -B -X utf8 scripts/check_secrets.py
python -B -X utf8 scripts/check_build_docs.py
python -B -X utf8 scripts/check_personal_info.py --tree --drive-paths
python -B -X utf8 scripts/check_style.py
```

**Release promotion gate:** Never cut, sign, or publish a release tag while GitHub Actions `Checks` on `main` is
red or pending. Merge release-prep commits first, confirm `Checks` passes on `main` (and regenerate
`docs/CODE-METRICS.md` and `docs/INVARIANTS.md` whenever version metadata or invariants change), and only then
sign and publish the release artifact and checksum.

CI checks are submission feedback, not complete product acceptance. Maintainers use the existing impact selectors,
quick pre-gates and required repository-level qualification on the frozen candidate. Physical-device testing,
private fixtures, evidence and generated-report reconciliation, independent quality review and final release
qualification are maintainer responsibilities. High-risk boundaries receive the applicable additional security,
performance, mutation and PALOB proof. Local host storage and device-preservation rules still apply to those runs.
A changed or unknown scope never silently loses a required check, and a skipped or blocked check is not a pass.

Maintainers apply the documented internal CQS rubric: target at least 90/100,
with no unresolved critical findings and every applicable hard gate satisfied. Independent review remains required;
passing tools or an AI's own assessment do not award acceptance. A score out of 100 is not a percentile ranking.

When a check fails, the maintainer or automated report should identify the violated requirement, a reproducible
command or action sequence, expected and observed behavior, and a sanitized evidence reference. A contributor
should be able to correct the finding without learning the entire codebase. Report security findings privately.

## What fits

The core Goldenage experience stays free and needs no account or developer registration. Optional external services
use the person's own accounts and keys. Goldenage never supplies games, BIOS files or emulators; scanning and
launching preserve originals and never silently rewrite emulator settings. Ideas that keep those promises fit best.

## How the documents are written

I write the project's documents in my own voice, so "I" and "my" mean me, Doug Trier, the maintainer. Each decision
says who made it, so you can see where it came from:

- **"(Doug, 2026-11-05)"**, **Doug, October 9, 2026: "…"** or **"approved by Doug"** marks a decision I made, with
  its date and, where there is one, my own words.
- **Claude and Codex** name the AI coding assistants in the project's records. Where Claude made a call under a standing direction of
  mine, by taking its own recommendation or by inferring what I would decide from my earlier decisions, the record says
  so: "decided by Claude as recommended, under my direction of October 13". A passage Claude wrote about its own work
  names Claude rather than saying "I". Codex-authored reviews and implementation records identify Codex in the same way.
- Quotes keep the speaker's own words; "…" marks a part left out.

## Licence of contributions

By contributing, you agree that your contribution is licensed under the licence of the files you change: Apache 2.0
for the launcher, MPL 2.0 for `bbs/`.
