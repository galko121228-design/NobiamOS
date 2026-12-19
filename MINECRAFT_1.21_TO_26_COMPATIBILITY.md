# Minecraft 1.21.x–1.26.x / 26.x compatibility

## Version handling

The launcher accepts recognized Bedrock versions from 1.21.80 through 1.26.x. It also
accepts the newer 26.x version labels. Both are normalized internally, for example
`26.60.6` becomes `1.26.60.6` for comparisons and native-rule selection. The previous
1.21.80 minimum is retained because builds below it were already rejected by the
project and their runtime layout has not been verified.

The same comparator is used by launch validation, runtime-library selection and
GamePackageManager cache-library selection. Unknown strings keep the prior fail-open
launch behavior; they are not evidence that the version works.

## Built-in feature matrix

| Feature | Compatibility behavior |
|---|---|
| Keystrokes overlay | Uses Android keyboard/mouse events; physical keys and mouse are version-independent. Touch joystick positions are not translated into WASD. |
| CPS display | Uses input-event fallback generally; exact LocalPlayer swing hook is included only for 1.26.52.x. |
| F5/F1 buttons, Auto Sprint, Quick Drop, Virtual Cursor | Route through Android/Preloader input events rather than fixed Minecraft function addresses. Runtime verification is still required. |
| FPS Display / FPS Unlock | Use EGL / Android frame-rate hooks instead of Minecraft class offsets. Runtime verification is still required. |
| Net Stats | Observes system socket traffic, not Minecraft private class layouts. Runtime verification is still required. |
| In-game menu/HUD state | Uses minimum-version Preloader profiles starting at 1.26.30, 1.26.40, 1.26.50 and 1.26.60, plus a pinned 1.26.52.x profile; missing or unmatched profiles fall back to the global Mod Menu. |
| Zoom / Snaplook | Existing CameraAPI vtable slot hooks are allowed only on the 1.26.52.x family. Other builds skip native initialization to avoid guessing a private vtable slot. |
| Armor HUD | Hooks `HudArmorRenderer::update` (vtable slot 4) and reads the equipment stacks; verified only for 1.21.80.x. Other builds skip native initialization and the panel reports that armor data is unavailable. |

## Known profile behavior

- 1.26.52.x: local pinned rule includes LocalPlayer::swing and the menu/HUD signatures.
- 1.26.60 and newer: tries the bundled menu/HUD signature family; missing signatures trigger the safe global-menu fallback.
- 1.26.50+: uses the 1.26.50 menu/HUD signatures and ClientInstance vtable index 151 until a newer minimum-version rule takes precedence.
- 1.26.40+: uses the 1.26.40 menu/HUD signatures and ClientInstance vtable index 150 until a newer rule takes precedence.
- 1.26.30+: uses the 1.26.30 signature-based menu-state rule until a newer rule takes precedence.
- 1.21.x and 26.x builds below 26.30: no private menu-state profile is bundled; the global Mod Menu fallback is used. Input-based overlays remain available.

The launcher refreshes Preloader rules from the Nobiam Hub GitHub repository in the
background. A failed download leaves the last valid cache intact. The launcher
keeps bundled pinned profiles and still uses newer bundled ranges when the file
on GitHub is older. Without a valid download it uses the bundled rules.

## Build and testing notes

The Android CI workflow copies the runtime patch into `preloader/src/pl/runtime` after
checking out the submodules. The source archive does not include the Preloader and
libHttpClient submodule contents, so a local full native build from this ZIP needs those
submodules. A release APK must be built and tested against each target Minecraft build
before claiming that every native function works on that version.
