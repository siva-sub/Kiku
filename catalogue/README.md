# Catalogue data

`models.json` is the registry snapshot behind `KikuCatalogue`. It was read from the Hugging Face model
API on 2026-10-25 using the revision tree endpoint; an LFS `oid` is the file's SHA-256, and the small
non-LFS `tokens.txt` files were downloaded and hashed.

- Kotlin source of truth: `pipeline/src/main/java/com/kiku/pipeline/model/KikuCatalogue.kt`.
- Consistency test: `pipeline/src/test/java/com/kiku/pipeline/model/CatalogueJsonConsistencyTest.kt`.
- Remote verifier: `./scripts/verify-catalogue.sh` (metadata only for weights; tokens are hashed).
- Evidence and the default rationale: `docs/research/model-catalogue-pins.md`.

`residentBytes` is the exact sum of installed weights unless the pack's `residentBasis` says it is a
measured peak. It is never presented as a phone RSS measurement when it is only a lower bound.
