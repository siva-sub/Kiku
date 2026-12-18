# Issue tracker

GitHub issues on this repository, via the `gh` CLI.

## Creating an issue

Every non-trivial change starts as an issue with:

- **Behaviour** — what the app does that it does not do today, in domain language from `CONTEXT.md`.
- **Acceptance criteria** — how a reviewer knows it works, on which device.
- **Which ADR it touches**, if any.

## Branch and PR

```
feat/<issue-number>-<short-description>
fix/<issue-number>-<short-description>
```

The PR body opens with a **bare** closing keyword on its own line:

```
Closes #44
```

GitHub does not parse a markdown-linked number. Verify the link afterwards:

```bash
gh api graphql -f query='{repository(owner:"OWNER",name:"kiku"){issue(number:44){closedByPullRequestsReferences(first:5,includeClosedPrs:true){nodes{number}}}}}'
```

An empty list means unlinked — edit the body, even after merge.

## Spikes

Spike code is never merged. Push a tag, not a branch:

```bash
git tag spike-<issue> && git push origin spike-<issue>
```

Then link `tree/spike-<issue>` from the issue's results comment.

## Labels

- `model` — changes a deliverable or the catalogue; needs a benchmark table in the PR.
- `capture` — touches Android audio capture; needs a real-device test with a real recording.
- `privacy` — any change that could let audio or transcript leave the device. Reviewed twice.
- `future` — intentionally deferred beyond the current delivery window.
