# How the Armor HUD reads durability

## What it shows

One compact row per armor slot (head, chest, legs, feet): the remaining durability in percent on the
left, right-aligned, and the piece icon (transparent PNGs `ic_armor_helmet/chestplate/leggings/boots`
in `drawable-nodpi`, 96x96, drawn from the 16x16 pixel-art grid) on the right. There is no panel
background and no bar; the percentage is green above 50%, amber down to 20%, red below that. A slot
with no armor is shown with a dimmed icon, and an item that has no durability (for example a carved
pumpkin) shows an em dash instead of a percentage. The panel is 52 x 62 dp at scale 1; the helmet and
boots rows are pulled 2 dp towards the chestplate/leggings (`HELMET_PULL`, `BOOTS_PULL`) because those
sprites are shorter. The HUD editor draws a faint frame so the panel can be grabbed. Nothing is drawn
from guesses: if the game side is unavailable the panel shows a dashed white outline of each piece
(no text), stroked from the exact sprite silhouettes in `SLOT_DASHES`.

## Where the numbers come from

The module copies what the game itself does for its own armor bar, in `src/armor/armor.cpp`:

```
HudArmorRenderer::update(self, provider, context)    vtable slot 4 -> 0x05f8201c
  provider->vtable[0x108](provider)   -> Actor*       local player
  ActorEquipmentComponent accessor    -> ItemStack*   0x0b0730c8, slots 0..4
    stack+0x8 -> item handle -> Item*                   0x0bafd564 does both loads
    ItemStackBase::getDamageValue     -> uint32         0x0bae28a8 ("Damage" tag getter)
    Item::getMaxDamage               -> uint16          vtable slot 36 -> 0x0bae15e4 (+0x110)
```

`update()` refreshes the vanilla armor bar every frame and already holds the player provider, so it
is used as a per-frame trigger: the detour calls the original first (with all arguments intact,
including the full 64-bit third context pointer), then (at most once per 100 ms) reads the five
equipment slots. No game function is called from Java, and the JNI side only copies a cached
snapshot guarded by a try-lock, so a busy read never stalls the render thread.

Item damage is read by calling `0x0bae28a8(stack)` - the exact accessor the game's Molang
`query.remaining_durability` uses. It guards the item handle and the stack's user data itself and
returns 0 when the stack has no `Damage` tag (an undamaged item). The function is resolved by a
unique 36-byte prologue signature, verified against the entry bytes and only then called.

Max damage is virtual: `Item::getMaxDamage` is vtable slot 36 and on 1.21.80 points at
`0x0bae15e4` (`ldrh w0, [x0, #0x110]; ret`). The HUD calls the item's own vtable slot (so subclass
overrides are respected) after checking that the entry is executable code, and falls back to the
RTTI-resolved, byte-verified base `4Item` getter if the slot is not callable.

## Version gate

Everything above was verified against Minecraft **1.21.80** only: the RTTI names
(`16HudArmorRenderer`, `4Item`), the vtable slot numbers, the `0x0b0730c8` and `0x0bae28a8` byte
signatures, the `+0x108` provider slot and the `+0x110` max-damage field.

`MinecraftVersionCompatibility.hasArmorDurabilityProfile()` accepts only 1.21.80.x.
`ArmorMod.init()` calls it before loading anything, so on every other build the module refuses to
run and the HUD shows the "unavailable" line. Even inside 1.21.80 the module still fails closed:
the resolved `update` entry must match its 16-byte prologue, the equipment accessor must resolve to
executable code, the damage getter must match its 36-byte signature/entry, and `Item::getMaxDamage`
must resolve through RTTI and match `ldrh w0, [x0, #0x110]; ret`; otherwise the hook is never
installed. Resolution failures are retryable because the game library may still be loading; the
panel tries again up to three times (1 s after it appears, then twice more at 2 s) and then shows
the unavailable line. The actual hook call is attempted at most once per process, so a half-finished
attempt cannot stack a second detour.

## Host checks

From `app/src/main/cpp/inbuiltmods`:

```sh
g++ -std=c++20 -Isrc tests/armor_core_test.cpp -o /tmp/armor && /tmp/armor
g++ -std=c++20 -Isrc tests/netstats_core_test.cpp -o /tmp/netstats && /tmp/netstats
```

The core math (missing slot, item without durability, damage above max, snapshot clipping and
staleness) is covered there. The actual hook, the vtable entries and the in-game HUD still require
a device test on 1.21.80.

## Material icons

Diamond, iron, gold and leather pieces have their own icons (`ic_armor_<material>_<piece>`, 96x96). The material
is recognised by max durability (`MATERIAL_MAX_DAMAGE` in `ArmorHudOverlay`). Chainmail shares the iron
values, so the native side looks for its id inside the Item object and reports it as present = 2.
If the id is not found, the piece is drawn as iron. Everything else uses the default icons.
