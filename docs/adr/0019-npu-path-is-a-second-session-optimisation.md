# The NPU path is real, is second-session, and belongs on the offline stage

Read from `eg2-transcribe`'s `Npu.kt` and its measurement table (see
[research/eg2-transcribe-analysis.md](../research/eg2-transcribe-analysis.md)), which is a working Qualcomm
NPU implementation on Android with LiteRT 2.2.0.

## Decision

Kiku supports an NPU path, but it is never on the critical path of starting a session, and it is attached to
the **offline** stages (final ASR, diarization) rather than the live one.

The rules, taken from the reference implementation:

1. **SoC to Hexagon version is a table, not a guess** — `SM8550→V73, SM8650→V75, SM8750→V79, SM8850→V81`,
   gated on `NpuCompatibilityChecker.Qualcomm.isDeviceSupported()`.
2. **Library presence is checked before the attempt**, and a failure names the missing files.
3. **`useLegacyPackaging = true` and `keepDebugSymbols += "**/*.so"`** — the vendor libraries are loaded by
   path from the extracted native lib dir, and stripping changes some of them.
4. **The JIT cache is keyed by the model file's sha256**, under `cache/npu_jit/<stem>/<hash>/`, with a
   `ContextWrapper` overriding `getCacheDir()` so LiteRT's cache does not mix with the app's own.
5. **A run is only reported as NPU when LiteRT's log says the dispatch delegate took the graph.** Otherwise it
   silently ran on the CPU.
6. **Vendor libraries are fetched at build time**, not committed — Qualcomm's licence allows them only inside
   an application, and they are ~2.4 GB.

## Why not on the critical path

The reference implementation measured the compile itself: **121.6 s** to compile a 10 s graph on a Galaxy
S26, leaving a **620 MB** cache entry, and 0.6 s on later starts. The 30 s graph **failed to compile at all**
— it needed more than the 6.8 GB the 12 GB phone had free.

So: an NPU session costs two minutes before the first result, once per model file. A meeting app cannot
spend two minutes at the moment the reader taps *start*, and the live transcript has a 200 ms latency budget
anyway. But after the meeting, when the reader taps *generate notes* and walks away, two minutes of compile
in exchange for 2× throughput is a good trade.

## Why it is worth having at all

Two times faster at 84% of the memory on the same phone, same model:

| Route | Speed | Peak memory |
|---|--:|---:|
| NPU encoder + GPU reader | 45.8× real time | 3.67 GB |
| GPU fp32 | 23.1× real time | 4.47 GB |

For a 60-minute meeting the final pass is the difference between roughly 2.5 minutes and 5 minutes.

## Considered Options

- **No NPU support.** Rejected: it is twice the throughput at lower memory on the devices most likely to run
  the larger deliverables, and the integration is ~160 lines.
- **NPU for the live pass.** Rejected: the compile cost lands exactly where it cannot be paid.
- **NPU as an opt-in "speed up this phone" action that pre-compiles on Wi-Fi/idle.** Chosen variant: the
  compile happens *after* the first completed session, while the notes stage runs, so the reader never sees it.
- **NPU on the offline stages, compiled opportunistically.** Chosen.

## Consequences

- The catalogue needs `socTargets` on a deliverable ([Deliverable.kt](../../core/src/main/java/com/kiku/core/Deliverable.kt)),
  so the download picks the artefact compiled for the device.
- The benchmark must report which delegate actually took the graph, per stage, or the NPU column is fiction.
- A device that compiles the graph and then falls back to CPU must say so, once, in the run report and in the
  UI — never silently ([components.md](../design/components.md) fallback rule).
- `INTERNET` is already required for downloads; the NPU libraries are a *build* dependency, so they must not
  become a runtime download.
