# ULTRA-00397: DOCS: Slumber strict reading, errors, numbers, dates, polymorphism; REST error answers; CSRF secret idiom

> **Status (2026-12-11): DESIGNED.** DOCS follow-up of ULTRA-00340 F1 to F8, ULTRA-00383 and ULTRA-00384, merged
> `923aaed24`, and the fix forward merged `0ce76aa70`.
>
> **Part of:** ULTRA-00340 (Plan: Slumber deep review (correctness, performance, bugfixes, missing features))

## Why this exists

The Slumber deep review changed what every app sees: reading is strict, errors are one line with properties, number
and date conversions are lossless, polymorphic hierarchies are checked when the codec is built, and the REST codec
answers fixed words. The CHANGELOG "Unreleased" section lists it all; the docs pages and the LLM mirrors do not yet.

## Decide before implementing

Nothing. Out of scope until settled, as they may change again: the cache removal (ULTRA-00381 deletes
`withSlumberCache` and `SlumberCache`), `Stored` nullability (ULTRA-00382), REST input limits (ULTRA-00381), Slumber
QUESTIONs 2, 5, 6, 7 and the two pooled questions (discriminator path in the 400, the `Redacted` constructor case).

## The work

Pages `docs-site/src/pages/ultra/slumber*` and `funktor/*`, mirrors `docs-site/src/data/llms/*.md`, moving together.
Compact beats comprehensive. Source of truth: the CHANGELOG "Unreleased" lines tagged ULTRA-00340, ULTRA-00383,
ULTRA-00384, ULTRA-00387.

1. Slumber strict reading: a present value that cannot be read is an `AwakerException`, also under a nullable type or
   a default; only null or an absent key gives null or the default. Example of the config Boolean `"TRUE"`.
2. Errors: `Cannot read <path>: <reason>`, the `path`, `expectedType`, `reason` properties, `SlumberException` is a
   `RuntimeException`, `maxDepth`, the two markers `constructorFailure` and `unknownDiscriminator`.
3. Numbers: lossless integer conversion, Double/Float rules (the three non-finite texts), beyond-Long integers.
4. Dates: the `ts` range and whole-number rule with the AQL and Mongo queries to find old documents, local types read
   in UTC, `MpTimezone` ids.
5. Polymorphism: what is refused when the codec is built and on write; the discriminator written first (MongoDB
   equality filters on embedded values).
6. Map keys as JSON object keys.
7. `ultra/common` `Redacted` kotlinx serializer: the placeholder refused on every format, the wrapper decoder limits.
8. funktor-rest error answers: a body refused by Slumber is a 400 with fixed words and the simple type name; a
   constructor `require` is a 400 with fixed words; a constructor bug of any other kind is a 500, answered as its own
   type by the status pages. Tell app authors to validate with `require`, as a parsing failure in a constructor
   (`LocalDate.parse`, `first()`) is a 500.
9. CSRF secret: `docs-site/src/data/llms/funktor.md:52-54` and `docs-site/src/pages/ultra/funktor/core.astro:144-154`
   still recommend the bare `csrfSecret = ${?CSRF_SECRET}` and say an incomplete block falls back to the default.
   Both are false under strict loading: use the override idiom (`csrfSecret = "CHANGE_ME"` then
   `csrfSecret = ${?CSRF_SECRET}`) or `${CSRF_SECRET}`; an incomplete block fails at load.

## Acceptance

- Each item above is on a page and in its mirror, checked against the code on master.
- `docs-site` builds (`pnpm`).
- No statement about the out-of-scope items.

## History

- 2026-12-11: created at the merge of ULTRA-00340's fix forward.
