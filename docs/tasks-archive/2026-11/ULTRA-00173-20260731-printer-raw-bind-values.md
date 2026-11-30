# ULTRA-00173: AqlPrinter / MongoPrinter render RAW bind values, not slumbered ones

> **Status (2026-11-30): DONE.** Gate CLEAN in round 4 (rounds 1-3 not clean; maintainer decisions after round 2); merged into master (4c59c42c); full suite on the branch 20 248 tests, 0 failures.
>
> **Part of:** ULTRA-00254 (Persistence epic)

**Plan:** ULTRA-00169 (redacted and jackson removal)
**Security-critical:** no — debug-only surface. But see "Why it is not zero-risk".

The code fix from "Fix direction" below shipped in commit `1bb495c8`, in BOTH printers —
`karango/core/src/main/kotlin/aql/printer.kt:34` and `monko/core/src/main/kotlin/lang/printer.kt:33`
now slumber before rendering, with the two-stage fallback so a debug helper cannot throw. The full
karango and monko suites stayed green, confirming the "scalars and lists slumber to themselves"
assumption that the fix rested on.

**What did NOT land: the three tests in "Tests to add".** `1bb495c8` touched no karango or monko test
file. So the new behaviour is real but unpinned — a regression would be silent, and the `Redacted`
row in particular is pinning a property that holds only by accident today. That is the remaining
work; it is small, and the blocker recorded in "Why it was not fixed when found" is gone (karango is
quiet again).

## What is wrong

`AqlPrinter.queryVars` holds the value the caller bound — `karango/core/src/main/kotlin/aql/base_expr.kt`
(`p.value(name, value as Any?)`). Slumbering happens later and elsewhere, in
`karango/core/src/main/kotlin/vault/KarangoDriver.kt`. `MongoPrinter` has the same shape.

When the Jackson mapper was replaced with `JsonUtil.toJsonElement()`, both printers acquired a comment
claiming *"Slumber already produced a plain tree; this only turns it into text"*. That is true for
`JsonPrinter` and `InsightsFull`, which both call `codec.slumber` first. It is **false at these two call
sites**. The comment is corrected; the behaviour is not.

## Consequences

`JsonUtil.toJsonElement` ends with `else -> JsonPrimitive(toString())`
(`ultra/slumber/src/commonMain/kotlin/JsonUtil.kt`), so:

| Bound value | Jackson rendered | Now renders |
|---|---|---|
| a data class (`INSERT(entity.aql()) INTO repo`) | `{ "name": "x", "age": 3 }` | the JSON **string** `"Person(name=x, age=3)"` |
| a `Map` with non-String keys | stringified keys | raw `ClassCastException` from the unchecked cast in `JsonUtil` |
| scalars, lists of scalars | unchanged | unchanged |

The last row is why 1898 karango tests and the monko suite stayed green: every printer spec binds
scalars and lists.

## Why it is not zero-risk despite being debug-only

- `printRawQuery` is **public API**, not an internal helper.
- A `ClassCastException` out of a debug printer is a crash where the previous behaviour degraded.
- The raw value bypasses `Redacted<T>`: a `Redacted` bound directly as a query parameter renders via
  `toString()`, which redacts — correct, but **by accident**, not because the printer knows the type.
  Worth a pinning test either way.

## Fix direction

Slumber before rendering, with a safe fallback so a debug helper never throws:

```kotlin
runCatching { codec.slumber(value).toJsonElement() }
    .recoverCatching { value.toJsonElement() }
    .getOrElse { JsonPrimitive(value.toString()) }
```

Scalars and lists slumber to themselves, so existing expectations should not move — but that must be
confirmed against the full karango and monko suites, not assumed.

## Why it was not fixed when found — RESOLVED

Another agent had ~24 uncommitted files under `karango/core/src/main/kotlin/aql/` at the time. Touching
the module would have meant compiling their in-flight work, so a green or red result would have proved
nothing about this change. That work has since been committed and the module is quiet, which is how
`1bb495c8` was able to land the fix.

## Tests to add — THE REMAINING WORK

