# Chunk Borders — state

## What it is

Inbuilt module `chunk_borders` ("Chunk Borders"). Draws chunk border lines
around the player on the local screen only: the four full-height border lines
of the player's chunk, inner vertical grid lines, horizontal grid layers from
build height -64 to 320, and border lines of neighbouring chunks. Geometry is
appended to the game's immediate-mode tessellator and flushed through the same
selection box material the vanilla block outline uses. No world state, player
state or packet is modified; nothing is sent to the server.

## Profile (Minecraft 1.21.80 only, fail closed)

- Image-base anchor: `LocalPlayer::handleActorEvent`, primary vtable slot 70
  (`0x230/8`), RVA `0x654a460`, 48-byte pristine prologue (same anchor as
  ViewModel/AutoTotem/DeathPoint), then `base + RVA`.
- Hook (entry verified byte-for-byte, 64 bytes, `HookPriority::High`,
  installed once, never removed):
  - In-game screen world pass helper RVA `0x747c2f0`
    (`(lrp, wrapper, a3, a4, a5)`), called from the in-game screen render
    (`0x5b16f44` -> `bl` at `0x5b1767c`, vtable slot `+0x370`). The detour
    draws the lines before calling the original. The original validates the
    block selection bounds, then tail-calls `0x747ac5c` (vanilla selection
    box renderer) or `0x747b09c` when global `0x8db690c` is 0.
- Draw path (mirrors vanilla `0x747ac5c` / `0x747aa98`):
  - `sc = *(wrapper + 0x28)` (`0x63e53a4` is literally `ldr x0,[x0,#0x28]; ret`),
    `tess = *(sc + 0xc8)`, shader color holder = `*(sc + 0x30)`.
  - `camPos = *(lrp + 0x630..0x638)`; material field is `lrp + 0x1110`
    (passed by address to `renderMeshImmediately`; inner pointer and its
    vtable slot `+0x38` must be non-null, same checks as `0xcf6d904`).
  - `Tessellator::reset` RVA `0x62b6790`, `setOrigin` RVA `0x62b82a4`,
    `begin` RVA `0x62b6828`, `color4f` RVA `0x62b6d34`, `vertex` RVA
    `0x62b6e70` (entry prefixes verified).
  - Sequence: bail if tessellator busy (`+0x248`) -> `reset(tess)` ->
    `setOrigin(tess, -camPos)` -> `begin(tess, 4, vertexCountHint, 0)`
    (`w1=4` lines, `w2` pre-reserves the vertex buffer via `0xcf6eb8c`,
    `w3=0` indices on, same as `0x747aa98`) -> `color4f` + `vertex` per line
    -> `setOrigin(tess, {0,0,0})`.
  - Shader color guard: save 16 bytes at holder, write white floats
    `{1,1,1,1}`, set dirty byte `+0x10 = 1`; after the draw restore the
    saved floats and set dirty `+0x10 = 1` again (same as `ScopedShaderColor`
    reference; vanilla `0x747ac5c` does the same via `0xd1f84fc` and a stack
    guard `0xd1ef96c` / `0xd1ef8e0`).
  - `renderMeshImmediately` RVA `0x74131ac` (`sc`, `tess`,
    `lrp + 0x1110`, zeroed 0x58-byte `renderData`). It resets the
    tessellator at the end (calls `0x62b6790`).
  - Variant cleanup after the call, identical to `0x747af1c`: tag at
    `renderData + 0x20`; if `0 <= tag < 6`, call the destructor read at
    runtime from `base + 0xe6f9610 + tag*8` with a zeroed 0x80-byte scratch
    and `renderData`. Tag 0 is a no-op (`ret`); -1 means empty. Early bail in
    `0xcf6d904` leaves the tag 0, so cleanup is safe.
- Coordinates: `x = floor(camX/16)*16 - camX`, `z = floor(camZ/16)*16 - camZ`
  (player chunk min corner relative to camera), `y` from `-64 - camY` to
  `320 - camY`; chunk size 16.
