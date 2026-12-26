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

## Native feed and overlay

- The module reuses the ESP name-tag feed (`EspMod`, hook on
  `HudNameTagRenderer::render`, 1.21.80 profile only, fail closed on other
  builds): the native side publishes each remote player's tag rectangle, name
  and armor; `EspMod.setEnabled(true)` is called when **either** ESP or
  Friends is enabled.
- `EspOverlay.updateModules(boolean espEnabled, boolean friendsEnabled,
  List<String> friends)` stores volatile flags + a set of friend keys. Per
  frame: an entry is drawn when `espEnabled` or it matches the friends list;
  friend entries use green (`0xFF5CF06A` stroke, `0x2A5CF06A` fill) and the
  FRIEND badge, all other entries use the classic ESP white (`ESP_FILL
  0x141A1A1A`). The armor row is drawn only while ESP is on; Friends alone
  draws just the frame, name and badge.
- `MinecraftActivity.applyEspPreference()` reads both modules, enables the
  native feed when either is on, shows the overlay when either is on and the
  device has the ESP profile (same overlay window is reused), hides it when
  both are off. It is invoked on module toggles and after the friends list
  changes.
- On boot `applyEspPreference()` runs from `onResume`; pause hides the overlay
  (`setActive(false)` in `onPause`).

## Wiring

`ModIds.FRIENDS`, `InbuiltModManager`, `InbuiltModuleProvider` (menu item,
`CFG_FRIENDS_EDIT`, `setConfig`), `InbuiltOverlayManager` (`modActiveStates`,
restore, `handleModToggle`, `showFriendsEditor`, `onFriendsChanged`),
`ModIconHelper` -> `ic_mod_friends`, EN/RU strings.

## Build

CI run `51976944873` for `608fb11` (standalone Friends module, Android CI):
success. First version (`e77924c`, run `51974719260`, ESP-only): success.

## Not yet verified in game

- Friends alone (ESP off): green frame + name + badge for listed players.
- How the name in the tag looks on a specific server (prefixes or colored
  text would need exact names in the list; matching is exact modulo case and
  `§` codes).
- Both modules on: friends green, others white.
