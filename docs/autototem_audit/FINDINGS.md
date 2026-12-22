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
4. Отправка: `ItemStackNetManagerClient::sendPending 0xaaf80dc` вызывается из настоящего `LocalPlayer::tick` (слот 25, RVA `0x6540bf4`) в `0x65416b8: ldr x0,[x19,#0x9e8]; 0x65416bc: bl 0xaaf80dc` (не в самом начале: ранние выходы `0x6540c54`/`0x6540c60` → `0x65417bc` минуют его; `0x65424ec` — это `setContainerManagerModel`, там свой вызов `sendPending` в `0x6542514`, см. §7):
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
| `LocalPlayer::tick` vtable slot 25 (`0xc8/8`), RVA `0x6540bf4` | ПОДТВЕРЖДЕНО (§7) | typeinfo `11LocalPlayer`, vtable `0xe624fa8`, слот 25 = `0x6540bf4`; 48-байтный префикс (`str d8,[sp,#-0x70]! ...`) встречается в бинарнике 1 раз; внутри `0x65416b8: ldr x0,[x19,#0x9e8]; 0x65416bc: bl 0xaaf80dc`; цепочка базовых вызовов `0x6540bf4` → `0xac87ffc` → `0xaecaf60` → `0xaf68c60` |
| `LocalPlayer` vtable slot 224 (`0x700/8`), RVA `0x65424ec` = `setContainerManagerModel(shared_ptr<ContainerManagerModel>)` (НЕ тик) | ПОДТВЕРЖДЕНО (§7) | вызывает базовый `Player::setContainerManagerModel 0xac8bde8` в `0x6542598`, копирует shared_ptr `[x19+0x568]` через `0xac9dc34`, уведомляет `[x19+0x788]` (vtable+0x18); строки в `0xac8bde8`: `'Player.cpp'`, `'mContainerManagerSubscribers'` |
| `LocalPlayer+0x580` = PlayerInventory* (offhand ItemStack at +0x18) | ПОДТВЕРЖДЕНО | `Player` ctor `0xac82304..0xac82360`: new 0xe8 → `0xac48080(&inv)`, `str x21,[x19,#0x580]`; ctor `0xac48080`: `add x0,x20,#0x18; bl 0xb9f7ba0` (embedded ItemStack), `[x20+0xb8]=Inventory*`; dtor `0xac480d8` (vtable slot 1) чистит `+0x18`; `OffhandContainerModel` ctor `0xab7c4c8(.., x3=Player)` и `0xab7c698` getSlotOffset = 1 |
| `PlayerInventory+0xb8` = `Inventory*`; `Inventory+0x140` = `std::vector<ItemStack>` (stride 0x98) | ПОДТВЕРЖДЕНО | `0xaaef0dc` getItem: `ldp x8,x9,[x0,#0x140]; mov w10,#0xca1b; movk w10,#0x286b,lsl#16; sub x9,x9,x8; lsr x9,x9,#3; mul w9,w9,w10; cmp w9,w1; ... mov w9,#0x98; umaddl x0,w1,w9,x8`; `0xaaef120` size аналогично |
| `ItemStack+0x08` handle → `[handle]` = Item* | ПОДТВЕРЖДЕНО | `0xabb25cc`/`0xb9fa624`/стек-хелперы `0xb9de6cc`, `0xb9f83ec`; повторно: `0x5deea2c`: `ldrb w8,[x0,#0x23]; cbz w8; ldr x8,[x21,#8]; cbz x8; ldr x8,[x8]` |
| `Item+0xa8` = HashedString, `Item+0xb0` = std::string полного имени `"minecraft:totem_of_undying"` | ПОДТВЕРЖДЕНО (косвенно для `+0xb0`) | строка в `.rodata` по `0x25dddf8`; прямой xref `0xb9a3030..0xb9a3038`: `adrp x2,#0x25dd000; add x2,x2,#0xdf8; bl 0xe0909bc` — статическая таблица HashedString (`0xb99cf88`), не конструктор Item; `HashedString` = hash + `std::string`; фикс `fd030bd` |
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
| Триггер | UI-действие / тик `LocalPlayer` | до шага 9: хук стоял на слоте 224 (`0x65424ec` = `setContainerManagerModel`), т.е. НЕ на тике; после шага 9: слот 25 (`0x6540bf4`); оригинал вызывается первым, затем логика | **ДА (E)**: на неверной функции (сеттер контейнера) логика не выполнялась в обычной игре → пустой лог; исправлено на слот 25. Оригинал всегда 1 раз; `sendPending` дренирует очередь на следующем тике, как и у ванили |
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