- Line thickness is faked by emitting 1..4 parallel copies offset by 0.015
  blocks (diagonally in XZ for vertical lines; in Y and in-plane perpendicular
  for horizontal lines).
- Threading: detour runs on the game render thread, JNI setters on the UI
  thread. Shared state is a set of `std::atomic` values; no locks, logging,
  or per-frame heap allocation on the render path (vertex buffer capacity is
  pre-reserved and survives resets). Any failed pointer/entry/state check
  falls back to just running the original helper.

## Settings (persisted in `inbuilt_mods_prefs`)

| key | meaning | range | default |
|---|---|---|---|
| `chunk_borders_radius` | neighbour chunk ring radius | 0..3 | 1 (12 lines) |
| `chunk_borders_vert_spacing` | spacing of horizontal layers (blocks, 0 = off) | 0..16 | 2 |
| `chunk_borders_horiz_spacing` | spacing of inner vertical grid (blocks) | 1..16 | 2 |
| `chunk_borders_thickness` | parallel line copies | 1..4 | 1 |
| `chunk_borders_color_main` | player chunk border color (ARGB hex) | `#AARRGGBB` | `#FF0000FF` |
| `chunk_borders_color_grid` | inner grid + horizontal layers color | `#AARRGGBB` | `#FF00FFFF` |
| `chunk_borders_color_adj` | neighbour chunk lines color | `#AARRGGBB` | `#FFFF0000` |

Four `SLIDER_INT` entries and three `COLOR` entries in `ModConfigView`. Moving
a control writes the pref and pushes all seven values into native atomics
immediately (`ChunkBordersMod.syncParams`). The module has no floating overlay
button and no overlay settings.

## Wiring

- Native: `chunkborders/chunkborders.cpp` (JNI class `ChunkBordersMod`, log
  tag `LeviChunkBorders`), added to `inbuiltmods/CMakeLists.txt`.
- Java: `nativemod/ChunkBordersMod.java` (`nativeInit(true)`,
  `nativeSetEnabled`, `nativeIsInitialized`, `nativeSetParams`,
  `nativeResetParams`; `NativeInitWorker` + retry backoff like ViewModelMod),
  `MinecraftVersionCompatibility.hasChunkBordersProfile()`,
  `ModIds.CHUNK_BORDERS`, `InbuiltModManager` getters/setters + color
  parse/format helpers, `InbuiltModuleProvider` (menu entry, configs,
  `setConfig`, no overlay configs), `InbuiltOverlayManager`
  (`modActiveStates`, restore, `handleModToggle`), `ModIconHelper` ->
  `ic_mod_chunkborders`, EN/RU strings.
- `MinecraftActivity`: `applyChunkBordersPreference()` syncs params and
  enables the module when the menu and the module pref are on; called from
  `refreshModMenu`; disabled in `onPause`, `onDestroy` and
  `stopInbuiltModServices`.

## Build

CI run `52055718270` for `474d9b5` (Android CI): success (build + unit tests).

## Not yet verified in game

- That the hook at `0x747c2f0` actually fires during gameplay (`w24`/`w25`
  and the weak_ptr gate) and that lines are visible; fallback would be a
  different hook point or 2D overlay.
- That drawing before the original leaves the tessellator, shader color and
  selection box rendering intact (no ghost geometry, missing block outline or
  broken colour).
- Line colors, thickness offsets and grid density visually; whether thickness
  should be visible enough at distance.
- Chunk alignment (`floor(cam/16)*16` of camera vs player chunk center at
  chunk edges), coordinates relative to `-camPos` origin, Y range -64..320.
- Behaviour when the alternate branch `0x747b09c` (`0x8db690c == 0`) is taken
  on a device.
- Live slider/color changes while the module is enabled, disable on pause and
  clean re-enable on resume.
- That the server and other players are unaffected.
