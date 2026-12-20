<h1 align="center">Kiku for Android &nbsp;<img src="docs/images/kiku.png" alt="" width="36" align="absmiddle"></h1>

<p align="center">
  <strong>Record and transcribe meetings on your phone, even offline.</strong><br>
  Follow live captions, then tap a line to hear it again and fix the transcript.
</p>

<p align="center">
  <strong><a href="https://github.com/siva-sub/Kiku/releases/latest">Check for the Kiku APK</a></strong> ·
  <a href="https://kiku.here/#how-it-works">Watch the film</a> ·
  <a href="docs/GUIDE.md">User guide</a> ·
  <a href="docs/MODELS.md">Model credits</a>
</p>

![Kiku on Android: two people speak at once, a waveform marks the words “The 40-seat tier is the floor”, and personal notes sit above summary versions.](docs/images/meeting.png)

<p align="center">
  Fictional meetings · View full size:
  <a href="docs/images/live.png">Live captions</a> ·
  <a href="docs/images/transcript.png">Timing editor</a> ·
  <a href="docs/images/notes.png">Notes</a> ·
  <a href="docs/images/sessions.png">Sessions</a>
</p>

**Android 12 or newer · arm64.** When an APK is available, open [Releases](https://github.com/siva-sub/Kiku/releases) on your phone and download the `.apk` under **Assets**. The source archives aren’t installers.

Open **Settings → Setup & providers** to check which models are ready. The GitHub installer includes local speech, voice matching, meeting notes and file search. You can use them without an API key.

## “Can we start with fewer seats?”

At 0:05, you start answering Ana. Half a second later she speaks again. Kiku shows both voices on one timeline. If it can’t separate them reliably, it marks the passage **Mixed audio**. Replay it before quoting anyone.

### Record the room and your phone

Get everyone’s permission first. In **Now**, choose the meeting languages or use **Auto** for English, Mandarin, Malay and Tamil.

**Microphone + playback** keeps the mic and eligible app audio separate. Approve Android’s screen capture prompt for this meeting. Kiku saves no video. Check both meters: calls and protected media can block playback capture. A laptop speaker reaches Kiku only through the mic.

Under **Speaker profiles**, enrol your voice to help Kiku distinguish you from others near the mic. Correct a label for one turn or the whole meeting. Before saving someone else’s voice, listen to the sample and get their permission. Kiku encrypts voiceprints and matches them on the phone. A match can be wrong.

### Look up the minimum order

Turn on **AI features** and add a folder of Markdown or plain text files under **Files & folders → Knowledge base**. Live assistance can check questions, claims and decisions against recent speech and those files. Ana’s question could bring up the 40-seat minimum in a pricing sheet.

If no prompt appears, tap **Ask** and type *What’s the smallest order in the pricing sheet?* Kiku still needs evidence to answer.

## Check a line before you share it

Use **Stop & save**, or confirm **Discard** to move the recording to Trash. You can also import audio files and queue them for transcription.

Find the meeting by speaker, date or tag in **Sessions**. Tap a line, open **Timing** and drag a waveform handle. **Selection** plays just those words. **Context** includes what came before and after. Timing edits leave the recording intact. Run transcription again and you can still restore earlier versions.

Write in **My notes** alongside the transcript. Kiku keeps your words separate from generated summaries. In **Chat**, select the meetings to search, ask *Who agreed to send the comparison?* and follow the citation back to the conversation. Export the recording, meeting Markdown or captions when you’re ready to share.

## What leaves the phone?

Kiku defaults to on-device processing. You choose speech recognition, live assistance, notes and Chat separately.

For example, keep speech on the phone. For live assistance, choose the OpenAI-compatible cloud option, tap **Use DeepSeek settings** and enter your API key. Approving this for one meeting lets DeepSeek help with live prompts and **Ask** without receiving the recording.

| Optional service | What you approve |
| --- | --- |
| **Deepgram** (Nova-3 by default) or **ElevenLabs** (Scribe) | Approve sending audio for each meeting or file you want transcribed. You can request anonymous speaker labels. |
| **DeepSeek** or another OpenAI-compatible provider | Live prompts can automatically send recent transcript text, names, sound cues, questions, meeting context and matching excerpts with filenames. Notes can send transcript excerpts, names, sound cues and the template, but not **My notes**. Chat uses your question, recent chat and excerpts from selected meetings, including any sound cues. |
| **Voyage AI** | Send new or changed passages for one indexing pass. Live queries need separate permission for each meeting. Optional reranking sends the query and matching excerpts. |
| **Web search** | Allow Context.dev or DeepSeek Search to receive short spoken or typed queries for this meeting. They can include other people’s words. |

Check [privacy and security](SECURITY.md) and your provider’s retention terms and fees. A server on your own network still receives data from your phone.

## Why Kiku?

In Japanese, **聞く** (*kiku*) means “to listen” or “to hear”. Siva built [NekoSpeak](https://nekospeak.com/) to read text aloud offline on Android. Kiku goes the other way. Inspired by [OpenOats](https://github.com/yazinsai/OpenOats) on the Mac, he wanted a notebook on his phone where he could check a word against the recording without sending the meeting to a server.

## Models and credits

Kiku’s [native Android speech pipeline](docs/ARCHITECTURE.md) can show a draft while it checks language and speaker changes against the same audio. Even a final line can be wrong. In one [test with two synthetic voices](docs/BENCHMARKS.md), “launch” became “lunch.”

For the [Kiku ASR teacher on Hugging Face](https://huggingface.co/sivasub987/kiku-asr-teacher-175m), Siva fine-tuned a 175-million-parameter X-ASR Zipformer on a server. It produced transcripts to help train a smaller speech recogniser. A separate Android experiment tested a converted copy on public audio clips. The app doesn’t use the teacher for live captions.

The Android release uses Scicom for live and final speech recognition, Silero for speech detection, pyannote and WeSpeaker for speaker labels, Qwen for notes, and EmbeddingGemma for search. Thanks to soniqo, Unsloth and prithivMLmods for the mobile conversions. Kiku runs them with sherpa-onnx, ONNX Runtime, LiteRT and llama.cpp.

**[Full model credits, conversions and licences](docs/MODELS.md)** · Model weights have their own terms. Some require approval or restrict commercial use.

---

[Build from source](docs/BUILD.md) · [Contribute](CONTRIBUTING.md) · [AGPL-3.0 source licence](LICENSE)
