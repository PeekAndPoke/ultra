# ULTRA-00286: Kraft pixijs addon: the renderer at run time (background color, resize to a given size)

> **Status (2026-11-29): DONE.** Gate CLEAN in round 2; merged into master (df16733e).
>
> **Part of:** ULTRA-00258 (Epic: Kraft addons)

## Why this exists

Spross's workshop still fills in two members as extensions on Kraft's `Application`
(spross `workshop/src/jsMain/kotlin/scenes/pixi/js/_pixi_gaps.kt`):

1. **The background color at run time:** `renderer.background.color`, read and set after `init()`. The options'
   `backgroundColor` is only the start; the stage's live background prop needs the setter.
2. **A resize to a given size:** `renderer.resize(width, height)` changes the canvas in place. Spross's StageFit
   computes the size (a fixed size, or a width with an aspect), which `resizeTo` cannot express.

Checked against the code (2026-10-30):
- `Application` (`kraft/addons/pixijs/src/jsMain/kotlin/js/pixi-definitions.kt:31`) has `stage`, `canvas`, `ticker`,
  `screen`, `init`, `render`, `resize()`, `queueResize()` and `destroy`. It has no `renderer`, so both needs go through
  `asDynamic()` today.
- `resize()` and `queueResize()` are the ResizePlugin's: they take the `resizeTo` target's size, as Spross says.
  `followElementSize` is built on them.
- `ApplicationOptions.backgroundColor` exists (line 21), for the start only.
- Pixi v8's `Renderer.resize(width, height, resolution?)` and `renderer.background.color` (a `Color`, with
  `toNumber()`) are taken from Spross's file and pixi's API. They are UNVERIFIED here, because web tools are blocked;
  check them against the pinned pixi.js 8.22.0 `.d.ts` before building.

Spross also noted, needing nothing: `Object3D.updateWorldMatrix`'s parameters are now `updateParents` and
`updateChildren` (they were `parents` and `children` in its gap file), and the nullable `Light.shadow` on the base class
is good.

## Decide before implementing

- The shape. Spross suggests `Application.renderer` with `resize(w, h)` and `background.color`, which follows pixi.
  The other choice is two members on `Application` (Spross's `backgroundColor` and `resizeCanvas`). Following pixi's
  shape keeps the definitions a mirror of the library.
- The color's type. Pixi's `ColorSource` takes a number or a string; Spross's getter returns `Int` through
  `toNumber()`.

## Decided (maintainer, 2026-11-29)

**Mirror pixi** ("Mirror pixi (Recommended)"): `Application.renderer` with `resize(width, height, resolution?)` and
`background` (`BackgroundSystem`) with `color` and `alpha`; a small `Color` external (`toNumber()`, `toHex()`); setting
the colour takes an `Int` or a `String`, as pixi's `ColorSource` does. No shortcuts on `Application`; Spross keeps its
own one-liners. Checked against the pinned pixi.js 8.22.0 typings: `AbstractRenderer.background: BackgroundSystem`,
`resize(desiredScreenWidth, desiredScreenHeight, resolution?)`, `BackgroundSystem.color` getter `Color`.

## The work

Built on `wt/pixi-renderer`, all in `kraft/addons/pixijs/src/jsMain/kotlin/js/pixi-definitions.kt`:

- `Application.renderer: Renderer` (`:45`), KDoc: set by `init`, undefined before (pixi's own `renderer` docs say
  nothing; the existing `canvas` / `screen` KDocs do not say it either).
- `external interface Renderer` (`:71`, KDoc `:70`): `background: BackgroundSystem` and
  `resize(width, height, resolution = definedExternally)` (`:81`). An interface, because pixi's `Renderer` is a union
  type (`WebGLRenderer | WebGPURenderer | CanvasRenderer`, `rendering/renderers/types.d.ts:14`), not one class.
  Parameters named `width` / `height` as in the decision; pixi calls them `desiredScreenWidth` /
  `desiredScreenHeight`, positions are the same. `Double`, as `Rectangle` and pixi's `number`.
- `external class BackgroundSystem` (`:88`, KDoc `:84-87`): `val color: Color` (`:90`), `var alpha: Double` (`:96`).
- `BackgroundSystem.setColor(color: Int)` and `setColor(color: String)` (`:103`, `:111`): Kotlin extensions that set
  pixi's `color` through `asDynamic()`.
- `external class Color` (`:116`): `toNumber(): Int`, `toHex(): String`.

**The colour's shape, and why.** Pixi's `color` has a getter of type `Color` and a setter of type `ColorSource`. A
Kotlin property, external or extension, has one type for get and set, so `var color` cannot mirror both. Options
weighed: `var color: dynamic` (loses the typed read); a second external member aliasing the same JS property through
`@JsName("color")` (two names for one property, confusing); an extension `var` under another name (still one type).
Chosen: the read stays pixi's (`background.color.toNumber()`), the write is `setColor(Int)` / `setColor(String)`, the
two `ColorSource` forms the decision names. `Color`'s other forms (arrays, rgb objects) are left out.

**A pixi 8.22 trap found while testing:** `TextureSource.resize` returns early when the new pixel buffer equals the old
one (`lib/rendering/renderers/shared/texture/sources/TextureSource.mjs:315`), before the texture frame updates, so
`screen` stays stale: `resize(300, 200)` at resolution 1, then `resize(150, 100, 2.0)` leaves `screen` at 300 x 200
(the canvas buffer is 300 x 200 either way). The spec uses 160 x 90 at 2 and says why; the `resize` KDoc names the
trap, and a contract row pins it (gate round 1, m2).

**Two alpha traps (gate round 1, M1), pixi 8.22.0:**
- Transparency is fixed at `init`: the view's `transparent` and the context's `alpha` come from
  `backgroundAlpha < 1` (`ViewSystem.mjs:60`, `GlContextSystem.mjs:65`, `CanvasContextSystem.mjs:34`). On an app
  started opaque a later `alpha = 0.0` reads back 0 but the canvas stays opaque.
- `setColor` resets `alpha` to 1: the setter calls `Color.setValue`, and a number always gives `a = 1`
  (`Color.mjs:654-659`), a string without an alpha too. So the alpha goes after the colour.
- The KDocs say so: `BackgroundSystem` (`:84-87`), `alpha` (`:92-95`), both `setColor` (`:99-102`, `:107-110`). The
  first-round KDoc ("live after init; the init options only set its start") was wrong for the alpha.

## Test evidence

`PixiJsContractSpec` (`kraft/addons/pixijs/src/jsTest/kotlin/PixiJsContractSpec.kt`):
- `:163` "renderer.background: ...": init with `backgroundColor = 0x112233` reads back through `color.toNumber()`;
  `setColor(0x336699)` and `setColor("#ff8800")` read back as number and hex; `alpha` set and read.
- `:184` "renderer.resize(width, height) ...": named arguments; `resize(width = 300.0, height = 200.0)` gives
  `screen` 300 x 200 and the same `canvas` element at 300 x 200; `resize(160.0, 90.0, resolution = 2.0)` gives
  `screen` 160 x 90 and canvas 320 x 180.
- `:208` "the alpha trap": on an `initializedApp { backgroundAlpha = 0.0 }` app, `alpha = 0.5` then
  `setColor(0x336699)` reads 1.0, the same with `setColor("#ff8800")`; `alpha = 0.5` after it stays 0.5.
- `:231` "the transparency trap": the context's `getContextAttributes().alpha` (the GL context, or the canvas 2D
  context when pixi falls back to the canvas renderer, as in Karma's headless Chrome where `renderer.gl` is
  undefined) is false on a default app even after `alpha = 0.0` (which reads back 0.0), and true with
  `backgroundAlpha = 0.0`.
