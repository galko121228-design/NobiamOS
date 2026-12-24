# EVIDENCE — AutoTotem Rebuild (1.21.80, libminecraftpe.so)

Легенда:
- **CONFIRMED**: адрес + дизасм/декомпиляция + объяснение
- **REFUTED**: доказано, почему кандидат неверен
- **NOT PROVEN**: кандидат, не подтверждённый

Все адреса — RVA (file offset). VA Ghidra = RVA + 0x100000. Релокации: .rela.dyn @ 0xa41000,
{r_offset, r_info, r_addend}; r_info=0x403 для R_AARCH64_RELATIVE (не путать с addend!).

---

## 1. Триггер и его «пульс» — CONFIRMED

- `LocalPlayer::handleActorEvent` = **0x654a460**, слот vtable **70 (0x230/8)** первичной vtable
  LocalPlayer `0xe624fa8` (релокация 0xe6251d8 → 0x654a460).
  - Сигнатура: `(this, w1 = eventId (byte), w2 = data)`; в прологе `and w9, w1, #0xff`;
    свитч `sub w8, w9, #0x23; cmp w8, #0x27`; ветка eventId **0x41** → 0x654a5e4.
  - `Player::handleActorEvent` = 0xac9a3fc (слот 70 vtable Player 0xe8a4f00) — 0x41 игнорирует;
    RemotePlayer наследует Player → чужие тотемы слот 70 LocalPlayer не вызывают.
  - Диспетчеризация: `ClientNetworkHandler::handleActorEvent` 0x66f80a4 → Level→actor (vt+0x230).
- `LocalPlayer::tick` = **0x6540bf4**, слот vtable **25 (0xc8/8)** — дискретный пульс мода.
  - Сигнатура `void tick(this)`: единственный ret 0x65417ec не записывает w0, w1 не читается.
  - Кто вызывает: `Level::tick` = **0xb4bdfe8** итерирует акторов (вектор @ +0xb8/+0xc0) и на каждом
    вызывает `vt[+0xc8]` — сайт вызова 0xb4be2c8..0xb4be2dc:
    `ldr x8,[x0]; ldr x8,[x8,#0xc8]; blr x8`.
  - Вызов Level::tick из 0x66ed294 (BL @ 0x66ed3f0). Т. е. тик LocalPlayer приходит каждый
    игровой тик, пока актор в списке уровня.

## 2. «Игрок сам открыл инвентарь» — REFUTED (механизм не существует)

Требование «не срабатывать, пока игрок держит инвентарь открытым сам», в 1.21.80 НЕ реализуемо
на подтверждённых фактах:

- Строковые вхождения в бинарнике: `OpenInventoryPacket`, `InventoryOpenPacket`,
  `PlayerInventoryPacket` — **0 штук** (только gameTip-строки вида «открой инвентарь»).
- Метода `openInventory` у клиента нет; ClientInstance/ServerNetworkHandler ничего подобного
  не рассылают.
- `ContainerOpenPacket` / `ContainerClosePacket` — **сервер→клиент** (в Encode-наборе клиента
  их нет), т. е. про «открытый ли экран у игрока» они ничего не говорят.
- Серверный обработчик запросов предметов `_handleRequestData` **0xaafb7b8** НЕ проверяет,
  открыт ли у игрока контейнер — значит сервер не отвечает отказом «закрой инвентарь».

Вывод: детект «экран инвентаря открыт» невозможен без неподтверждённых механизмов → мод НЕ
реализует этот детект (fail closed: не выдумываем). Вместо него щит и другие предметы в левой
руке без срабатывания не трогаются; занятый слот никогда не освобождается.

**Задокументированный конфликт требований**: прежний дизайн требовал «триггер только 0x41»;
новое требование «пустая левая рука → поставить тотем без срабатывания (idle)» отменяет его.
Итог: idle-скан раз в 200 мс ставит тотем только в ПУСТУЮ offhand; щит/иные предметы — только
по срабатыванию. Это сознательное решение, зафиксированное здесь.

## 3. Offhand: чтение/запись — CONFIRMED

- **`getOffhandSlot(player)` = 0xaf736fc** → `ItemStack const&`. Трамплин:
  `stp x29,x30,[sp,#-0x10]!; mov x29,sp; add x0,x0,#8; bl 0xac41968; ldr x8,[x0];
  mov w1,#1; ldr x2,[x8,#0x40]; ldp x29,x30,[sp],#0x10; br x2` (40 байт).
  Используется в `Player::setOffhandSlot` 0xac9c694, `Mob::consumeTotem` 0xac8b5d4,
  `Mob::getEquippedTotem` 0xac9e024.
- **`setOffhandSlot(player, ItemStack const&)` = 0xaf736f4** → `mov w2,#1; b 0xaf732e0`.
- `Player::setOffhandSlot` 0xac9c694: проверяет `[player+0x9e8]` (ItemStackNetManagerClient)
  vt+0x10 (флаг +8): флаг != 0 → локальная ветка 0xac9c754 → 0xaf736f4 → 0xaf732e0 →
  PlayerInventory vt+0x68(slot=1, stack) (без сети); флаг == 0 → строит
  NetworkItemStackDescriptor (0xb9d10c0) старого и нового стека, копии ItemStack
  (0xb9f8378), событие player+0x9a0, в конце 0xaf736f4. Подробно — §9.
- **REFUTED**: offhand @ PlayerInventory+0x18 — прямого доступа `player+0x580 → +0x18` в коде
  нет (единственный кандидат 0xac9d668 ложный — add на стеке). Offhand читается только через
  0xaf736fc. Старый код читал неверный слот.

## 4. Идентификация тотема и count — CONFIRMED

- **`isItem(stack, HashedString const*, bool)` = 0xb9e2b60** → bool. Пустой стек (stack+8 == null)
  → false (ветка 0xb9e2bc8).
- HashedString тотема: глобальный слот **[0xeb6d1a0]** → статический HashedString @ 0xecadcc8:
  hash **0x4f6f857bc820ff04** = `minecraft:totem_of_undying` (init 0xb9a3020-0xb9a3044, строка
  0x25dddf8). Используется в `Mob::getEquippedTotem` 0xac9e024 (0xac9e06c-0xac9e07c).
- HashedString щита: **[0xeb6ca68]** → 0xecad610 = `minecraft:shield`
  (hash 0xa1cd604ea7d4cacf, init 0xb9a26b8-0xb9a26dc, строка 0x2569dd0) — так делает сам
  consumeTotem (классификация offhand в логах мода).
- `Mob::getEquippedTotem` 0xac9e024: offhand → если isItem(totem) → offhand; иначе
  selected = 0xac48f3c(PlayerInventory) → если isItem(totem) → selected; иначе EMPTY 0xecb0518.
  → **рука = offhand, если там тотем; иначе выбранная** — refill повторяет ровно это правило.
- `Mob::consumeTotem` 0xac8b5d4 проверяет offhand (+0x23 valid, +0x8 handle, isItem) и иначе
  забирает из selected → та же семантика «какая рука сработала».
- Статический пустой ItemStack = **0xecb0518**; [0xeb6bc08] → 0xecb0518; сравнение стеков 0xba00838.
- **count = u8 @ ItemStack+0x22** (НЕ int16 @ +0x24):
  - `setCount` 0xb9fc20c: `strb w1,[x0,#0x22]; ret`;
  - `add` 0xb9fc200 / `sub` 0xb9f9664 — байтовые чтения/записи +0x22;
  - empty-check 0xb9f45cc: `ldrb wzr-сравнение [x0,#0x22]` (сначала +0x8 handle, потом +0x22 count).
  - +0x24 — ЧЕТЫРЁХбайтовое поле с иной семантикой (НЕ count); старый код читал его зря.
  - Для тотема amount всегда 1 (стак-сайз 1), независимо от count.

## 5. Инвентарь и маппинг слотов — CONFIRMED

- PlayerInventory* @ Player+0x580; Inventory* @ PlayerInventory+0xb8;
  вектор слотов: begin @ Inventory+0x140, end @ Inventory+0x148, stride 0x98, 36 слотов.
  `Container::getItem(int)` 0xaaef0dc: (end-begin)/0x98 <= slot → EMPTY 0xecb0518, иначе begin+slot*0x98.
- selected u32 @ PlayerInventory+0x10 (0..8); `getSelected`-семейство: **0xac48f3c**
  `(PlayerInventory*) → ItemStack const&`:
  `ldrb w8,[x0,#0xb0]; cbz w8,+0x10; adrp x0,#0xecb0000; add x0,x0,#0x518; ret` (флаг +0xb0 → EMPTY
  или выбранный стек через +0x10).
- **SlotInfo-сериализация 0xabb25cc: `src.slot = srcIndex` — РАВНЫЙ сырой индекс (0..8 для cid 28,
  9..35 для cid 29), НЕ `srcIndex - 9`.** Дизасм 0xabb25cc: индекс передаётся в дескриптор слота
  как есть; для cid 29 слоты идут 9..35. **Поправка к прежней пометке REFUTED — она была
  ошибочной: верен именно slot = idx.**
