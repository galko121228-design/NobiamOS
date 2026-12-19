# Nobiam Hub colour system (Glass & Sky)

The launcher UI follows the approved blue-glass reference screens. The Minecraft in-game HUD continues to use its own independent `overlay_*` palette.

| Role | Token | Value | Use |
|---|---|---:|---|
| Sky background | `background` | `#93B9D2` | Launcher backdrop |
| Deep glass | `HubScene.Glass` | `#D6365672` overlay | Main content panels |
| Secondary glass | `glass_fill` | `#28FFFFFF` | Cards and nested surfaces |
| Glass rim | `glass_rim` | `#66FFFFFF` | Fine card outline |
| Primary green | `primary` | `#7BDB68` | Selected tabs, primary actions |
| On primary | `on_primary` | `#10220E` | Text/icons on green |
| Marketplace yellow | `tertiary` | `#FFC857` | Store-category emphasis |
| Main text | `on_surface` | `#FFFFFF` | Titles and body text |
| Secondary text | `text_secondary` | `#D6E4ED` | Descriptions and hints |

Rules:
- Use the shared `HubScene.Glass` for major launcher panels.
- Use `hub_green` / `primary` only for selected or primary actions.
- Keep secondary cards translucent blue; do not introduce unrelated white Material surfaces.
- Keep `overlay_*` tokens separate from launcher colours.
- Preserve the launcher’s voxel island/cloud backdrop and the top/bottom app chrome.

The reference layouts and implementation scope are documented in `NOBIAM_HUB_GLASS_DESIGN.md`.