- `:254` "the pixel-buffer trap": `resize(300, 200)` then `resize(150, 100, 2.0)` leaves `screen` at 300 x 200, canvas
  300 x 200. The screen assertions come first, so a pixi that fixes it fails on `screen`.
- `:121` the renderer row reads `app.renderer` typed (was `asDynamic()`); `:457-462` the "every API declared" row lists
  `renderer`, `background`, `resize`, `color`, `alpha`, `toNumber`, `toHex`.

RED before (`console/wt-gradle.sh :kraft:addons:pixijs:jsBrowserTest`):
1. Spec only, no members: `compileTestKotlinJs` FAILED, `Unresolved reference 'renderer'` / `'setColor'`.
2. Members added wrongly (setters with empty bodies, `resize(height, width, ...)`): 23 tests, 2 failed (XML:
   Contract 19 / 2 failures). Colour row: `expected:<3368601> but was:<1122867>` (0x336699 vs the init 0x112233);
   resize row: `expected:<300> but was:<200>`.

Mutants (backup by `cp` in the session scratchpad, `-x generateDocs`, restored and checked with `cmp`), each killed,
XML Contract 19 tests / 1 failure:
- M1 `setColor(Int)` not wired: `expected:<3368601> but was:<1122867>`.
- M2 `setColor(String)` not wired: `expected:<16746496> but was:<3368601>`.
- M3 `resize` parameters swapped (`height, width`): `expected:<300> but was:<200>`.
- M4 resolution dropped (an ignored third parameter before `resolution`, so pixi gets `undefined`):
  `expected:<320> but was:<160>` (canvas width).

Green after restore (XML): PixiJsAddonSpec 3/0, PixiJsContractSpec 19/0, Kotest 1/0: 23 tests, 0 failures, 0 errors.

Gate round 1 (the three trap rows; backups by `cp`, restored, `cmp` clean). Each run 26 tests, XML Contract 22 / 1
failure. The two `setColor` mutants are production mutants; the three fixture mutants turn a pinned pixi fact around
(they stand for a pixi that changed):
- M5 `setColor(Int)` keeps the alpha (saves and restores it): alpha row `expected:<1> but was:<0.5>`.
- M6 `setColor(String)` keeps the alpha: alpha row `expected:<1> but was:<0.5>`.
- F1 the transparent app without `backgroundAlpha = 0.0`: transparency row `expected:<true> but was:<false>`.
- F2 the opaque app started with `backgroundAlpha = 0.0`: transparency row `expected:<false> but was:<true>`.
- F3 the second resize to 160 x 90 at 2 (the buffer changes, as a fixed pixi would act): pixel-buffer row
  `expected:<300> but was:<160>` (`screen.width`).
