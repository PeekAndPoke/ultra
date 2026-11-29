# ULTRA-00279: Kraft testing: pointer helpers with coordinates, pointer type and buttons, to drive drag and drop

> **Status (2026-11-29): IN PROGRESS.** Built on `wt/kraft-pointer`; the review gate is next. From the ULTRA-00265
> review gate.
>
> **Part of:** ULTRA-00244 (Epic: Kraft testing (TestBed, KQuery and friends))

## Why this exists

Found by the review gate of ULTRA-00265 (round 2, domain charter; out of scope there). `kraft/testing/src/jsMain/kotlin/
kquery_events.kt:161-167`: `pointerDown()`, `pointerMove()` and `pointerUp()` dispatch a plain `Event`, with no
`pointerId`, `pointerType`, `isPrimary`, `button`, `buttons` or `clientX/Y`. `DndManager.startDrag` takes only the
primary button of the primary pointer, so a project spec (Klang's equip grid) that drives a drag through these helpers
gets no drag at all. `DndSpec` and `DropZoneStateSpec` each carry their own `pointer()` helper meanwhile.

## The work

1. `PointerEvent` helpers in kraft:testing: coordinates (default: the element's centre), pointer type and id, `button`
   and `buttons` held from down to up; a `drag(from, to)` that presses, moves past the threshold and releases.
2. Port `DndSpec`'s and `DropZoneStateSpec`'s helpers onto them; docs page `testing.astro` and its mirror.
3. Keyboard modifiers (Klang-Main-Dev, meeting 2026-10-30): `keyDown`/`keyUp`/`dispatchKeyboard` take `ctrlKey`,
   `shiftKey`, `altKey`, `metaKey` (today only `key` and `code`, `kquery_events.kt:30-39`), so a chord spec needs no
   hand-built `KeyboardEvent` (klang `workshop/src/jsTest/kotlin/keys/_key_events.kt`). `getModifierState("AltGraph")`
   through `KeyboardEventInit.modifierAltGraph` if the browsers honour it (UNVERIFIED: try Chrome and Firefox first).

## Decide before implementing

## Decided (maintainer, 2026-11-29)

Asked one at a time, with an example each:

1. **Pointer helpers** ("Yes, as proposed"): `pointerDown` / `pointerMove` / `pointerUp` / `pointerCancel` and the
   enter / leave / over / out ones dispatch a real `PointerEvent` with optional parameters and browser-like defaults:
   `x` / `y` (default: the element's centre, as clientX / clientY), `pointerType = "mouse"`, `pointerId = 1`,
   `isPrimary = true`, `button = 0`; `buttons` is 1 while held, 0 on up and cancel. Existing calls keep compiling.
2. **Drag helper** ("dragTo, as proposed"): `source.dragTo(target)` and `source.dragTo(x, y)`: pointerdown at the
   source's centre, pointermoves in a few steps past DndManager's 4 px threshold to the target's centre, each move and
   the final pointerup dispatched on the element under the pointer (`document.elementFromPoint`), as a browser does;
   it waits for re-renders between steps. (`drag()` stays the HTML5 `drag` event.)
3. **Keyboard modifiers** ("Yes, as proposed"): `keyDown` / `keyUp` / `dispatchKeyboard` take `ctrlKey`, `shiftKey`,
   `altKey`, `metaKey` (default false). AltGraph via `KeyboardEventInit.modifierAltGraph` only if a test shows Chrome
   AND Firefox honour it; otherwise left out and the docs say why.
4. **All event families alike** ("Yes, all families alike"): mouse and pointer helpers take coordinates (default:
   centre), `button`, and the four modifier flags; keyboard takes the modifiers. `click(...)` with options dispatches
   a `MouseEvent` "click" instead of `HTMLElement.click()`. Examples: `row.click(ctrlKey = true)`,
   `card.dragTo(column, altKey = true)`.

## Acceptance

- [x] DndSpec and DropZoneStateSpec drive their drags through the new helpers (their private `pointer()` helpers go).
- [x] Each helper family is pinned by tests (event type, coordinates, buttons, modifiers), RED first. kraft/testing
  has no test source set: the tests live with Kraft's other tests in kraft/core-tests (`KQueryEventsSpec`).
- [x] `click()` without arguments behaves exactly as before (activation of checkboxes, links, submit buttons).
- [x] Docs page `testing.astro` and its LLM mirror.
- [ ] CHANGELOG (New) by the coordinator (text below).

## Implementation notes

All in `kraft/testing/src/jsMain/kotlin/kquery_events.kt`:

- `mouseInit` (:34) builds the init of every mouse and pointer event: `clientX` / `clientY` (default: the element's
  `getBoundingClientRect()` centre), `button`, `buttons`, the four modifiers, `composed = true`, `view = window`.
  `x` / `y` are `Number?`, so `x = 10` and `x = 10.5` both compile. Chrome and Firefox keep fractions on a
  PointerEvent and truncate them on a MouseEvent (probe below).
- `dispatchMouse` (:69) gained `cancelable`, `x`, `y`, `button`, `buttons` and the modifiers after its old
  parameters; `dispatchPointer` (:89) is new and dispatches a real `PointerEvent`; `dispatchKeyboard` (:115) gained
  `cancelable`, the modifiers and `altGraphKey` (`modifierAltGraph`). Existing positional calls keep compiling.
- `held(button)` (:25): the `buttons` bit of a held button (0 to 1, 1 to 4, 2 to 2). The default of `buttons` is
  `held(button)` on pointerdown / pointermove / mousedown / mousemove and 0 on every other helper, so the decided
  "1 while held" holds for `button = 0`, and a right press reports 2 as a browser does.
- Bubbles / cancelable as the browser: down, up, move, over, out, click, dblclick, contextmenu bubble and are
  cancelable; pointercancel bubbles and is not cancelable; enter and leave do neither; keydown / keyup via
  `keyDown` / `keyUp` are now cancelable (they were not).
- `click()` (:145) is unchanged and still calls `HTMLElement.click()`; the overload `click(x, y, button, ...)` (:154)
  dispatches a `MouseEvent` "click". Kotlin picks the overload without defaults for `click()`.
- `dragTo(target)` (:520) and `dragTo(x, y)` (:553): pointerdown on the source at its centre, then the moves of
  `dragPath` (:611): one 5 px towards the end (`DRAG_START_DISTANCE`, :515, past the 4 px default of
  `DndManager.startDrag`; to the right for a drag onto its own spot), then `steps` (default 5) even steps, leaving
  out those still within 5 px; then pointerup at the end. Moves and the release go to `document.elementFromPoint`
  (`underPointer`, :604). After every event it awaits an animation frame (:591), the TestBed's own settle
  (`awaitAnimationFrame` in `TestBed.kt:22`, now `internal`); Preact redraws in a microtask, so one frame covers it.
  Pointer events only: no mouse compatibility events, no click. `dragTo` takes `steps`, `pointerType`,
  `pointerId`, `button` and the four modifiers; the source is the query's first element, an empty source or
  target fails.
- Not changed: `wheel()` (still a plain `Event`; a `WheelEvent` wants deltas, which no decision covers), the touch
  helpers, `contextMenu()`'s default `button = 0` (the decided default; a browser's contextmenu has 2).
- Choices the decisions left open, for the gate to confirm: `buttons` from `held(button)` rather than a fixed 1;
  `buttons = 0` by default on the enter / leave / over / out helpers (no press implied); browser-like `cancelable`
  (mouse helpers and `keyDown` / `keyUp` were not cancelable before); `composed` and `view` set; the name
  `altGraphKey`; `dragTo`'s `steps` parameter and its 5 px first move; `contextMenu()` keeps `button = 0`.
- `DndSpec` (kraft/core-tests): `pointer()` is gone; `at(x, y)` (:454) returns the element under the pointer as a
  KQuery, `down` / `move` / `up` (:457) use `pointerDown` / `pointerMove` / `pointerUp`; every other call uses the
  helpers with `x`, `y`, `pointerId`, `pointerType`, `button`, `buttons`, `isPrimary`. Through `dragTo`: "every app
  has drag and drop" (:498), "a drag onto a zone: start, enter, drop, stop in order" (:516) and Klang's equip grid
  (:765-782; its fixed `delay(20)` between drags is gone, and the drag of slot 0 onto itself now exercises the
  within-threshold path). `DropZoneStateSpec` (kraft/semanticui): `pointer()` gone, same `at()`.

### AltGraph probe (2026-11-29)

A plain HTML page under headless Chrome 158 and headless Firefox 159 (`/snap/bin/firefox`; the build has no Firefox
launcher), not committed: `new KeyboardEvent('keydown', {modifierAltGraph: true}).getModifierState('AltGraph')` is
`true` in both; also on `MouseEvent` and `PointerEvent`. `{ctrlKey: true}` gives `getModifierState('Control')` true;
`{modifierControl: true}` gives false in both. `clientX: 10.5` reads 10.5 on a PointerEvent and 10 on a MouseEvent in
both. So AltGraph is in, as `altGraphKey` on the keyboard helpers (decision 3). Mouse and pointer helpers keep the
four flags of decision 4; AltGraph there would work too, if wanted.

## Test evidence

New spec `kraft/core-tests/src/jsTest/kotlin/KQueryEventsSpec.kt` (13 tests): pointer defaults and parameters
(each modifier on its own), mouse defaults and parameters, `click()` through `HTMLElement.click()` (an instance
override counts the calls; the options overload does not call it), activation of `click()` (checkbox toggles, link
followed: `location.hash`, submit button submits) and of `click(...)` (checkbox, submit), keyboard key / code /
each modifier / AltGraph / `getModifierState`, `dragTo` path (down at the centre, first move past 4 px, at least 3
moves, last move and up at the target's centre, each event's target is `elementFromPoint` at its coordinates),
`dragTo(x, y)`, a drag within the threshold, pointer / button / modifiers on every event of a drag, and the wait
for re-renders (a press renders an overlay; every move and the release must reach it).

**RED first.** The new signatures with the old bodies (mouse: `MouseEvent` with bubbles only; pointer: a plain
`Event`; keyboard: key and code only; `click(...)` through `HTMLElement.click()`; `dragTo` built on those):
`:kraft:core-tests:jsTest` 607 tests, 51 failures (KQueryEventsSpec 10 of 13, DndSpec 41 of 56), `:kraft:semanticui`
31 tests, 1 failure (DropZoneStateSpec). Reasons: "expected PointerEvent ... but was pointerdown Event bubbles",
"expected (215, 105) but was (null, null)", `click(shiftKey = true)` "expected 1 but was 2" calls of
`HTMLElement.click()`, the equip grid "expected [blue, red] but was [red, blue]" (no drag), DropZoneStateSpec
"expected [counter, secondary] but was [counter]". The three that passed: both activation tests (behaviour that must
not change) and the re-render test (the stub `dragTo` awaited frames too; mutant M5 shows it RED).

**Mutants** (each from a `cp` backup in the scratchpad, restored and checked with `cmp`, `:kraft:core-tests:jsTest`):

| Mutant | Failures (of 607) | Killed by |
|---|---|---|
| M1 `buttons` always 0 | 44 | KQueryEventsSpec 6 (pointer, mouse, dragTo), DndSpec 38 |
| M2 coordinates dropped | 47 | KQueryEventsSpec 7, DndSpec 40 |
| M3a `metaKey` not passed (mouse / pointer) | 3 | pointer parameters, mouse parameters, dragTo modifiers |
| M3b `altKey` not passed (keyboard) | 1 | keyboard |
| M3c `dragTo(target)` drops `shiftKey` | 1 | dragTo modifiers |
| M3d `modifierAltGraph` not passed | 1 | keyboard |
| M4 `dragTo` first move 3 px (below the threshold) | 2 | dragTo path, dragTo within the threshold |
| M5 `dragTo` does not wait for re-renders | 2 | dragTo re-render, DndSpec equip grid |
| M6 moves and release on the source, not under the pointer | 3 | dragTo path, dragTo(x, y), dragTo re-render |
| M7 `click()` without arguments through the `MouseEvent` path | 1 | the `HTMLElement.click()` pin |
| M8 `pointerType` not passed | 11 | KQueryEventsSpec 4, DndSpec 7 |
| M9 `held()` gives 1 for every button | 3 | pointer parameters, mouse parameters, dragTo modifiers |

M6 kills no DndSpec test: `DndManager` listens on the window in the capture phase, so the target of a move does not
matter to it; KQueryEventsSpec pins it. M7 kills only the pin, not the activation tests: a dispatched `MouseEvent`
"click" activates a checkbox, a link and a submit button just as `HTMLElement.click()` does (both pass), so the
activation tests guard the behaviour and the pin guards the decided implementation.

Per-module counts (from the XML, `.build-claude/<module>/test-results/jsBrowserTest/`), final code:

| Module (`jsTest`) | tests | failures | errors | skipped |
|---|---|---|---|---|
| kraft/core-tests (KQueryEventsSpec 13, DndSpec 56) | 607 | 0 | 0 | 0 |
| kraft/semanticui (DropZoneStateSpec 1) | 31 | 0 | 0 | 0 |
| kraft/addons/avatars | 4 | 0 | 0 | 0 |
| kraft/addons/browserdetect | 3 | 0 | 0 | 0 |
| kraft/addons/chartjs | 20 | 0 | 0 | 0 |
| kraft/addons/jwtdecode | 3 | 0 | 0 | 0 |
| kraft/addons/marked | 3 | 0 | 0 | 0 |
| kraft/addons/pdfjs | 10 | 0 | 0 | 0 |
| kraft/addons/pixijs | 21 | 0 | 0 | 0 |
| kraft/addons/prismjs | 10 | 0 | 0 | 0 |
| kraft/addons/signaturepad | 4 | 0 | 0 | 0 |
| kraft/addons/threejs | 24 | 0 | 0 | 1 (`.config(enabled = false)`, existing) |
| kraft/addons/visnetwork | 4 | 0 | 0 | 0 |
| funktor/auth | 37 | 0 | 0 | 0 |
| funktor/inspect | 19 | 0 | 0 | 0 |

These are all the modules whose build uses `:kraft:testing` (grep of `build.gradle.kts`); their test compiles are the
source-compatibility check for existing callers. Command: `console/wt-gradle.sh <each module>:jsTest --continue`.

Docs: `docs-site/src/pages/ultra/kraft/testing.astro` (event simulation: "Coordinates, buttons and modifiers",
"Dragging with dragTo") and the testing section of `docs-site/src/data/llms/kraft.md`. `pnpm install
--frozen-lockfile` and `pnpm astro build`: complete, no errors; the built page and mirror carry the new sections.

## Changelog text

New:

- `kraft/testing`: pointer helpers (`pointerDown`, `pointerMove`, `pointerUp`, `pointerCancel`, enter / leave / over /
  out) dispatch a real `PointerEvent` with `x` / `y` (default: the element's centre), `pointerType`, `pointerId`,
  `isPrimary`, `button` and `buttons`; mouse helpers take `x` / `y`, `button`, `buttons`; both take `ctrlKey`,
  `shiftKey`, `altKey`, `metaKey`. `click(...)` with arguments dispatches a `MouseEvent`; `click()` stays
  `HTMLElement.click()` (ULTRA-00279).
- `kraft/testing`: `dragTo(target)` and `dragTo(x, y)` drive a pointer drag such as a `DndManager` one, on the element
  under the pointer and waiting for re-renders (ULTRA-00279).
- `kraft/testing`: `keyDown`, `keyUp` and `dispatchKeyboard` take `ctrlKey`, `shiftKey`, `altKey`, `metaKey` and
  `altGraphKey` (ULTRA-00279).

## History

- 2026-10-30: created from the ULTRA-00265 review, round 2.
- 2026-10-30: keyboard modifiers added (Work 3), Klang-Main-Dev's request.
- 2026-10-31: Klang's KLANG-00325 step 4 waits for Work 3 (Klang-Main-Dev).
- 2026-11-29: the four design questions decided by the maintainer; built on `wt/kraft-pointer`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: implemented on `wt/kraft-pointer` (helpers, `dragTo`, keyboard modifiers and AltGraph, specs ported,
  docs); tests RED first, mutants killed; IN PROGRESS, review gate next.