- `InventoryContainerModel` vtable 0xe895d40:
  - vt+0xb8 → 0xabe7f60: `ldrb [x0+0x28]` (containerId); если == 0x1d → base = 9; иначе 0;
  - vt+0xc8 → 0xabe8214: `w1 = base + slot` → getItem.
  → hotbar (cid 28) slot 0..8 → Inventory idx 0..8; inventory (cid 29) slot 9..35 → idx 9..35
  (offset 9 применяется при ЧТЕНИИ контейнера, а в запросе слот остаётся сырым).
- offhand: cid 0x22 (34), slot 1 (OffhandContainerModel ctor 0xab7c4c8, w1=0x22, 1 слот;
  OFF_HAND_BEDROCK_SLOT=1).

## 6. ItemStackRequest pipeline и ответы сервера — CONFIRMED

- Guard/beginRequest **0xab04034**, addRequestAction **0xab04094**, finish **0xab0405c**;
  запрос 0x48 байт. **requestId i32 @ request+8** (из глобального счётчика DAT_0ed96d5c,
  отрицательный нечётный; чтение после guard'а из [mgr+0x60]+8).
- Descriptor SlotInfo 0x28 байт: {u8 containerId @0, i32 netIdRaw @4, i32 hasValue @8, u8 slot @0xc,
  payload[0x10] @0x10, i32 variant @0x20}; payload из stack+0x80: 0xaaf23c8(payload, stack+0x80);
  `stack+0x80` = 0xb9fa624 (`add x0,x0,#0x80; ret`).
- Фабрика: **makePlace 0xabb2934** `out& = (amountPtr, src, dst)` (x0=amount, x1=src, x2=dst,
  x8=out; ActionSlot с невладеющим деструктором — addRequestAction 0xab04094 переносит владение).
  **makeSwap 0xabb2a0c из дизайна УДАЛЁН**: щит не трогаем, main-hand refill идёт через Place
  (source → пустой выбранный слот). makeTake 0xabb29a0 не используется.
- ItemStackNetManagerClient @ LocalPlayer+0x9e8 (объект 0x88 байт, ctor 0xaaf47a8→0xaaf3514):
  - +0x08 u8 флаг отправки (vt+0x10; sendPending 0xaaf80dc через vtable; = 0 → очередь дропается);
  - +0x10 отправитель (vt+0x738);
  - +0x58 u8 «в обработке ответа»;
  - +0x60 текущий запрос (guard ставит, finish снимает);
  - +0x68 очередь (vector request*).
- addAction при неудаче **молча дропает** действие → после вызова проверять непустой вектор
  (request+0x30 != request+0x38) ДО finish.
- **Ответ сервера: `handleItemStackResponse` = 0xaaf877c**, сигнатура
  `void(mgr, &vector<ItemStackResponse>)`, вызов из 0x66f84a8 (x1 = packet+0x30).
  Элемент stride 0x30: **result u8 @ +0x00 (0 = OK), requestId u32 @ +0x10**.
  Хук читает вектор ДО вызова orig (по образцу tablist.cpp); в network-потоке — только
  ограниченные чтения и атомарные записи, лог/обработка — в tick-хуке.
- **pending НЕ снимается по «Sent»**: ждём ответ (таймаут 2500 мс) или повтор (макс 2 повтора).

## 7. Старые кандидаты — статус

| Кандидат | Статус |
|---|---|
| PlayerInventory+0x18 = offhand | REFUTED (см. §3) |
| LocalPlayer slot 70 handleActorEvent | CONFIRMED (0x654a460) |
| LocalPlayer::tick 0x6540bf4 slot 25 | CONFIRMED (+ доказательство вызова vt[+0xc8] из Level::tick, §1) |
| Swap factory 0xabb2a0c | CONFIRMED, но УДАЛЁН из дизайна (щит не трогаем) |
| Guard 0xab04034 / Add 0xab04094 / Finish 0xab0405c | CONFIRMED |
| Item name via Item+0xb0 string | NOT PROVEN — заменено на isItem 0xb9e2b60 + HashedString тотема |
| srcSlot = idx (0..35) для cid 29 | **CONFIRMED** (SlotInfo 0xabb25cc: slot = srcIndex; прежняя пометка REFUTED снята, §5) |
| count int16 @ ItemStack+0x24 | REFUTED — count u8 @ +0x22 (§4) |
| OpenInventory-поток как триггер/детект | REFUTED — пакетов нет, сервер экран не проверяет (§2) |

## 8. Фантомный тотем в слоте-источнике — корень и фикс — CONFIRMED

Симптом (подтверждён пользователем в игре): после авто-постановки тотема в offhand в
слоте-источнике остаётся видимый тотем, который нельзя выбросить/передвинуть — сервер слот
очистил, клиентское зеркало нет.

- Обработчик ответа **0xaaf877c** ищет контекст запроса по requestId в map'е **mgr+0x38**
  (начало разбора 0xaaf87b8+: `ldp x26,x23,[x1]` — вектор ответов; далее lookup в контексте).
  Контекст строится guard'ом 0xab04034 → beginRequest **0xaaf74dc**: он находит/создаёт
  запись по requestId (lookup 0xd68a32c) и переносит туда модели, зарегистрированные у
  **экранного** менеджера. Без открытого инвентаря моделей в контексте нет → слот-инфы
  ответа (в т.ч. очистка слота-источника) применяются некуда.
- UI-путь подтверждает механику: drag-builder 0xabb4c98 берёт дескрипторы слотов из
  event-реестра **0xaad6214** (поиск по вектору записей {u32 тип, cid, netIdRaw @8,
  hasValue @0xc, slot, amount @0x14, ItemStack @0x18}, stride 0xb0), makeTake/makePlace
  получают готовые SlotInfo с заполненными netIdRaw/hasValue — это данные открытого экрана.
- **Фикс — зеркальная очистка через игру**:
  - vtable Inventory 0xe8a4d30: getItem = vt+0x40 → 0xaaef0dc; **setItem = vt+0x68** —
    thunk **0xac7c368** (`08 00 40 f9 e3 03 1f 2a 04 39 40 f9 80 00 1f d6`):
    `ldr x8,[x0]; mov w3,wzr; ldr x4,[x8,#0x70]; br x4` — виртуальный вызов +0x70
    (impl 0xac7c378) с flags=0. Impl: slot < getContainerSize() (vt+0xa8), dispatch
    listener'у @ this+0x158 (0xaaf4244), затем запись слота в вектор (this+0x140, stride
    0x98) функцией 0xaaeeb20.
  - Сигнатура setItem (this, int slot, ItemStack const&) доказана использованием в
    **setSelectedStack 0xac48f68**: `ldr x8,[x0,#0xb8]` (Inventory*), `ldr w1,[x0,#0x10]`
    (selected slot), вызов vt+0x68 с x2 = стек.
  - **ItemStack::EMPTY_ITEM = 0xecb0518**: возвращается getItem'ом при выходе за границы
    (0xaaef10c: `adrp x0,#0xecb0000; add x0,#0x518`) и getSelected при флаге +0xb0. В файле
    нули (PROGBITS, секция vaddr 0xe4cb4a0..0xee64fd8) → конструируется статической
    инициализацией. Рантайм-валидность перед использованием: [empty] == base+0xe982d28
    (vtable ItemStack, его же записывает copy-ctor 0xb9f8378) и count u8 @+0x22 == 0.
  - applyMirrorClear (game thread, на OK): идентичность playerInv/inventory тем же, что
    при отправке; слот в границах вектора; в слоте всё ещё зеркалится тотем (isItem) →
    только тогда setItem(inventory, srcIndex, EMPTY_ITEM). Любое несовпадение — пропуск.

## 9. «Тотем ставится только при открытии инвентаря» — корень и фикс — CONFIRMED

Симптом (подтверждён пользователем в игре): после срабатывания тотем не появляется в руке,
пока не откроешь инвентарь; при открытии инвентаря тотем «сам ставится».

- Флаг отправки `mgr+0x08` (ItemStackNetManagerClient): геттер vt+0x10 = 0xaaf3bb0
  (`ldrb w0,[x0,#8]; ret`). sendPending 0xaaf80dc (вызывается каждый тик из
  LocalPlayer::tick: 0x65416bc и 0x6542514) при флаге 0 обнуляет очередь mgr+0x68 и удаляет
  запросы, при флаге 1 отправляет через vt+0x738 и очищает очередь.
- Флаг — параметр конструктора и после создания не меняется: ctor 0xaaf47a8 → 0xaaf3514
  (`strb w3,[x0,#8]`), единственный создатель 0x653f4b0 (вызов из 0x670dedc), значение —
  байт `[x19+0x568]` (настройка сессии/сервера, не константа). «Сеттеры» в соседних
  vtable — мёртвые (`brk #1`).