- The first transparency-row run read `renderer.gl` and failed with a TypeError (no GL renderer in headless
  Chrome); the row now reads whichever context exists.

Green after round 1 (XML): PixiJsAddonSpec 3/0, PixiJsContractSpec 22/0, Kotest 1/0: 26 tests, 0 failures, 0 errors.

Gate round 2 (CLEAN; one MINOR batch):
- The alpha reset has a condition: a number, or a colour without alpha, resets it; a colour with one sets it
  (`Color.mjs:819` HEX_PATTERN takes 8 digits; `@pixi/colord` parses the alpha as `round(a / 255, 2)`). KDoc
  `alpha` (`:92-95`), docs (`addons.astro:358-361`, `kraft.md:2521-2523`), Changelog text. The alpha row
  (`PixiJsContractSpec.kt:224-226`) pins it: `setColor("#ff880080")` reads 0.5 (plusOrMinus 0.001; 0x80 / 255 is
  0.502, colord rounds it; the first run with 0.502 failed with "0.5 should be equal to 0.502").
- M7 `setColor(String)` that always sets the alpha to 1.0: alpha row `1 should be equal to 0.5 within tolerance of
  0.001` (26 tests, Contract 22 / 1). Restored from the `cp` backup, `cmp` clean.
- The transparency probe (`:233-241`) branches on `renderer.name`: "webgl" reads `gl`, "canvas"
  `canvasContext.rootContext`, anything else fails with "no context probe for renderer <name>". The else branch
  is not reached here (headless Chrome gets a GL or canvas renderer).
- `destroy` KDoc (`:63-66`): with `rendererDestroy` the renderer too, which loses a WebGL context
  (`GlContextSystem.mjs:198`) and destroys a WebGPU device pixi created (`GpuDeviceSystem.mjs:82`); the canvas
  renderer's 2D context is only let go (`CanvasContextSystem.mjs:135`).
- `preference` comment (`:26`): "webgl" | "webgpu" | "canvas", or an array tried in order
  (`autoDetectRenderer.d.ts:10`, `:26`). The type stays `String`: narrower than pixi's (no array) but not wrong.
- The pixel-buffer row's comment (`:260`) says "a fixed pixi would give 150 x 100".

Green after round 2 (XML): PixiJsAddonSpec 3/0, PixiJsContractSpec 22/0, Kotest 1/0: 26 tests, 0 failures, 0 errors.
Docs rebuilt: 119 pages, complete; the new clause is in the built page and in `llms/kraft.md`.
Also m3: `setColor` import after `Ticker` (`PixiJsContractSpec.kt:14`).

Docs: the pixijs "More of pixi" list in `docs-site/src/pages/ultra/kraft/addons.astro` and its mirror in
`docs-site/src/data/llms/kraft.md`. `pnpm install --frozen-lockfile` and
`pnpm astro build --outDir ../.build-claude/docs-site-dist`: 119 pages, complete; the text is in the built page and in
`llms/kraft.md`. Round 1 added the alpha clause (`addons.astro:358-360`, `kraft.md:2521-2522`); rebuilt, 119 pages,
complete, the clause in both outputs.

## Changelog text

```
### Kraft pixijs addon
- New: `Application.renderer` (after `init`) with `resize(width, height, resolution?)`, to size the canvas to a given
  size in place, and `background` with the live `color` (`toNumber()`, `toHex()`), `setColor(Int)` /
  `setColor(String)` and `alpha`. Set the alpha after `setColor`: a number, or a colour without alpha, resets it to
  1.0; it shows only on an app initialized with `backgroundAlpha` below 1. (ULTRA-00286)
```

## Acceptance

- A spec that inits an app, sets the background color and reads it back, and that resizes to a given size and reads
  `screen` and `canvas` sizes.

## History

- 2026-10-30: created from Spross's request.
- 2026-11-29: shape decided by the maintainer (mirror pixi); built on `wt/pixi-renderer`.
- 2026-11-29: IN PROGRESS.
- 2026-11-29: built and tested on `wt/pixi-renderer` (RED, four mutants killed, 23/0); docs written. Review gate next.
- 2026-11-29: gate round 1 (1 MAJOR, 3 MINOR) fixed: alpha KDocs and docs, renderer union in KDoc, three trap rows,
  import order (26/0; five mutants killed). Round 2 next.
- 2026-11-29: gate round 2 CLEAN; its MINOR batch fixed (alpha condition pinned, probe per renderer, destroy and
  preference texts; 26/0, M7 killed).
- 2026-11-29: merged into master (df16733e); CHANGELOG written. Docs changed in the same branch: no DOCS follow-up
  needed. DONE.
- 2026-11-29: DONE.
