# DeathPoint — state

## What it is

Inbuilt mod `death_point` ("Death Point"). Remembers where the local player
last died and draws a marker over the game: a pixel skull icon pinned to the
screen border in the direction of the death point, an arrow pointing towards it
relative to the player's head yaw, and the exact distance in blocks (`%.1f` +
`m`, Minecraft-style 5x7 pixel font with drop shadow) below the skull.

## Native side (`app/src/main/cpp/inbuiltmods/src/deathpoint/deathpoint.cpp`)

Verified 1.21.80 profile, fail closed on any other build (RVA must match and
entry bytes must be pristine before any hook is installed):

| what | slot / RVA | verified bytes |
| --- | --- | --- |
| `LocalPlayer::handleActorEvent` (anchor + death trigger, ActorEvent id 3) | vtable slot 70, RVA `0x654a460` | 48 |
| `LocalPlayer::tick` (samples position + head yaw) | vtable slot 25, RVA `0x6540bf4` | chain-hooked, slot must equal base + RVA |
| position getter (reads Vec3 at `[actor+0x208]`) | vtable slot 12, RVA `0xaf67aa8` | 32 |
| head rotation reader (ECS `ActorHeadRotationComponent` `0xbabe7211`) | RVA `0xaf86004` | 36 |

Both hooked functions are also hooked by AutoTotem; `pl::memory::hook` chains
detours (DeathPoint uses `HookPriority::High`). Shared state is atomics only;
the game thread never allocates, takes locks or calls JNI.

JNI (`DeathPointMod`): `nativeInit`, `nativeSetEnabled`, `nativeIsInitialized`,
`nativeFillState(float[9])` -> player xyz, head yaw, death xyz, has-death flag,
death sequence.

Log tag `LeviDeathPoint`: hooks-ready line, heartbeat `player pos=... yaw=...
death#N at (...)`, and one line per captured death.

## Java side

- `DeathPointMod` — version gate (`MinecraftVersionCompatibility.hasDeathPointProfile`),
  lazy install on a worker with retries, enable flag.
- `DeathPointOverlay` — passive full-screen `TYPE_APPLICATION_PANEL` window,
  Choreographer loop, hidden while a menu / input is active. Skull is 8x8
  pixels, digits/`.`/`m` are 5x7 pixels, arrow shows relative bearing
  (`atan2(-dx, dz) - yaw`).
- Wired through `ModIds.DEATH_POINT`, `InbuiltModuleProvider` (no size/opacity
  configs, like ESP), `InbuiltOverlayManager`, `MinecraftActivity`
  (`applyDeathPointPreference`, `ensureDeathPointOverlay`, pause/destroy),
  `values/strings.xml`.

## Build

CI run `51949470541` for `54ea5ec`: success.

## Not yet verified in game

- That the server delivers ActorEvent id 3 to `LocalPlayer::handleActorEvent`
  on local death.
- That vtable slot 12 (`0xaf67aa8`) is the player position (candidate from
  static analysis; heartbeat log prints the sampled coordinates for checking).
- Head yaw sign / forward convention (0 = +Z, 90 = -X) against the game camera.
- Font is an approximation of the Minecraft pixel font (no game font asset is
  available in the repo), not the game's own glyph atlas.
