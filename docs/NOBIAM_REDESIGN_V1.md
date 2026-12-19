# Nobiam redesign — first pass

## Visual system
- Replaced the inherited green/Levi-style accent system with Nobiam cyan (`#28C8F4` light / `#45D5FA` dark) and violet (`#756BFA` light / `#928AFF` dark). See `NOBIAM_COLOR_SYSTEM.md` for how each colour role is used.
- Updated light and dark surfaces, text, outlines, dividers, and navigation capsule colors.
- Applied the updated accent to launcher UI drawable/layout resources and the default personalization preset.
- Added a distinct active navigation-tab capsule.

## Navigation and responsiveness
- Replaced the longer plain fade with a short fade + subtle vertical movement.
- Top-level Home, Settings, and About navigation now reuses an existing screen with `CLEAR_TOP | SINGLE_TOP` rather than stacking duplicate copies.

## Important verification notes
- XML resources were checked for well-formedness.
- A Gradle build could not be run in this environment because the Gradle 8.13 distribution was not cached and network access to `services.gradle.org` was unavailable.
- The original ZIP has empty `preloader` and `libHttpClient` submodule directories; those dependencies still need to be initialized before a full build.
- This is a foundation pass, not a claim that every screen has received a final device-specific layout polish. The next pass should review each activity on-device, especially narrow phone layouts, long lists, dialogs, and content-management screens.
