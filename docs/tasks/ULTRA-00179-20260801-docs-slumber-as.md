# ULTRA-00179: DOCS — `@Slumber.As` and the generated datetime query paths

> **Status (2026-08-01): NOT STARTED.** created 2026-08-01 on passing the `/feature-review` gate for
> ULTRA-00170 (slumber as declared wire shape).
>
> **Part of:** ULTRA-00260 (Docs backlog epic)

**Plan:** none.
**Security-critical:** no.

## Why this exists

The change is **breaking** and moves public API in three places, so applications must edit code:

- `io.peekandpoke.ultra.slumber.Slumber` → `io.peekandpoke.ultra.common.slumber.Slumber`
- `io.peekandpoke.karango.aql.ts` and `io.peekandpoke.monko.lang.ts` are **deleted**; the replacement is
  the generated `io.peekandpoke.ultra.datetime.ts`
- new public types: `Slumber.As`, `MpDateTimeRawData` (was `internal SerializationTuple`)

## Wait for settling before writing

Per CLAUDE.md, docs go against SETTLED code, and the maintainer's own review comes after the gate. The
review already changed the annotation's KDoc twice. **Do not start until the maintainer has looked at it**
— and check ULTRA-00180 (slumber as followups) §3 first, because that decision (whether the
round-trip check becomes public API) changes what there is to document.

## What to write, when it is time

- [x] **The migration** (SUPERSEDED, see Premise check), since every consumer hits it: the import change for `Slumber`, and `.ts` now
      coming from `io.peekandpoke.ultra.datetime`.
- [ ] **What `@Slumber.As` is for** — a custom-coded type declares its wire shape once, instead of each
      consumer mirroring it. One form, `As(KClass)`, scalars included.
- [ ] **That it is descriptive, not generative.** It does not create the codec and nothing derives the
      codec from it. Keeping it true is the type author's job, like the codec itself.
- [ ] **The two limits**, both already on the KDoc — it describes the SLUMBER direction only
      (`Redacted<T>` proves the directions can differ), and replacing a codec via `prependModules`
      silently invalidates every generated path for that type.
- [x] **The datetime query paths**, which is what most readers actually came for: `MpInstant` and friends
      store as `{ts, timezone, human}`, so `entity.createdAt.ts` is the sortable/indexable field. Say
      plainly that `timezone` is a literal `"UTC"` for all but `MpZonedDateTime`, and that `human` is a
      debug rendering with no stable format — filtering on either is a footgun that compiles.

## What NOT to write

Per the docs-vs-skills split: the KSP internals stay out — `getSlumberAsShape`, the blacklist, the
per-module generation, the `AqlPathExpr` typealias equivalence. Those are "what will bite me if I change
this code" and belong in a skill or the task record, not on a docs page.

## Premise check and what was written (2026-12-10, against master)

- The migration: shipped in v0.109.0 (`4902d6bf8`, the annotation move); the docs already import
  `io.peekandpoke.ultra.common.slumber.Slumber` (`slumber/data-classes.astro`, `llms/slumber.md`), and
  `io.peekandpoke.ultra.datetime.ts` is what the repos use. A migration note on a page for a release this old would
  be noise; not written. (No CHANGELOG line for it exists either; history, left alone.)
- The datetime query paths: written. `datetime/types.astro` Serialization gets "Stored shape and database queries"
  (`{ts, timezone, human}` for the four object-shaped types, `MpLocalTime` as milliseconds, `MpTimezone` as its id,
  query on `ts` with the `io.peekandpoke.ultra.datetime.ts` import, `timezone` a literal "UTC" but for
  `MpZonedDateTime`, `human` debug only); `llms/datetime.md` Serialization the same. Matches the KDoc of
  `MpDateTimeRawData` on master.
- `@Slumber.As` (what it is for, descriptive not generative, the two limits): NOT written, still BLOCKED. ULTRA-00180
  §3 (should the round-trip check be public for downstream users) is still open, and this ticket says to wait for it
  and for the maintainer's look. The three boxes stay open.
- `pnpm run build` in `docs-site/`: 119 pages, no errors.

## History

- 2026-10-21: numbered ULTRA-00179 (was `docs/tasks/20260801-docs-slumber-as.md`).
- 2026-11-25: the ULTRA-00356 truth audit (merged 9636ac3a) fixed the false spots this ticket lists where the code is
  settled; the new documentation it asks for is still open.
- 2026-12-10: premise checked; datetime query paths written (page and mirror); `@Slumber.As` part still blocked on ULTRA-00180 §3. Not DONE: the ticket stays open for that part.