- У пользователя флаг == 1: запрос уходит и принимается сервером при закрытом экране (это
  доказывает сам фантомный тотем из §8 — сервер слот очистил). Значит проблема не в
  отправке, а в применении ответа: слот-инфы ответа применяются только к container-моделям
  контекста запроса (mgr+0x38), которых при закрытом экране нет — зеркало не узнаёт ни
  назначение (§8 закрыл только источник), ни очистку источника. Открытие инвентаря
  пересоздаёт экранные модели и синхронизирует зеркало с сервером — «тотем сам ставится».
- **Фикс — зеркалирование назначения через игру** (симметрично §8), до очистки источника:
  - **v1 (коммит 8a05d02) — НЕДОСТАТОЧЕН, тест в игре**: фантом исчез (логика applyMirror
    прошла до конца — источник очищен), но тотем в руке без открытия инвентаря так и не
    появлялся. Причина: мод звал **базовый** `Player::setOffhandSlot 0xac9c694` напрямую —
    он пишет offhand в PlayerInventory, но не рассылает событие «экипировка изменена»,
    поэтому видимая модель руки не обновлялась до пересинхронизации экраном.
  - **vtable-семейство setOffhandSlot (слот 80 = 0x280)** — CONFIRMED по релокациям+RTTI:
    - `0x654933c` — **LocalPlayer** (vtable 0xe624fa8, typeinfo `11LocalPlayer`),
      entry-байты: `ff0303d1 fd7b09a9 fd430291 f6570aa9 f44f0ba9 56d03bd5 f40301aa c81640f9`
      (32 байта). Тело: сравнить новый стак с текущим offhand (`getOffhandSlot 0xaf736fc`
      + `0xba00838`; равен → выход) → `0xac9c694` → если стак непустой: координатор
      `player vt+0x740` → **`sendPlayerItemEquipped` 0xab5408c** (RTTI-лямбда
      `PlayerEventCoordinator::sendPlayerItemEquipped::$_51`, vtable std::function
      0xe8905c0; диспетчер 0xab4f26c; копия ItemInstance через 0xb9f5aa0, деструктор
      0xb9dd744, слот = 1). Прямых BL нет — только vtable-слот (вызов виртуальный).
    - `0x9504720` — **ServerPlayer** (vtable 0xe7dc0b8) и **SimulatedPlayer** (0xe7d8a98),
      тот же слот 80: `0xac9c694` → `0x8e8038c(0x77, player)` → `[player+0x1d0] vt+0x9d8`
      (рассылка ActorEvent 0x77 клиентам). Серверный путь, не наш.
    - Вывод: слот 80 — виртуальный `setOffhandSlot`, и у LocalPlayer он ДОПОЛНИТЕЛЬНО
      рассылает sendPlayerItemEquipped — это ровно путь игры при локальной экипировке
      тотема через экран инвентаря (рука обновляется мгновенно).
  - **Фикс v2**: мод зовёт **LocalPlayer::setOffhandSlot 0x654933c** (сигнатура та же
    `(player, ItemStack const&)`, проверка флага mgr+8 != 0 сохранена — внутри он всё равно
    дойдёт до 0xac9c694, чья ветка флага 1 = локальная запись
    0xac9c754 → 0xaf736f4 → 0xaf732e0 → PlayerInventory vt+0x68(slot=1, stack), без
    построения запроса; ветка флага 0 строит новый запрос — не вызываем).
  - **Назначение в hotbar (cid 28, slot=selected)**: Inventory::setItem thunk 0xac7c368
    (vt+0x68, тот же, что в §8) с src-стеком вместо EMPTY_ITEM.
- Мод: sendRequest запоминает {playerInv, inventory, srcSlot, dstContainer, dstSlot}; на OK
  applyMirror(): 1) назначение — offhand: если getOffhandSlot() сейчас Empty и флаг mgr != 0
  → g_setOffhand(self, srcStack) [= LocalPlayer::setOffhandSlot 0x654933c]; hotbar: если
  слот назначения сейчас Empty → g_setItem(dst, srcStack); если назначение уже Totem
  (экран был открыт) — не трогаем; если там что-то другое — оба слота не трогаем; 2) источник
  — g_setItem(src, EMPTY_ITEM). Всё под теми же проверками идентичности playerInv/inventory
  и границ вектора.

## 10. Что проверяется ТОЛЬКО в игре (после сборки CI)

- Примет ли сервер Place без открытого экрана; порядок ActorEvent 0x41 vs слот-апдейт
  (pending-окно 1000 мс + Wait-состояния должны это пережить).
- Реально ли тотем в offhand и в основной руке (щит+тотем): главная рука заполняется тем же
  Place-путём (cid 28 slot=selected).
- Два срабатывания подряд: окно/кулдаун/ретраи (макс 3 попытки) не должны терять второе.
- Поведение при открытом инвентаре/сундуке, смерти/респавне/смене мира.
- Пустая offhand без срабатывания: idle-скан ставит тотем ≤ 200 мс.
- **Фантом (фикс setItem+EMPTY_ITEM)**: после авто-постановки в слоте-источнике НЕТ
  призрачного тотема; в освободившийся слот можно положить/выбросить предмет; слот
  корректно отображается при открытом инвентаре; повторные срабатывания не ломаются.
- **Постановка без открытия инвентаря (фикс зеркала назначения, §9)**: тотем появляется в
  левой руке сразу после ответа OK, не открывая инвентарь; в руке его можно использовать
  (следующее срабатывание снова берёт тотем из инвентаря); hotbar-путь (щит+тотем) так же
  заполняет выбранный слот сразу; при открытом во время ответа инвентаре двойной записи нет.
- Логи `LeviAutoTotem`: хуки → срабатывание → запрос (cid, slot, netId, requestId) → статус
  ответа (OK/ERROR/timeout + retry) → «Mirrored the totem from slot N into the offhand
  slot» / «... into hotbar slot M» → «Cleared the ghost totem from the client-side source
  slot N».

## 11. Видимая рука = кэш Player+0xc70 + событие [player+0x788] (разбор LocalPlayer::tick, фикс v5)

- **Гейты в начале тика**: 0x6540c50 `bl 0xc40b27c; tbz w0,#0, 0x65417bc`;
  0x6540c5c `bl 0xc3d2e94; tbz w0,#0, 0x65417bc`. Обе функции — presence-check
  (soondool-lookup, хэш 0x48f5d1e7) в `[x0+8]`; неудача → выход на 0x65417bc, минуя
  ВСЁ обновление кэшей рук (0x6540d00..0x654129c). Без открытого экрана блок не выполняется.
- **Кэш offhand Player+0xc70**: блок 0x65411d0..0x654129c — `bl 0xaf736fc` (getOffhandSlot,
  x20), `x21 = x19+0xc70`, `0xba007fc(x21, x20)` (operator!=, проверено дизасмом), при
  равенстве — выход 0x654129c; при отличии:
  - `0xb9dd710(x21, x20)` = ItemStack::operator= (dst=x0, src=x1; тело + хвост net-id
    +0x80 через 0xaaf2530; пролог-дизасм: stp/stp/mov x19,x1/mov x20,x0/bl 0xb9f5934/bl
    0xaaf2530/ret);
  - `x1 = 0xaf62f68(x19)` (геттер контекста: хэш-lookup 0xfc0dbbb5 в [player+0x10],
    при неудаче — assert 0x49ba860; в тике вызывается безусловно, у реального игрока
    всегда успешен);
  - `0x8e9a3c4(sp+0x48, x1, x2=x20, w3=1, w4=0, w5=0x77)` — конструктор события
    «container changed» (0x77 = offhand; двух-vtable объект ~0x98 байт: vtable1
    0xe791c58 @+0, vtable2 0xe530e48 @+0x38, ctx @+0x30, копия ItemStack @+0x50,
    containerId w5 @+0x90; внутри — копия стека во временный буфер, реальный ctor
    0x8e9a4d8, затем частичный dtor временной копии);
  - `x0=[player+0x788]` → `x0->vt[0x18](sp+0x48)` — ДИСПЕТЧ события слушателю
    (стандартный паттерн тика: тот же вызов в 0x653f278, 0x6542490 и др.).
- **Главную руку тик кэширует аналогично**: Player+0xd08 (стак) и +0xda0 (u32 slot);
  нотифай с (slot=w21, w4=[x19+0xda0], w5=w20).
- **Почему v1/v2/v3 не работали**: инвентарь писался корректно (фантом исчез, инвентарь при
  открытии показывал тотем), но first-person рука обновляется не самой записью кэша
  +0xc70, а событием через [player+0x788]->vt+0x18 (триггер рендера руки). v3 скопировал
  кэш, но НЕ стрелял событием → рука пуста до открытия инвентаря (подтверждено в игре).
  sendPlayerItemEquipped (v2) событие экипировки видимую руку не обновляет — v2 не дал
  эффекта.
- **После dispatch тик НЕ вызывает dtor события** (0x6541234 сразу перезаписывает
  стек-слот) — значит событие не требует очистки, и v5 тоже её не делает.
