# EVIDENCE — AutoTotem Rebuild (1.21.80, libminecraftpe.so)

Легенда:
- **CONFIRMED**: адрес + дизасм/декомпиляция + объяснение
- **REFUTED**: доказано, почему кандидат неверен
- **NOT PROVEN**: кандидат, не подтверждённый

Все адреса — RVA (file offset). VA Ghidra = RVA + 0x100000. Релокации: .rela.dyn @ 0xa41000,
{r_offset, r_info, r_addend}; r_info=0x403 для R_AARCH64_RELATIVE (не путать с addend!).

---

## 1. Триггер: собственное срабатывание тотема — CONFIRMED

- `LocalPlayer::handleActorEvent` = **0x654a460**, слот vtable **70 (0x230/8)** первичной vtable
  LocalPlayer `0xe624fa8` (релокация 0xe6251d8 → 0x654a460).
  - Сигнатура: `(this, w1 = eventId (byte), w2 = data)`; в прологе `and w9, w1, #0xff`;
    свитч `sub w8, w9, #0x23; cmp w8, #0x27`; ветка eventId **0x41** → 0x654a5e4.
  - `Player::handleActorEvent` = 0xac9a3fc (слот 70 vtable Player 0xe8a4f00) — 0x41 игнорирует;
    RemotePlayer наследует Player → чужие тотемы слот 70 LocalPlayer не вызывают.
  - Диспетчеризация: `ClientNetworkHandler::handleActorEvent` 0x66f80a4 → Level→actor (vt+0x230).
- `LocalPlayer::tick` = **0x6540bf4**, слот vtable **25 (0xc8/8)** — используется для отложенной
  обработки (окно ожидания слот-апдейта).

## 2. Порядок «событие vs слот-апдейт» — NOT PROVEN статически (решается логикой)

- Серверный отправитель ActorEvent 0x41 статически не найден (интегрированный сервер).
- Решение: **order-independent**: после события 0x41 ставим pending на 1000 мс; каждый тик:
  - offhand — тотем → ждём (слот-апдейт ещё не пришёл, либо тотем реально остался);
  - offhand не тотем → ищем тотем в инвентаре → Place (offhand пуст) / Swap (offhand занят);
  - нет тотема / окно истекло → pending снимается.

## 3. Offhand: чтение/запись — CONFIRMED

- **`getOffhandSlot(player)` = 0xaf736fc** → `ItemStack const&`. Трамплин:
  `stp x29,x30,[sp,#-0x10]!; mov x29,sp; add x0,x0,#8; bl 0xac41968; ldr x8,[x0];
  mov w1,#1; ldr x2,[x8,#0x40]; ldp x29,x30,[sp],#0x10; br x2` (40 байт).
  Используется в `Player::setOffhandSlot` 0xac9c694, `Mob::consumeTotem` 0xac8b5d4,
  `Mob::getEquippedTotem` 0xac9e024.
- **`setOffhandSlot(player, ItemStack const&)` = 0xaf736f4** → `mov w2,#1; b 0xaf732e0`.
- `Player::setOffhandSlot` 0xac9c694: проверяет `[player+0x9e8]` (ItemStackNetManagerClient)
  vt+0x10, строит NetworkItemStackDescriptor (0xb9d10c0) старого и нового стека, копии ItemStack
  (0xb9f8378), событие player+0x9a0, в конце 0xaf736f4.
- **REFUTED**: offhand @ PlayerInventory+0x18 — прямого доступа `player+0x580 → +0x18` в коде
  нет (единственный кандидат 0xac9d668 ложный — add на стеке). Offhand читается только через
  0xaf736fc. Старый код читал неверный слот.

## 4. Идентификация тотема — CONFIRMED

- **`isItem(stack, HashedString const*, bool)` = 0xb9e2b60** → bool. Пустой стек (stack+8 == null)
  → false (ветка 0xb9e2bc8).
- HashedString тотема: глобальный слот **[0xeb6d1a0]** → статический HashedString @ 0xecadcc8:
  hash **0x4f6f857bc820ff04** = `minecraft:totem_of_undying` (init 0xb9a3020-0xb9a3044, строка
  0x25dddf8). Используется в `Mob::getEquippedTotem` 0xac9e024 (0xac9e06c-0xac9e07c).
- `Mob::getEquippedTotem` 0xac9e024: offhand → если isItem(totem) → offhand; иначе
  selected = 0xac48f3c(PlayerInventory) → если isItem(totem) → selected; иначе EMPTY 0xecb0518.
- `Mob::consumeTotem` 0xac8b5d4 использует [0xeb6ca68] → HashedString @ 0xecad610 = `minecraft:shield`
  (hash 0xa1cd604ea7d4cacf, init 0xb9a26b8-0xb9a26dc, строка 0x2569dd0).
