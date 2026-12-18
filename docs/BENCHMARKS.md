# What the timing numbers mean

Measured on a OnePlus CPH2663 (Android 16) with the arm64 offline preview, 18 December 2026. These are replay measurements, not microphone-to-screen latency. Timing stopped at the in-memory transcript update. A draft can be revised; a final line includes the speaker decision.

## Four languages, two paced passes

One 67.272-second tape combined public English, Mandarin, Malay and Tamil clips. The first five clips per pass were isolated by silence. Rapid switches were excluded from the draft median: a changed word might still belong to the previous phrase.

| Metric | Earlier pipeline | Quick local setting |
| --- | ---: | ---: |
| Median clip start to changed draft, 10 clips | 4.768 s | 1.327 s |
| Median end of speech to attributed final | 6.183 s | 3.228 s |

With 2.604 s of preparation before playback, the median from the clip boundary to a draft was 1.245 s. The slowest final took 9.251 s. Startup, noise and an unresolved overlap can all add delay.

## Four turns, two synthetic English voices

On the same 20.789-second, 51-word sample, the first draft took 3.287 s from an immediate start and 0.980 s after 2.516 s of preparation. The prepared run preserved the A/B/A/B speaker order, with one substitution: “launch” became “lunch.” One synthetic example is not a general accuracy estimate.

The [speech-pair generator](../scripts/preview_speech_pair.py) uses Flite and FFmpeg. The [paced harness](../scripts/preview_latency.py) checks fixture digests and targets a disposable debug package. The [overlap harness](../scripts/preview_overlap.py) uses separately obtained AMI samples. No recordings or private test corpus are bundled.

These are [on-device speech](ARCHITECTURE.md) numbers. Automated tests use local fixtures and mocks rather than sending data to commercial APIs.
