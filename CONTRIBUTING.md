# Contributing to Kiku

Start with an issue for changes beyond simple corrections. Describe the expected behavior and how to verify it. Work on a focused branch, add a failing test first and keep commits small. See [project conventions](AGENTS.md) and the [build guide](docs/BUILD.md).

```sh
./scripts/check-contracts.sh
python3 -B -m pytest -q -p no:cacheprovider scripts
./gradlew detekt :core:test :pipeline:test :app:testDebugUnitTest :ml:testDebugUnitTest
```

Use the Android setup in the build guide for the full command. Run `bash scripts/check-secrets.sh` on the staged snapshot before submitting. Tests must use generated credentials, fixtures or loopback servers. Do not attach recordings, raw logs or real credentials.

For speech changes, report timings and accuracy on the same public or synthetic sample, including failures. Model additions need a pinned revision, digest, byte count, license, credit and measured impact. Do not commit weights.

For a pull request, link the issue, explain user-visible changes and list what you actually tested. See [security reporting](SECURITY.md) for sensitive findings.