Still outstanding. Monko has `monko/core/src/test/kotlin/io/peekandpoke/monko/lang/MongoPrinterSpec.kt`
to extend; karango has no printer spec at all, so that one needs creating.

- A structured bind value renders as a JSON object, not a string.
- A `Map` with non-String keys does not throw.
- A `Redacted<String>` bound as a parameter renders as the placeholder — pinning the property that
  currently holds only because `Redacted.toString()` redacts.

## Implementation (2026-11-29, `wt/vault-small`)

The three tests, for BOTH printers, through the public `Result.raw`:

- `karango/core/src/test/kotlin/aql/AqlPrinterSpec.kt` (new): binds through `AqlPrinter().value("p", x)`, the
  real binding path. Cases at `:20` (structured value is a JSON object), `:29` (Map with Int keys does not throw
  and yields valid JSON), `:37` (`Redacted<String>` renders as `Redacted.PLACEHOLDER`, the secret absent).
- `monko/core/src/test/kotlin/io/peekandpoke/monko/lang/MongoPrinterSpec.kt:23` (extended): `MongoPrinter` has no
  `value()` binding, so the cases build `MongoPrinter.Result(query = "@p", vars = ...)` directly.
- KDoc of `render` corrected in `karango/core/src/main/kotlin/aql/printer.kt:26` and
  `monko/core/src/main/kotlin/lang/printer.kt:25`: the `[Redacted]` link did not resolve (now plain code), and the
  text claimed only `toString()` keeps a `Redacted` redacted. Since the fix, Slumber's `RedactedSlumberer` emits the
  placeholder first; `toString()` is the fallback. No code change.

Observed: a `Map<Int, String>` renders as the JSON string `"{1=a, 2=b}"`, i.e. the LAST fallback
(`toString()`): neither the slumbered nor the raw value converts to a tree. The test pins "no throw, valid JSON",
not that string.

### Test evidence

Green from the start against the fixed code, as expected; the RED evidence is the mutants (both printers mutated
together, restored from `cp` backups, `cmp` clean):

| Mutant | Result |
|---|---|
| drop the slumber step (`runCatching { value.toJsonElement() }.getOrElse { toString }`) | RED, both specs, 1 failure each: `expected {name: x, age: 3} but was "AqlPrinterSample(name=x, age=3)"` (Monko: `MongoPrinterSample`) |
| drop the fallbacks (`codec.slumber(value).toJsonElement()` only) | RED, both specs, 1 failure each: `No exception expected, but a ClassCastException was thrown ... Integer cannot be cast to String` |

The `Redacted` case survives both mutants by design: every path yields the placeholder (codec and `toString()`).
It would go RED only if both the codec and `toString()` stopped redacting.

XML counts (`.build-claude/<module>/test-results`): `:karango:core:test` 1680 tests, 0 failures, 0 errors
(`AqlPrinterSpec` 3); `:monko:core:test` 294 tests, 0 failures, 0 errors (`MongoPrinterSpec` 19).

### Changelog text

This track adds tests only. The fix itself shipped in `1bb495c8` (2026-07-31, first released in v0.109.0)
and `CHANGELOG.md` never mentions it, so the coordinator may add it as a late note; otherwise nothing:

```
### Fixes
- karango, monko: `printRawQuery` / `Result.raw` render a structured bind value as a JSON object again (it was
  rendered as the string of its `toString()`), and a bind value that cannot be converted no longer throws (a Map
  with non-String keys threw ClassCastException); it degrades to its `toString()`. A bound `Redacted` renders as
  the placeholder. (ULTRA-00173)
```

## History

- 2026-10-21: numbered ULTRA-00173 (was `docs/tasks/20260731-printer-raw-bind-values.md`).
- 2026-11-29: the maintainer asked to close ULTRA-00254; the three tests are built on `wt/vault-small`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: tests for both printers added and mutation-checked; KDoc of `render` corrected. Review gate next.
- 2026-11-30: merged into master (4c59c42c) with ULTRA-00141/00142/00173 after a full suite on the branch
  (20 248 tests, 0 failures, 4 skipped). CHANGELOG written. Docs changed in the same branch: no DOCS follow-up. DONE.
- 2026-11-30: DONE.