- **Фикс v5** (applyMirror шаги 3–4, только dst=offhand): после зеркалирования
  инвентаря —
  1) `g_stackAssign(self+0xc70, g_getOffhand(self))` через 0xb9dd710 (как раньше);
  2) `ctx = 0xaf62f68(self)`; `event = 0x8e9a3c4(buf, ctx, offhandStack, 1, 0, 0x77)`;
     `[player+0x788]->vt[0x18](&buf)` — точная репликация notify из тика 0x65411fc.
  Fail closed: listener/vtable/dispatch-указатель/ctx проверяются (isReadable/
  isExecutable, null-checks), entry-валидация kEventCtxGetterEntry/kEventCtorEntry
  (прологи). Буфер события — 0x98 байт на стеке, alignas(16).
  Главный кэш +0xd08 не трогается (жалоб на фантом в главной руке не было).
- **Что проверять в игре (дополнение к §10)**: тотем в левой руке появляется СРАЗУ после
  срабатывания, без открытия инвентаря; исчезновение потраченного тотема из руки тоже
  незамедлительное; логи «Refreshed the offhand hand cache from the inventory» +
  «Fired the offhand container-changed notification» при каждом зеркалировании.

## 12. НАСТОЯЩИЙ КОРЕНЬ: очередь запросов дренится только за экран-гейтами тика — CONFIRMED

- **Тест v5 в игре**: рука по-прежнему обновляется только после открытия инвентаря →
  зеркала/события не при чём: при закрытом экране ответ сервера вообще не приходил.
- **sendPending 0xaaf80dc(mgr)** — единственный отправитель очереди исходящих запросов
  mgr+0x68 (finish 0xab0405c → 0xaaf76b8 пушит current request в вектор [mgr+0x68]).
  Вызыватели (скан BL по всему коду) — ровно 2:
  - 0x65416bc — LocalPlayer::tick, ПОСЛЕ экран-гейтов 0x6540c50/0xc5c (гейт-выход
    0x65417bc = сразу эпилог: при закрытом экране вызов пропускается);
  - 0x6542514 — виртуальный слот 224 (vtable+0x700) LocalPlayer = 0x65424ec, дренаж в
    начале; вызывается из ~24 событийных мест (в т.ч. рядом с network handler —
    похоже на onContainerClosed), регулярного тикового вызова при закрытом экране НЕТ.
  Ваниль не страдает: при закрытом экране клиент вообще не создаёт ItemStackRequest'ы,
  очередь копится только у нашего мода.
- **sendPending внутри**: `ldr x8,[mgr+0x68]; cbz → выход` (пусто — нечего отправлять);
  затем `mgr->vt[0x10]()` = 0xaaf3bb0 = `ldrb w0,[mgr+8]; ret` (тот самый флаг
  отправки): при 0 — очередь УНИЧТОЖАЕТСЯ без отправки (0xaaf8190: str xzr + destroy),
  при 1 — элементы строятся в пакеты и отправляются.
- **Следствие для v1–v5**: запрос мода лежал в очереди до открытия любого экрана;
  таймаут 2500 мс истекал, retry тоже копились (state 13 «queue is not drained»);
  при открытии инвентаря drain отправлял, сервер принимал, модел применяли, тик чинил
  кэш руки + событие. Поэтому всё «работало при открытии» и не работало без.
- **Фикс v6** (sendRequest, после успешного finish): сам вызываем `g_drain(mgr)` —
  ровно тот же вызов, что тик делает за гейтами. Флаг mgr+8 уже проверен выше по коду
  (при 0 drain бы уничтожил очередь, но sendRequest с флагом 0 и так не доходит).
  Двойной drain безопасен: при пустой очереди sendPending сразу выходит.
- **Диагностическое логирование v6**: таймстампы t= (мс) на срабатывание тотема,
  создание запроса, drain, ответ сервера; heartbeat 1 Гц в тик-хуке с состоянием
  экран-гейтов тика (0xc40b27c/0xc3d2e94 от player+8: оба вызываются с x0=player+8,
  чистые hash-lookup по реестру, безопасно звать; оба 1 = гейтнутый блок тика работает).


## 13. v6 провален в игре: сервер отклоняет запрос при закрытом экране — CONFIRMED

Тест v6 (коммит a3b7d13, CI зелёный) в игре: «Не работает». При закрытом инвентаре
запрос уходит (drain выполняется — лог «drained to the server»), но ответа OK нет:
сервер Bedrock отклоняет ItemStackRequest к InventoryContainer, когда у клиента
не открыт экран инвентаря. Подтверждение — заметки baritone-bedrock (DEVELOPMENT.md
§26.60): «49/50 requests rejected without the screen; mirror the inventory-key
handler: send InteractPacket action 6 with the player's runtime id. The server then
opens the client inventory».

Вывод: единственный надёжный путь — открывать инвентарь тем же путём, что кнопка
инвентаря, переносить тотем, закрывать. Прямой вызов openInventory у ClientInstance
не подходит (клиентская UI-логика, не сетевой путь).

## 14. Открытие/закрытие инвентаря самим модом — CONFIRMED (v7)

### 14.1 Открытие: inventory-key handler 0x5ef60ac(CI, 0)
Полный дизасм 0x5ef60ac..0x5ef6298:
- `x0 = CI` (ClientInstance), `w1` сохраняется в w20 и используется ТОЛЬКО в
  транспортной ветке (0x5ef620c: `mov w1,w20; bl 0x59d74c0`) — в нашем пути не нужен,
  передаём 0.
- Проверки: `CI vt[0x108]` (0x5f0f440, getLocalPlayer) — null → выход; `CI vt[0x5c0]`
  (0x5f1ca44, сложный предикат «можно действовать»; внутри — CI vt[0x5e8]=0x5f1d888 =
  `ldrb w8,[x0,#0x5c0]; cset w0,eq` и вызовы контроллеров через CI vt[0x828]) —
  bit0=0 → выход; `0xac90450(player)` (true ⇔ [player+0x568]==0 && 0xaf7f398==0 &&
  (mgr==0 || 0xaaf3b9c(mgr)==0)) — false → выход.
- Транспорт: `0xaf63090(player)` → если не 0 (в транспорте), CI vt[0x618], затем
  vt[0x988] — у пешего игрока ветка 0x5ef6198 НЕ выполняется.
- Отправка: id = `0xaf62f68(target)`; `0x8e7d9d4(&pkt, /*action*/6, id, zeroVec3)`,
  zeroVec3 = [base+0xeb68068] (GOT addend 0x3179690, байты
  `0000000000000000000000000000803f`); sender = `CI vt[0xa48]` = 0x5f2a594
  (`ldr x0,[x0,#0xd0]; ret`); `sender->vt[0x18](&pkt)`.
- Сервер отвечает ContainerOpenPacket → обработчик 0x67144b8 (LegacyClientNetworkHandler
  vt+0x258) создаёт HudContainerManagerModel и ставит его в [player+0x568].
- Entry-байты (48): ff 03 03 d1 fd 7b 08 a9 fd 03 02 91 f7 4b 00 f9 f6 57 0a a9
  f4 4f 0b a9 57 d0 3b d5 f4 03 01 2a e8 16 40 f9 f3 03 00 aa a8 83 1f f8 08 00 40 f9.
- CI у игрока: `[player+0xc40]` (подтверждено чтением в 0x654261c и 0x654267c).
  Рантайм-валидация CI: vtable CI должна иметь [0x108]=base+0x5f0f440 и
  [0xa48]=base+0x5f2a594 (entry-байты 16 и 8 соответственно).

### 14.2 Закрытие: LocalPlayer vt[0x700] = 0x65424ec
Слот +0x700 подтверждён через RELA addrpoint LocalPlayer 0xe624fa8: +0x700 [224] →
0x65424ec (+0x708 → 0x654a7d8; +0x710 → 0x654922c — соседние не наши).
Полный дизасм 0x65424ec:
- `g_drain([player+0x9e8])` (та же sendPending 0xaaf80dc);
- `0xac9dc34(player, sp+0x18)` — копия shared_ptr из [player+0x568]/[+0x570];
- id = `model->vt[0x10]()` (ContainerManagerModel::getContainerId, [+0x50]);
- `0x8ebcd84(&pkt, id, 0xf7, 0)` — ContainerClosePacket(type 0xf7);
- `[player+0x788]->vt[0x18](&pkt)` — dispatch слушателю;
- `0xac8bde8(player)` — обнуляет [player+0x568]/[+0x570] (релиз control block) и
  нотифает UI-контроллер [player+0x578] (экран закрывается).
Сигнатура `void f(void* player)`; обёртка 0x654261c(player, id) не нужна (она для
серверного ContainerClosePacket: [player+0xda4]=id, [player+0xda5]=1, CI vt[0x648]).
Entry-байты (32): ff 03 02 d1 fd 7b 05 a9 fd 43 01 91 f6 57 06 a9 f4 4f 07 a9
56 d0 3b d5 f3 03 00 aa c8 16 40 f9.

### 14.3 Модель контейнера в [player+0x568]
- `0xac9d548(player)` = `[player+0x568] != 0` — «экран контейнера открыт»;
  `0xac9d558(player, id)` = model && model->vt[0x20]() == id — совпадение типа.
