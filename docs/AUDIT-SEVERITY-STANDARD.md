# GoldenAge Retro Audit Severity Standard (GASS v1.0)

This standard is the authoritative severity classification law for all internal and independent audits, certifications, and release-readiness reviews of GoldenAge Retro.

## Core Principle

Severity is based on:

- Actual user impact
- Reproducibility
- Likelihood of occurrence
- Scope of impact

Severity is **NOT** based solely on:

- Code style
- Theoretical risk
- Architectural preference
- Personal coding philosophy
- Framework recommendations

---

## Severity Tiers

### P0 — Release Blocker / Catastrophic

- **Definition:** A defect that makes the product unusable, causes data loss, or threatens user trust.
- **Requirements:** Must be reproducible **OR** proven through direct code-path analysis.
- **Examples:**
  - Database corruption
  - Data loss
  - ROM library destruction
  - Launcher cannot start
  - Endless startup crash loop
  - Save data deletion
  - Major security vulnerability
  - Scan permanently stuck
- **Release Status:** Release prohibited until fixed.

### P1 — Critical Functional Failure

- **Definition:** A core feature fails to function correctly under normal supported use.
- **Requirements:** Must be reproducible on a real device, emulator, or deterministic test path.
- **Examples:**
  - Games launch incorrectly
  - Scanner misses valid games
  - Duplicate library records generated
  - Deterministic scan produces inconsistent results
  - Metadata assigned to wrong game
  - Navigation dead-end preventing library usage
  - Controller navigation broken in a primary workflow
- **Release Status:** Should be fixed before release. Exception allowed only with documented justification.

### P2 — Major Degradation

- **Definition:** Feature works, but performance, reliability, or user experience is significantly degraded.
- **Examples:**
  - Scan takes 10x longer than expected
  - Noticeable UI lockups
  - Frequent retries required
  - Navigation confusion affecting usability
  - Large metadata import delays
  - Memory leaks causing instability during long usage
- **Release Status:** Can release if risk is understood and documented. Should be remediated prior to major release.

### P3 — Moderate Issue

- **Definition:** Limited impact issue affecting edge workflows or uncommon scenarios.
- **Examples:**
  - Minor navigation inconsistency
  - Non-critical visual glitch
  - Incorrect sorting in rare circumstances
  - Edge-case device handling
  - Rare metadata mismatch
- **Release Status:** Acceptable for release. Should be included in backlog.

### P4 — Minor Issue

- **Definition:** Issue is observable but does not materially affect functionality.
- **Examples:**
  - Layout alignment issue
  - Minor animation problem
  - Slightly confusing wording
  - Redundant calculations
  - Non-optimal code organization
  - Minor performance inefficiencies
- **Release Status:** Fully acceptable for release. Fix when convenient.

### P5 — Observation / Recommendation

- **Definition:** Non-defect finding with no demonstrated user impact.
- **Examples:**
  - Refactoring suggestion
  - Alternative architecture suggestion
  - Coding style recommendations
  - Future scalability concerns
  - Naming convention preference
  - Additional test coverage recommendation
- **Release Status:** No action required. Consider only if beneficial.

---

## Reproducibility Rule

A finding **cannot** be rated higher than **P3** unless at least one of the following exists:

- **A.** Reproducible on a supported device, **OR**
- **B.** Reproducible through deterministic testing, **OR**
- **C.** Provable through direct code-path analysis with clear evidence.

If none of A, B, or C exist:

> **Maximum severity = P4**

This prevents speculative or stylistic observations from being elevated into release blockers.
