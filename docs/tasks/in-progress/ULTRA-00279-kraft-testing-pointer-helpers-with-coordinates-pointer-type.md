# ULTRA-00279: Kraft testing: pointer helpers with coordinates, pointer type and buttons, to drive drag and drop

> **Status (2026-11-29): IN PROGRESS.** From the ULTRA-00265 review gate. Not scheduled.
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

- [ ] DndSpec and DropZoneStateSpec drive their drags through the new helpers (their private `pointer()` helpers go).
- [ ] Each helper family is pinned by tests in kraft/testing (event type, coordinates, buttons, modifiers), RED first.
- [ ] `click()` without arguments behaves exactly as before (activation of checkboxes, links, submit buttons).
- [ ] Docs page `testing.astro` and its LLM mirror; CHANGELOG (New) by the coordinator.

## History

- 2026-10-30: created from the ULTRA-00265 review, round 2.
- 2026-10-30: keyboard modifiers added (Work 3), Klang-Main-Dev's request.
- 2026-10-31: Klang's KLANG-00325 step 4 waits for Work 3 (Klang-Main-Dev).
- 2026-11-29: the four design questions decided by the maintainer; built on `wt/kraft-pointer`.
- 2026-11-29: IN PROGRESS.
