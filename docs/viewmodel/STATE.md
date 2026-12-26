# View Model — state

## What it is

Inbuilt module `view_model` ("View Model"). Moves, tilts and scales the
first-person hand and the held item on the local screen only: offset X/Y/Z,
pitch/yaw/roll and separate hand/item scale. It only transforms the local
render matrices — the player, the world and what is sent to the server do not
change.

## Profile (Minecraft 1.21.80 only, fail closed)

- Image-base anchor: `LocalPlayer::handleActorEvent`, primary vtable slot 70
  (`0x230/8`), RVA `0x654a460`, 48-byte pristine prologue (same anchor as
  AutoTotem/DeathPoint), then `base + RVA`.
- Hooks (each entry verified byte-for-byte, 64 bytes, unique in the image,
  `HookPriority::High`, installed once, never removed):
  - `ItemInHandRenderer::renderFirstPerson` RVA `0x743ae88`
    (`(self, renderContext, itemFlags)`), called only from the local
    first-person pass in `InGamePlayScreen`. The detour appends
    `T(pos) * Rx(pitch) * Ry(yaw) * Rz(roll)` to the top matrix stack entry
    around the original call and restores the saved 16 floats afterwards.
  - First-person hand renderer RVA `0x7438bb4`
    (`(self, renderContext, player, flag)`), called only from
    `renderFirstPerson`. Scales the top matrix around the original call.
  - First-person item renderer RVA `0x743bc74`
    (`(self, renderContext, player, itemFlags)`), called only from
    `renderFirstPerson`. Scales the top matrix around the original call.
- Matrix stack layout (verified from `0x63de4dc` / `0xd1f5c54` / `0xd1f648c`):
  `Q = [rc+0x28]`, `holder = [Q+0x18]`, `stack = holder+0x48`,
  `blocks = [stack+0x08]`, `start = [stack+0x20]`, `size = [stack+0x28]`,
  `last = start + size - 1`, `top = blocks[last/64] + (last%64)*64`
  (64-byte `Matrix4f`, column-major, translation floats 12/13/14).
- Unit limits in native: positions ±1.0 blocks, rotations ±90°, scale
  0.25..2.0; non-finite values fall back to defaults.
- Threading: hooks run on the game render thread; JNI setters run on the UI
  thread. Shared state is a set of `std::atomic` values; no allocation, locks
  or logging on the render path. If the top matrix cannot be resolved or the
  result is not finite, the original call runs untouched.

## Settings (persisted in `inbuilt_mods_prefs`)

| key | meaning | range | default |
|---|---|---|---|
| `view_model_pos_x` | offset X, % of one block | -100..100 | 0 |
| `view_model_pos_y` | offset Y, % of one block | -100..100 | 0 |
| `view_model_pos_z` | offset Z, % of one block | -100..100 | 0 |
| `view_model_rot_pitch` | rotation X, degrees | -90..90 | 0 |
| `view_model_rot_yaw` | rotation Y, degrees | -90..90 | 0 |
| `view_model_rot_roll` | rotation Z, degrees | -90..90 | 0 |
| `view_model_hand_scale` | hand scale, % | 25..200 | 100 |
| `view_model_item_scale` | item scale, % | 25..200 | 100 |

All eight are `SLIDER_INT` entries (shown in the "Appearance" / "Look"
group of `ModConfigView`). Moving a slider writes the pref and pushes all
eight values into native atomics immediately (`ViewModelMod.syncParams`).
The module has no floating overlay button and no overlay settings.

## Wiring

- Native: `viewmodel/viewmodel.cpp` (JNI class `ViewModelMod`, log tag
  `LeviViewModel`), added to `inbuiltmods/CMakeLists.txt`.
- Java: `nativemod/ViewModelMod.java` (`nativeInit(true)`,
  `nativeSetEnabled`, `nativeIsInitialized`, `nativeSetParams`,
  `nativeResetParams`; `NativeInitWorker` + retry backoff like EspMod),
  `MinecraftVersionCompatibility.hasViewModelProfile()`, `ModIds.VIEW_MODEL`,
  `InbuiltModManager` getters/setters, `InbuiltModuleProvider` (menu entry,
  configs, `setConfig`, no overlay configs), `InbuiltOverlayManager`
  (`modActiveStates`, restore, `handleModToggle`),
  `ModIconHelper` -> `ic_mod_viewmodel`, EN/RU strings.
- `MinecraftActivity`: `applyViewModelPreference()` syncs params and enables
  the module when the menu and the module pref are on; called from
  `refreshModMenu`; disabled in `onPause`, `onDestroy` and
  `stopInbuiltModServices`.

## Build

CI run `52020892988` for `52462ec` (Android CI): success.

## Not yet verified in game

- That the top-matrix transform is picked up by the hand/item renderers
  (they push their own child matrix from the modified top) and that the
  saved matrix is restored cleanly (no drift of the first-person pose).
- Visual direction/scale of each axis and rotation (sign of pitch/yaw/roll),
  i.e. whether the slider captions match what the player sees.
- That third-person view, other players and the server are unaffected.
- That slider changes apply live while the module is enabled.
