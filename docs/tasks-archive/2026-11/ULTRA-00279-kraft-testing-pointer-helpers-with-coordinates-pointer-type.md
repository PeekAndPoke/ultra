# ULTRA-00279: Kraft testing: pointer helpers with coordinates, pointer type and buttons, to drive drag and drop

> **Status (2026-11-29): DONE.** Gate PASS in round 2; merged into master (6ddb5b63); full suite on the branch 20 129 tests, 0 failures; CHANGELOG 7acbfb30. the ULTRA-00265 review gate.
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

### Revision (maintainer, 2026-11-29, from review round 1)

Decided verbatim, as the coordinator relayed them:

A. Pointer capture: "Model capture". During dragTo, record setPointerCapture calls (e.g. wrap
   Element.prototype.setPointerCapture / releasePointerCapture for the duration of dragTo, restoring them in a
   finally), and treat pointerType "touch" as implicitly captured by the pressed element (Pointer Events: direct
   manipulation behaves as if setPointerCapture was called before the pointerdown listeners run). Send moves and the
   release to the capturing element; fall back to the element under the pointer when nothing captured. KDoc and docs
   say what is modelled (and, if a gap remains, e.g. got/lostpointercapture events, say so). Tests: a drop zone with
   an onPointerUp on itself does NOT get the release when the source captured (DndManager case); a slider that
   captures gets moves after the pointer leaves its box; touch without explicit capture sends to the pressed element;
   RED first; mutants (capture ignored; touch not captured).
B. Bare mouseMove() and pointerMove() (and the hover-like helpers) default to buttons = 0 ("Hover = no button"); only
   pointerDown and dragTo's moves hold the button. Pass buttons explicitly for a held move.
C. pointermove and pointerover/out/enter/leave default to button = -1 ("Yes, -1 like browsers"), dragTo's moves too;
   pointerdown / pointerup / pointercancel keep 0; mouse events keep 0. Adjust KQueryEventsSpec ~:444 accordingly.

## Acceptance

- [x] DndSpec and DropZoneStateSpec drive their drags through the new helpers (their private `pointer()` helpers go).
- [x] Each helper family is pinned by tests (event type, coordinates, buttons, modifiers), RED first. kraft/testing
  has no test source set: the tests live with Kraft's other tests in kraft/core-tests (`KQueryEventsSpec`).
- [x] `click()` without arguments behaves exactly as before (activation of checkboxes, links, submit buttons).
- [x] Docs page `testing.astro` and its LLM mirror.
- [ ] CHANGELOG (New) by the coordinator (text below).

## Implementation notes

All in `kraft/testing/src/jsMain/kotlin/kquery_events.kt` (line numbers after review round 2):

- `mouseInit` (:41) builds the init of every mouse and pointer event: `clientX` / `clientY` (default: the element's
  `getBoundingClientRect()` centre), `button`, `buttons`, the four modifiers, `view = window`, `composed` = bubbles
  (:58; enter / leave are not composed), `detail` 1 on click / mousedown / mouseup and 2 on dblclick (:60). `x` / `y`
  are `Number?`, so `x = 10` and `x = 10.5` both compile. Chrome and Firefox keep fractions on a PointerEvent and
  truncate them on a MouseEvent (probe below).
- `dispatchMouse` (:82) gained `cancelable`, `x`, `y`, `button`, `buttons` and the modifiers after its old
  parameters; `dispatchPointer` (:102) is new and dispatches a real `PointerEvent`, `pressure` 0.5 while a button is
  held and 0 otherwise (:124); `dispatchKeyboard` (:130) gained `cancelable`, the modifiers and `altGraphKey`
  (`modifierAltGraph`), composed = bubbles (:143). Existing positional calls keep compiling.
- Defaults (decisions B and C): `buttons` is `held(button)` (:29, the bit of a held button: 0 to 1, 1 to 4, 2 to 2)
  on `pointerDown` and `mouseDown` only, 0 on every other helper, so a bare `pointerMove()` / `mouseMove()` is a
  hover; `button` is -1 on `pointerMove` (:426) and pointer enter / leave / over / out, 0 on pointer down / up /
  cancel and on all mouse helpers.
