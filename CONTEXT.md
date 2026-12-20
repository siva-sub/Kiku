# Kiku

On-device meeting notes for Android. Both sides of a conversation are captured, transcribed and
attributed as they happen; the transcript is summarised locally when the meeting ends. Nothing leaves
the phone. The behaviour is modelled on OpenOats (macOS), and the structure of this document is Yomu's.

## Language

### Models

**Deliverable**:
One model at one quantization — the unit the curated catalogue lists, gates on device fit, and downloads.
Two quantizations of the same model are two deliverables, each with its own size, checksum and licence.
_Avoid_: model variant, build, quant entry, artefact

**Slot**:
The named position a deliverable fills: ASR, diarization, embedding, notes, VAD. Exactly one deliverable
fills a slot at a time. The slots are loaded and unloaded independently, so a session never holds the
live model and the notes model at once.
_Avoid_: model role, engine, backend

**Fit budget**:
The RAM a deliverable must fit inside to be offered on a given device — its file size plus a fixed
resident-overhead estimate, against a fraction of the device's total memory. Estimated from measurement,
never by parsing a file Kiku has not downloaded.
_Avoid_: RAM gate, memory limit, device tier

**Speed label**:
Fast, Medium or Slow, read off a deliverable's download size, so the picker warns a reader how slow a
model will feel before megabytes are spent. Separate from the [[fit budget]].
_Avoid_: performance tier, device tier

**Accuracy tier**:
Which of the two ASR deliverables a session uses for its final pass — the accuracy-tier model, or the
low-storage tier when the device cannot hold the larger one.
_Avoid_: quality tier, premium model

**Curated deliverable**:
A deliverable Kiku selects, hosts a download URL for, and supports. The only kind allowed in the live
ASR, diarization and embedding slots.
_Avoid_: bundled model, official model

**Experimental deliverable**:
A curated deliverable added on desk research and not yet confirmed on the reference phone, shown with an
Experimental tag. A temporary state with three exits — confirmed, demoted, or removed.
_Avoid_: beta model, untested model

### Capture

**Capture tier**:
What the operating system will let Kiku hear: **Basic** (microphone only), **Basic+playback** (media audio
from other apps, after a one-time consent), or **Privileged** (both sides of a call, split into uplink and
downlink, through a shell-tier helper). The tier decides which [[stream]]s exist, and therefore how much
[[diarization]] is needed.
_Avoid_: recording mode, permission level

**Stream**:
One continuous audio source with a fixed identity: *Me* (the microphone, always the person holding the
phone) or *Them* (everything the phone is playing). A stream is not a speaker.
_Avoid_: channel, source, track

**Remote stream**:
The *Them* stream specifically. Diarization runs only here; see [[speaker turn]].
_Avoid_: system audio, downlink

### Transcription

**Segment**:
The span of one stream between two voice-activity boundaries — the unit the ASR model sees. Typical
length is a sentence or two.
_Avoid_: chunk, window, block

**Utterance**:
A finished piece of transcript: text, its [[stream]], its speaker label, and its start and end times. The
unit the session stores, displays and summarises.
_Avoid_: line, entry, phrase

**Speaker label**:
The name shown against an utterance. *You* and *Them* are always available; *Speaker 2*, *Speaker 3* come
from [[diarization]]; a name comes only from the reader labelling a cluster.
_Avoid_: speaker id, participant id

**Speaker turn**:
A run of consecutive utterances by one [[speaker label]] on one [[remote stream|stream]]. Turns are what the
notes prompt reads; utterances are what the transcript shows.
_Avoid_: run, speaker block

**Diarization**:
Assigning [[speaker label]]s within one stream. It never runs across streams, because *Me* and *Them* are
already separated by capture, not by a model.
_Avoid_: clustering, speaker segmentation

**Channel attribution**:
Speaker labels that come free from capture — the privileged tier's uplink is *You* and its downlink is
*Them*. Cheaper and more reliable than any model, so it is always preferred where it exists.
_Avoid_: hardware split, stereo split

**Live transcript**:
What is on screen during a meeting: streaming ASR output, provisional until the segment ends.
_Avoid_: realtime transcript, preview

