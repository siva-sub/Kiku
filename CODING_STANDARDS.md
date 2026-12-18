# Coding Standards

Review every change. Detekt and `scripts/check-code-standards.sh` enforce the mechanical rules.
New main sources have a 300-line limit and must not use `!!`. Existing exceptions are capped.

## Code

1. **Type everything.** No `Any`, no unchecked casts.
2. **Comments carry the why.** KDoc states a function's contract. An inline comment states only a reason
   the code can't show.
3. **Follow existing patterns.** A new file reads like its neighbours.
4. **Files are focused.** One responsibility per file.
5. **No dead code.** No commented-out code.
6. **Model claims carry evidence.** A constant that encodes a model's size, latency or quality links to
   the measurement or the model card it came from, with the date it was checked.
7. **Threads are named and bounded.** Anything that touches an audio buffer or an inference session
   documents which thread it runs on and why it is bounded.

## Tests

1. **Test the behavior, not the implementation.** A test's name says what should happen.
2. **Every public function has a test.**
3. **Audio tests use fixtures, not silence.** A test that passes on a zero buffer proves nothing.

## Privacy

1. **Local by default.** Only explicit sharing or a separately approved online provider may send audio
   or text off device. See [ADR-0022](docs/adr/0022-api-providers-are-opt-in-and-off-by-default.md).
2. **No logging of transcript text or audio content** outside a session's own store.
