# Compatibility and FAQ

## Supported Devices

Nobiam Hub targets Android 9.0 or later on ARM64 devices. Devices with more
available RAM and storage will have a better experience, especially when
managing multiple versions or large worlds.

## Minecraft Requirement

Nobiam Hub requires the official Minecraft Bedrock Edition app from Google
Play. It is designed for legitimate players and does not provide a Minecraft
license.

If Minecraft is not installed, installed from an unsupported source, or too old
for the current launcher behavior, the launcher may stop before starting the
game.

## Minecraft Versions

The launcher accepts recognized Minecraft Bedrock versions from 1.21.80 through
1.26.x. It also recognizes the newer 26.x numbering scheme and normalizes it to
the matching 1.26.x compatibility line (for example, 26.60 is compared as
1.26.60). The previous 1.21.80 minimum is retained because earlier 1.21 builds
were explicitly rejected by the project and their runtime layout has not been
verified here. Unrecognized version strings retain the launcher's previous
fail-open behavior and are not proof of compatibility.

Imported versions should use version isolation when their data should remain
separate from the installed version.

## Built-in feature compatibility

Features that use Android input events, ordinary overlay drawing, EGL frame
callbacks, or socket observation do not depend on Minecraft's private class
layout. Their core implementation is shared across the supported version range,
but still needs device-by-device runtime testing.

Features that hook private Minecraft functions use separate version profiles:

- The in-game menu/HUD state hooks have bounded profiles for minimum-version profiles starting at 1.26.30,
  1.26.40, 1.26.50, and 1.26.60, plus a pinned 1.26.52.x profile. Other builds or unmatched
  signatures use the global Mod Menu fallback instead of guessing an address.
- The LocalPlayer swing hook is pinned to the 1.26.52.x profile. On other
  versions, CPS uses the available input-event fallback.
- The current Zoom and Snaplook vtable hooks are restricted to the 1.26.52.x
  family. On other versions their native initialization is skipped until a
  matching CameraAPI profile is added; this avoids calling an unverified vtable
  slot.

Therefore, launcher support across 1.21.x–1.26.x does not mean every private
Minecraft hook is available on every release. A native profile must be checked
against that exact game build before it is enabled.

## Storage and Migration

The launcher may need to migrate older data directories before continuing. Do
not delete the old directory until the migration succeeds and you have confirmed
that worlds, packs, and settings are available.

Backups are stored under the launcher-managed backup location. For important
worlds, keep another copy outside app storage.

## Native Modules

Native modules run native code in the game process. Install only modules from
sources you trust, and test them with an isolated version first.

## Common Questions

### Why does the launcher say Minecraft is missing?

Install or update the official Minecraft app from Google Play, then open
Nobiam Hub again.

### Why can an imported version fail to launch?

Imported versions often need version isolation. Enable it in the instance
settings and try again.

### Where should developer API questions go?

Use the [Developer](/guide/developer) section. The Preloader API reference is
intentionally grouped there instead of the main user guide.
