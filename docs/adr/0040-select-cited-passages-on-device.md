# Ask the small local model to select evidence, not reproduce identifiers

This amends [ADR-0008](0008-suggestions-pass-a-surfacing-gate.md) and
[ADR-0023](0023-query-and-pushback-are-one-contract.md) for grammar-capable local inference. Explicit Ask,
remote chat, platform summarizers and specialized note templates retain their existing protocols.

## Why

A real device run retrieved the correct passage for each of a follow-up, decision and numeric conflict,
yet showed none of them. The short model abstained twice and overran the unconstrained conflict budget.
A second run produced four plausible-looking notes with unrelated transcript IDs in their text and no
task. A valid machine-readable citation alone did not make those notes useful.

## Local automatic cards

- Separate the original trigger from the latest earlier turn. Keep the top reranked independent document
  or a related earlier statement. Exact echoes are not independent support. A cosine score below 0.72
  without lexical or contextual support was too common for unrelated text on the measured encoder.
- The first model call classifies relevance, helpfulness, timeliness and novelty independently as Yes
  or No under GBNF. Use the two endpoints of the existing scale. A challenge needs an additional positive
  contradiction judgement. Missing fields, incomplete calls and an empty passage all veto the card.
- The second call selects a sentence from that passage or abstains. Render the actual words, not a
  reconstruction. An index outside the request is invalid. Keep the same source for the challenge and
  the answer; recall links to a supporting earlier turn. Continue to check grounding, deadline, visibility,
  cooldown and source feedback. Quoted claims remain claims, not verified external facts.
- This favors precision over coverage. Long unpunctuated text, indirect questions, non-English phrasing
  and subtle requirements may lose cards. The model is neither a truth oracle nor a general NLI benchmark.

## Generic local notes

The llama.cpp model ranks momentary source numbers within each transcript chunk. A valid selection
is required before the app restores citations. Include omitted explicit decisions and commitments with
known owners or deadlines within the existing six-line cap. Questions are not decisions. Use unmodified
words apart from whitespace, retain ASR uncertainty, and never guess a named participant from a similar
sound. English promotions are conservative; other languages may remain uncategorized. No hidden turn
enters the prompt. Distinguish this mode with `/extractive` in the engine identifier. An invalid selection
fails that rung. Do not mark a transcript-only recovery as successful generation.