- **E (ПОДТВЕРЖДЕНО, главная причина «не работает» после фиксов A/B и пустого лога; исправлено в шаге 9)**: хук стоял на слоте 224 (`0x700/8`, `0x65424ec`), а это `LocalPlayer::setContainerManagerModel(std::shared_ptr<ContainerManagerModel>)`, а не тик. В обычной игре после входа в мир этот сеттер не вызывается, поэтому `trySwapTotem` не выполнялся и лог был пуст. Настоящий `LocalPlayer::tick` — слот 25 (`0xc8/8`, `0x6540bf4`), он и захукан теперь. Почему раньше в логе была строка A: сеттер контейнера всё же вызывается при смене контейнера (например, при входе в мир/открытии UI), тогда `trySwapTotem` один раз срабатывал и из-за бага A писал `"No totem of undying found in inventory"`.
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
5. Шаг 9: точка хука исправлена — слот 25 (`0xc8/8`), RVA `0x6540bf4`, 48-байтный `kTickEntry`
   нового пролога; комментарии про тик и `sendPending` исправлены (раньше ошибочно указывали
   слот 224 / `0x65424ec`).

## 6. Недоказанное / остаточные риски

- Не доказано, что `mgr+8` бывает 0 в игровом процессе (B — реальная ошибка кода, но её вклад в симптом не подтверждён логом).
- Не прослежено до конца: соответствие wire-`ContainerId 34` (offhand) обёртке id 1..4 в `handleItemStackResponse` и запись принятого ответа именно в `PlayerInventory+0x18`; типы backing-контейнеров id 2/3/4 (`0xac41868(Player+8)` → `[+0]`/`[+8]`, `[Player+0x848]`) не установлены. Сам факт применения ответа через `setItem` backing-контейнера — ПОДТВЕРЖДЕНО.
- Поведение сервера (C) на конкретном сервере не проверялось; после фикса A+B лог покажет: «Sent swap request» без переноса → C; перенос только после перезахода → D.
- Пока сервер не ответил, мод при каждом тике после истечения 500 мс кулдауна может повторно отправлять тот же swap (исходный слот и offhand ещё не изменились) — это следствие требования «один запрос за раз, кулдаун 500 мс»; после принятого ответа offhand содержит тотем → состояние 2, отправка прекращается.
- Не проверено на устройстве, что GlossHook (`libGlossHook.a`, закрытый) корректно релоцирует пролог `0x6540bf4` с pre-index инструкцией `str d8,[sp,#-0x70]!`. Это стандартная инструкция сохранения callee-saved FP-регистра; при ошибке `pl::memory::hook` вернёт ошибку и будет `LOGE("Failed to install LocalPlayer::tick hook...")`, но проверить это можно только запуском.
- Ранние выходы тика `0x6540c54`/`0x6540c60` → `0x65417bc` (эпилог) минуют `sendPending`; в эти тики наш хук всё равно вызывает `trySwapTotem` после оригинала, но если запрос уже в очереди `[mgr+0x68]`, он ждёт следующего полного тика (проверка `+0x68 == 0`), т.е. безопасно.

## 7. Шаг 9: ручной ре-аудит точки хука и сущностей (после пустого лога)

### 7.1 Главное: слот 224 — не тик; настоящий тик — слот 25 (ПОДТВЕРЖДЕНО)

