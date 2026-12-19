# Nobiam Hub — Field Deck in-game HUD

## Design direction

The in-game interface has been redesigned as a compact **Field Deck** control surface. It is a new visual direction, not a restyle of the previous screenshot layout: a narrow vertical dock, a session header, fast filters, a dedicated quick-action strip, and a responsive module library (one to four columns depending on the available landscape width).

Palette: deep forest graphite, Nobiam moss green as the primary action color, and amber as a secondary highlight. The panel is translucent so the Minecraft world remains faintly visible behind it. The default menu opacity is 88%; existing user-selected opacity values remain respected.

## In-game usability

- Navigation uses a compact dock with larger touch targets and short labels.
- Module cards have a stronger visual hierarchy: icon, name, short description, favorite, state, and configuration entry.
- The module library adapts from one to four columns to preserve label width and touch comfort across different landscape screen sizes.
- Search and category filters remain available without leaving the module library.
- The enabled-module counter and favorite bulk action are available in the quick-action strip.
- The destructive "Disable all" action asks for confirmation.
- The HUD Editor toolbar is a detached compact panel; leaving the editor restores the menu scrim.
- Floating mod buttons, external keycaps, HUD Editor selection states, notifications, cursor and FPS/CPS panels share the new cyan / midnight identity.

## Behavior preservation

Existing module providers, toggle handlers, favorite persistence, module configuration renderers, external button overrides, and overlay positioning callbacks remain the source of truth. The layout changes retain the IDs consumed by the existing overlay controller and adapter.

## Checks

- Parsed all Android resource XML files successfully.
- Checked resource references in the updated overlay layouts.
- Checked that Java view IDs used by `ModMenuOverlay` and `ModMenuAdapter` are present in the layouts.
- Full Android resource processing / APK build was not available in this environment: the Gradle wrapper needs Gradle 8.13 from `services.gradle.org`, but network access was unavailable. Runtime validation on a device is still required.

Build from the project root with:

```bash
./gradlew :app:assembleDebug
```

## Nobiam Moss update

- Overlay palette moved from cyan/midnight to the launcher's green identity (#8CC866 accent, amber for favorites); surfaces are ~80-85% opaque so the world shows through.
- Menu opacity slider now goes 45-100% (default 90%).
- Enabled modules: solid green status pill + green accent bar on the card.
- New: session timer in the dock, compact side panel mode (game stays visible), haptic feedback toggle.

## Black glass menu (current style)

- Panel is a translucent **black** shell with a thin light outline. The menu-opacity slider (45-100%) now changes only the alpha of this background (100% = 80% black), so text and controls stay sharp and no offscreen layer is needed while scrolling.
- Header: Nobiam logo + "Nobiam Hub" on the left; search field and a single **"-"** (hide) button on the right. The old cross and the separate minimize button are gone from the header.
- Left rail: Modules / Favorites / Enabled / Inbuilt / External (with live counters), then HUD Editor and Settings. Footer holds the session timer and the compact side-panel toggle. Under 500 dp panel width the rail collapses to icons only (52 dp) and the module grid recalculates its columns.
- Module pills are flat translucent tiles; enabled ones get a soft accent fill + thin accent line (follows the overlay accent of the current theme, moss in night / violet otherwise).
- Performance: no gradients, no elevation/shadow, no whole-view alpha, alpha-only section transitions (120 ms), shorter enter/exit animation, fixed-size RecyclerView with a larger view cache, `FLAG_HARDWARE_ACCELERATED` on the overlay window.
- Not verified on a device (no Android SDK here): resource references, view ids and Java syntax were checked statically only.

## v15 UI pass: quick options, module options, settings, notifications

- **Long press on a module** opens a docked *Quick options* column on the right of the grid (232 dp) instead of the old bottom strip: icon tile + live status + close, option cards (compact variant of `ModConfigView`), and an "All options" pill in the section header row. A plain tap now only toggles the module; the grid drops to 1-2 columns while the column is open.
- **Module options page** and the quick column share one renderer: flat cards with inset hairlines, uppercase group labels, value chips, a segmented control for radio options, accent-tinted sliders with [-]/[+] steppers.
- **Settings**: two flat cards (behaviour / appearance) with icon tiles, inset dividers, shared switch tints (`hud_switch_thumb/track`), value chips; left column is wider so descriptions stay on one line. Reset button uses the danger colour.
- **Notifications** moved to the bottom-right corner (18 dp from the edges): black glass card, icon tile, name + live status dot, "N ACTIVE" chip and a thin countdown bar. Slides in from the right, non-touchable (touches pass through to the game).
- New drawables: `bg_hud_card`, `bg_hud_chip`, `bg_hud_divider`, `bg_hud_divider_icon`, `bg_hud_toast`, `bg_hud_tile_on`, `bg_hud_dot`, `bg_hud_bar`, `ic_hud_arrow_right`. New string: `mod_menu_quick_options` (en, ru).
- Not built on a device here (no Android SDK): XML, resource references, view ids and Java syntax were checked statically only.

## v15 motion: "Bloom" menu open/close

- New `MenuMotion` drives the menu animation. Opening: the panel grows out of the Nobiam logo that was tapped (circular reveal centred on the logo + the panel settling 90% -> 100% around the same point), a thin accent ring leaves the logo, and the header, rail, section header and module tiles arrive in a wave that follows the circle (start delay = distance from the logo). Closing: the reveal runs backwards (240 ms) and the panel folds into the logo.
- Only transforms, a circular clip and the scrim colour are animated: no blur, no whole-panel layer. The scrim now fades through its own drawable alpha instead of fading the whole overlay view.
- `ModMenuOverlay.setOriginView(...)` receives the logo from `ModMenuButton.openMenu()`; without an origin the bloom starts from the panel centre. If the animation cannot start, the old fade/scale is used as a fallback and a 900 ms safety net makes the panel visible.
- Timings live as constants at the top of `MenuMotion` (`OPEN_MS`, `CLOSE_MS`, `WAVE_START_MS`, `WAVE_SPREAD_MS`).

## v15 glass: slate glass menu background

- `MenuGlass` now draws a softly blurred live frame (1 sample per 1.5 dp instead of 6 dp, so the world texture stays readable), natural colours (saturation 1.0, was 1.6), a cold slate-teal tint `rgb(20,30,35)` whose alpha follows the menu-opacity slider (about 70% at the default 90%), a faint top sheen and a thin even rim. Corner radius 16 -> 20 dp (also in the `bg_hud_shell` fallback).
- Structural hairlines (header, rail/content divider, settings columns) use the new `hud_hairline` colour (pale slate-teal, 20%). The scrim behind the panel is lighter (12%) so the game around the menu is no longer dimmed.
- Constants: `DP_PER_SAMPLE`, `RADIUS_DP`, `TINT_R/G/B` at the top of `MenuGlass.java`.
