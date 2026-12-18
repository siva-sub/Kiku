## Kiku Project — Agent Instructions

All command and file paths below are relative to the checkout root.

### Git Conventions

1. **worktrees.** All feature work happens in a separate git worktree, not the main checkout.
2. **branch per feature.** Branch name: `feat/<short-description>`. One branch, one purpose.
3. **commits.** Use Conventional Commits. Subject ≤50 chars. Body only when "why" isn't obvious.
   ```
   feat: add silero VAD pipeline stage

   Splits each stream into segments at 256 ms chunk granularity with 2 chunks of preroll,
   matching OpenOats' StreamingTranscriber behaviour.
   ```
4. **no force push.** Never rewrite pushed history.
5. **commit after every passing test.** Each green test = one commit.

### Issue and Branch Workflow

Work is tracked as plain GitHub issues. **There are no phases and no milestones.**

| Situation | Required action |
|---|---|
| Any feature, bugfix, refactor, or research task | Create a real GitHub issue first → create a focused branch → PR closes the issue |
| Bug found during device testing or review | Create an issue before implementation |
| New follow-up discovered during a PR | Create a separate issue; do not expand the current PR unless the user explicitly approves it |
| Infrastructure work (CI, Dependabot, review, security) | Create an issue before implementation |
| Trivial typo or one-line documentation correction | Direct branch/PR is allowed; no issue required |

**Required sequence:**
1. Create an issue with the behavior and acceptance criteria.
2. Create one focused branch: `feat/<issue-number>-<short-description>`.
3. Keep the PR focused. Its body must open with a bare `Closes #<issue-number>`.
4. Self-review the PR diff, run required verification, then request review.

- **The closing keyword must be bare: `Closes #44`.** GitHub does not parse a markdown-linked number.
- **Spikes publish a tag, never a branch.** `git tag spike-<issue> && git push origin spike-<issue>`.

### Model and Runtime Changes Are Measurements

A change to a model, a runtime, a quantization, or the deliverable catalogue is **not** a refactor. It
lands with a `scripts/run-speed-benchmark.sh` table pasted in the PR, naming the device it ran on. The
numbers are report-only; nothing gates on them, but a model change without them is incomplete.

Any new deliverable also records, in the catalogue entry: exact size, sha256, pinned revision URL,
licence, and the evidence link behind its speed and quality claims.

### Device Testing

Use `adb` on a connected phone or emulator. Kiku's recording overlay and live transcript are their own
windows, so a plain `uiautomator dump` misses them; use `uiautomator dump --windows`.

**When to test on-device:**
- After capture changes (nothing about Android audio capture is unit-testable)
- After foreground-service or overlay changes
- After pipeline changes that affect the live transcript
- When the user reports an audio or timing bug

**When NOT to test on-device:**
- Pure logic changes (gate scoring, file writing, chunking) — unit tests suffice
- Build/config changes — `assembleDebug` is enough

Audio capture must be tested with a **real recording**, not a synthetic sine wave: VAD, endpointing and
diarization all behave differently on silence and on noise.

### Testing

1. **TDD.** Red → Green → Refactor. Always write the failing test first.
2. **Run the test before implementation to confirm it fails.** Run it after to confirm it passes.
3. **Fixtures are local.** Do not commit recorded conversation audio. Fixtures live in
   `scripts/speed-fixtures/` (gitignored) and are referenced by path.

Code and test-quality rules live in `CODING_STANDARDS.md`; review checks every diff against them.

### Kiku Project Context

- **Stack:** Kotlin, Jetpack Compose, sherpa-onnx, LiteRT, llama.cpp
- **Architecture:** main app + foreground capture/transcription service
- **Scope:** on-device, single session at a time, Android 12+, arm64-v8a
- **Behavioural reference:** OpenOats (MIT). When in doubt about session behaviour, suggestions or the
  meeting file, read OpenOats' `docs/meeting-format-spec.md` and `LiveSessionController`.

### When stuck

1. Read the relevant ADR or `docs/research/on-device-models.md` first.
2. If a skill exists for the problem, load it.
3. Ask the user for clarification before guessing.

## Agent skills

### Issue tracker

GitHub via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Domain docs

Single-context — `CONTEXT.md` + `docs/adr/` at repo root. See `docs/agents/domain.md`.

## Verification before a PR that touches capture, models or runtime

1. `./scripts/probe-device-contracts.sh --json probe.json` on the reference phone, and paste the table into the
   PR. A `FAIL` is a design change, not a flake: it means a documented platform behaviour is not true on this
   device (`docs/design/android-api-contracts.md`).
2. `./scripts/check-contracts.sh` — ADR links, Kotlin imports, probe/slot traceability, standards, strays.
3. `./gradlew detekt :core:test :pipeline:test` — host tests, no device needed. A failing test is never
   "flaky" on first sight: this suite is pure logic and runs in seconds.
4. `./scripts/run-speed-benchmark.sh` for anything that changes a deliverable or a runtime (ADR-0019).
