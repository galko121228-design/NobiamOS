# FINDINGS — аудит AutoTotem (Minecraft 1.21.80, libminecraftpe.so)

Обозначения: **ПОДТВЕРЖДЕНО** = RVA + инструкции + объяснение; **ГИПОТЕЗА**; **НЕ НАЙДЕНО**.
Ghidra VA = ELF RVA + 0x100000 (ниже везде ELF RVA).

## 1. Эталон: как ваниль делает swap через UI

Цепочка (ПОДТВЕРЖДЕНО):

1. `0xabaac54` — обработчик swap/перемещения в `ContainerManagerController` (38 вызовов, напр. `0xabaa808` при `[controller+0x88]==0` вызывает `0xabaac54(controller, 0, src, dst, descA, descB, 1, 0)`).
2. Внутри:
   - `0xac0368c(src,dst)` — ранняя валидация; false → return 0.
   - `0x5397fac(controller+0x28, slot)` — поиск слота (HashMap); `0xac03f28` — извлечение `ItemStack`/валидация непустого стека.
   - `0xabb1a00(controller, 0)` — получает guard в `sp+0x118`:
     - `[controller+0x30]` → `0xac90428` → `mgr`;
     - если `mgr != 0` и `0xaaf3b94(mgr)` (`ldrb w0,[x0,#9]`, всегда 1 из конструктора) → `0xaaf73d4(guard, mgr)`;
     - иначе fallback `0xab04028(guard)` (пустой guard, active=0).
   - `0xaaf73d4`: `ldr x9,[x0,#0x60]; str x0,[x8]; cmp x9,#0; cset w10,eq; strb w10,[x8,#8]; cbz x9,#0xaaf73f0; ret; 0xaaf73f0: mov w1,wzr; b 0xaaf74dc` — guard = `{mgr, active = (mgr->builder == 0)}`; если builder пуст — `0xaaf74dc(mgr, 0)` создаёт builder (см. п.3).
   - `0xabb25cc(model, slotIdx, payload)` строит `SlotInfo` (0x28 байт):
     - `+0x00` `containerId` (u8) и `+0x04` `rawId` (u32) ← `[model+0x28]` (8 байт);
     - `+0x08` `hasValue` (u8) ← `[model+0x30]`;
     - `+0x0c` `slot` (u8) ← `[model->vtable+0xb8]()` (getSlotOffset) + slotIdx;
     - `+0x10..+0x23` — payload из `0xaaf23c8(SlotInfo+0x10, stack+0x80)`; `+0x20` — вариант net-id (`-1`, если net-id отсутствует); при пустом стеке вызывается `0xaaf23bc` (payload пустой, variant = -1).
   - `0xabb2730(controller, batch, actx, containerA, slotA, containerB, slotB)` — локальное изменение клиентской модели контейнера UI (при `[obj+0xc8]==2`: `ldr x9,[obj+0xd0]`, запись `str w8,[obj+0x18]` в `0xabb27a0..0xabb27d4`, `bl 0xb9f5aa0` в `0xabb2824`) и UI-колбэки контроллера (вызовы через vtable). Это НЕ запись в `PlayerInventory`/`Inventory`; реальный инвентарь меняется только ответом сервера (п.5).
   - `0xabb2a0c(srcSlotInfo, dstSlotInfo)` → `0xab01620` (ctor `ItemStackRequestActionSwap`, размер 0x60) → `0xab00834(action, w1=2, w2=0, src, dst, w5=1, w6=0)` копирует поля SlotInfo и payload (если variant != -1).
   - `0xab04094(&guard, &action)` — addRequestAction: `x0=[guard]` (mgr), `x1` — указатель на action; вызывает `0xaaf82a4(mgr, &action)`.
     - `0xaaf82a4`: `0xaaf40a0(mgr, action)` (проверка допустимости по типу действия; для swap/transfer смотрит `[mgr+0x40]`), затем пишет действие в builder `[mgr+0x60]`.
   - `0xab0405c(&guard)` — finish: если `guard.active` → `0xaaf76b8([guard])`; затем guard обнуляется.
     - `0xaaf76b8`: `0xaaf77c4(mgr)` — забирает builder `[mgr+0x60]` (в `0xaaf77c4`: `str xzr,[x19,#0x60]`) и кладёт его в очередь `[mgr+0x68]` (вектор; при `==0` аллоцируется 0x18 байт: `mov w0,#0x18; bl 0xe41f750; ... str x0,[x20,#0x68]`).
