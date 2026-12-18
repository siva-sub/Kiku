# Working on Kiku

Read the [full instructions](docs/agents/workflow.md) before making changes. The same rules apply throughout this repository.

- Work on `feat/<issue-number>-<description>` in a separate worktree. Use a GitHub issue first except for trivial corrections. Do not force-push. Open the PR with `Closes #<number>` and review the diff before requesting review. [Issue workflow](docs/agents/issue-tracker.md).
- Write a failing behavior test, implement the fix, then refactor. Commit each passing change separately with a Conventional Commit subject of at most 50 characters. Stage specific files.
- Read the [domain language](CONTEXT.md), [coding standards](CODING_STANDARDS.md) and relevant [decisions](docs/adr). Document a change that supersedes an earlier decision.
- Preserve the offline default. Never commit keys, recordings, model files, reports from private devices or personal data. Keep fixtures local. [Privacy checklist](SECURITY.md).
- Run [CI checks](docs/BUILD.md) before review. Capture, live timing, overlays and foreground services also need a consenting device test with real speech, not a sine wave. Inspect all windows for overlays.
- Model, runtime or quantization changes need pinned sizes, hashes, licenses and measured evidence. Use `scripts/probe-device-contracts.sh` and `scripts/run-speed-benchmark.sh` on a dedicated test device. Report the device class and any failures, never a serial or raw log.