**Final transcript**:
The transcript after the [[accuracy tier]] model has re-decoded every segment. It may differ from the
[[live transcript]]; the final one is what gets stored as the meeting file's transcript.
_Avoid_: corrected transcript, re-pass

**Two-pass transcription**:
Running a streaming model live and a separate, more accurate model at the end. Live accuracy and final
accuracy are different deliverables because no on-device model is best at both.
_Avoid_: dual decode, cascade

### Meetings

**Session**:
One recording, from start to stop. A session owns its [[utterance]] store, its [[conversation state]], and
its [[meeting file]].
_Avoid_: recording, call, meeting

**Session store**:
The append-only JSONL log of a session's utterances and suggestion events — the durable record, and the
input to the [[meeting file]].
_Avoid_: database, history

**Meeting file**:
The markdown artefact written at the end of a session: frontmatter plus summary, action items and
decisions above the transcript. Kiku adopts OpenOats' `openoats/v1` schema unchanged (ADR-0007).
_Avoid_: notes export, summary file

**Stage**:
One of the three processing steps that produce a [[meeting file]]: **1** transcription, **2** cleanup
(formatting the display, preserving raw speech), **3** intelligence (LLM sections inserted above
the transcript, which is never rewritten).
_Avoid_: phase, pass

**Transcript cleanup**:
A separate, optional suggestion review for a finished session. Only accepted display changes enter a new
transcript version. Restoring a version does not change the original recording or discard newer versions.

**Noise suppression**:
Optional local processing of the microphone signal for transcription and playback. The original is what
Android delivered, even if the headset processed it. A cleaned recording is a separate, aligned copy.

**Note template**:
The prompt that shapes stage 3 — the sections, their order and their rules. A session picks one; a
customer-discovery template and a generic one ship.
_Avoid_: prompt, format, style

### Suggestions

**Suggestion**:
A short talking point surfaced during a meeting from the reader's own notes, with the evidence it came
from. Never generated from the transcript alone.
_Avoid_: hint, insight, tip, nudge

**Trigger**:
The moment in the conversation that makes a suggestion worth looking for — a question, a claim, or a
topic shift. Detected locally on the remote stream's utterances.
_Avoid_: event, signal

**Knowledge base**:
The reader's own files, chunked and embedded locally, that [[suggestion]]s are retrieved from.
_Avoid_: vault, corpus, documents

**Chunk**:
One indexed unit of the knowledge base, carrying its file, its header breadcrumb and its text.
_Avoid_: passage, fragment, snippet

**Surfacing gate**:
The scoring step that decides whether a retrieved match becomes a visible [[suggestion]] — relevance,
helpfulness, timing and novelty, against a threshold, plus a cooldown. A suggestion that fails the gate is
never shown, and the gate's reason is recorded.
_Avoid_: filter, threshold check, ranking

**Cooldown**:
The minimum gap between suggestions, set by verbosity (quiet, balanced, eager). It is the main defence
against the app becoming noise.
_Avoid_: throttle, rate limit

**Conversation state**:
The running local summary of what the meeting is about — topic, short summary, open questions, active
tensions, recent decisions, the other side's goals. Refreshed periodically, and the context every
[[surfacing gate]] and [[suggestion]] reads.
_Avoid_: memory, context window, scratchpad

**Angle**:
The short description of what a suggestion would say, kept so later suggestions avoid repeating it.
_Avoid_: topic, idea

## Boundaries

**On-device**:
Every byte of audio, every embedding and every generated token is computed on the phone. Network use is
limited to downloading [[deliverable]]s, which is content-free and happens before a session.
_Avoid_: offline-first, local-first

**Cloud**:
Out of scope. Kiku has no server, no account and no key. An external provider is not a fallback, it is a
different product (ADR-0001).

### Speaker identity

**Speaker profile**:
A person Kiku knows, identified by an opaque id, never by name. Created by naming a cluster, by matching
a calendar attendee, by matching a contact, or by enrolling a voice (ADR-0021).
_Avoid_: contact, participant record, user.

**Voiceprint**:
The stored voice of one profile: a unit-normalised embedding, the spread of the segments it was built from,
and the deliverable that produced it. Biometric, encrypted at rest, never exported, never written into a
meeting file (ADR-0021).
_Avoid_: voice signature, speaker vector, template.