- Bubbles / cancelable as the browser: down, up, move, over, out, click, dblclick, contextmenu bubble and are
  cancelable; pointercancel bubbles and is not cancelable; enter and leave do neither; keydown / keyup via
  `keyDown` / `keyUp` are now cancelable (they were not).
- `click()` (:160) is unchanged and still calls `HTMLElement.click()`; the overload `click(x, y, button, ...)` (:169)
  dispatches a `MouseEvent` "click". Kotlin picks the overload without defaults for `click()`.
- `dragTo(target)` (:538) and `dragTo(x, y)` (:569) run `pointerDrag` (:583):
  - the source and the target must be in the document and rendered (`centre`, :664, fails on an empty box), and
    the source's centre and the end in the viewport (`requireInViewport`, :680), all checked before any event; the
    re-measured end is checked again after the first move, and a failure from then on is answered with a
    `pointercancel` (buttons 0, not cancelable) to the capture target or the element under the last point before
    it is rethrown (:653), so no `DndManager` drag stays behind;
  - the press goes to the element under the source's centre when it lies inside the source (a text field), else to
    the source (:631), so `DndManager`'s form-field guard acts as in a browser;
  - a first move of 5 px towards the end (`DRAG_START_DISTANCE`, :532, past the 4 px default of
    `DndManager.startDrag`; to the right for a drag onto its own spot) (:642); then the end is measured again
    (:645; `dragTo(target)` re-reads the target's centre) and `steps` (default 5) even moves go on to it; the
    pointerup at the end. Moves have `button` -1 and the held `buttons`; the press and release `button`;
  - pointer capture (decision A): `PointerCapture` (:694) keeps one registry of the running drags by pointer id; the
    wrappers of `Element.prototype.setPointerCapture`, `releasePointerCapture` and `hasPointerCapture` are installed
    with the first running drag (:705, :713) and the browser's functions put back with the last (:780, :734), so
    overlapping drags end in any order; other pointer ids reach the browser. A touch is captured by the pressed
    element before its listeners run (:632). A `MutationObserver` (childList, subtree; :746, :769) ends the capture
    when the capturing element or an ancestor is removed, also when it is moved within the page (a removal first),
    as in a browser; the getter takes pending records first, so a removal in the handler of the previous event
    counts; the observer is disconnected in `close()`. Moves and the release go to the capturing element, else to
    `document.elementFromPoint` (`underPointer`, :676). Not modelled: `gotpointercapture` / `lostpointercapture`, the spec's "pending" capture
    (taking effect at the next event; here at once, which is the same for a drag whose next event is a move), mouse
    compatibility events and the click after the release;
  - after every event it awaits an animation frame (:619), the TestBed's own settle (`awaitAnimationFrame` in
    `TestBed.kt:22`, now `internal`); Preact redraws in a microtask, so one frame covers it. Line numbers in this
    bullet list are after review round 2: `pointerDrag` :583, press :631, first move :642, re-measure :645, pointerup
    :652, moves :626.
- Not changed: `wheel()` (still a plain `Event`; a `WheelEvent` wants deltas, which no decision covers), the touch
  helpers, `contextMenu()`'s default `button = 0` (the decided default; a browser's contextmenu has 2).
- Choices left to the gate (not covered by decisions A to C): `buttons` from `held(button)` rather than a fixed 1;
  browser-like `cancelable` (mouse helpers and `keyDown` / `keyUp` were not cancelable before); `view` set; the name
  `altGraphKey`; `dragTo`'s `steps` parameter and its 5 px first move; `contextMenu()` keeps `button = 0`; the
  viewport check also covers the source's centre.
- `DndSpec` (kraft/core-tests): `pointer()` is gone; `at(x, y)` (:454) returns the element under the pointer as a
  KQuery, `down` / `move` / `up` use `pointerDown` / `pointerMove` / `pointerUp`, `move` with `buttons = 1` (:461,
  decision B); every other call uses the helpers with `x`, `y`, `pointerId`, `pointerType`, `button`, `buttons`,
  `isPrimary`. Through `dragTo`: "every app has drag and drop" (:499), "a drag onto a zone: start, enter, drop, stop
  in order" (:517) and Klang's equip grid (:769-783; its fixed `delay(20)` between drags is gone). `DropZoneStateSpec` (kraft/semanticui): `pointer()` gone,
  same `at()`, moves with `buttons = 1`.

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