- ContainerManagerModel: containerId u8 @ +0x50 (геттер vt+0x10 = 0xabd8c1c,
  сеттер vt+0x18 = 0xabd8c24 `strb w1,[x0,#0x50]; ret`); тип u8 @ +0x51
  (геттер vt+0x20 = 0xabd8c2c `ldrb w0,[x0,#0x51]; ret`; сеттер vt+0x28 = 0xabd8c34
  `strb w1,[x0,#0x51]` + assert через 0xaaec520 при [+0x58]==0).
- HudContainerManagerModel (инвентарь игрока): vtable addrpoint 0xe8954d0, typeinfo
  0xe895f80, name @0x2d2e764, ctor 0xabde8f8 задаёт тип 0x1f (`mov w1,#0x1f; blr vt+0x28`).
  ChestContainerManagerModel addrpoint 0xe52bfd0 — другой тип.
- Чтение в моде: `[player+0x568]` напрямую (load), тип — u8 @ model+0x51 после
  isReadable(model). Инвентарь игрока ⇔ тип 0x1f.

### 14.4 Правила владения экраном (v7)
- `g_ownedManager` = модель, появившаяся в [player+0x568] ПОСЛЕ нашего открытия
  (до него 0). Закрываем экран вызовом 0x65424ec ТОЛЬКО если текущая модель
  == g_ownedManager (сравнение перед вызовом; смена модели = не трогаем).
- Если [player+0x568] != 0 ещё ДО нашего открытия — экран пользовательский:
  тип 0x1f → только перенос, ничего не открываем/не закрываем; тип != 0x1f
  (сундук/печь/меню) → ждём, ничего не шлём.
- Таймаут kStepTimeoutMs=1000 на каждый шаг (открытие, settle+send, ответ);
  при disable мода свой экран закрывается.

### 14.5 Что проверяется только в игре
- Приходит ли ContainerOpenPacket после InteractPacket action 6 на целевом сервере
  и ставится ли модель +0x568 (лог «container opened by the server»).
- Флаг mgr+8 при открытом экране (sendRequest Busy-ретраи до таймаута).
- Мелькание экрана (ожидаемо ~5-8 тиков; скрытие — следующий шаг, п.4 плана).


## 15. isReadable не применим к heap-объектам — CONFIRMED (баг v7)

`isReadable` обходит `dl_iterate_phdr` по PT_LOAD-сегментам ЗАГРУЖЕННЫХ БИБЛИОТЕК —
адреса в куче он не находит никогда. Функция писалась для адресов внутри
libminecraftpe.so (entry-байты, EMPTY_ITEM, HashedString-слоты) — там она корректна.
Ошибка v7: ей проверяли heap-объекты:

- `validClientInstance([player+0xc40])`: ClientInstance живёт в куче → проверка всегда
  false → «ClientInstance is unavailable» → InteractPacket никогда не отправлялся
  (симптом: экран инвентаря не мелькает);
- модель контейнера `[player+0x568]` в фазах Scan/Opening: модель в куче → проверка
  всегда false → путь «пользователь сам открыл инвентарь» отбрасывался до отправки
  (симптом: тотем не ставится даже при открытом инвентаре);
- listener `[player+0x788]` в applyMirror (ещё из v5): нотифай видимой руки никогда
  не стрелял — совпадает с тем, что v5 не изменил ничего в тесте.

### Фикс: валидация heap-объекта через его vtable
Живой объект хранит vtable-указатель на +0 — и vtable лежит ВНУТРИ библиотеки, где
isReadable корректен. Хелпер `heapVtableOf(obj)`: vptr = [obj], 0 если null или
isReadable(vptr) = false. Чтение +0 у живого объекта — ровно то, что игра сама делает
при каждом виртуальном вызове.

Проверка модели контейнера (validContainerModel): vtable должна содержать в слотах
- `+0x10` → `base+0xabd8c1c` (ContainerManagerModel::getContainerId, `ldrb w0,[x0,#0x50]`)
- `+0x20` → `base+0xabd8c2c` (getType, `ldrb w0,[x0,#0x51]`)

Подтверждено дампами RELA-аддр-поинтов (elf.py): HudContainerManagerModel vtable
0xe8954d0 и ChestContainerManagerModel vtable 0xe52bfd0 — ОБЕ содержат 0xabd8c1c/+0x10
и 0xabd8c2c/+0x20 (наследуют базу без переопределения), т.е. проверка не отсекает
чужие контейнеры и не пропускает битые указатели. ClientInstance валидируется как
раньше (vt[0x108]=0x5f0f440, vt[0xa48]=0x5f2a594), но через heapVtableOf.

## 16. Модель инвентаря НИКОГДА не появляется в [player+0x568] — CONFIRMED (причина отказа v7.1)

> ОПРОВЕРГНУТО в v9.2 (см. §22): модель инвентаря появляется в `[player+0x568]` — это
> `CraftingContainerManagerModel` (vptr `base+0xe895350`, type `0xff`). Раздел верен
> только в том, что Hud-модель (type `0x1f`, vtable `0xe8954d0`) ставится один раз в
> `[player+0x790]` и в `+0x568` не попадает; вывод «любой указатель в +0x568 — чужой»
> неверен.

Тест v7.1 (cffdc9e) в игре: экран инвентаря открывается сам, но тотем не переносится и
экран не закрывается. Мод в фазе Opening ждал модель с типом 0x1f в `[player+0x568]`.
Статически доказано, что этого не происходит никогда:

- `HudContainerManagerModel` (тип 0x1f, containerId 0xff) создаётся ровно ОДИН раз —
  ctor `0xabde8f8` имеет единственного вызывателя: init игрока `0xac823a0`. Модель
  хранится в `[player+0x790]` (control block +0x798) и привязывается к PlayerInventory
  (`0xac4824c` → `[playerInv+0xd8]`), т.е. живёт постоянно, а не на время экрана.
- Поля модели: vt[0x10]/vt[0x18] = `0xabd8c1c`/`0xabd8c24` — getter/setter `+0x50`
  (containerId); vt[0x20]/vt[0x28] = `0xabd8c2c`/`0xabd8c34` — getter/setter `+0x51`
  (тип). `isContainerOpen(type)` `0xac9d558` сравнивает vt[0x20] модели из +0x568 с
  аргументом. Дамп vtable Hud 0xe8954d0 (RELA): +0x10→0xabd8c1c, +0x18→0xabd8c24,
  +0x20→0xabd8c2c, +0x28→0xabd8c34.
- Единственный писатель ContainerManagerModel в `[player+0x568]` — установщик
  `0xac8bf1c(player, shared_ptr*)` и generic-обёртка `0xabfe054` (29 вызывателей:
  кластер 0x4b5e–0x4be, `0x59579ac`, `0x6a8382c`, `0x6a89cb8`, `0x9502b80`,
  `0x9502cd0`). Проверенные вызыватели создают модели Trade2 (`0x9502b80` → vtable
  0xe66acf0 = `Trade2ContainerManagerModel`), Cartography (`0x4b5ef68`), иные
  контейнеры — ни один не вызывает ctor Hud.
- Путь открытия инвентаря (`0x5ef60ac` → InteractPacket action 6; ветка через
  `vt[0x618]` → `0xc7c6160`) модель не создаёт и не устанавливает.
- Обработчик ContainerClosePacket `0x671479c` и close-процедура `0x65424ec` читают
  +0x568 только для release уже установленной модели.

Вывод: любой указатель в `[player+0x568]` — это ЧУЖОЙ контейнер (сундук, верстак,
меню транспорта). Своего инвентаря там не бывает.

### Закрытие экрана без модели — работает
`0x65424ec` (LocalPlayer vt[0x700]): drain очереди (`0xaaf80dc` от [player+0x9e8]) →
копия + release модели → ВСЕГДА `0xac8bde8(player)`: очистка +0x568/+0x570, затем при
ненулевом UI-контроллере `[player+0x578]` → `0xac9dc8c(controller, &copy)` с нулевой
моделью (`0xe062dbc` → `0xe0629f8`) — нотифай «экран закрыт». При отсутствии
контроллера — assert-путь, поэтому мод закрывает только при `[player+0x578] != 0`.

## 17. Флаг mgr+8 (ItemStackNetManagerClient) константен — CONFIRMED

`0xaaf3bb0` (vtable +0x10, унаследован от ItemStackNetManagerBase 0xe882b10 / Client
0xe882bc0 / Server 0xe882c50) = `ldrb w0,[x0,#8]; ret`; `sendPending` `0xaaf80dc` через
этот слот решает: 0 → очередь +0x68 уничтожается.

Единственный писатель +8 — `0xaaf3514(mgr, player, w2→+9, w3→+8)`; у клиента её
вызывает только ctor `0xaaf47a8` ← `0x653f4b0(player, w1)` (создание менеджера 0x88
байт, запись в `[player+0x9e8]`) ← `0x670dedc` (`ldrb w1,[x19+0x568]` — флаг мира,
не экрана). Полный скан .text (0x2b00000..0xe4ca4a0): нет ни одного `strb → [xN,#8]`
в окне 24 инструкции после не-стекового `ldr [xM,#0x9e8]`. У пользователя флаг был
равен 1 (EVIDENCE §9).

