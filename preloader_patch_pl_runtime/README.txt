NobiamHub version-aware Preloader runtime patch

This folder contains the Preloader runtime files used by the launcher. GitHub Actions
copies these seven files into the checked-out Preloader submodule before CMake runs:

  app/src/main/cpp/preloader/src/pl/runtime/

The patch provides:
- Version-bounded signature rules for 1.26.30.x, 1.26.40.x, 1.26.50.x, 1.26.52.x and 1.26.60.x families.
- Vtable-index based isShowingMenu resolution where the upstream profile uses it.
- A pinned LocalPlayer::swing signature for the 1.26.52.x family, so CPS can count
  swings in air, on blocks and on entities when that hook is available.
- Safe fallback behavior when a version has no matching menu or swing signature.

The signature rules also normalize the newer 26.x Bedrock version labels to the
corresponding 1.26.x compatibility line. This does not make unknown native offsets
safe: camera vtable hooks are separately restricted in Java to the 1.26.52.x family.

The repository ZIP does not contain the Preloader submodule itself. In a normal GitHub
checkout, actions/checkout fetches it recursively and the workflow copies these sources.
For a manual local build, copy the seven C++ files listed in the workflow into the path
above before running Gradle/CMake.

Important: source-level checks do not replace a build and in-game verification on each
Minecraft version. The launcher can start the stated version range, but native hooks are
only enabled for versions with a matching profile.