3. `0xaaf74dc(mgr, mode)` — создаёт builder: `mov w0,#0x48; bl 0xe41f750`, vtable `0xe882ab0`, пишет `[builder+8]=id`, `[builder+0x28]=-1`, `str x8,[mgr+0x60]`.
4. Отправка: `ItemStackNetManagerClient::sendPending 0xaaf80dc` вызывается из `LocalPlayer::tick 0x65424ec` (`ldr x0,[x0,#0x9e8]; bl 0xaaf80dc` в самом начале тика):
   - если `[mgr+0x68] != 0`: `[mgr vtable+0x10]` = `0xaaf3bb0: ldrb w0,[x0,#8]; ret`;
   - если байт `[mgr+8] == 0` → очередь очищается без отправки (`0xaaf8190: str xzr,[x19,#0x68]` + освобождение);
   - если `== 1` → `0x8e84888` формирует пакет и `[mgr+0x10]->[vtable+0x738](packet)`; вектор очищается.
5. Ответ сервера: `0xaaf877c` (`ItemStackNetManagerClient::handleItemStackResponse`, 0x97c):
   - проходит результаты ответа (stride 0x30), ищет запрос по clientRequestId, ставит/снимает `[this+0x58]`;
   - для каждого slot-result (stride 0x48) вызывает `0xaaf9288` → `0xaac1f5c` (валидация net-id/стека, возврат 1/2) → при принятом результате `0xaac25a4`;
   - `0xaaf9288(record, wrapper, slotResult)` (вызывается из `0xaaf8d8c`): ищет wrapper в контексте (`0xab097cc(ctx, key)` → `[record+0x50]`), проверяет net-id через `0xaac1f5c([wrapper+8], ...)`, матчит `containerId` результата слота со списком ожидаемых контейнеров запроса (`0xaaf956c: ldrb w8,[x19]; ldr w9,[x25,x27]; cmp`), и для принятого результата вызывает `0xaac25a4` (`0xaaf9644`).
   - `0xaac25a4(SparseContainerClient*, slot, ..., stack)`: в конце `0xaac26c0: ldr x0,[x22,#0x150]; mov w1,w20; mov x2,x19; ldr x8,[x0]; ldr x8,[x8,#0x68]; blr x8` — виртуальный `setItem(slot, stack)` **backing-контейнера** `[SparseContainerClient+0x150]`; до этого проверяется `slot < this->size()` (`[+0x148] != 0` → `[+0x150]->vtable+0xa8`, `0xaac106c`).
   - Обёртки игрока создаются в `0xaaf482c` (вызывается из `0xaaf7258` внутри `0xaaf71c4`, vtable+0x58 `ItemStackNetManagerClient`): контекст `ctx = 0xaaf4e10(mgr)`, в вектор `[ctx+0x70]` добавляются 4 обёртки (`0xaaf5054`, внешний объект 0x68 байт, vtable `0xe882b80`, `[обёртка+8]` = встроенный `SparseContainerClient` 0x2c8 байт из `0xab0944c`→`0xaac1534`, `[обёртка+0x10]` = база) с id 2, 3, 4, 1 и backing-контейнерами:
     - id 1: `0xac9a8b4(Player)`: `ldr x0,[x0,#0x580]; b 0xac49110`; `0xac49110`: `ldr x0,[x0,#0xb8]; ret` → **`Inventory*`** (тот же `PlayerInventory+0xb8`, что ищет мод);
     - id 2: `0xac41a68(Player+8)` → `0xac41868` → `[рез+8]`;
     - id 3: `0xac41948(Player+8)` → `0xac41868` → `[рез]`;
     - id 4: `[Player+0x848]`;
     - `0xb1d66f4` лишь присваивает контейнеру runtime-id `[+0x138]` (счётчик `0xeca800`), тип контейнера не кодирует.