- Статический пустой ItemStack = **0xecb0518**; [0xeb6bc08] → 0xecb0518; сравнение стеков 0xba00838.
- ItemStack layout (CONFIRMED): vtable 0xe982d28, handle @ +0x08 (→ [handle] = Item*), Item* +0x18,
  short id +0x20 (0x7fff=any), short count +0x24; sizeof 0x98; net-id payload tail +0x80.
  Пустой стек: handle == null (проверено в 0xb9e2b60, 0xac9e024, 0xb9ff66c).

## 5. Инвентарь и маппинг слотов — CONFIRMED

- PlayerInventory* @ Player+0x580; Inventory* @ PlayerInventory+0xb8;
  вектор слотов: begin @ Inventory+0x140, end @ Inventory+0x148, stride 0x98, 36 слотов.
  `Container::getItem(int)` 0xaaef0dc: (end-begin)/0x98 <= slot → EMPTY 0xecb0518, иначе begin+slot*0x98.
- `Inventory::getSlotOffset` 0xaaef0d4 = `mov w0,#9; ret`; 0xac48838 = `Inventory* = [PlayerInventory+0xb8]; b 0xaaef0d4`.
- `InventoryContainerModel` vtable 0xe895d40:
  - vt+0xb8 → 0xabe7f60: `ldrb [x0+0x28]` (containerId); если == 0x1d → `PlayerInventory::getInventory?` + getSlotOffset (=9); иначе 0;
  - vt+0xc8 → 0xabe8214: `w1 = base + slot` → getItem.
  → **hotbar (cid 28) slot 0..8 → Inventory idx 0..8; inventory (cid 29) slot 0..26 → idx 9..35**.
  - offhand: cid 0x22 (34), slot 1 (OffhandContainerModel ctor 0xab7c4c8, w1=0x22, 1 слот; OFF_HAND_BEDROCK_SLOT=1).

## 6. ItemStackRequest pipeline — CONFIRMED

- Guard/beginRequest 0xab04034, addRequestAction 0xab04094, finish 0xab0405c; запрос 0x48 байт.
- Descriptor SlotInfo 0x28 байт: {u8 containerId @0, i32 netIdRaw @4, i32 hasValue @8, u8 slot @0xc,
  payload[0x10] @0x10, i32 variant @0x20}; payload из stack+0x80: 0xaaf23c8(payload, stack+0x80);
  `stack+0x80` = 0xb9fa624 (`add x0,x0,#0x80; ret`).
- Фабрики: makeTake 0xabb29a0 (type 0), makePlace 0xabb2934 (type 1), makeSwap 0xabb2a0c (type 2).
  Сигнатуры: `out& = makePlace(amountPtr, src, dst)` (x0=amount, x1=src, x2=dst, x8=out),
  `out& = makeSwap(src, dst)`. Ctor'ы: Place 0xab015dc, Take 0xab01598, Swap 0xab01620 →
  общий ctor 0xab00834 (typeId +8, amount +0xb, src-блок +0x10, dst-блок +0x38, 0x60 байт).
  UI-пример: dec_uiswap (0xabb4c98) — FUN_0acb2934(out, amountPtr, src, dst), FUN_0acb2a0c(out, src, dst).
- ItemStackNetManagerClient @ LocalPlayer+0x9e8: поле +8 (u8) — флаг отправки (vt+0x10), +0x60 —
  открытый запрос, +0x68 — очередь (sendPending 0xaaf80dc).

## 7. Старые кандидаты — статус

| Кандидат | Статус |
|---|---|
| PlayerInventory+0x18 = offhand | REFUTED (см. §3) |
| LocalPlayer slot 70 handleActorEvent | CONFIRMED (0x654a460) |
| LocalPlayer::tick 0x6540bf4 slot 25 | CONFIRMED (старый код верифицировал байты) |
| Swap factory 0xabb2a0c | CONFIRMED |
| Guard 0xab04034 / Add 0xab04094 / Finish 0xab0405c | CONFIRMED |
| Item name via Item+0xb0 string | NOT PROVEN — заменено на isItem 0xb9e2b60 + HashedString тотема |
| srcSlot = idx (0..35) для cid 29 | REFUTED — верно `idx - 9` для cid 29 (см. §5) |

## 8. Что проверяется ТОЛЬКО в игре (после сборки CI)

- Примет ли сервер Place/Swap без открытого экрана; реально ли тотем в offhand (9 сценариев).
- Порядок прихода ActorEvent 0x41 и слот-апдейта (pending-окно).
- Поведение при открытом инвентаре/сундуке, смерти/респавне/смене мира.
- Значение count @ +0x24 у тотема (amount для Place; fallback 1 при <=0).