Вывод: +8 — это НЕ «экран открыт». Проверка `+8 == 0 → Busy` в sendRequest остаётся
как защита очереди, но сигналом готовности служат экран-гейты тика.

### Экран-гейты как признак «какой-то экран открыт»
`0x6540c50/0xc5c`: `bl 0xc40b27c; tbz w0,#0,0x65417bc` и `bl 0xc3d2e94; tbz w0,#0,
0x65417bc` — оба гейта — компонентные lookup в EntityContext (player+8); блок тика
(обновление кэша руки, sendPending) выполняется только при обоих == 1. Они НЕ различают
инвентарь, чат и паузу. Поэтому в v8: «гейты == 1 И нет модели в +0x568» = «уже открыт
экран без контейнера» → перенос без открытия/закрытия; после kMaxDirectTimeouts=2
таймаутов таких прямых отправок гейтам не верят и экран открывает мод.

## 18. Ответ сервера на наш Place: result=50 = FailedToValidateDstSlot — CONFIRMED (v9.2)

Лог теста v9.1 (внутриигровая LOG-панель, фильтр «Тотем»):
`Request #-3 Place: src cid=28 slot=1 netId[var=0 val=0x0000000000000007] -> dst cid=34 slot=1`
→ через ~50 мс `Response for request #-3: ERROR result=50` (так же #-17 и #-19 во всех
попытках). Запрос реально уходит: при нашем экране тик очередь не дренил
(`still queued after 5 ticks: drained manually`), но ручной drain отправил её, сервер
ответил именно result=50.

Формат ответа (перепроверено): вектор элементов stride 0x30, result u8 @+0x00
(`ldrb w0,[x26]`), requestId u32 @+0x10. `handleItemStackResponse` 0xaaf877c диспетчеризует
result по хэш-таблице 0xaaf90f8 (код→обработчик, ветка ошибки 0xaaf8ef0). Зеркало v5
выполнялось только при result==0 → в тестах v5 сервер отвечал OK.

ItemStackNetResult (совпадает с BedrockProtocol):

| код | имя |
|-----|-----|
| 0   | Success |
| 1   | Error |
| 12  | InvalidItemNetId |
| 49  | FailedToValidateSrcSlot |
| 50  | FailedToValidateDstSlot |
| 51  | InvalidAdjustedAmount |
| 54  | CannotSwapItem |
| 55  | CannotPlaceItem |
| 61  | InvalidSourceContainer |
| 67  | ScreenStackError |

Вывод: источник проходит валидацию (cid 28 slot 1 — слот инвентаря с тотемом), отвергается
именно слот-назначение (cid 34 slot 1, offhand). Проверяемые гипотезы:
(а) поля dst SlotInfo (variant/payload пустого offhand, rawId/hasValue);
(б) номер слота offhand: 1 или 0; (в) схема действий — в ванильном UI драг, вероятно, идёт
парой Take(слот→курсор) + Place(курсор→offhand) через псевдо-контейнер курсора, а не
прямым Place(инвентарь→offhand). Для ответа на все три вопроса v9.2 снимает ванильные
действия хуками фабрик (§19) и печатает dst SlotInfo (§22).

## 19. ItemStackRequest: SlotInfo, действия, фабрики, ванильный билдер — CONFIRMED (v9.2)

### SlotInfo (0x28 байт)
`+0x00 u8 containerId`, `+0x04 i32 rawId`, `+0x08 u8 hasValue`, `+0x0c u8 slot`,
`+0x10..0x1f payload[0x10]`, `+0x20 i32 variant`.

Заполнение payload: `0xaaf23c8(out, netIdPtr)`:
- `out[0] = 0`, `out+0x10` (variant) = -1;
- `variant = [netIdPtr+0x10]`; если `variant == -1` → выход (payload остаётся нулевым);
- иначе вызов копировщика из таблицы `0xe8832b0[variant]` и `[out+0x10] = variant`;
- variant 0 → `ldr/str w8,[netIdPtr]→[out]` (копируются 4 байта значения).

Net-id хвост ItemStack: `g_stackNetId 0xb9fa624` = `stack+0x80`; вариант лежит в
`stack+0x90` (netId+0x10), первые 4 байта значения — в `stack+0x80` (netId+0x00).
В логе v9.1 `netId[var=0 val=0x7]` — это variant @SlotInfo+0x20 и payload[0..3] @+0x10.

### Слоты из модели контейнера: 0xabb25cc(out, containerModel, slotOffset, netIdPtr)
- берёт shared/weak на модель (0xac043b4), `slot = vt[0xb8](model) + slotOffset`;
- копирует 8 байт `model+0x28` → `SlotInfo+0` (cid u8 @+0x28, rawId i32 @+0x2c) и 4 байта
  `model+0x30` → `SlotInfo+8` (hasValue), slot → `+0xc`;
- payload/variant — через `0xaaf23c8(out+0x10, netIdPtr)`;
- `x1 == 0` → SlotInfo обнуляется (`0xaaf23bc`).

### Действие (0x60 байт), ctor 0xab00834(this, w1 type, w2 amount, x3 src, x4 dst, w5 hasSrc, w6 hasDst)
`+0 vptr`, `+8 u8 type`, `+9 u8 hasSrc`, `+0xa u8 hasDst`, `+0xb u8 amount`,
`+0x10 SlotInfo src (0x28)`, `+0x38 SlotInfo dst (0x28)`. Variant -1 → payload не копируется.
Запись в пакет: vtable+0x28 = `0xab009cc` (amount, `0xabfca70(src@+0x10)`, slot @+0x1c,
switch по variant, затем dst).

### Фабрики (все возвращают объект 0x60 байт через скрытый указатель x8)
| фабрика | аргументы (x0,x1,x2) | вызов | type | vptr |
|---------|----------------------|-------|------|------|
| Place `0xabb2934` | `&amount i32, src*, dst*` | `0xab015dc` → ctor(w1=1, w5=1, w6=1) | 1 | `0xe882e70` |
| Take  `0xabb29a0` | `&amount i32, src*, dst*` | `0xab01598` → ctor(w1=0, w5=1, w6=1) | 0 | `0xe882e28` |
| Swap  `0xabb2a0c` | `src*, dst*` (без amount) | `0xab01620` → ctor(w1=2, w5=1, w6=0) | 2 | `0xe882eb8` |

(Entry-байты всех трёх проверены в v9.2 до установки хуков.)

### Ванильная сборка запроса Place: 0xabaac54 (вход 0xabaa808)
- `0xabab228`: netId стеков `0xb9fa624(stack)` → `0xaaf23c8` для src (`[sp+0x100]`, payload
  @x29-0x58) и dst (`[sp+0x10]`, payload @x29-0x70);
- `0xabb25cc` строит src SlotInfo @x29-0x98 (модель x27, слот `[x19+0x18]`) и dst SlotInfo
  @x29-0xc0 (модель x28, слот `[x21+0x18]`);
- amount @0xabab4a4 = `w25` (count до, `[sp+0x16a]` загружен @0xabab29c) − `w8` (count после,
  @0xabab468); `sp+0x148` — ItemStack (count @+0x22);
- ветвление по типу `[sp+0x1c]`: 0 и 2 → фабрика Take (`0xabb29a0`, @0xabab4cc); 1 → фабрика
  Place (`0xabb2934`, @0xabab4f4); при `[sp+0xc] != 0 && после != 0` — альтернативная ветка
  `0xabab474..`;
- вторая фаза (`0xabab50c..0x5d8`): фабрика Swap (`0xabb2a0c`, @0xabab5b8), addAction
  (`0xabab5e4`), finish (`0xabab650`);
- курсорные дескрипторы-кандидаты: `0xac03e58` (`{0, w1, 0}`), `0xac03e64` (`{1, w1, 0}`),
  `0xac03e74` (`{2, w1, 0}`) — маленькие struct'ы {u32 вид, u32 слот, u8 флаг}; точная роль
  в сборке запроса не разобрана;
- не разобраны: `0xabb2730`, `0xabb1a00`, `0xac04d88`, `0xac04f28`→`0xac0482c`,
  `0xac043e4`, `0xb9f5aa0`.

Гипотеза для v9.2: ванильный драг в UI идёт НЕ одним Place(инвентарь→offhand), а парой
Take(слот→курсор) + Place(курсор→offhand) через псевдо-контейнер курсора. Хуки фабрик
(place/take/swap) в v9.2 покажут точный набор действий и все поля SlotInfo при ручном драге.

## 20. Модели контейнеров: Offhand/Inventory/база; модель в [player+0x568] при инвентаре — CONFIRMED (v9.2)