## Review round 1 (2026-11-29): NOT CLEAN

Domain charter CLEAN; implementation charter one MAJOR (a maintainer decision) and MINORs from both reviewers. All
fixed on `wt/kraft-pointer`; the loop goes on to round 2.

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 1 | MAJOR | `kquery_events.kt` dragTo (was :594-604) | dragTo ignores pointer capture: a captured drag's moves and release went to the element under the pointer | fix (maintainer decision A, B, C) | `PointerCapture` (:667) wraps the capture functions for the drag and restores them; touch implicitly captured (:619); moves / release to the capturing element (:614, :639). B: bare moves are hovers; C: `button` -1 on moves and hovers |
| 1 | MINOR | `kquery_events.kt` (was :594) | the press always went to the source, so `DndManager`'s form-field guard never acted | fix | press on `elementFromPoint` at the centre when inside the source (:618); test "a text field at the source's centre does not start a drag" |
| 1 | MINOR | `kquery_events.kt` (was :531) | `dragTo(target)` measured the target once, before the press | fix | end re-measured after the first threshold move (:632); test "a list that hides the dragged row drops on the intended row" (was `a onto d`, now `a onto c`) |
| 1 | MINOR | `kquery_events.kt` `mouseInit` | fidelity: composed on enter / leave, no `detail`, no `pressure` | fix | composed = bubbles (:54, :139), `detail` (:56), `pressure` (:120); pinned in the default tests |
| 1 | MINOR | `kquery_events.kt` dragTo KDoc (was :549) | the move count in the KDoc was wrong | fix | KDoc now: a first move past the threshold, then `steps` moves on (exactly `steps` since the re-measure, no filtering) |
| 1 | MINOR | `kquery_events.kt` (was :604-605) | an end outside the viewport silently hit the document element | fix (fail, not scroll) | `requireInViewport` fails, naming the point and the viewport, before any event for the source's centre and the first measured end. CORRECTED in round 2: the reason said "before any event" also for the re-measured end, which is checked after the pointerdown and the first move; that case now cancels the drag (round 2, MINOR 3). Test "fails naming the point, before any event" covers the first measure only |
| 1 | MINOR | `testing.astro`, `llms/kraft.md` | "Events fire on all matched elements" is not true for dragTo | fix | page and mirror: dragTo drags the first matched element |
| 1 | MINOR | ticket, Changelog text | no "Changed" entry for what existing callers see | fix | "Changed" block below |
| 1 | MINOR | docs | `click(...)` / `contextMenu()` send a `MouseEvent` while Chrome sends `PointerEvent` | fix | one line in the page's Aside and the mirror. Verified: headless Chrome 158, `button.click()` gives a `PointerEvent` (pointerType "", pointerId -1) |

