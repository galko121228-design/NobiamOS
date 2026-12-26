# Friends — state

## What it is

Inbuilt module `friends` ("Friends"). It has no window of its own: while it is
on together with ESP, ESP colors other players by the friends list — friends
green with a `FRIEND` tag under the body box, everyone else red. With the
module off ESP keeps its classic white look.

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

## ESP integration

- `EspOverlay.setFriendHighlight(boolean enabled, List<String> friends)`:
  stores the switch and a set of friend keys; the render thread reads volatile
  fields per frame.
- `MinecraftActivity.applyEspPreference()` reads ESP + Friends state and calls
  `EspOverlay.setFriendHighlight(friendsEnabled, manager.getFriends())`
  (Kotlin `manager.friends`). It is invoked on module toggles and after the
  friends list changes.
- Colors: friend `0xFF5CF06A` / fill `0x2A5CF06A`, enemy `0xFFFF5B5B` /
  fill `0x2AFF5B5B`; `FRIEND` badge in `esp_friend_tag`. Armor row colors stay
  by material.

## Wiring

`ModIds.FRIENDS`, `InbuiltModManager`, `InbuiltModuleProvider` (menu item,
`CFG_FRIENDS_EDIT`, `setConfig`), `InbuiltOverlayManager` (`modActiveStates`,
restore, `handleModToggle`, `showFriendsEditor`, `onFriendsChanged`),
`ModIconHelper` -> `ic_mod_friends`, EN/RU strings.

## Build

CI run `51974719260` for `e77924c` (Android CI): success.

## Not yet verified in game

- How the name in the ESP tag looks on a specific server (prefixes or colored
  text would need exact names in the list; matching is exact modulo case and
  `§` codes).
- Readability of the red/green palette in game.
