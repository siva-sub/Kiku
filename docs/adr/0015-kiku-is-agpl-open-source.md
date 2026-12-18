# Kiku is AGPL-3.0

## Decision

Kiku is licensed under the GNU Affero General Public License v3.0.

## Why not MIT

OpenOats is MIT and this app deliberately reproduces its behaviour. Behaviour is not copyrightable; code is.
Kiku's own code is written against OpenOats' *specification* (`docs/meeting-format-spec.md`) and its
documented architecture, and its capture technique is learned from a **GPL-3.0** project
(ShizuCallRecorder). Re-licensing the result as MIT would misrepresent where the technique came from.

## Why AGPL and not GPL

An on-device app with no server has no network-service clause to trigger, so AGPL is strictly equivalent to
GPL here. It is chosen for consistency with the FOSS Android ecosystem this app borrows from, and it keeps
a future server-side variant (a "meeting archive" that a reader might self-host) inside the same terms
rather than opening a loophole.

## Consequences

- Every dependency's licence must be compatible. sherpa-onnx (Apache-2.0), onnxruntime (MIT), LiteRT
  (Apache-2.0) and llama.cpp (MIT) are.
- Model weights are not covered by the app's licence; each carries its own
  ([ADR-0012](0012-licence-policy.md)).
- Contributions are accepted under AGPL-3.0. No CLA.
