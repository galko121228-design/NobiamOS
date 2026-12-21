# Nobiam Hub UI — Glass & Sky reference

This document defines the launcher-facing visual system used by the v26 UI pass. The three approved reference screens are Quick Launch, About, and Resource Packs.

## Visual language

- Background: soft sky blue (`#93B9D2`) with the pixel-cloud/island scene drawn by `HubScene`.
- Main surfaces: deep translucent blue glass with rounded corners and a fine white rim (`HubScene.Glass`).
- Secondary surfaces: lighter blue translucent cards and search fields.
- Primary action/selected state: bright green (`#7BDB68`) with dark ink (`#10220E`).
- Secondary marketplace accent: warm yellow (`#FFC857`).
- Typography: MiSans, white primary text, pale-blue secondary text.
- App chrome: the shared Nobiam Hub title chip and Change background action at the top, with the same five-item bottom navigation.

## Reference compositions

- **Quick Launch:** left information/voxel illustration column; segmented two-tab control; three-column action grid with section labels.
- **About:** wide identity header, Bedrock badge and voxel island; two side-by-side credit/maintainer glass cards.
- **Resource Packs:** left title/description panel; three-item content selector; search field and green Import action; dashed empty/content region.

## Implementation

- `BaseActivity` provides the shared top/bottom app chrome.
- `HubScene` draws the sky and voxel scene; `HubScene.Glass` is the common glass surface.
- `activity_quick_launch.xml`, `activity_about.xml`, and `activity_content_list.xml` define the three reference compositions.
- Material-based secondary pages are wrapped in the same glass shell. Their existing view IDs and activity click handlers are preserved.
- Launcher UI colour tokens in `values/colors.xml` and `values-night/colors.xml` follow the same sky/glass palette. The `overlay_*` colours remain independent so the in-game HUD keeps its own visual identity.

## Non-goals

The Minecraft runtime, URI launch handlers, mod/HUD rendering, account authentication, file operations, and content import/export logic are not changed by the visual pass.

## Validation

Resource XML files were parsed locally. A Gradle build could not be run in this environment because the wrapper distribution was not cached and `services.gradle.org` was unreachable. Device rendering still needs a real Android build/device check, especially for compact portrait layouts and user-selected custom backgrounds.
