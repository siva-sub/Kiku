# Domain docs

Single-context repository:

- [`CONTEXT.md`](../../CONTEXT.md) — the domain language. Read it before naming anything.
- [`docs/adr/`](../adr) — why the architecture is what it is. An ADR is part of a change that contradicts it.
- [`docs/research/`](../research) — the measurements. Every number a deliverable claims traces here.
- [`docs/design/`](../design) — the visual system and the component inventory, with provenance.
- [`docs/features/openoats-parity.md`](../features/openoats-parity.md) — the feature map against the
  reference app.

## Rules

1. **A new term goes in `CONTEXT.md` first**, with the "Avoid:" alternatives, before it appears in code.
2. **A reversed decision gets a new ADR** that names the one it supersedes. Do not edit history away.
3. **A model claim carries its source and the date it was checked** (`CODING_STANDARDS.md` rule 6).
4. **Do not compare benchmark numbers across sources.** Two organisations score the same reference model
   differently; see the warning at the top of `docs/research/on-device-models.md`.
