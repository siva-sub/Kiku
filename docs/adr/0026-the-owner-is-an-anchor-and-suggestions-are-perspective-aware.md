# The owner is an anchor identity, and every suggestion knows whose claim it is about

This ADR **amends [ADR-0002](0002-two-streams-you-and-them.md)** (streams are not people) and
**[ADR-0006](0006-diarize-the-remote-stream-only.md)** (the mic may hold several people).

## Context

OpenOats labels the microphone stream `Speaker.you` and the system stream `Speaker.them`. That is correct on a
Mac at a desk, and it is what makes its suggestions feel personal: they are *for you*, about what *they* said.

Two facts break that assumption on a phone:

1. **A phone on a table is a room microphone.** It hears everyone. `Stream.ME` is not a person; it is a position
   in the room. [ADR-0002](0002-two-streams-you-and-them.md) already says "a stream is not a speaker" for the
   remote side — the same is true of the mic.
2. **Pushback without perspective is noise.** "Actually, that's wrong" is valuable when *they* said it and
   infuriating when *you* did. A copilot that cannot tell the two apart cannot push back.

Microsoft states the requirement plainly for its own product: *"The most essential input for Copilot in Teams
is the identity of each speaker… without speaker recognition, the audio for people in the room would be
attributed to the space (for example, Conference Room 1), not the individuals speaking."* Otter ships a
**primary speaker profile** tied to the account for exactly this reason. Kiku needs the same anchor, on-device.

## Decision

### 1. The owner is an identity, resolved by voice, not by stream

- A `SpeakerProfile` may be marked `isOwner`. It is enrolled once (two short prompts, ~20 s, skippable) and its
  voiceprint lives under the same biometric rules as any other (ADR-0021).
- **Owner resolution happens per segment**: each mic-stream segment is compared against the owner print. Three
  outcomes: `OWNER` (confident), `NOT_OWNER` (confident it is someone else), `UNCERTAIN`.
- With no enrolment, the app falls back to ADR-0002's assumption — mic = `You` — and **says so** in the
  transcript header ("speaker identification off") rather than silently guessing.

### 2. The mic stream is diarized when it holds more than the owner

If owner coverage on the mic stream is low and non-owner speech is detected above a floor, the mic stream is
diarized like the remote stream, and non-owner clusters become participants (`Speaker 2`, `Speaker 3`). The
owner keeps `You` wherever the print matches. This is ADR-0006's pipeline applied to the second stream,
triggered by evidence rather than always on.

Cost is what stops it being unconditional: diarizing two streams doubles the batch cost, so it runs only when
coverage says it is needed, and the decision is recorded in the session.

### 3. Three speaker-label modes, borrowed from Teams' own policy model

| Mode | Transcript shows | Requires |
|---|---|---|
| `OFF` | no speaker labels at all | nothing |
| `DISTINGUISH` | `You`, `Speaker 2`, `Speaker 3` | diarization |
| `ATTRIBUTE` | `You`, `Ana`, `Ben` | diarization **and** enrolment |

Default is `DISTINGUISH`. `ATTRIBUTE` is offered after the first meeting, when the reader has seen the labels
and can name them. This keeps the honest middle ground visible instead of pretending identification always
works.

### 4. Every suggestion carries a perspective

```kotlin
enum class Perspective {
    THEIR_CLAIM,      // someone else asserted something — pushback is welcome
    MY_CLAIM,         // the owner asserted something — correction only, higher bar
    ADDRESSED_TO_ME,  // a question or request aimed at the owner — most helpful
    AMBIENT           // topic, decision, or logistics with no clear claim owner
}
```

Perspective is decided **before** the surfacing gate and determines **eligibility**, not score:

| Perspective | `SURFACE` | `PUSHBACK` | `RECALL` |
|---|:--:|:--:|:--:|
| `THEIR_CLAIM` | yes | **yes** — evidence must disagree | yes |
| `MY_CLAIM` | yes | only with contradicting evidence **and** a threshold raised by 0.15, framed as a correction to me | yes |
| `ADDRESSED_TO_ME` | yes | no | yes |
| `AMBIENT` | yes | no | yes |

Cooldown is tracked **per (perspective, angle)**, so a pushback on a fresh claim is not blocked by a topic card
shown ten seconds earlier. The gate's decision records the perspective, so a suppressed pushback can be
explained after the fact.

### 5. Direction also fixes three existing behaviours

- **Echo filtering** (ADR-0018) becomes evidence-based: a mic segment matching the owner's print while the
  remote stream is playing the same text is *echo*; a different voice is a real second speaker.
- **Notes attribution**: "I said" and "they said" are distinguishable, so action items can be assigned to the
  owner or to a named participant instead of to "the meeting".
- **Titles** (ADR-0016) gain participants: "Acme renewal — Ana, Ben" is derivable once names exist.

## Considered Options

- **Keep stream = speaker.** Rejected: false in any room, and it is the reason a table-phone meeting produces a
  transcript where everyone is "You".
- **Diarize both streams always.** Rejected on cost; the trigger is measurable instead.
- **Never push back on the owner.** Rejected: a correction to your own error ("you said 40 seats; the doc says
  25") is one of the most useful things this app can say — it just needs a higher bar and a different voice.
- **Owner by device unlock/account only.** Rejected: the person holding the phone is not always the person
  speaking into it.

## Consequences

- Onboarding gains an optional 20-second owner enrolment; skipping it is a supported, clearly-labelled state.
- `SpeakerLabel` gains nothing new — `You` is simply the label produced when the owner print matches — so
  `openoats/v1` compatibility is unaffected (ADR-0007).
- `Suggestion` gains `perspective` and `subjectUtteranceId`; the gate gains an eligibility pre-check and
  per-perspective cooldowns.
- The egress audit and notes now name the owner explicitly, which is what makes "assign the action item to me"
  possible at all.