- `OffhandContainerModel`: ctor `0xab7c4c8`, vtable `0xe891cb8`, cid `0x22` (34), 1 слот;
  `vt+0xb8` = `0xab7c698` = `mov w0,#1; ret` (база слота offhand = 1); `vt+0xc8` =
  `0xab7c748`. Единственный вызыватель ctor — `0xabd985c` (конструктор экрана инвентаря;
  там же cid 0x1c(28) через `0xabdaacc`, cid 0x1d(29) через `0xabdabcc`, броня cid 0xd
  через `0xab7c8bc`).
- `InventoryContainerModel`: vtable `0xe895d40`; `vt+0xb8` = `0xabe7f60`: cid==0x1d →
  `0xac7ac70`+`0xac48838` (=9), иначе 0; `vt+0xc8` = `0xabe8214`.
- Базовый ctor `ContainerManagerModel` `0xabe2f38(x0, {cid u8, rawId i32, hasValue u8}, w2, w3, w4)`
  кладёт cid/rawId в `+0x28`, hasValue в `+0x30`, и НЕ пишет `+0x50`/`+0x51` (тип ставит
  сабкласс через `vt[0x28]`). Для offhand/инвентаря hasValue=0, rawId=0 → наш заголовок
  SlotInfo совпадает с ванильным (при условии, что ванильный дескриптор offhand имеет
  slotOffset=0 → slot = 1).
- `HudContainerManagerModel`: vtable `0xe8954d0`; vt+0x10/+0x18 — getter/setter containerId
  @+0x50, vt+0x20/+0x28 — getter/setter type @+0x51; ctor `0xabde8f8` вызывает
  `vt[0x28](this, 0x1f)`; единственный вызыватель — init игрока `0xac823a0` → `[player+0x790]`.
- Писатель модели в `[player+0x568]`: `0xac8bf1c(player, shared_ptr*)` (требует ненулевой
  UI-контроллер `[player+0x578]`, уведомляет `0xac9dc8c`), обёртка `0xabfe054` — 29 вызовов.

### Факт из лога v9.1 (опровергает §16 в части «ничего не появляется»)
После открытия инвентаря модом (`0x5ef60ac`) в `[player+0x568]` ПОЯВИЛАСЬ модель и висела:
`container model ... (type=0xff)` → `container screen open ... type=0xff: waiting`; гейты
тика при этом `screenGates=01` (не 11). Т.е. модель инвентаря в 1.21.80 всё же ставится в
+0x568, но её байт типа `+0x51` = 0xff (а не 0x1f, как у Hud-модели из +0x790). База
ContainerManagerModel +0x51 не пишет — вероятно, это `InventoryContainerModel`
(vtable `0xe895d40`) или другой сабкласс без установленного типа. v9.2 логирует у модели
`vtable=base+0x...` и `cid=0x..` (+0x50), чтобы опознать её точно; в v9.3 «свой инвентарь»
надо определять по этой модели (тогда же исчезнет ручной drain: тик будет дренить очередь
при gates=11).

## 21. Справочник: валидация Take/Place на сервере (PocketMine ItemStackRequestExecutor)

PocketMine-MP — не цель, а открытый эталон серверной логики:
- Take и Place обрабатываются одинаково: `transferItems(src, dst, count)` =
  `removeItemFromSlot(src)` → `addItemToSlot(dst)`;
- `getBuilderInventoryAndSlot` транслирует container id/slot через
  `ItemStackContainerIdTranslator` + `locateWindowAndSlot` и проверяет существование слота;
  ошибки источника → 49 (`FailedToValidateSrcSlot`), назначения → 50
  (`FailedToValidateDstSlot`);
- если `stackId != requestId` — `matchItemStack`: серверный net id должен совпадать с
  отслеживаемым (отрицательные id — клиентские request id);
- `addItemToSlot` отвергает непустой несовместимый dst.

Согласуется с нашим result=50: источник (cid 28 slot 1) прошёл, отказал dst-слот (cid 34
slot 1). Значит в dst SlotInfo или в схеме действий есть отличие от того, что шлёт ваниль.

## 22. Тест v9.2 в игре: причина result=50 — запрос без открытого экрана; модель инвентаря — CraftingContainerManagerModel (vptr base+0xe895350, type 0xff) — CONFIRMED (v9.2/v9.3)

Тест v9.2 (`555ee77`, CI success), лог 12:57:11–12:57:18 и повтор 12:57:39.

### Запросы
- Наши `Request #-11` и `#-13` (Place, src cid=28 slot=0 → dst cid=34 slot=1) ушли ДО
  появления экрана: перед ними в логе
  `a screen is already open without a container model (gates=11, failedDirect=0/2):
  sending the Place request without opening anything`, `[player+0x568]` пуст.
  Ответ сервера: `Response for request #-11: ERROR result=50`.
- Ванильный драг на открытом моде экране (`factory call #2 place own=0`, 12:57:14.513):
  `src cid=28 slot=0` (хотбар) → `dst cid=34 slot=1` (offhand), `rawId=0 hasVal=0 var=0`,
  `amount=1`, action `type=1 hasSrc=1 hasDst=1 amount=1`, `requestId=-15 result=0`.
- Наш `Request #-11/#-13`: ТЕ ЖЕ поля и одно действие Place (`type=1 hasSrc=1 hasDst=1
  amount=1`), та же схема SlotInfo/payload. Отличие только одно: на момент ванильного
  Place экран инвентаря был открыт, на момент нашего — нет.
- Схема запроса верна: Take+Place/Swap/курсор ваниль не использует; хватает одного
  прямого Place. Хвост payload в action после первых 4 байт (значение net-id, variant 0) —
  неинициализированный мусор и у ванили, и у нас; сервер на него не смотрит.
- `screenGates=11` и в idle без экрана, и с открытым инвентарём → гейты 0xc40b27c/0xc3d2e94
  не различают наличие экрана; ветка «прямая отправка без открытия» и счётчики
  `g_directTimeouts`/`kMaxDirectTimeouts` удалены в v9.3, гейты оставлены только в
  heartbeat-логе.

### Модель экрана инвентаря
- После `InteractPacket action 6` (12:57:11.327) через ~70 мс в `[player+0x568]` появилась
  модель: `vtable=base+0xe895350, cid=0x03, type=0xff`; при втором открытии (12:57:39) —
  `cid=0x04, type=0xff`. cid растёт на каждом открытии (динамический id контейнера) —
  для распознавания не годится. `validContainerModel` проходит (getter cid @+0x50 =
  0xabd8c1c, getter type @+0x51 = 0xabd8c2c).
- vptr `0xe895350` = vtable `0xe895340` + 0x10; RTTI: `CraftingContainerManagerModel`
  (typeinfo `...29CraftingContainerManagerModel`). Ctor `0xabd9388` (единственный
  вызыватель `0x5957d40`): база `0xabd77b4`, пишет vptr `0xe895350`, поля `+0x13c/+0x13d/
  +0x13e` из w3/w4/w5, строку `+0x140` (`0xe41f730`), `+0x158..` (`0xb216668`),
  `+0x1a0..` (`0xb57d708`), `+0x1c8..` (`0xb9f58e4`), `+0x248=0`; затем
  `ldrb w8,[x19,#0x13c]; mov w8,#-1; cneg w1,w8,ne; vt[0x28](this,w1)`: при
  `[this+0x13c]==0` тип = `0xff`, иначе `1`.
- Фабрика `0x5957c1c` (строит `CraftingContainerManagerModel`; `w3=(x19!=0)`,
  `w4=(x20!=0)`, `w5=(x25!=0)`) ← `0x5957984` внутри `0x59578f8` (аллоцирует объект
  0x288 байт, кладёт `0xff` в локальную структуру, устанавливает модель через
  `0xabfe054(player, shared_ptr)`) ← `0x592508c` ← `0x5924ba0` (вызывающие `0x4be701c`
  и `0x5a5673c`).
- Вывод: экран инвентаря = модель в `[player+0x568]` с vptr `base+0xe895350` и типом
  `0xff`. Любая другая модель (и эта же с другим типом) — чужой контейнер. §16 опровергнут
  в части «модель не появляется»: Hud-модель (type `0x1f`) действительно живёт только в
  `+0x790`, а инвентарь ставит `CraftingContainerManagerModel` в `+0x568`.

### Решение v9.3
- Place отправляется ТОЛЬКО при установленной модели инвентаря (`isInventoryModel`:
  `validContainerModel` + vtable rel `0xe895350` + type `0xff`).
- Scan: модель инвентаря уже есть (пользовательский экран) → использовать как есть,
  `g_weOpenedScreen=false`, не закрывать; чужая модель → ждать, ничего не слать; модели
  нет → открыть `InteractPacket action 6` (`g_weOpenedScreen=true`).
- Opening: ждать появления модели инвентаря (до 1000 мс); при появлении запомнить её в
  `g_ownedManager` → ContainerWait; чужая модель → оставить, Scan; таймаут → закрыть свой
  экран и failAttempt.
- ContainerWait: settle 3 тика, затем Place через очередь (тик дренит очередь сам при
  gates=11); пропажа модели или чужая модель → Scan (для своего экрана — failAttempt).