### Вывод по обработке ответа (D)
- Ванильный swap из UI отправляет **тот же самый** `ItemStackRequestActionSwap` (те же SlotInfo, тот же payload `stack+0x80`, те же `0xab04034`/`0xab04094`/`0xab0405c`).
- Локальное изменение в `0xabaac54` (`0xabb2730`) меняет только клиентскую модель/колбэки UI, а не `PlayerInventory`/`Inventory`. Реальный инвентарь клиента обновляется из `ItemStackResponsePacket` через `0xaaf877c`.
- Следовательно, отсутствие локального предсказания в моде не мешает серверу принять запрос и не мешает клиенту применить принятый ответ; визуально инвентарь обновится после ответа сервера (задержка RTT). **D не является причиной «не работает»** (при условии, что запрос реально уходит и сервер его принимает).
- **ПОДТВЕРЖДЕНО**: принятый ответ применяется через `setItem` (vtable+0x68) к backing-контейнеру обёртки, с которой связан pending-запрос (`0xaaf9288` → `0xaac25a4` → `[+0x150]`); id 1 имеет backing `Inventory*` (`[Player+0x580]+0xb8`).
- **НЕ ДОКАЗАНО**: соответствие wire-`ContainerId 34` (offhand) конкретной обёртке id 1..4 и то, что её backing `setItem` пишет именно `PlayerInventory+0x18`. Backing'и id 2/3/4 получены через `0xac41868(Player+8)` (`+0x00`/`+0x08`) и `[Player+0x848]`; их типы (armor/offhand/enderchest) не прослежены. Также не прослежено, какая именно обёртка попадает в запись pending-запроса при `0xaaf77c4` (карта `ctx`). Это не влияет на код мода: запрос создаётся и отправляется теми же функциями и с теми же данными, что и у ванильного UI-swap, а привязку запроса к контейнерам выполняет сам менеджер игры.

## 2. Подтверждённые сущности, используемые модом

