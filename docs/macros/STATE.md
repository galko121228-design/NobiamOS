# Macro Buttons — state

## What it is

Inbuilt mod `macros` ("Macro Buttons"). A list of user-defined floating buttons
over the game HUD. Tapping a button opens the Minecraft chat with a synthetic
`T` key press, writes the stored command/text into the vanilla text widget and
submits it. If the action ends with a space (for example `/tpa `), the chat is
left open with the caret at the end so the player can finish typing the
argument and press send manually.

Default buttons on first run: `Home` -> `/home`, `Spawn` -> `/spawn`,
`TPA` -> `/tpa ` (trailing space).

## Data

- `MacroEntry` (`model`): immutable `id` (12 hex chars), `label` (max 16,
  derived from the action when empty), `action` (max 256, one line, leading
  whitespace removed, trailing space preserved).
- Stored in `inbuilt_mods_prefs` as JSON array `macros_json`
  (`[{id, label, action}]`). Missing key -> defaults; `[]` -> no buttons.
  Corrupt JSON falls back to defaults; entries with empty/whitespace-only
  action are dropped on read.

## UI

- `MacroOverlay` (`extends BaseOverlayButton`): one floating button per macro,
  layout `overlay_macro_button.xml` (label text, centered, bold, auto-size
  8-12 sp, max 2 lines), width scale 1.25. `getModId()` and
  `getOverlayConfigKey()` are `macros` (shared size/opacity/lock); position is
  stored per macro through the new `BaseOverlayButton.getPositionKey()` ->
  `macro_<id>`.
- Default first-run layout: column on the right edge below Quick Drop
  (`x = width - 84dp`, `y = 132dp + 64dp * index`, extra columns when the
  screen is too short). "Reset positions" in the HUD editor sends macro buttons
  back to this column.
- `MacroEditorDialog`: opened from the module settings button "Edit Macro
  Buttons" (`ConfigType.BUTTON` key `macros_edit` -> `InbuiltModuleProvider`
  -> `InbuiltOverlayManager.showMacrosEditor()`). Lists buttons with
  Edit/Delete, Add macro, delete confirmation; the add/edit sub-dialog has
  Label and Command/text fields, rejects an empty command, saves immediately
  and calls `refreshMacroOverlays()`.

## Chat delivery

- `MainActivity` (`com.mojang.minecraftpe`) gained two public helpers that wrap
  the package-private JNI text-box methods:
  - `injectTextboxText(String)` — when the text widget is `VISIBLE`: `setText`
    and `setSelection(end)` with `mPauseTextboxUIUpdates = true` (same pattern
    as `setupKeyboardViews`), then one `nativeSetTextboxText(text, end, end)`.
  - `submitTextbox()` — `nativeReturnKeyPressed()` when the widget is visible.
- `InbuiltOverlayManager.runMacro(MacroEntry)`: gated by `canRunMacro()`
  (resumed, overlays enabled, not HUD editor, controls visible, module active,
  mod menu closed, no game/pause menu, confirmed gameplay HUD, chat/other
  keyboard input not active). Dispatches synthetic `KEYCODE_T` (down + up, same
  `KeyEvent` shape as Quick Drop), polls `isTextWidgetActive()` every 50 ms up
  to 1500 ms, injects the text, and 80 ms later calls `submitTextbox()` unless
  the action ends with a space. A flag prevents overlapping runs; activity
  pause / overlay hide / module disable cancels the pending steps.
- Log tag `LeviMacros`: `opening chat for macro '<label>'`, `macro text
  entered, chat left open for the argument`, `macro sent`, `macro cancelled:
  <reason>`.
- Visibility in `updateHud` follows Quick Drop:
  `controlsVisible && (hudEditorMode || canRunMacro())`. `show_everywhere` is
  not exposed for this module.

## Wiring

`ModIds.MACROS`, `InbuiltModManager` (`getMacros`/`saveMacros`/`defaultMacros`),
`InbuiltModuleProvider` (menu item, configs, `CFG_MACROS_EDIT`),
`InbuiltOverlayManager` (`modActiveStates`, restore, `showModOverlay` /
`hideModOverlay` special cases, `setResumed`, `hideAllOverlays`,
`applyConfigurationChanges`, `resetAllPositionsToCenter`),
`ModIconHelper` -> `ic_mod_macros`, `values/strings.xml`,
`values-ru/strings.xml`.

## Build

CI run `51959995617` for `e0e9af8` (Android CI): success.

## Not yet verified in game

- Whether synthetic `KEYCODE_T` dispatched through `MinecraftActivity`
  actually opens chat on 1.21.80.
- Whether `setText` + `nativeSetTextboxText` reaches the game text box in the
  opened chat and whether `nativeReturnKeyPressed()` sends the command/message.
- Whether the chat opens with prefilled text that should be preserved instead
  of replaced (current design replaces it with the macro action).
- Soft keyboard behaviour and whether the overlay buttons hide/reappear
  cleanly around chat open/close.