- `resolveVtableFunction("11LocalPlayer", slot, "libminecraftpe.so")`: typeinfo `0xe626018` (`"11LocalPlayer"`), vtable `0xe624fa8`.
- Слот 224 (`0x700/8`, `0xe624fa8 + 0x700`) = RVA **`0x65424ec`** — это `LocalPlayer::setContainerManagerModel(std::shared_ptr<ContainerManagerModel>)`:
  - вызывает базовый `Player::setContainerManagerModel 0xac8bde8` в `0x6542598`;
  - копирует `shared_ptr` из `[x19+0x568]` через `0xac9dc34`;
  - уведомляет `[x19+0x788]` (vtable+0x18);
  - в `0xac8bde8` строки `'Invalid container manager publisher in Player'`, `'mContainerManagerSubscribers'`, `'Player.cpp'`, `'void Player::setContainerManagerModel(std::shared_ptr<ContainerManagerModel>)'`;
  - собственный вызов `sendPending 0xaaf80dc` в `0x6542514` — поэтому старый хук изредка срабатывал и один раз написал строку A, но в обычном тике не вызывался.
  - BL-вызовов на `0x65424ec`/`0x6540bf4` нет — только виртуальные вызовы.
- Слот 25 (`0xc8/8`, `0xe624fa8 + 0xc8`) = RVA **`0x6540bf4`** — настоящий `LocalPlayer::tick`:
  - пролог: `str d8,[sp,#-0x70]!; stp x29,x30,[sp,#0x10]; add x29,sp,#0x10; stp x28,x27,[sp,#0x20]; stp x26,x25,[sp,#0x30]; stp x24,x23,[sp,#0x40]; stp x22,x21,[sp,#0x50]; stp x20,x19,[sp,#0x60]; sub sp,sp,#0x270; mrs x25,tpidr_el0; mov x19,x0; ldr x8,[x25,#0x28]; stur x8,[x29,#-0x20]; ldrb w8,[x0,#0xdc8]`;
  - байты 48-байтного префикса: `e8 0f 19 fc fd 7b 01 a9 fd 43 00 91 fc 6f 02 a9 fa 67 03 a9 f8 5f 04 a9 f6 57 05 a9 f4 4f 06 a9 ff c3 09 d1 59 d0 3b d5 f3 03 00 aa 28 17 40 f9`; в бинарнике этот 48-байтный префикс встречается 1 раз (32-байтный — 183 раза);
  - `x1` не используется как аргумент: первая запись в `x1` — `0x6540c90: mov x1,x0`, т.е. сигнатура только `this` (x0);
  - цепочка базовых вызовов: `0x6540bf4` → `0x6540cb4: bl 0xac87ffc` (Player slot 25) → `0xac8824c: bl 0xaecaf60` (Mob slot 25) → `0xaecafa4: bl 0xaf68c60` (Actor slot 25) → `0xab87d4c`, `0xaf68ca8`, tail-call slot 26 `[x8+0xd0]`;
  - `sendPending 0xaaf80dc` на `[x19+0x9e8]`: `0x65416b8: ldr x0,[x19,#0x9e8]; 0x65416bc: bl 0xaaf80dc` (реальная дренажка очереди каждый полный тик); `0xac9dc34` в `0x65412b8`; далее `0xac8c5c8(x19)` в `0x65416c4`, таймеры `[+0xed0]`/`[+0xf28]`, хелперы `0xaf71c78`, `0xaf5fd3c`, `0xaf663f8`, `0x6541ba8`, `0x6541d4c`, `0x6542088`; строки `'gamePlayEmote'`, `'gamePlayFlying'`, `'/gameplay/death'`, `'gamePlayNormal'`, `'gamePlayInWater'`;
  - ранние выходы `0x6540c54: tbz w0,#0,#0x65417bc` и `0x6540c60: tbz w0,#0,#0x65417bc` ведут в эпилог (`0x65417bc`), минуя `sendPending`.
- `0x654261c` (BL из `0x671484c`, fn `0x671479c`) ставит `[x19+0xda4]`, `[x19+0xda5]=1` и условно tail-call'ит слот 224 — это не тик.