| Сущность | Статус | Доказательство |
|---|---|---|
| `LocalPlayer::tick` vtable slot 224 (`0x700/8`), RVA `0x65424ec` | ПОДТВЕРЖДЕНО | typeinfo `11LocalPlayer`, vtable `0xe624fa8`, слот 224 = `0x65424ec`; префикс 48 байт совпадает с `kTickEntry`; в начале тика `ldr x0,[x0,#0x9e8]; bl 0xaaf80dc` |
| `LocalPlayer+0x580` = PlayerInventory* (offhand ItemStack at +0x18) | ПОДТВЕРЖДЕНО | `LocalPlayer::tick`/инвентарь: `[self+0x580]+0x18`; `OffhandContainerModel` ctor `0xab7c4c8(.., x3=Player)` и `0xab7c698` getSlotOffset = 1 |
| `PlayerInventory+0xb8` = `Inventory*`; `Inventory+0x140` = `std::vector<ItemStack>` (stride 0x98) | ПОДТВЕРЖДЕНО | `0xaaef0dc` getItem: `ldp x8,x9,[x0,#0x140]; mov w10,#0xca1b; movk w10,#0x286b,lsl#16; sub x9,x9,x8; lsr x9,x9,#3; mul w9,w9,w10; cmp w9,w1; ... mov w9,#0x98; umaddl x0,w1,w9,x8`; `0xaaef120` size аналогично |
| `ItemStack+0x08` handle → `[handle]` = Item* | ПОДТВЕРЖДЕНО | `0xabb25cc`/`0xb9fa624`/стек-хелперы `0xb9de6cc`, `0xb9f83ec` |
| `Item+0xa8` = HashedString, `Item+0xb0` = std::string полного имени `"minecraft:totem_of_undying"` | ПОДТВЕРЖДЕНО | строка в `.rodata` по `0x25dddf8`; `HashedString ctor 0xe0907f4`/assign `0xe090a50`; фикс `fd030bd` |
| libc++ std::string layout: long: flag в бите 0 `+0`, size `+8`, data `+16`; short: size `+0>>1`, data `+1` | ПОДТВЕРЖДЕНО | `0x5397fac`/`0xe0907f4`: `ldp x10,x9,[x1,#8]; ldrb w8,[x1]; tst w8,#1; lsr x8,w8,#1; csinc x1,x9,x1,ne; csel x2,x8,x10,eq` |
| `mgr+8` = байтовый флаг отправки; `mgr+9` = 1 (клиент) | ПОДТВЕРЖДЕНО | `0xaaf3514`: `strb w3,[x0,#8]; strb w2,[x0,#9]`; `0xaaf47a8`: `mov w3,w2; mov w2,#1; bl 0xaaf3514`; `0xaaf3bb0` (`vtable+0x10`): `ldrb w0,[x0,#8]; ret`; `0xaaf80dc`: `[vtable+0x10]` → при 0 очередь удаляется (`0xaaf8190`), при 1 пакет уходит (`0xaaf825c blr [vtable+0x738]`) |
| `mgr+0x60` = builder (unique_ptr), `mgr+0x68` = очередь (unique_ptr<vector>) | ПОДТВЕРЖДЕНО | ctor `0xaaf47a8`: `str xzr,[x20,#0x60]!` (`+0x60=0`), `str xzr,[x19,#0x68]`; `0xaaf74dc`: `str x8,[x0,#0x60]`; `0xaaf76b8`: `str x19,...` в `[x20+0x68]`, при null `mov w0,#0x18; bl 0xe41f750`; `0xaaf80dc`: `ldr x8,[x0,#0x68]; cbz` |
| `guard 0xab04034` эквивалентен ванильному `0xaaf73d4` | ПОДТВЕРЖДЕНО | `0xab04034`: `str x1,[x0]; ldr x8,[x1,#0x60]; cmp x8,#0; cset w9,eq; strb w9,[x0,#8]; cbz x8,#0xab04050; ret; 0xab04050: mov x0,x1; mov w1,wzr; b 0xaaf74dc` — инструкция в инструкцию совпадает с `0xaaf73d4`/`0xaaf73f0` |
| `guard 0xab0405c` (finish) | ПОДТВЕРЖДЕНО | `0xab0405c`: `ldrb w8,[x0,#8]; cbz w8,#0xab0407c; ldr x0,[x19]; bl 0xaaf76b8; ... str xzr,[x19]; strb wzr,[x19,#8]` |
| `addRequestAction 0xab04094` | ПОДТВЕРЖДЕНО | `0xab04094`: `ldr x8,[x1]; ldr x0,[x0]; str xzr,[x1]; str x8,[sp]; mov x1,sp; bl 0xaaf82a4` (владение action переходит в builder) |
| `0xaaf82a4` пишет в `[mgr+0x60]` builder | ПОДТВЕРЖДЕНО | `0xaaf82e0/0xaaf8334: ldr x9,[x20,#0x60]; ldr w9,[x9,#8]; ...` и добавление в вектор builder |
| `swap factory 0xabb2a0c` | ПОДТВЕРЖДЕНО | `mov w0,#0x60; bl 0xe41f750; mov x1,x22(src); mov x2,x21(dst); bl 0xab01620; str x20,[x19]` (возврат через x8) |
| `SlotInfo` layout 0x28: containerId +0, rawId +4, hasValue +8, slot +0xc, payload +0x10..+0x23 (variant tag +0x20) | ПОДТВЕРЖДЕНО | `0xabb25cc` (`str x8,[x20]; str w9,[x20,#8]; strb w10,[x20,#0xc]; add x0,x20,#0x10; bl 0xaaf23c8`), `0xab00834` (копирование), `0xaaf23c8`: `strb wzr,[x0]; str w9,[x0,#0x10]` |
| `rawId=0`, `hasValue=0` для моделей инвентаря/offhand | ПОДТВЕРЖДЕНО | `0xabe7e90` (Inventory ctor): `strb w1,[sp,#8]; str wzr,[sp,#0xc]; strb wzr,[sp,#0x10]; ... bl 0xabe2f38`; `0xab7c4c8` (Offhand ctor): те же `str wzr,[sp,#0xc]`, `strb wzr,[sp,#0x10]`; `0xabe2f38` кладёт desc в `[model+0x28]`/`[model+0x30]` |
| ContainerId: hotbar 28 (offset 0, слоты 0..8), inventory 29 (offset 9, слоты 9..35), offhand 34 (offset 1, slot 1), full inventory 12 | ПОДТВЕРЖДЕНО | фабрика `0x5308928`: три `0xabe7e90` с w1 = 0x1c/0x1d/0xc; `0xabe7f60` (getSlotOffset): `[model+0x28]==0x1d` → `[model+0x130]→0xac7ac70→[+0x580]→0xac48838→[+0xb8]→0xaaef0d4` = 9, иначе 0; `0xab7c698`: `mov w0,#1; ret`; `0xabd985c` — единственное создание offhand-модели с w1=0x22 (34) |
| `0xaaf23c8(dst, src)` payload: копирует вариант net-id; `0xb9fa624(stack) = stack+0x80` | ПОДТВЕРЖДЕНО | `0xb9fa624`: `add x0,x0,#0x80; ret`; `0xaaf23c8`: `ldr w8,[x1,#0x10]; cmn w8,#1; b.eq; ... ldr w8,[x20,#0x10]; str w8,[x19,#0x10]` |

