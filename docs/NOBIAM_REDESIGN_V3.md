> Historical note: this Deepslate & Moss proposal has been superseded by the approved Glass & Sky reference design in `NOBIAM_HUB_GLASS_DESIGN.md`. The current launcher palette is documented in `NOBIAM_COLOR_SYSTEM.md`.

# Nobiam Reborn — UI v3 "Deepslate & Moss"

Goal: a calm, landscape-first launcher that feels crafted. No neon, no gradients on controls,
no glow; one accent, tonal layers, and feedback on every touch.

## Layout
- **Navigation rail** replaces the top bar (`nav_bar.xml`, wrapped in `BaseActivity`). Landscape has
  plenty of width and little height, so the rail spends width, frees vertical space for content and
  keeps the three destinations under the thumb. The active destination is a pill indicator.
  Window insets: the wrapper pads for display cutouts, since landscape cutouts sit on the left/right.
- **Home** is two panes: left, the thing you do most (instance picker and a full-width Launch);
  right, content counts (rows share the panel height) and two quiet tool tiles.
- Radii step down with importance: 28 hero, 24 panel, 18 tile, 14 row/field.

## Surfaces and state
- Cards have no border; hierarchy is tone (`background` < `surface` < `surface_variant` < `surface_raised`).
- Every tappable surface has a ripple. Selected = accent ring or accent container. Disabled launch goes quiet.
- Light and dark share one set of token-based drawables (the duplicated `drawable-night` shapes with
  hard-coded blues were removed).

## Motion
- One orchestrated entrance on Home: panes settle in from their sides (380 ms, emphasized decelerate).
- Press feedback uses a medium-stiffness spring (it was low, which felt sluggish): 0.97 on large
  surfaces, 0.98 on dense rows.
- The tip text reserves two lines so rotating tips never move the Launch button.

## Palette
See `NOBIAM_COLOR_SYSTEM.md`. The legacy cyan default accent is migrated to "follow the theme".

## Fixes found on the way
- `levi_bg` had no night value, so the window flashed light behind the dark theme.
- Stray hard-coded greys/reds/cyan in dialogs, instance settings and switch tracks now use tokens.

## Not changed
- Launcher icon (`mipmap/ic_launcher*`) is still the cyan "N" on black; swap the asset if you want it to match.
- Overlay layouts used inside the game and the pixel-art sprites keep their own colours.
- `activity_main_new.xml` is unused and still includes the nav bar in a vertical stack.

## Validation
Gradle was not run here (no network for the Gradle distribution or the empty submodules). Checked
statically: all 277 resource XML files are well-formed, every `@resource` reference resolves, every
`R.id.*` used by code is still declared, the home layout's view ids and types are identical to before,
and the edited Java files are brace/paren balanced. Visual checks were done on an HTML render of the
layout, not on a device. Please build and look at the real thing on a small (about 640x320dp) and a
large landscape screen.