### 7.2 Повторная проверка сущностей мода (ПОДТВЕРЖДЕНО)

- `PlayerInventory` ctor `0xac48080` (vtable `0xe89cf08`, slot 1 dtor `0xac480d8`): `mov x20,x0; ... add x0,x0,#0x18; bl 0xb9f7ba0` (embedded ItemStack по `+0x18`), `[x20+0x10]=0`, `[x20+0xb0]=0`; `ldr x8,[x19]; str xzr,[x19]; str x8,[x20+0xb8]` → `+0xb8 = Inventory*`. Вызов: `0xac8232c: mov w0,#0xe8; bl new; ... 0xac82340: bl 0xac48080`; `Inventory` (0x160 байт, `0xaaed370`) создан на `0xac82304..0xac82324` (vt `0xe8a4d30`), затем `0xac82360: str x21,[x19,#0x580]`.
- `0xabb25cc(out, model, w2=idx, x3=payloadSrc)`: `ldr x8,[x23]; ldr x8,[x8,#0xb8]; blr x8` (getSlotOffset); `ldr x8,[x23,#0x28]; add w10,w0,w22; ldr w9,[x23,#0x30]; str x8,[x20]; str w9,[x20,#8]; strb w10,[x20,#0xc]; add x0,x20,#0x10; mov x1,x21; bl 0xaaf23c8` → `SlotInfo`: `+0` containerId(u8)+rawId, `+8` hasValue(u32), `+0xc` slot(getSlotOffset+idx), `+0x10` payload. Наш `SlotInfo` (0x28) совпадает.
- `InventoryContainerModel` getSlotOffset `0xabe7f60`: `ldrb w8,[x0,#0x28]; cmp w8,#0x1d; b.ne → 0`; иначе `[x0+0x130] → 0xac7ac70 → [+0x580] → 0xac48838 → [+0xb8] → 0xaaef0d4` = 9 (`mov w0,#9; ret`). Offhand `0xab7c698`: `mov w0,#1; ret`.
- `OffhandContainerModel` ctor `0xab7c4c8(model, w1=0x22, w2=1, x3)`: desc `{strb w1,[sp,#8]; str wzr,[sp,#0xc]; strb wzr,[sp,#0x10]}`, `bl 0xabe2f38`, `[model+0x130]=x3`, vt `0xe891cb8`; единственный вызов — `0xabd985c` в fn `0xabd9694`; `0xab7c638` (slot 22) `ldr x8,[x0,#0x130]; add x0,x8,#8; b 0xac41948` → `0xac41868` (поиск контейнера) → `ldr x0,[x0]; ret`.
- `Item+0xa8`/`+0xb0`: строка `"minecraft:totem_of_undying"` RVA `0x25dddf8`; единственный xref — `0xb9a3030..0xb9a3038` в статической инициализации `0xb99cf88` (`adrp x2,#0x25dd000; add x2,x2,#0xdf8; bl 0xe0909bc` — HashedString с хэшем `0x4f6f857bc820ff04`), это таблица HashedString, не конструктор Item; `HashedString` = hash + `std::string`, поэтому `Item+0xb0` — std::string имени (косвенное подтверждение, фикс `fd030bd`).
- `sendPending 0xaaf80dc`: `ldr x8,[x0,#0x68]` в начале; на всех путях `str xzr,[x19,#0x68]` (`0xaaf812c`, `0xaaf8190`, `0xaaf81a4`) — очередь обнуляется; проверка `[mgr+0x68] == 0` в моде после оригинала тика корректна.
- `MinecraftActivity.onNewIntent` обновляет `MINECRAFT_VERSION`; `applyAutoTotemPreference()` требует `manager.isModMenuEnabled && manager.resolveInbuiltModEnabled(AUTO_TOTEM,false)`, `isModMenuEnabled` по умолчанию true, `showEnabledOverlays` сбрасывает `AUTO_TOTEM` в false и вызывает `restorePersistedInbuiltModState` → `handleModToggle(modId,true)` при включённой префке — Java-обвязка включения логически связна (правок не требует).