## 3. Таблица сравнения: шаг | ваниль | мод (до фикса) | расхождение

| Шаг | Ваниль | Мод (до фикса) | Расхождение |
|---|---|---|---|
| Триггер | UI-действие / тик `LocalPlayer` | хук `LocalPlayer::tick`; оригинал вызывается первым, затем логика | Нет (оригинал всегда 1 раз; `sendPending` дренирует очередь на следующем тике, как и у ванили) |
| Получение mgr | `[controller+0x30]→0xac90428` | `*(LocalPlayer+0x9e8)` | Нет (тот же объект, `0x653f4b0` пишет `[player+0x9e8]`) |
| Проверка mgr | `0xaaf3b94` (`+9`), `[mgr+0x60]` | `load<uintptr_t>(mgr,8)==0` | **ДА (B)**: 8-байтовое чтение захватывает `+9=1`; флаг `+8` (который проверяет `sendPending`) не проверяется фактически |
| Builder/guard | `0xaaf73d4`/`0xab04034`: active = `[mgr+0x60]==0`, при 0 — `0xaaf74dc(mgr,0)` | `0xab04034(&guard,mgr)` | Нет (инструкция в инструкцию) |
| Очередь | `[mgr+0x68]` | требует `[mgr+0x68]==0` перед запросом | Нет (консервативно; ваниль добавляет в очередь; мод ждёт дренажа) |
| Поиск тотема | Item+0xb0 std::string | `readStdString`: long → ptr=`+8`, len=`+16` | **ДА (A)**: перепутаны size/data → `len` = адрес указателя (огромный) → `len>=cap` → `isTotemItem` всегда false → «No totem…» |
| Слот-источник | SlotInfo из модели: containerId/rawId/hasValue/slot = offset+idx | `srcIndex<9 ? (28,idx) : (29,idx)`; rawId=0, hasValue=0, slot=idx | Нет (совпадает с getSlotOffset 0/9) |
| Слот-назначение | offhand container 34, slot 1 | 34, slot 1 | Нет |
| Payload | `0xaaf23c8(SlotInfo+0x10, stack+0x80)` | `g_slotInfoPayload(src.payload, g_stackNetId(stack))` | Нет (та же функция, те же аргументы; variant -1/из стека) |
| Begin/Add/Finish | `0xab04034` → `0xabb2a0c` → `0xab04094` → `0xab0405c` | те же 4 функции | Нет; каждому begin есть finish (в т.ч. на ошибках) |
| Локальное предсказание | `0xabb2730` меняет модель UI | нет | Отличие есть, но это UI-предсказание; реальный инвентарь обновляется ответом сервера (см. §1 D) |
| Ответ сервера | `handleItemStackResponse 0xaaf877c` → setItem backing-контейнера | тот же путь (мод не вмешивается) | Нет |
| Кулдаун/один запрос | — | 500 мс, один запрос за раз | Нет |
| Лог причины при каждом return | — | часть return была без лога (mgr=0, +8=0, +0x60!=0, cooldown, inventory и т.п.) | **ДА (диагностика)** — исправлено: коды состояний 0..12, лог один раз на смену состояния |