Verification of the MAJOR before the fix: the RED run below shows it (a zone's own `onPointerUp` got the release of a
drag whose source captured; a capturing slider's moves outside its box went to `HTML`).

**Tests first, RED** (round-1 tests against the round-0 code `2e65da36`): `:kraft:core-tests:jsTest` 613 tests, 12
failures, all in KQueryEventsSpec (19 tests); DndSpec 56 and DropZoneStateSpec 1 green. Reasons:
`["zone:drop card", "zone:pointerup"]` for `["zone:drop card", "source:pointerup"]`; slider and touch targets
`[slider, HTML]` / `[source, HTML]`; the press on `source` instead of `name`; `a onto d` for `a onto c`; "Expected
exception IllegalStateException but no exception was thrown"; the default / parameter tests on `button -1`,
`buttons 0`, `pressure`, `composed`, `detail`. A 20th test ("puts the browser's capture functions back, also when
the drag fails") came with the fix; it passes trivially on code without the wrapper, and mutant R13 shows it RED.

**Mutants round 1** (`cp` backup in my scratchpad, restored and `cmp`-checked; `:kraft:core-tests:jsTest`, 614 tests):

| Mutant | Failures | Killed by |
|---|---|---|
| R1 capture ignored (moves / release under the pointer) | 3 | DndManager release, slider, touch |
| R2 touch not captured | 1 | touch |
| R3 `releasePointerCapture` ignored | 1 | touch (second half: release on press) |
| R4 press always on the source | 1 | text field at the centre |
| R5 no re-measure of the end | 2 | hiding list; capture functions restored (its midway failure needs the re-measure) |
| R6 no viewport check | 2 | outside the viewport; capture functions restored |
| R7 `composed` always true | 2 | pointer defaults, mouse defaults (enter / leave) |
| R8 `detail` always 0 | 2 | mouse defaults, mouse parameters |
| R9 `pressure` always 0 | 4 | pointer defaults and parameters, dragTo path and modifiers |
| R10 `pointerMove` default `button` 0 | 2 | pointer defaults and parameters |
| R11 `pointerMove` default `buttons = held(button)` | 0 | survived: equivalent, `held(-1)` is 0 under decision C; replaced by R11b / R11c |
| R11b `pointerMove` default `buttons` 1 | 1 | pointer defaults |
| R11c `mouseMove` default `buttons = held(button)` | 1 | mouse defaults |
| R12 dragTo moves with `button` instead of -1 | 2 | dragTo path, dragTo modifiers |
| R13 capture functions not restored | 1 | capture functions restored |

No mutant fails a DndSpec test: `DndManager` listens on the window in the capture phase and hit-tests with
`elementsFromPoint`, so the target of a move or release does not matter to it; KQueryEventsSpec pins them.

Per-module counts after round 1 (XML, `.build-claude/<module>/test-results/jsBrowserTest/`):

| Module (`jsTest`) | tests | failures | errors | skipped |
|---|---|---|---|---|
| kraft/core-tests (KQueryEventsSpec 20, DndSpec 56) | 614 | 0 | 0 | 0 |
| kraft/semanticui (DropZoneStateSpec 1) | 31 | 0 | 0 | 0 |
| kraft/addons: avatars 4, browserdetect 3, chartjs 20, jwtdecode 3, marked 3, pdfjs 10, pixijs 21, prismjs 10, signaturepad 4, threejs 24, visnetwork 4 | 106 | 0 | 0 | 1 (threejs, existing) |
| funktor/auth | 37 | 0 | 0 | 0 |
| funktor/inspect | 19 | 0 | 0 | 0 |

Docs after round 1: page and mirror updated together; `pnpm install --frozen-lockfile` and `pnpm astro build` complete,
no errors; the built page and mirror carry the new text.

## Review round 2 (2026-11-29): CLEAN

0 CRITICAL, 0 MAJOR; five MINORs, all fixed on `wt/kraft-pointer` (line numbers after the fix).

| Round | Sev | `path:line` | Claim | Disposition | Reason |
|---|---|---|---|---|---|
| 2 | MINOR | `kquery_events.kt` `PointerCapture` (was :672-696) | each drag saved and restored the prototype blindly: overlapping drags ending in start order left a dead drag's wrappers on `Element.prototype` | fix | one registry of running drags by pointer id; wrappers installed with the first (:705, :713), originals back with the last (:780, :734). Test "overlapping drags of two pointers ...": touch id 1 (1 step) and pen id 2 (8 steps) launched together, the first ends first; each pointer's events reach its own element, the pen's `hasPointerCapture` is true on all 9 moves, and the three functions are the originals afterwards |
| 2 | MINOR | `kquery_events.kt` (was :669-670) | a capturing element removed and put back kept the capture | fix (MutationObserver) | chosen over "not modelled" because it is small and exact: childList + subtree on the document, cleared when the element or an ancestor is in `removedNodes` (a move by `appendChild` removes first), pending records taken in the getter, disconnected in `close()` (:746, :769). Test "a capturing element taken out of the document loses the capture for good, also when it is put back" |
| 2 | MINOR | `kquery_events.kt` (was :632), KDoc, `testing.astro`, `kraft.md`, round-1 ledger | "fails before any event" was wrong for the re-measured end, and a midway failure left a live `DndManager` drag | fix | a `catch` sends `pointercancel` (buttons 0, not cancelable) to the capture target or the element under the last point, then rethrows (:653); KDoc, page and mirror now say "fails before any event if the source or the end lies outside the viewport ...; if the end leaves it once the drag has started, the drag is cancelled". The round-1 row's reason is corrected: it claimed "before any event" for the re-measured end too, which is checked after the pointerdown and the first move. Test "a drag whose end leaves the viewport midway is cancelled": the last event is a pointercancel to the source and `dnd.current` is null |
| 2 | MINOR | `kquery_events.kt` `centre` (was :547, :587, :646-647) | a detached or `display: none` element has an empty box at (0, 0), which passed the viewport check | fix | `centre` fails for an element not connected or with an empty box (:664-668): "dragTo: the target (the source) is no longer in the document or not rendered; query it again". Test with a stale target after a keyed re-render (`key = "target-<generation>"`) and a `display: none` source: both fail before any event |
| 2 | MINOR | ticket notes (was :125-126) | stale clause about slot 0 onto itself exercising the within-threshold path | fix | dropped (since round 1 the first move always goes 5 px out, so no path is "within the threshold") |

Also new: a second drag of a pointer id already dragging fails at once (`PointerCapture.open`), as no browser
reports one pointer twice.

**Tests first, RED** (round-2 tests against the round-1 code `abebdaf3`): `:kraft:core-tests:jsTest` 618 tests, 4
failures, exactly the four new tests: the overlap test (capture functions not the originals afterwards), the removal
test (moves after the re-append still on the source), the midway test ("expected pointercancel ... but was
pointermove ... buttons 1": no cancel), the stale test ("Expected exception IllegalStateException but no exception was
thrown"). The overlap test was strengthened afterwards (pen with `setPointerCapture` and `hasPointerCapture` on every
move) because mutant S1b survived the first version; its RED reason on the round-1 code stays the restore.

**Mutants round 2** (`cp` backup in my scratchpad, restored and `cmp`-checked; `:kraft:core-tests:jsTest`, 618 tests):

| Mutant | Failures | Killed by |
|---|---|---|
| S1 wrappers installed on every open | 1 | overlap |
| S1b originals put back on every close | 0, then 1 | survived the first overlap test (the pen's capture was recorded before the first drag ended); killed after `hasPointerCapture` was pinned on every move |
| S2 removal ignored while the element is back in the page | 1 | removal |
| S3 no pointercancel on a midway failure | 1 | midway |
| S4 no detached / empty-box check | 1 | stale target / hidden source |
| S5 the pointercancel cancelable | 1 | midway |

None fails a DndSpec test (as in round 1: `DndManager` listens on the window).

Counts after round 2 (XML), the kraft modules and every module using kraft:testing:

| Module (`jsTest`) | tests | failures | errors | skipped |
|---|---|---|---|---|
| kraft/core-tests (KQueryEventsSpec 24, DndSpec 56) | 618 | 0 | 0 | 0 |
| kraft/semanticui (DropZoneStateSpec 1) | 31 | 0 | 0 | 0 |
| kraft/addons: avatars 4, browserdetect 3, chartjs 20, jwtdecode 3, marked 3, pdfjs 10, pixijs 21, prismjs 10, signaturepad 4, threejs 24, visnetwork 4 | 106 | 0 | 0 | 1 (threejs, existing) |
| funktor/auth | 37 | 0 | 0 | 0 |
| funktor/inspect | 19 | 0 | 0 | 0 |

Full suite (`console/wt-gradle.sh --full-suite`, machine-wide lock), all modules from the XML:

`BUILD SUCCESSFUL in 12m 25s` (`clean build --continue`, commit `6190df9b`). All `TEST-*.xml` under
`.build-claude/**/test-results/` (a clean build, so all from this run): 75 module test tasks, **20129 tests, 0
failures, 0 errors, 4 skipped** (funktor/core jvmTest 2, kraft/addons/threejs 1, ultra/common jsBrowserTest 1; all
existing disabled tests). The kraft rows: kraft/core-tests 618, kraft/core js 217 and jvm 210, kraft/semanticui 31,
kraft/addons 108 (datetime 2 included), funktor/auth js 37 and jvm 322, funktor/inspect js 19; all 0 failures.

Docs after round 2: page and mirror together; `pnpm install --frozen-lockfile` and `pnpm astro build` complete, no
errors; the built page and mirror carry the new failure wording.

## Changelog text

New:

- `kraft/testing`: pointer helpers (`pointerDown`, `pointerMove`, `pointerUp`, `pointerCancel`, enter / leave / over /
  out) dispatch a real `PointerEvent` with `x` / `y` (default: the element's centre), `pointerType`, `pointerId`,
  `isPrimary`, `button` and `buttons`; mouse helpers take `x` / `y`, `button`, `buttons`; both take `ctrlKey`,
  `shiftKey`, `altKey`, `metaKey`. `click(...)` with arguments dispatches a `MouseEvent`; `click()` stays
  `HTMLElement.click()` (ULTRA-00279).
- `kraft/testing`: `dragTo(target)` and `dragTo(x, y)` drive a pointer drag of the first matched element, such as a
  `DndManager` one: pointer capture modelled (`setPointerCapture`, and a touch captured by the pressed element), else
  the element under the pointer; the target measured again once the drag started; waiting for re-renders. It fails
  before any event when the source or the end lies outside the viewport or an element is detached or not rendered,
  and cancels the drag (`pointercancel`) when the end leaves the viewport midway (ULTRA-00279).
- `kraft/testing`: `keyDown`, `keyUp` and `dispatchKeyboard` take `ctrlKey`, `shiftKey`, `altKey`, `metaKey` and
  `altGraphKey` (ULTRA-00279).

Changed:

- `kraft/testing`: the pointer helpers dispatch a `PointerEvent` (was a plain `Event`) at the element's centre, of
  pointer 1 of the mouse, primary; `buttons` 1 on `pointerDown` only, `button` -1 on moves and enter / leave / over /
  out, `pressure` 0.5 while a button is held. Mouse helpers carry the element's centre as `clientX` / `clientY`, and
  `detail` (1 on click, mousedown, mouseup; 2 on dblclick). Mouse helpers and `keyDown` / `keyUp` are now
  cancelable; mouse, pointer and keyboard events are composed when they bubble. A bare `mouseMove()` or
  `pointerMove()` stays a hover (`buttons` 0): pass `buttons = 1` for a held move (ULTRA-00279).

## History

- 2026-10-30: created from the ULTRA-00265 review, round 2.
- 2026-10-30: keyboard modifiers added (Work 3), Klang-Main-Dev's request.
- 2026-10-31: Klang's KLANG-00325 step 4 waits for Work 3 (Klang-Main-Dev).
- 2026-11-29: the four design questions decided by the maintainer; built on `wt/kraft-pointer`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: implemented on `wt/kraft-pointer` (helpers, `dragTo`, keyboard modifiers and AltGraph, specs ported,
  docs); tests RED first, mutants killed; IN PROGRESS, review gate next.
- 2026-11-29: review round 1 NOT CLEAN (1 MAJOR, maintainer decisions A to C; MINORs 1 to 8). All fixed: capture model,
  hover defaults, button -1, press under the pointer, target re-measured, viewport check, composed / detail /
  pressure, docs and changelog. RED first, 16 mutants (1 equivalent, replaced); IN PROGRESS, round 2 next.
- 2026-11-29: review round 2 CLEAN (0 CRITICAL / MAJOR); its five MINORs fixed (capture registry, removal ends the
  capture, midway cancel, detached / unrendered elements fail, stale note), round-1 ledger reason corrected. RED
  first, 6 mutants killed; kraft modules and the full suite green; IN PROGRESS.
- 2026-11-29: merged into master (6ddb5b63); CHANGELOG written (New and Changed). Docs changed in the same branch
  (testing page and LLM mirror): no DOCS follow-up needed. Klang's KLANG-00325 step 4 is unblocked. DONE.
- 2026-11-29: DONE.
