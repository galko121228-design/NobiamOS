# Nobiam Reborn — UI refresh v2

This pass refreshes the launcher UI for its existing landscape-first layout.

## Design system
- Cyan + indigo accent system with separate light and dark palettes.
- Consistent rounded surfaces, borders, chips, dashboard tiles and selected states.
- Semantic text, divider and surface colors replace several hard-coded grays.

## Screens refreshed
- Main launcher dashboard and quick-action rows.
- Settings header, segmented tabs and shared cards.
- Minecraft instance picker and instance cards.
- Accounts screen and account list cards.
- Content manager category tiles.
- Full-screen mods page and mod rows.
- About screen with separate upstream author credit and Nobiam fork maintainer credit.
- Shared navigation bar and cross-fade transitions.

## Preserved behavior
Existing view IDs, RecyclerView IDs, adapter contracts, game launch handlers, account actions,
content-manager actions, settings controls and world actions were retained. The About screen
adds a GitHub link to the NobiamHub fork while keeping the NobiamOS Telegram link.

## Validation
This archive contains source changes only. Resource XML is checked for well-formedness;
Gradle/Android build status is reported separately after validation.
