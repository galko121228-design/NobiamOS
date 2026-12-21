# Nobiam Hub

Nobiam Hub is a landscape-first Android launcher for Minecraft: Bedrock Edition. It imports an official Minecraft APK, manages isolated game instances, and organizes worlds, packs, and backups. The launcher requires a legitimately owned copy of Minecraft from Google Play and runs on ARM64 devices with Android 9 (API 28) or later.

## Downloads and support

- Project: [galko121228-design/NobiamHub](https://github.com/galko121228-design/NobiamHub)
- Downloads: [Nobiam Hub releases](https://github.com/galko121228-design/NobiamHub/releases). If no APK is published there, build from source. Do not install a different project's release as a Nobiam Hub update.
- Issues: [Nobiam Hub issues](https://github.com/galko121228-design/NobiamHub/issues)

Nobiam Hub does not check for APK updates in the background. Install updates manually from its own release channel and use the same release signing key. Preloader refreshes its compatibility rules from the Nobiam Hub repository in the background, with the last valid download and bundled rules available offline.

## Build from source

Use JDK 21, Android SDK 36, Android NDK `28.2.13676358`, and CMake `3.22.1`.

```sh
git clone --recurse-submodules https://github.com/galko121228-design/NobiamHub.git
cd NobiamHub
```

A source ZIP does not include the `preloader-android` and `libHttpClient` submodules. Use the corresponding Git checkout with `git submodule update --init --recursive`. To fetch the matching GitHub versions for an unpacked ZIP, run `sh scripts/fetch-native-deps.sh` (on Windows, use Git Bash). The libraries are downloaded for the build, not by the installed launcher. See the [build guide](docs/guide/build.md) for the Nobiam Preloader patch, Firebase build setup, and Gradle command.

The Android application ID and legacy backup format were kept unchanged for compatibility. Upgrade compatibility still requires the same signing key. Back up your worlds before replacing an installed APK.

## License and origin

Nobiam Hub is a modified derivative of LeviLaunchroid, developed by the LeviMC / LiteLDev team and contributors. The original attribution and the Apache-2.0 license are retained in [NOTICE](NOTICE) and [LICENSE](LICENSE). Individual dependencies keep their own licenses. Nobiam Hub is not affiliated with Mojang or Microsoft.
