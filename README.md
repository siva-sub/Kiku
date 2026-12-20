<h1 align="center">Kiku for Android &nbsp;<img src="docs/images/kiku.png" alt="" width="36" align="absmiddle"></h1>

<p align="center">
  <strong>Record and transcribe meetings on your phone, even offline.</strong><br>
  Follow live captions, then tap a line to hear it again and fix the transcript.
</p>

<p align="center">
  <strong><a href="https://github.com/siva-sub/Kiku/releases/download/v0.1.8/Kiku-0.1.8-arm64.apk">Download Kiku for Android (.apk)</a></strong> ·
  <a href="https://kiku.here/#how-it-works">Watch the film</a> ·
  <a href="docs/GUIDE.md">User guide</a> ·
  <a href="docs/MODELS.md">Model credits</a>
</p>

<p align="center">
  <a href="https://github.com/siva-sub/Kiku/releases/latest"><img alt="Latest APK release" src="https://img.shields.io/github/v/release/siva-sub/Kiku?label=APK&amp;color=5758ae"></a>
  <a href="https://github.com/siva-sub/Kiku/releases"><img alt="APK downloads" src="https://img.shields.io/github/downloads/siva-sub/Kiku/total?label=downloads&amp;color=386958"></a>
  <a href="https://kiku.here/guides/install/"><img alt="Android 12 or newer, arm64" src="https://img.shields.io/badge/Android-12%2B%20%C2%B7%20arm64-26704f?logo=android&amp;logoColor=white"></a>
  <a href="https://github.com/siva-sub/Kiku/actions/workflows/android-ci.yml"><img alt="Android CI" src="https://github.com/siva-sub/Kiku/actions/workflows/android-ci.yml/badge.svg?branch=main"></a>
  <a href="LICENSE"><img alt="Source: AGPL-3.0" src="https://img.shields.io/badge/source-AGPL--3.0-515b77"></a>
</p>

![Kiku on Android: two people speak at once, a waveform marks the words “The 40-seat tier is the floor”, and personal notes sit above summary versions.](docs/images/meeting.png)

<p align="center">
  Fictional meetings · View full size:
  <a href="docs/images/live.png">Live captions</a> ·
  <a href="docs/images/transcript.png">Timing editor</a> ·
  <a href="docs/images/notes.png">Notes</a> ·
  <a href="docs/images/sessions.png">Sessions</a>
</p>

**Android 12 or newer · arm64.** [Download the APK](https://github.com/siva-sub/Kiku/releases/download/v0.1.8/Kiku-0.1.8-arm64.apk) on your phone and open it. The installer includes all seven local model packs. No account, subscription or second download. [Install guide](https://kiku.here/guides/install/) · [Release notes and checksum](https://github.com/siva-sub/Kiku/releases/tag/v0.1.8)

On first launch, Kiku checks the bundled files on your phone. **Settings → Setup & providers** shows what’s ready.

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

## Why I built Kiku

I wanted to walk into a meeting and focus on the person talking. If I’m still writing down what someone said a minute ago, I’m already missing what they’re saying now.

I also wanted to keep the recording and my notes on my phone. I didn’t want to pay a monthly subscription for a handful of transcription minutes and then have to watch the clock.

The surprise was how well a phone worked for this. It’s already in my pocket. With everyone’s permission, I can set it on the table and listen. Later, if I’m not sure whether someone said *fourteen* or *forty*, I can tap that line and hear it again.

I built [NekoSpeak](https://nekospeak.com/about/) because I wanted to listen to my books without sending the text to a server. I wanted the same privacy for my meetings. [OpenOats](https://github.com/yazinsai/OpenOats) on the Mac gave me the idea for a meeting notebook. I called mine **Kiku** because 聞く (*kiku*) means “to listen” or “to hear” in Japanese.

If Kiku helps you, please [give it a star on GitHub](https://github.com/siva-sub/Kiku). It helps other people find it.

## Models and credits

Kiku’s [native Android speech pipeline](docs/ARCHITECTURE.md) can show a draft while it checks language and speaker changes against the same audio. Even a final line can be wrong. In one [test with two synthetic voices](docs/BENCHMARKS.md), “launch” became “lunch.”

I fine-tuned a 175-million-parameter X-ASR Zipformer on a compute server and published [the Kiku speech teacher on Hugging Face](https://huggingface.co/sivasub987/kiku-asr-teacher-175m). I used it to produce training transcripts for a smaller recogniser. I also tried a converted copy on Android. It made fewer errors on one Singapore English sample and more on another English set. The teacher isn’t in the APK. [How I trained and tested it](https://kiku.here/articles/training-kiku-on-android/)

The Android release uses Scicom for live and final speech recognition, Silero for speech detection, pyannote and WeSpeaker for speaker labels, Qwen for notes, and EmbeddingGemma for search. Thanks to soniqo, Unsloth and prithivMLmods for the mobile conversions. Kiku runs them with sherpa-onnx, ONNX Runtime, LiteRT and llama.cpp.

**[Full model credits, conversions and licences](docs/MODELS.md)** · Model weights have their own terms. Some require approval or restrict commercial use.

---

[Contribute](CONTRIBUTING.md) · [Developer documentation](docs/BUILD.md) · [AGPL-3.0 source licence](LICENSE)