**Enrolment**:
The act of attaching audio to an existing profile so it can later be recognised. Requires naming a person
first; there is no silent enrolment (ADR-0021).
_Avoid_: training, registration, fingerprinting.

**Identification**:
Deciding which known profile a diarized cluster is. Distinct from diarization, which only says who spoke
when. Three outcomes: matched, ambiguous (ask), unknown (offer enrolment) — never a guess (ADR-0021).
_Avoid_: recognition, labelling, naming.

**Name source**:
Why a name appears in a transcript: typed, calendar, contact, voiceprint, imported. Shown to the reader, so a
name never appears without a reason (ADR-0021).

### Model providers

**Provider**:
Something that answers for a role. Four classes: on-device, system recognizer, local server, network
(ADR-0022).
_Avoid_: backend, engine, adapter.

**Role**:
Which job a provider does: ASR, notes, suggestions, embeddings. Roles are chosen independently — an
on-device ASR with a local-server notes model is a normal configuration (ADR-0022).
_Avoid_: task, capability, feature.

**Egress**:
Any inference request that leaves the device. There is exactly one egress path, it requires per-session
consent, and every egress is recorded in the session file under `x_kiku_egress` (ADR-0022).
_Avoid_: upload, call, request.

**Consent**:
A per-session, non-remembered permission to let one role use one egress-capable provider, granted after
seeing what would leave (ADR-0022).
_Avoid_: opt-in, toggle, agreement.

### Queries

**Query**:
A question put to the models, from either side: the reader asks, the model pushes back, or the model recalls
something earlier. Three intents, one contract (ADR-0023).
_Avoid_: prompt, completion, generation.

**Pushback**:
A model-initiated challenge to a claim just made. Valid only with at least one piece of evidence that
disagrees with the claim; otherwise it is downgraded to a surface or suppressed with a reason (ADR-0008,
ADR-0023).
_Avoid_: correction, contradiction, objection.

**Insufficient evidence**:
The named outcome when retrieval found passages but none answers the question. Rendered as "I don't have
that" plus the nearest passages — never as a confident sentence (ADR-0023).

**Bypass**:
The surfacing gate not applying, which happens only when the reader asked. Repetition and cooldown still
apply to everything the model starts itself (ADR-0023).

### Identity and perspective

**Owner**:
The person whose phone this is, resolved per segment by voiceprint — not by which stream the audio arrived on.
Unenrolled, the app falls back to "the microphone is you" and labels that assumption in the transcript header
(ADR-0026).
_Avoid_: user, self, primary speaker (Otter's term, cloud-tied).

**Perspective**:
Whose claim a live card is about: their claim, my claim, addressed-to-me, or ambient. Decides which kinds of
card are allowed before any score is considered (ADR-0026).
_Avoid_: direction, side, role.

**Owner coverage**:
How much of the microphone stream the owner actually spoke. When someone else's speech is a meaningful share,
the microphone is diarized too — the phone is a room microphone (ADR-0026).
_Avoid_: voice share, attribution rate.

**Label mode**:
`OFF` (no labels), `DISTINGUISH` (`Speaker 2`), `ATTRIBUTE` (names, needs enrolment). Default `DISTINGUISH`;
`ATTRIBUTE` is offered once, after the reader has seen the labels (ADR-0026).
_Avoid_: mode, level, setting.

**Provisional text**:
Recogniser output that can still change. Shown greyed, never selectable, never persisted. The live transcript
shows at most one segment per stream; the floating preview shows at most one overall (recording-ux.md).
_Avoid_: partial, interim, draft.

**My notes**:
What the reader typed. A normal note section, never rewritten by the model (ADR-0027).

**Citation**:
A link from a generated note line to the utterance and time it came from. Stored as an id, rendered with the
current speaker name (ADR-0027).
_Avoid_: reference, source, quote.

**Note version**:
One generation run, kept so a regenerate can be compared and restored (ADR-0027).

**Title source**:
Where a meeting title came from — user, calendar, topic, participants, fallback — shown in the `auto` chip
(ADR-0016/0027).
