# Preserve the room voice when phone playback overlaps

## Decision

Amend [the echo filter](0018-transcript-cleanup-two-cleaners.md) and [saved audio modes](0033-quality-modes-and-attune.md). The microphone is a room input, not proof of who spoke. Phone audio is captured separately from eligible Android playback. Never infer an absent signal from zero transcript lines.

Similar pauses are insufficient evidence that two speakers are duplicates. Require synchronized acoustic evidence for the signal gate and readable overlapping reference words before discarding a microphone turn. The independent lexical comparison accounts for order. When no reference transcript exists, prefer a possible duplicate over losing the only recognized line. Keep a late match pending without using it for voice attribution.

An explicit **Room recovery** command estimates phone leakage from the original tapes, without the denoiser, a network service or another model. Estimate the delay on overlapping 800 ms windows (400 ms hop), fit a regularized 256-tap linear filter, subtract only a supported prediction, and limit make-up gain. Pass through unverifiable frames. The derived stereo WAV preserves the original playback channel and timeline; compare it at the same cursor or audition one input. Listening to just one channel never changes recognition, the export or the file.

Rerunning from a recovered copy is on-device only and creates an existing-style transcript version. No in-place rewrite, capture-policy change or automatic selection on load. A nonlinear speaker, changing delay, missing samples or prior hardware processing may defeat cancellation. Keep the original available and never promise complete recovery.

## Interaction and history

Follow [Word’s transcript pattern](https://support.microsoft.com/en-us/word/transcribe-your-recordings): navigate with time-linked words and keep edits separate from seeking. The visible pencil and the line menu enter the same inline editor. Preserve timing mode across previous/next, retain an explicit save, and offer [non-drag alternatives](https://www.w3.org/WAI/WCAG22/Understanding/dragging-movements) for adjusting boundaries.

Use a [contextual app bar](https://developer.android.com/develop/ui/compose/components/app-bars-dynamic?hl=en) during selection rather than stacking more controls above the transcript. Provide [48 dp targets](https://support.google.com/accessibility/android/answer/7101858?hl=en) for action icons. All, range, find and copy use readable turns in display order. A removal is one validated hide operation; one undo restores all its turns. Older single-turn events still replay.
