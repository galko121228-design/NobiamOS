# Friends — state

## What it is

Standalone inbuilt module `friends` ("Friends"). It works on its own, without
ESP: the players on the friends list are highlighted in the game with a green
frame, their nickname and a `FRIEND` badge (RU: `ДРУГ`) under the frame.
Other players are not drawn by this module. If ESP is also enabled, ESP keeps
its classic white look for everyone and friends stay green.

## Data

- `FriendNames` (`model`): `sanitize` (drops `§` formatting codes and control
  chars, trims, max 32), `key` (lowercase, collapsed spaces, formatting codes
  ignored), `matches(candidate, keys)`.
- Stored in `inbuilt_mods_prefs` as JSON array `friends_json` (display form,
  unique by `FriendNames.key`, in list order). Missing key -> empty list.
- `InbuiltModManager.getFriends()` / `saveFriends(List<String>)`.

## UI

- `FriendsEditorDialog`: opened from the module settings button "Edit Friends
  List" (`ConfigType.BUTTON` key `friends_edit` -> `InbuiltModuleProvider` ->
  `InbuiltOverlayManager.showFriendsEditor()`). Lists nicknames with Edit /
  Delete, "Add Friend", delete confirmation, label validation (empty ->
  `friends_name_required`, duplicate -> `friends_duplicate`), saves
  immediately and calls `InbuiltOverlayManager.onFriendsChanged()`.

## Native hook and overlay

- Own native module: `friends/friends.cpp` (own JNI class `FriendsMod`, log
  tag `LeviFriends`). It does **not** use the ESP feed and does not change
  anything ESP draws.
- Hook: its own detour on `HudNameTagRenderer::render` (vtable slot 17 of
  `15NameTagRenderer`, RVA `0x5e0c8f0`, prologue + body pattern verified
  byte-for-byte on the 1.21.80 profile, `HookPriority::High`, chained with the
  nametag/ESP detours). Fail closed on any other build (`hasEspProfile()`).
- Inside the detour after the original call: actor = `*(ctx + 0x10)`; RTTI
  type name must be exactly `6Player` (own `11LocalPlayer` and mobs ignored).
  Nickname is read from `[actor + 0xf0]` (C string, copied with
  `process_vm_readv` so an unmapped pointer cannot crash the render thread)
  with a fallback to the formatted string at `renderer + 0x10` (same reader as
  ESP). Both candidates are normalized like `FriendNames.key` (`§` codes
  dropped, whitespace collapsed/trimmed, ASCII lowercase) and compared with
  the native key set pushed via `nativeSetFriends(String[])`.
- The detour never modifies game memory and never calls game functions; it
  only reads and copies (actor, tag rect from the 6th argument, name) into a
  small snapshot mutex-guarded table (max 24 entries, stale after 250 ms).
- Java overlay `FriendsOverlay` (own class, not `EspOverlay`): each frame polls
  `FriendsMod.nativeFillFriends(rects, names)` and draws a green frame
  (`0xFF5CF06A` stroke, `0x2A5CF06A` fill), the nickname and the FRIEND badge
  (`esp_friend_tag`) for every published entry. Works with ESP off; ESP, if
  enabled separately, keeps its classic white look for everyone.
- `MinecraftActivity.applyFriendsPreference()` reads `ModIds.FRIENDS` +
  `manager.friends`, pushes the list via `FriendsMod.setFriends(...)`, enables
  the hook (`FriendsMod.setEnabled`), shows `FriendsOverlay` when the device
  has the ESP profile and hides it otherwise. Runs from `onResume`, module
  toggles and after the friends list changes; `onPause` sets the overlay
  inactive; `onDestroy`/`stopInbuiltModServices` disable the module.

## Wiring

`ModIds.FRIENDS`, `InbuiltModManager`, `InbuiltModuleProvider` (menu item,
`CFG_FRIENDS_EDIT`, `setConfig`), `InbuiltOverlayManager` (`modActiveStates`,
restore, `handleModToggle`, `showFriendsEditor`, `onFriendsChanged`),
`ModIconHelper` -> `ic_mod_friends`, EN/RU strings.

## Build

CI run `51976944873` for `608fb11` (standalone Friends module, Android CI):
success. First version (`e77924c`, run `51974719260`, ESP-only): success.
v3 (own hook `friends.cpp` + `FriendsMod` + `FriendsOverlay`): run
`51999558916` for `71cf007` (Android CI, includes the `applyFriendsPreference`
fix and the `p_memsz` typo fix in `friends.cpp`): success. Two earlier v3
runs failed on build (`51991258492` missing `applyFriendsPreference`,
`51998901405` `q->p_memsz` typo in `isExecutable`); the workflow now saves
Gradle output to `gradle-build-failure.log` in the `build-reports` artifact
when the release build fails.

## Not yet verified in game

- Friends alone (ESP off): green frame + name + badge for listed players.
- That the nickname really lives at `[actor + 0xf0]` in this build and the
  fallback `renderer + 0x10` still matches the formatted name (if neither
  matches, friends are simply not drawn — no crash risk).
- That the 6th render argument really holds the vanilla `[x0,x1,y0,y1]` HUD
  quad (same assumption as ESP).
- Both modules on: friends green, others white.