## 4. Объяснение симптома

- **A (ПОДТВЕРЖДЕНО, объясняет «No totem of undying found in inventory» при наличии тотема)**: неверный `readStdString` для long-строки. Пользовательский лог это подтверждает.
- **B (ПОДТВЕРЖДЕНО как ошибка кода; влияние на симптом — ГИПОТЕЗА)**: чтение `mgr+8` как 8 байт. Так как `mgr+9=1` всегда, проверка `!=0` проходит даже при `+8==0`. Если `+8==0`, `sendPending` молча удаляет очередь (`0xaaf8190`), запрос не уходит, сервер ничего не делает. После исправления при `+8==0` мод выведет «ItemStackNetManagerClient cannot send requests (flag +8 is off)». Насколько часто `+8==0` в реальной игре — не доказано (флаг задаётся из `[x19+0x568]` в `0x670becc` при создании менеджера; в штатной игре ожидается 1).
- **C (НЕ НАЙДЕНО как причина)**: маппинг ContainerId/слотов, SlotInfo, payload, begin/add/finish совпадают с ванилью (см. таблицу). Если сервер всё же отклонит запрос, в логе будет «Sent swap request», а тотем не перенесётся — это и будет признаком C (или неучтённого состояния).
- **D (не причина)**: ваниль тоже отправляет запрос через очередь и обновляет реальный инвентарь ответом сервера; отсутствие локального предсказания не блокирует принятие/применение. Полная привязка backing-контейнера offhand не прослежена (ГИПОТЕЗА), поэтому после исправления A+B проверка пользователем покажет, нужна ли дополнительная диагностика по D (если сервер принял, а offhand не обновился до перезахода).

## 5. Что изменено

`app/src/main/cpp/inbuiltmods/src/autototem/autototem.cpp`:
1. `readStdString`: для long-строки `len = load<size_t>(str, 8)`, `ptr = load<const void*>(str, 16)`; комментарий обновлён со ссылкой на `0x5397fac`/`0xe0907f4`.
2. Проверка флага менеджера: `load<uint8_t>(mgr, 8) == 0` вместо `load<uintptr_t>(mgr, 8) == 0` (по `0xaaf3bb0`/`0xaaf80dc`).
3. Логи причин при каждом return по смене состояния (коды 0..12), сохранён лог отправленного запроса.
4. Комментарии в шапке уточнены (байтовый флаг `+8`, SlotInfo поля, `0xaaf74dc` создание builder).

## 6. Недоказанное / остаточные риски

- Не доказано, что `mgr+8` бывает 0 в игровом процессе (B — реальная ошибка кода, но её вклад в симптом не подтверждён логом).
- Не прослежено до конца: соответствие wire-`ContainerId 34` (offhand) обёртке id 1..4 в `handleItemStackResponse` и запись принятого ответа именно в `PlayerInventory+0x18`; типы backing-контейнеров id 2/3/4 (`0xac41868(Player+8)` → `[+0]`/`[+8]`, `[Player+0x848]`) не установлены. Сам факт применения ответа через `setItem` backing-контейнера — ПОДТВЕРЖДЕНО.
- Поведение сервера (C) на конкретном сервере не проверялось; после фикса A+B лог покажет: «Sent swap request» без переноса → C; перенос только после перезахода → D.
- Пока сервер не ответил, мод при каждом тике после истечения 500 мс кулдауна может повторно отправлять тот же swap (исходный слот и offhand ещё не изменились) — это следствие требования «один запрос за раз, кулдаун 500 мс»; после принятого ответа offhand содержит тотем → состояние 2, отправка прекращается.