- AwaitingResponse: модель инвентаря — ожидаемая (ownership сохраняется), чужая — не наша;
  успех → applyMirror → 3 тика руки → закрыть только если экран открывал мод.

## 23. Установка модели 0xac8bf1c и нотифай 0xac9dc8c — два разных вызова; ContainerClosePacket шлёт close независимо от UI — КОНСТАНТЫ ПОДТВЕРЖДЕНЫ, ВЫВОД ОПРОВЕРГНУТ (v9.4)

Разбор для скрытия мелькания экрана (бинарник, статический анализ).

### Raise и установка модели — два разных вызова
- Установщик модели `0xac8bf1c(player, &пара)`:
  1) `ldp x23, x22, [x1]` — читает пару (модель, control block);
  2) сохраняет старую пару из `[player+0x568/+0x570]` и заменяет её на новую
     (`str x23, [x19, #0x568]; str x22, [x19, #0x570]`), release старого control block;
  3) только ПОТОМ читает UI-контроллер `x8 = [player+0x578]`; при `x8 != 0`:
     `0xac8bfe0`: `ldr x8, [x19, #0x568]` (уже новая модель) → `str x8, [sp]` →
     `x0 = [player+0x578]`, `x1 = sp` → `bl 0xac9dc8c`.
- `0xac9dc8c(controller, &пара)`: `[x1]` = модель. Внутри: берёт контекст экрана
  (0xe062dbc → sp+0x10), при `[x1] != 0` читает модель `x9 = [x19]` и делает виртуальный
  вызов `[model+0x60]->vt[0x30]` с указателем на модель — это и есть показ экрана.
- Закрытие `0xac8bde8` (вызывается из close `0x65424ec`): СНАЧАЛА обнуляет пару
  (`str q0, [x8]`, x8 = player+0x568), release control block, ПОТОМ зовёт `0xac9dc8c` с
  `[x1] = 0` (значение из уже обнулённого `+0x568`) — «спрятать экран».
- Вызывающих у `0xac9dc8c` ровно два: `0xac8bfe0` (открытие) и `0xac8beac` (закрытие).

### ContainerClosePacket не зависит от UI
- Close `0x65424ec` (LocalPlayer vt[0x700]): дренирует очередь item-stack
  (`[player+0x9e8]` → sendPending 0xaaf80dc), берёт текущую пару моделей (0xac9dc34),
  создаёт `ContainerClosePacket` (vtable 0xe795100, ctor 0x8ebcd84; typeinfo name
  `20ContainerClosePacket` на 0x2b42f0c) и диспатчит через слушателя
  `[player+0x788]->vt[0x18]` — то же самое отправляется независимо от того, показан ли UI.
- Живое подтверждение из теста v9.2: сервер выдал cid `0x03` при первом открытии и `0x04`
  при повторном — контейнер действительно закрывался на сервере после нашего close.

### Вывод (реализован в v9.4) — ОПРОВЕРГНУТ тестом в игре
- Подавление вызова `0xac9dc8c` с ИНВЕНТАРНОЙ моделью (isInventoryModel) пока взведён
  `g_suppressInventoryUi` скрывает экран, не трогая ни модель, ни пакеты: модель уже
  стоит в `[player+0x568]`, Place уходит как раньше, close шлёт ContainerClosePacket сам.
- Null-модель (закрытие) и чужие модели проходят насквозь; флаг гаснет в самом хуке при
  первом проглоченном raise инвентарной модели и на всех выходах Opening/reset/disable —
  зацикливание подавления исключено.
- ТЕСТ v9.4 В ИГРЕ: подавление сработало (в логе обеих попыток есть «container screen
  raise suppressed (inventory model …)», Place result=0, тотем в руке, close), но экран
  ПО-ПРЕЖНЕМУ МЕЛЬКАЛ. Вывод: `0xac9dc8c` — НЕ показ экрана. Это нотифай слушателям
  (реестр через 0xe062dbc, для каждого слушателя `[listener+0x60]->vt[0x30](&model)`);
  реальный показ — создание и пуш `CraftingScreenController` на сцену.

## 24. Настоящий источник экрана: обработчик ContainerOpenPacket; полностью скрытое открытие — основа v9.5

Статический разбор после провала v9.4 (адреса — RVA 1.21.80).

### Цепочка показа экрана инвентаря
- Кнопка инвентаря `0x5ef60ac(CI, 0)` шлёт ТОЛЬКО `InteractPacket(action 6)` (ctor
  `0x8e7d9d4`, отправка через CI vt[0xa48] → vt[0x18]); локально клиент экран НЕ
  поднимает — он приходит от обработчика `ContainerOpenPacket` сервера (~11 мс).
- Обработчик: `LegacyClientNetworkHandler::handle(NetworkIdentifier, ContainerOpenPacket)`
  (~0x67145xx, RTTI-имя лямбды `$_32` на 0xe638aa8) строит функтор 0x78 байт и ставит
  его в очередь главного потока (`0x66f338c`).
- Тело лямбды `0x6751a7c(self=функтор, blockSource)`: switch по windowType
  `[self+0x35]` (таблица 0x28bfde0, 37 веток). Инвентарная ветка — `type 0xff`:
  `[self+0x50]` (CI) → `CI->vt[0x638]()` = `0x5f1dd4c` — синхронный подъём экрана.
- `0x5f1dd4c`: гейт `vt[0x630]()`, объект через `vt[0x620]()` (CI+0xb0) → его
  `vt[0x440]()`; внутри создаются `CraftingScreenController` (ctor `0x5924ba0`,
  vptr 0xe583768) и его сцена.
- КРИТИЧНО: модель создаётся ВНУТРИ ctor контроллера: `0x5924ba0` → `0x592508c` →
  `0x59578f8` → фабрика `0x5957c1c` → ctor `CraftingContainerManagerModel 0xabd9388`
  → установка `0xabfe054` → `0xac8bf1c` (пара в `[player+0x568/+0x570]`). Подавить
  создание контроллера, сохранив модель, нельзя: они неразделимы.
- Пост-обработка лямбды (`0x6751ff8..0x6752060`): берёт модель (0xac9dc34), сверяет
  `model->vt[0x20]()` с `[self+0x35]` и зовёт `model->vt[0x18]([self+0x34])` —
  ПОДТВЕРЖДЕНО: `+0x34` = windowId (cid), `+0x35` = windowType. `[self+0x70]` —
  мастер-флаг «можно открывать» (0 → ветка reject: ContainerClosePacket(-1), экрана нет).

### Протокольная сторона скрытого открытия
- Запрос Place (SlotInfo) несёт только enum-контейнеры (hotbar=28, inventory=29,
  offhand=34) — динамический windowId в запросе НЕ участвует; он нужен только
  ContainerClosePacket.
- v9.2 доказал: клиентская отправка работает вообще без экрана и модели (сервер
  ответил result=50 — ошибка СЕРВЕРНОЙ валидации; тогда InteractPacket не шёл и у
  сервера просто не было открытого контейнера).
- `0x65424ec` (close): sendPending (0xaaf80dc) → пара моделей (0xac9dc34) → при
  ОТСУТСТВИИ модели пакет НЕ шлётся вовсе (`cbz → 0x6542590`). Значит скрытому режиму
  нужен свой close. Пакет — обычный стековый объект: ctor
  `0x8ebcd84(this, windowId, type, serverInitiated)` (vptr 0xe795110; cid +0x2c,
  type +0x2d, flag +0x2e; ванильный close зовёт с (wid, 0xf7=NONE, 0)), отправка —
  `[player+0x788]->vt[0x18](&packet)` (тот же валидируемый слот, что в
  refreshVisibleHand).

### Решение v9.5 (реализовано)
- Хук на `0x6751a7c`: пока взведён `g_hiddenOpen`, инвентарное событие (type 0xff,
  accept!=0) ПРОГЛАТЫВАЕТСЯ ЦЕЛИКОМ — ни контроллера, ни модели, ни экрана. windowId
  из `+0x34` запоминается, `g_serverOpenSeq++` — сигнал готовности вместо модели.
  Чужой windowType и reject-события проходят насквозь; хук гасит флаг на любом
  событии (one-shot).
- Машина состояний: Opening (hidden) ждёт seq-бамп; ContainerWait (hidden) — без
  проверок модели, чужая модель → abandon (экран не наш); AwaitingResponse (hidden) —
  OK → applyMirror + refreshVisibleHand (гейтовый блок тика без экрана не работает,
  ручной drain 0xaaf80dc — основной путь); финал — sendHiddenClose (ctor 0x8ebcd84 +
  dispatch слушателем) вместо ванильного close.
- Липкий откат: ERROR от сервера в скрытом режиме → `g_hiddenFallback = true` — все
  последующие попытки идут видимым путём v9.4 (мелькание, но гарантированно работает).
- Entry-байты `0x6751a7c` и `0x8ebcd84` проверяются при установке (fail closed), флаги
  скрытого режима чистятся на disable/reset, при выключении с открытым скрытым
  контейнером шлётся скрытый close.
