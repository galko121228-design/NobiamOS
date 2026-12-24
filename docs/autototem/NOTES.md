# NOTES — AutoTotem Rebuild (1.21.80, libminecraftpe.so)

Живой журнал находок. Прочитать его первым после сжатия контекста.
Адреса везде RVA (file offset). VA Ghidra = RVA + 0x100000.

## База
- Бинарник: `F:\Users\1\Desktop\libminecraftpe.so`, 1.21.80. RVA = file offset; ELF VA == RVA.
- Инструменты в `F:\Users\1\AppData\Local\Temp\opencode\`: vtinfo.py (ELF/vtable/rela-парсер), gh.py/ghdec.py (HTTP-клиент Ghidra-моста 127.0.0.1:8089, force_decompile принимает RVA? см. ловушку ниже).
- Релокации: .rela.dyn @ 0xa41000, ~764k записей R_AARCH64_RELATIVE {r_offset=ELF VA слота, addend=RVA метода}. Vtable-слоты в файле нулевые — читать только через релокации.

## HEX-ЛОВУШКИ (проверять арифметику дважды!)
- 0xbaf7ba0 - 0x100000 = 0xb9f7ba0 (НЕ 0xaaf7ba0 — занимание разряда!). Из-за этого чуть не записал ложный адрес ItemStack ctor.
- addend релокации = RVA напрямую (не вычитать 0x100000).
- В numpy-сканах кодирования инструкций маска НЕ должна резать imm-биты (пример: ldr xN,[xM,#0x580] → mask 0xFFFFFC00, не 0xFFC00000). cmp wN,#imm → mask 0xFFFFFC1F.
- ghdec.dec(rva) шлёт на мост rva+0x100000 (как VA) — это работает: декомпилируется функция с байтами по file offset = rva (проверено многократно: 0xac48080→FUN_0ad48080, 0xb9f7ba0→FUN_0baf7ba0, оба тела совпали с capstone-дизасмом file offset = rva).

## CONFIRMED — триггер
- LocalPlayer::handleActorEvent RVA 0x654a460; eventId 0x41 → ветка 0x654a5e4.
- Диспетчер: ClientNetworkHandler::handleActorEvent 0x66f80a4 (Level→actor по runtimeId, vt[+0x230]).
- Player::handleActorEvent 0xac9a3fc игнорирует 0x41 → чужие тотемы не попадают.
- Серверный отправитель тотема NOT FOUND статически (все константные методы исчерпаны) — порядок событие/слот-апдейт решается order-independent логикой.

## CONFIRMED — инвентарь
- **PlayerInventory\* @ Player+0x580** (str x21,[x19,#0x580] в Player ctor 0xac80ed8+0x2234; heap-объект 0xe8 байт).
- **Player::getSupplies()** = RVA 0xac9e2b8 и 0xac7ac70 (`ldr x0,[x0,#0x580]; ret`).
- Player ctor 0xac80ed8 вызывается из 0x653e004 (клиент) и 0x94fe128 (ServerPlayer) — общий для обоих.
- PlayerInventory (0xe8 байт): vtable 0xe89cf08 (RTTI "15PlayerInventory"), вторичная vt 0xe89cf40 @+8;
  - +0x10 u32 = выбранный слот (передаётся в Inventory::getItem);
  - +0xb0 byte = флаг (getSelected* проверяют);
  - +0xb8 = Inventory* (getInventory() = 0xac49110: `ldr x0,[x0,#0xb8]; ret`);
  - move-ctor 0xac48080: +0x18 конструируется через **ItemStack ctor 0xb9f7ba0** (→ +0x18 — ItemStack, гипотеза offhand: старый код так и читал; ФИНАЛЬНО НЕ ДОКАЗАНО — см. TODO);
  - +0xc0..+0xe0 вектор<ItemStack> (dtor 0xac480d8: begin +0xc0, end +0xc8, элементы stride 0x98, вызывают vt-dtor).
- **Inventory** (создаётся в Player ctor: operator_new(0x160), ctor 0xaaed370(this, player, 36, 0xff), vtable 0xe8a4d30):
  - слоты = vector<ItemStack>: **begin @ +0x140, end @ +0x148**;
  - **Container::getItem(int slot)** = RVA 0xaaef0dc: `(end-begin)/8*0x286bca1b <= slot ? &static_empty : begin + slot*0x98` (магия 0x286bca1b = деление на 0x98);
  - 36 слотов = hotbar 0–8 + main 9–35.
- **sizeof(ItemStack) = 0x98**: ctor 0xb9f7ba0 = `base ctor 0xb9f5040; vtable 0xe982d28; str x8,[x0],#0x80; init(this+0x80)` → 0x80 база + 0x18 хвост.
- ItemStack layout: vtable 0xe982d28, handle @ +0x08 (→ [handle] = Item*), **count u8 @ +0x22**
  (setCount 0xb9fc20c = `strb w1,[x0,#0x22]`, add 0xb9fc200, sub 0xb9f9664, empty-check 0xb9f45cc),
  sizeof 0x98; net-id payload tail +0x80. Поля +0x18/+0x20/+0x24 из старого разбора НЕ использовать как count.

## CONFIRMED — запрос (ItemStackRequest)
- Билдер: Guard 0xab04034, AddAction 0xab04094, Finish 0xab0405c; запрос 0x48 байт, requestId из DAT_0ed96d5c.
- Фабрики: makeTake 0xabb29a0 / makePlace 0xabb2934 / makeSwap 0xabb2a0c.
- Общий ctor экшена 0xab00834: typeId u8 +8, флаги +9/+10, amount +0xb, src-блок +0x10, dst-блок +0x38, объект 0x60 байт.
- Дескриптор слота 13 байт: {u8 containerId @+0, i32 netIdRaw @+4, i32 hasValue @+8, u8 slot @+0xc}; блок 0x28 байт (13 байт + netId-variant {type i32 @+0x20, val @+0x10/+0x18} = нули → вариант None, сервер сам заполнит netId).
- **Сериализация SlotInfo 0xabb25cc: `src.slot = srcIndex` — сырой индекс 0..35 (для cid 29 слоты 9..35, НЕ idx-9)**; offset 9 применяется только при чтении контейнера (InventoryContainerModel vt+0xb8: base=9 только для cid 0x1d).
- Десериализатор 0xaafce88: 0=Take, 1=Place, 2=Swap.
- vtable Swap-экшена 0xe882eb8 (сериал. +0x28 → 0xab009cc, десериал. +0x30 → 0xab00b54).
- containerId: **offhand = 34 (0x22)** (OffhandContainerModel ctor 0xab7c4c8, w1=0x22, 1 слот); **hotbar = 28**, **inventory = 29** (InventoryContainerModel ctor 0xabdabcc: 0x1c/9 слотов, 0x1d/27); armor = 6; combined = 12 (36). Совпадает с официальным enum Mojang ContainerEnumName.
- **Слот offhand = 1** (внешние реализации Pumpkin/Geyser: offhand — слот 1 hand-контейнера, Mainhand=0; 0x22 в запросе, slot=1).
- ContainerModel base ctor 0xabe2f38: (this, &desc{u8 cid,...}, w2=числоСлотов, w3, w4).
- UI-путь строит экшены из drag: 0xabb4c98, дескрипторы через FUN_0abd6214(event, 1/2/3).
- ItemStackNetManagerClient @ LocalPlayer+0x9e8 — существует всегда (создатель 0x653f4b0 из 0x670becc).
- Старый код мода: см. app/src/main/cpp/inbuiltmods/src/autototem/autototem.cpp (гипотезы, часть подтверждена выше, часть — нет).

## CONFIRMED — ответ сервера (ItemStackResponse)
- **handleItemStackResponse = 0xaaf877c**, `void(mgr, &vector<ItemStackResponse>)`, вызов из 0x66f84a8 (x1 = packet+0x30).
- Элемент stride 0x30: result u8 @ +0x00 (0 = OK), requestId u32 @ +0x10. Макс. элементов ограничиваем (64).
- Хук читает вектор ДО вызова orig (образец: tablist.cpp); в network-потоке только атомики (seq/result/requestId), лог — в tick-хуке.
- requestId: i32 @ [mgr+0x60]+8 после guard; отрицательный нечётный из DAT_0ed96d5c; 0 = сентинел «нет».
- addAction молча дропает неудачу → после вызова проверять вектор request+0x30 != +0x38 ДО finish.
- makeSwap 0xabb2a0c УДАЛЁН из дизайна: щит не трогаем, main-hand refill через Place (cid 28 slot=selected).

## CONFIRMED — «игрок сам в инвентаре» детект невозможен (REFUTED)
- OpenInventoryPacket / InventoryOpenPacket / PlayerInventoryPacket — 0 вхождений в бинарнике.
- ContainerOpenPacket/ContainerClosePacket — сервер→клиент, об экране игрока не говорят.
- Серверный _handleRequestData 0xaafb7b8 не проверяет открытый контейнер.
- → мод не пытается детектить экран; щит/предметы в offhand без срабатывания не трогаются.
- Конфликт требований задокументирован: прежнее «триггер только 0x41» отменено новым «idle: пустая offhand → поставить тотем».

## Тотем — идентификация
- Хэш имени `minecraft:totem_of_undying` = **0x4f6f857bc820ff04** (из static-init: movk-цепочка на 0xb9a3020..0xb9a3044, строка 0x25dddf8).
- Пул статических HashedString @ 0xecad000 (stride 0x28, запись тотема 0xecad0cc8), инициализация через 0xe0909bc(this, hash64, str), регистрация в __cxa_atexit. Это НЕ реестр предметов.
- TODO: offset хэша/имени внутри `Item` для сравнения ItemStack→тотем. Вариант-обход: сравнивать по id (short @ ItemStack+0x20), нужен численный id тотема — либо найти в регистрации, либо по Item* через реестр.

## CONFIRMED — offhand доступ и идентификация тотема (финал)
- **getOffhandSlot = 0xaf736fc(player)** — trampoline: `player+8 → 0xac41968 (резолв объекта из словаря) → obj->vt[0x40](1)` → **ItemStack const&**. Доказано использованием в `Player::setOffhandSlot` (0xac9c694: результат копируется ItemStack copy 0xb9f8378 и передаётся в ctor NetworkItemStackDescriptor 0xb9d10c0), в `Mob::consumeTotem` (0xac8b5d4), `Mob::getEquippedTotem` (0xac9e024).
- **setOffhandSlot = 0xaf736f4(player, ItemStack const&)** — `mov w2,#1; b 0xaf732e0` (установка слота руки 1).
- **`Player::setOffhandSlot` = 0xac9c694**: сначала `[player+0x9e8]` (ItemStackNetManagerClient!) vt+0x10 → bool (если true — ручная синхронизация пропускается); строит 2 дескриптора NetworkItemStackDescriptor (старый offhand + новый item), event на player+0x9a0, в конце вызывает 0xaf736f4. ВАЖНО: клиент сам шлёт слот-апдейт через менеджер при setOffhand.
- **`Mob::getEquippedTotem()` = 0xac9e024**: `offhand=getOffhand(); серия проверок; если isTotem(offhand) → вернуть offhand; иначе selected=0xac48f3c(playerInventory) — если isTotem(selected) → selected; иначе EMPTY (0xecb0518)`.
- **isTotem-примитив: 0xb9e2b60(stack, HashedString const*, bool)** — «стек — предмет с этим именем». TOTEM HashedString грузится из **[0xeb6d1a0]** (в runtime → &static HashedString @ 0xecadcc8: hash 0x4f6f857bc820ff04 = `minecraft:totem_of_undying`, init 0xb9a3020-0xb9a3044, строка 0x25dddf8). SHIELD HashedString — из [0xeb6ca68] → 0xecad610 (hash 0xa1cd604ea7d4cacf, init 0xb9a26b8-0xb9a26dc, строка 0x2569dd0 `minecraft:shield`) — так делает сам consumeTotem.
- **Статический пустой ItemStack = 0xecb0518** (RVA). Сравнение стеков: 0xba00838(a, b) (используется с EMPTY).
- Мелочь: [0xeb6bc08] → тоже 0xecb0518 (EMPTY) — используется в consumeTotem.
- ВНИМАНИЕ-ловушка: при чтении релокаций из arr[:,3] НЕ путать столбцы: r_offset, r_info (R_AARCH64_RELATIVE=0x403!), r_addend. 0x403 в выводе = info, НЕ addend.

## PlayerInventory +0x18 — закрыто как НЕДОКАЗАННОЕ
- Прямого доступа `player+0x580 → +0x18` в коде НЕ найдено (единственный кандидат 0xac9d668→add — ложный, add на стеке). offhand живёт в отдельном хранилище (доступ только через 0xaf736f4/0xaf736fc). Для мода это НЕ нужно — геттер/сеттер подтверждены.

## CONFIRMED — фантомный тотем в слоте-источнике (ghost slot) и его фикс
- Симптом: после авто-постановки тотема в offhand в слоте-источнике остаётся видимый «тотем»,
  который нельзя выбросить/передвинуть — сервер слот уже очистил, клиентское зеркало — нет.
- Корень: слот-инфы ItemStackResponse применяются ТОЛЬКО к container-моделям,
  зарегистрированным в контексте запроса (map @ mgr+0x38; beginRequest 0xaaf74dc ищет там
  по requestId через lookup 0xd68a32c). Пока экран инвентаря закрыт, моделей нет → апдейт
  слота-источника теряется. UI-путь (drag 0xabb4c98) берёт дескрипторы из event-реестра
  (0xaad6214 — поиск по вектору записей {тип, cid, netIdRaw, hasValue, slot, amount, ItemStack}),
  но это след открытого экрана, а не причина применения ответа.
- Фикс (клиентское зеркало): после OK — Inventory::setItem(srcIndex, EMPTY_ITEM).
  - vtable Inventory 0xe8a4d30: getItem = vt+0x40 (0xaaef0dc), **setItem = vt+0x68**;
    thunk **0xac7c368** (`ldr x8,[x0]; mov w3,wzr; ldr x4,[x8,#0x70]; br x4`) → реальный
    **0xac7c378** `(this, int slot, ItemStack const&, bool flags)`: проверка slot <
    getContainerSize() (vt+0xa8), listener @ this+0x158 (dispatch 0xaaf4244), запись
    вектора слотов (this+0x140, stride 0x98) в **0xaaeeb20**.
  - setItem подтверждён использованием в setSelectedStack 0xac48f68 (PlayerInventory:
    `ldr x8,[+0xb8]; ldr w1,[+0x10]; vt+0x68`).
  - **EMPTY_ITEM = 0xecb0518** — статический ItemStack (в файле нули, PROGBITS; сконструирован
    статической инициализацией; getItem 0xaaef0dc и getSelected 0xac48f3c возвращают его как
    «пусто»). vtable ItemStack = **0xe982d28** (его записывает copy-ctor 0xb9f8378; рантайм-
    проверка: [empty] == base+0xe982d28 и count u8 @+0x22 == 0).
- Мод: sendRequest запоминает {playerInv, inventory, srcIndex}; на OK в tick-хуке
  applyMirrorClear(): сверка идентичности playerInv/inventory, границы вектора, слот всё ещё
  зеркалит тотем (classifyStack) → только тогда g_setItem(inventory, slot, EMPTY_ITEM).

## CONFIRMED — «тотем ставится только при открытии инвентаря» и фикс зеркала назначения
- Симптом: тотем появляется в руке только после открытия инвентаря.
- Проверено: флаг отправки mgr+0x08 (vt+0x10 = 0xaaf3bb0 `ldrb [x0,#8]`) — параметр ctor'а
  0xaaf47a8→0xaaf3514, задаётся из байта [x19+0x568] (настройка сессии), рантайм-сеттеров
  нет; sendPending 0xaaf80dc при флаге 0 дропает очередь, при 1 — отправляет (vt+0x738).
  У пользователя флаг == 1 (запрос принимается при закрытом экране — это доказывает фантом
  из §8). Причина та же, что у фантома: слот-инфы ответа применяются только к моделям
  экрана (mgr+0x38), которых при закрытом экране нет → зеркало не узнаёт ни назначение, ни
  очистку источника; открытие инвентаря синхронизирует зеркало с сервером.
- Фикс v1 (коммит 8a05d02): после OK applyMirror() звал базовый Player::setOffhandSlot
  0xac9c694 + Inventory::setItem. **Тест в игре**: фантом исчез (логика дошла до очистки
  источника), но тотем в руке без открытия инвентаря НЕ появлялся.
- **Диагноз по бинарнику (без логов) — CONFIRMED**: 0xac9c694 пишет offhand-стек в
  PlayerInventory, но не рассылает событие экипировки → видимая модель руки не обновляется
  до пересинхронизации экраном. vtable-семейство setOffhandSlot — **слот 80 (0x280)**,
  найдено по релокациям + RTTI:
  - `0x654933c` = **LocalPlayer::setOffhandSlot** (vtable 0xe624fa8, entry
    `ff0303d1 fd7b09a9 fd430291 f6570aa9 f44f0ba9 56d03bd5 f40301aa c81640f9`): сравнить с
    текущим offhand (равен → выход) → 0xac9c694 → если стак непустой: `player vt+0x740`
    (PlayerEventCoordinator) → **sendPlayerItemEquipped 0xab5408c** (RTTI-лямбда $_51,
    vtable std::function 0xe8905c0) — это событие обновляет видимую руку; ровно путь игры
    при локальной экипировке через экран инвентаря.
  - `0x9504720` = тот же слот у ServerPlayer/SimulatedPlayer: 0xac9c694 + рассылка
    ActorEvent 0x77 клиентам (серверный путь, не наш).
- Фикс v2: мод зовёт **LocalPlayer::setOffhandSlot 0x654933c** (сигнатура та же
  `(player, ItemStack const&)`; проверка флага mgr+8 != 0 сохранена — обёртка внутри зовёт
  0xac9c694, чья ветка флага 1 = локальная запись без запроса). Hotbar-путь без изменений:
  Inventory::setItem 0xac7c368 с src-стеком.
  - условия: назначение только если оно ещё Empty (или уже Totem — не трогаем), при ином
    содержимом не трогаем ничего; источник чистится только если всё ещё тотем.
- Детали: EVIDENCE §9; чек-лист проверки в игре — EVIDENCE §10.

## Механизм видимой руки (разбор тика, дек 2026)
- LocalPlayer::tick 0x6540bf4: в начале (0x6540c50/0xc5c) два presence-гейта
  (0xc40b27c / 0xc3d2e94, хэш-lookup 0x48f5d1e7) — при неудаче выход на 0x65417bc,
  МИНУЯ весь блок обновления кэшей рук.
- Главную руку тик кэширует в Player+0xd08 (+0xda0 u32 slot), offhand — в **Player+0xc70**.
  Блок 0x65411d0..0x654129c: getOffhandSlot 0xaf736fc vs кэш+0xc70 через operator!=
  0xba007fc (0xba00838 = operator==); при отличии — ItemStack::operator= 0xb9dd710(кэш,
  инвентарный стак) и нотифай 0x8e9a3c4(out, 0xaf62f68(player), &stack, slot=1, 0,
  containerId=0x77) — строит локальный MobEquipmentPacket (vtable 0xe791c58).
- Вывод: первая рука рендерит из кэша +0xc70, НЕ из инвентаря (все 32 вызывателя
  getOffhandSlot читают инвентарь — среди них нет first-person пути руки). Без открытого
  экрана гейты не пропускают блок → кэш не обновляется → рука «оживает» только при
  открытии инвентаря. Это объясняет провал v1/v2: инвентарь писался, кэш — нет.
- Фикс v3: applyMirror (шаг 3, только dst=offhand) после записи инвентаря копирует свежий
  getOffhandSlot в self+0xc70 через 0xb9dd710 — точная репликация шага тика. Нотифай
  сознательно НЕ вызываем: современный ClientNetworkHandler игнорирует MobEquipmentPacket,
  sendPlayerItemEquipped (v2) визуально ничего не дал, а пакет серверу избыточен (сервер
  уже применил перенос). Главный кэш +0xd08 пока не трогаем (жалоб на фантом в главной
  руке нет; c await теста).

## v3 провален → настоящий триггер руки = событие [player+0x788] (дек 2026)
- Тест в игре: v3 НЕ обновил руку без открытия инвентаря → гипотеза «рука рендерит прямо
  из кэша» неполна. Пере-разбор 0x8e9a3c4 и хвоста тика:
  - 0x8e9a3c4 — НЕ MobEquipmentPacket-билдер, а **конструктор события «container
    changed»** (containerId 0x77 = offhand, w3=1 слот): внутри копия ItemStack во временный
    буфер (0xb9d10c0), реальный ctor 0x8e9a4d8 (двух-vtable объект: vtable1 0xe791c58 @+0,
    vtable2 0xe530e48 @+0x38, ctx @+0x30, копия стека @+0x50, containerId @+0x90,
    размер ~0x98), затем частичный dtor временной копии.
  - Тик 0x6541220..0x6541230: `x0=[player+0x788]; x0->vt[0x18](&event)` — **диспетчеризация
    события слушателю** (тот же паттерн в 0x653f278, 0x6542490, 0x6542578...). Именно
    слушатель обновляет рендер видимой руки.
  - После blr тик НЕ вызывает dtor события (0x6541234 сразу перезаписывает sp+0x48) —
    событие чистить не нужно.
  - ctx-геттер 0xaf62f68 (→ 0xaf62f88, хэш 0xfc0dbbb5 в [player+0x10]) в тике вызывается
    безусловно; при null у него внутри assert — у реального игрока всегда успешен (у нас
    дополнительный null-check перед вызовом).
- Вывод: v3 записал кэш, но не стрелял событием → слушатель (и рендер) не узнали об
  изменении. Это объясняет и то, что при открытии инвентаря всё чинилось (resync-путь
  InventoryContent сам вызывает player->vt+0x280 = LocalPlayer::setOffhandSlot... а при
  закрытом экране handle(InventoryContent) идёт через событие 0xba5b758 + vt+0x280).
- Фикс v5: applyMirror шаг 4 (после кэш-записи, только dst=offhand): реплицировать notify
  тика 1:1 — `ctx=0xaf62f68(self)`, `event=0x8e9a3c4(buf,ctx,fresh,1,0,0x77)`,
  `[player+0x788]->vt[0x18](&buf)`. Fail closed: listener/vtable/dispatch/ctx проверки;
  буфер 0x98 байт alignas(16); entry-валидация обеих новых функций. Детали: EVIDENCE §11.

## v5 провален → настоящий корень: drain очереди за экран-гейтами (дек 2026)
- Тест v5 в игре: рука по-прежнему обновляется только при открытии инвентаря → ответ
  сервера при закрытом экране НЕ приходил вообще. Проверили путь отправки:
  - finish 0xab0405c → 0xaaf76b8: current request [mgr+0x60] пу́шится в вектор очереди
    [mgr+0x68]. Отправляет очередь ТОЛЬКО sendPending 0xaaf80dc(mgr).
  - Вызывателей ровно два: 0x65416bc (тик, ЗА гейтами 0x6540c50/0xc5c; при закрытом
    экране тик выходит на 0x65417bc раньше) и 0x6542514 (vtable-слот 224 LocalPlayer
    0x65424ec, событийные вызовы). Регулярного дренирования при закрытом экране НЕТ.
  - Внутри sendPending: vt+0x10 = флаг mgr+8; при 0 очередь уничтожается, при 1 —
    отправляется. У пользователя флаг 1 (подтверждено ранее).
- Следствие: v1–v5 правили применение ответа, но ответа при закрытом экране не было.
  Ваниль не копит очередь при закрытом экране — баг виден только нашему моду.
- Фикс v6: sendRequest после успешного finish сам вызывает g_drain(mgr) (0xaaf80dc);
  + диагностика: t= таймстампы на всех шагах и heartbeat 1 Гц с состоянием экран-гейтов
  (0xc40b27c/0xc3d2e94, x0=player+8). EVIDENCE §12.

## v6 провален в игре → v7: открытие инвентаря самим модом (дек 2026)
- Тест v6 (a3b7d13, CI зелёный): «Не работает». Drain выполняется, но сервер при
  закрытом экране отклоняет запрос к InventoryContainer (baritone §26.60: 49/50 без
  экрана; решение — зеркало inventory-key: InteractPacket action 6, сервер сам открывает
  инвентарь клиента). Прямой вызов openInventory ClientInstance не подходит (там UI-логика
  клиентского экрана, не сетевой путь).
- Разобраны и подтверждены (EVIDENCE §14):
  - 0x5ef60ac(CI, w1) — inventory-key handler: CI vt[0x108] → LocalPlayer; CI vt[0x5c0]
    (0x5f1ca44, предикат «можно действовать»); 0xac90450(player) (экран закрыт, запроса
    нет); 0x684ddc0(CI)→0xac140f0; target = 0xaf63090(player) (транспорт) ?: player;
    id = 0xaf62f68(target); InteractPacket ctor 0x8e7d9d4(&pkt, 6, id, zeroVec3
    [base+0xeb68068]); отправка CI vt[0xa48]=0x5f2a594 (sender=[CI+0xd0]) → vt[0x18].
    w1 в нашем пути не используется (нужен только в транспортной ветке) → передаём 0.
    Entry 48 байт.
  - LocalPlayer vt[0x700] = 0x65424ec — close: g_drain([player+0x9e8]) →
    0xac9dc34(player, sp+0x18) (копия shared_ptr +0x568/+0x570) → model->vt[0x10]()
    (containerId [+0x50]) → ContainerClosePacket ctor 0x8ebcd84(&pkt, id, 0xf7, 0) →
    [player+0x788]->vt[0x18] → 0xac8bde8(player) (обнуляет +0x568/+0x570, нотифай UI
    [player+0x578]). Слот +0x700 подтверждён через RELA addrpoint 0xe624fa8. Entry 32 байта.
  - ContainerManagerModel: тип u8 @ +0x51 (геттер 0xabd8c2c, сеттер 0xabd8c34; ctor
    HudContainerManagerModel 0xabde8f8 задаёт 0x1f через vt[0x28]); containerId @ +0x50.
    Инвентарь игрока = тип 0x1f. Проверка «экран открыт» = [player+0x568] != 0.
  - CI = [player+0xc40] (подтверждено в 0x654261c); CI vt[0x108]=0x5f0f440,
    vt[0xa48]=0x5f2a594 — используются для рантайм-валидации CI.
- v7 в autototem.cpp: машина состояний в tickHook (Scan → Opening → ContainerWait →
  AwaitingResponse; таймаут kStepTimeoutMs=1000 на шаг; settle 3 тика; kGiveUpBackoffMs
  после ретраев). Открытие: g_openInventory(CI,0) с валидацией CI по двум слотам.
  Закрытие: только g_ownedManager (модель после НАШЕГО открытия), 0x65424ec.
  Пользовательский инвентарь — только перенос; чужой контейнер — ждём. При disable —
  свой экран закрывается. applyMirror сохранён как guarded-fallback (при открытом экране
  модель применяет ответ сама — зеркало увидит применённые слоты и выйдет). Все новые
  адреса проверяются entry-байтами до установки хуков; слот +0x700 дополнительно сверяется
  resolveVtableFunction. Логи t= на каждом шаге.

## v7 не сработал в игре → найден и исправлен баг валидации heap-объектов (дек 2026)
- Тест v7 (2d31206, CI зелёный): экран вообще не мелькает, а тотем не ставится ДАЖЕ при
  открытом пользователем инвентаре. Оба симптома — один баг: isReadable (dl_iterate_phdr
  по PT_LOAD загруженных библиотек) видит ТОЛЬКО библиотеки; heap-объекты он всегда
  «не находит». В v7 им проверяли: ClientInstance (validClientInstance) → открытие
  никогда не запускалось (нет мелькания); модель контейнера в Scan/Opening → путь
  «пользователь открыл инвентарь» всегда отбрасывался (тотем не ставится). Тот же баг
  был в listener-проверке applyMirror (v5) — нотифай руки никогда не стрелял.
- Фикс: heap-объект валидируется через его vtable (vtable лежит в библиотеке —
  isReadable для неё корректен): новый хелпер heapVtableOf(obj) = vptr(obj) с
  isReadable(vptr). validClientInstance — как раньше (2 слота CI); модель контейнера —
  новый validContainerModel: слоты vtable +0x10 → 0xabd8c1c (getContainerId) и
  +0x20 → 0xabd8c2c (getType); проверено дампом vtable Hud (0xe8954d0) И Chest
  (0xe52bfd0) — обе наследуют ContainerManagerModel, слоты не переопределены.
  Listener applyMirror — heapVtableOf вместо isReadable(listener).
- isReadable остался только для адресов внутри libminecraftpe.so (entry-байты,
  EMPTY_ITEM, хэши, vtable-указатели) — для этого он и писался.

## v7.1 в игре: экран открывается, модель не приходит → v8 (дек 2026)
- Тест v7.1 (cffdc9e, CI #92 зелёный): инвентарь открывается сам при появлении тотема,
  но тотем не переносится и экран не закрывается. Логов нет — диагноз статический.
- Причина (EVIDENCE §16): мод ждал HudContainerManagerModel (тип 0x1f) в
  [player+0x568]. Её там не бывает: ctor Hud 0xabde8f8 вызывается только из init игрока
  0xac823a0, модель постоянна в [player+0x790]; установщик +0x568 (0xac8bf1c /
  0xabfe054, 29 вызывателей) получает только чужие контейнеры. Opening таймаутился
  (1000 мс), failAttempt — а экран, открытый модом, никто не закрывал (баг дизайна).
- Второй вывод (EVIDENCE §17): флаг mgr+8 ставится один раз при создании менеджера
  (0x653f4b0 ← 0x670dedc, флаг мира) и больше не меняется — это не «экран открыт».
- v8: Opening = только settle kContainerSettleTicks (модель не ждём); ЛЮБАЯ модель в
  +0x568 = чужой экран → не трогаем, не закрываем; флаг g_weOpenedScreen (мод сам
  открыл экран) — закрывается только такой экран (0x65424ec работает и без модели:
  0xac8bde8 → 0xac9dc8c с нулевой моделью); таймаут/ошибка → свой экран закрывается
  (утечка устранена); «гейты тика == 1 и модели нет» → экран уже открыт (пользователь)
  → перенос без открытия/закрытия; после 2 таймаутов прямой отправки гейтам не верим.
- Непроверено в игре: закрывает ли 0x65424ec экран инвентаря БЕЗ модели (по дизасму —
  нотифай контроллеру уходит всегда); верна ли полярность гейтов для инвентаря.
- Тест v8 (2f33526): «вообще ничего не происходит» — ни экрана, ни тотема. Гипотеза
  (EVIDENCE §17): гейты вернули 1 при ЗАКРЫТОМ экране → мод всегда шёл в «прямую
  отправку» → сервер отвечал ERROR, но счётчик недоверия (g_directTimeouts)
  наращивался только по таймаутам → вечный цикл без открытия экрана и без видимого
  эффекта. Фикс v8.1: и ERROR, и таймаут прямой отправки наращивают счётчик;
  после 2 неудач гейтам не верим и открываем экран сами (путь v7.1 — доказан);
  в лог решения выведены значения гейтов (gates=%d%d failedDirect=%d/%d) — тест
  сразу покажет, лгут ли гейты.
- Тест v8.1 (ff3ba0a, CI success): «тотем сносится, инвентарь сразу открывается, но
  тотем в левую руку не ставится». Экран открылся → машина состояний дошла до
  отправки; перенос не прошёл. Разбор истории показал: последний РАБОЧИЙ перенос был
  в v5 (98dc232) — «тотем ставился в руку при открытии инвентаря». Механика v5:
  (1) sendRequest только СТАВИЛ запрос в очередь mgr+0x68; (2) очередь отправлял сам
  игровой тик — sendPending 0xaaf80dc на [player+0x9e8] вызывается из
  LocalPlayer::tick на 0x65416bc ЗА экран-гейтами (проверено байтами: ldr x0,[x19,
  #0x9e8]; bl 0xaaf80dc), т.е. при открытом экране — каждый тик, тем же тиком;
  (3) экран при этом оставался открытым, и тик сам обновлял кэш руки +0xc70 и
  стрелял render-нотифай — рука рисовалась.
  Отличия v6–v8.1 от рабочей механики: ручной g_drain сразу после finish (v6,
  вводился для закрытого экрана, где сервер отвергает) и мгновенное закрытие экрана
  после OK (v7+) — до того, как гейт-блок тика сам обновит руку.
- v9 (порт механики v5): ручной drain убран (только очередь; резервный ручной drain
  через 5 тиков — с логом «still queued after N ticks: drained manually», чтобы тест
  показал, drains ли тик сам); после OK экран держится ещё kCloseDelayTicks=3 тика
  (состояние «Transfer accepted; the tick is updating the hand»), закрытие — после.
- Тест v9 (636ce9e, CI success): «фантома нет, инвентарь открывается, тотем не
  ставится». Фантома нет = источник очищен = перенос на сервере ПРОШЁЛ (ответ OK).
  Значит, сломано последнее звено — видимая рука. В рабочей v5 руку обновляло ЗЕРКАЛО
  (шаги 3-4: кэш +0xc70 через operator= 0xb9dd710 + событие 0x8e9a3c4 через слушателя
  [player+0x788]) — валидировано тестом v5. Но applyMirror выходит ДО шагов 3-4 по
  ветке «источник уже не зеркалит тотем»: при открытом экране Hud-модель
  зарегистрирована в контексте запроса, ответ применяет сама игра (источник чист,
  фантома нет) — а кэш руки при этом не обновляет никто: гейт-блок тика для
  поднятого модом экрана, судя по всему, не выполняется (та же история, что в v8:
  гейты не отражают экран, открытый через key handler из тика).
- Фикс v9.1: обновление руки выделено в refreshVisibleHand(self) (кэш + нотифай;
  действует ТОЛЬКО когда в offhand уже лежит тотем — безопасно всегда) и вызывается
  (1) в раннем выходе applyMirror «источник уже не тотем» (2) на КАЖДОМ тике
  отсчёта закрытия — самозаживление руки независимо от того, кто записал offhand и
  выполнялся ли гейт-блок тика.
- Тест v9.1 (26d8fb1, CI success) + лог из внутриигровой LOG-панели: «тотем остался в
  инвентаре — переноса нет вообще»; РУЧНОЙ драг тотема в offhand на мод-открытом экране
  сработал. Разбор лога (EVIDENCE §18–§21):
  * наш запрос уходит (после ручного drain через 5 тиков: `still queued after 5 ticks:
    drained manually`), сервер отвечает `Response for request #-3: ERROR result=50` через
    ~50 мс; result=50 = FailedToValidateDstSlot: источник (cid 28 slot 1) валиден,
    отвергнут слот-назначение (cid 34 slot 1, offhand);
  * при нашем открытом экране гейты тика = 01 (тик не дренит очередь), при
    пользовательском = 11; после открытия модом в [player+0x568] висит модель с
    type=0xff (не Hud-тип 0x1f) → мод считает её чужой и ждёт; v9.2 логирует её
    vtable/cid;
  * разобраны: SlotInfo/Place-action/ctor 0xab00834, фабрики Place/Take/Swap
    (0xabb2934/0xabb29a0/0xabb2a0c), ванильный билдер 0xabaac54, модель слотов
    0xabb25cc, Offhand/Inventory-модели (offhand vt+0xb8 = 1, cid 0x22), база
    ContainerManagerModel 0xabe2f38 (+0x51 не пишет), справочник PocketMine
    (Take/Place = transferItems, ошибки 49/50).
- v9.2 (калибровка, без изменения логики переноса): (1) кольцо ВСЕХ ответов сервера в
  response-хуке (requestId+result) + сырые 0x30 байт нашей записи; (2) fail-closed хуки
  трёх фабрик действий с логом входа (amount, src/dst SlotInfo) и собранного действия
  (type/hasSrc/hasDst/amount + обе SlotInfo), свои вызовы помечаются own=1; (3) полный
  дамп src/dst SlotInfo и входных net-id в строке «Request #N Place»; (4) в логах модели
  контейнера vtable=base+0x..., cid и type. Цель: снять ванильный ручной драг
  (LOG → «Тотем» → «Копировать») и сравнить с нашим Place.
- Тест v9.2 (555ee77, CI success) + лог из LOG-панели (разбор — EVIDENCE §22):
  * Корень result=50 найден: наш Place уходил БЕЗ открытого экрана (ветка «screen is
    already open without a container model»; гейты 11 и без экрана, и с экраном → они не
    индикатор). Ванильный драг при открытом экране: ТОТ ЖЕ один Place (cid 28 slot 0 →
    cid 34 slot 1, amount=1, type=1 hasSrc=1 hasDst=1, rawId/hasVal/var=0) → result=0.
    Схема запроса верна, нужен только открытый экран.
  * При открытии модом через InteractPacket action 6 через ~70 мс в [player+0x568]
    появляется CraftingContainerManagerModel (vptr base+0xe895350, vtable 0xe895340),
    type=0xff, cid динамический (0x03, 0x04…). Раньше мод считал её чужой и ждал.
  * v9.3: модель инвентаря распознаётся (validContainerModel + vtable 0xe895350 + type
    0xff); прямой путь без открытия и g_directTimeouts/kMaxDirectTimeouts удалены; свой
    экран открывается InteractPacket action 6 → Opening ждёт модель (до 1000 мс) →
    ContainerWait (settle 3 тика) → Place через очередь → ответ 0 → applyMirror → 3 тика
    руки → закрыть (только если открыл мод). Пользовательский инвентарь используется без
    открытия/закрытия; чужая модель — ждём, ничего не шлём.
- Тест v9.3 (4146223, CI success): ПОДТВЕРЖДЕНО ПОЛЬЗОВАТЕЛЕМ — мод сам открывает
  инвентарь, тотем ставится в левую руку, экран закрывается. Перенос работает.
- v9.4 (скрытие мелькания экрана; разбор — EVIDENCE §23):
  * Установщик модели 0xac8bf1c СНАЧАЛА ставит модель в [player+0x568], только потом
    показывает экран: 0xac9dc8c([player+0x578], &пара), где [x1] = модель (у закрытия
    0xac8bde8 модель уже обнулена → [x1]=0 → «спрятать»). Вызывающих у 0xac9dc8c ровно
    два: открытие и закрытие.
  * ContainerClosePacket шлёт close 0x65424ec сам (ctor 0x8ebcd84, vtable 0xe795100 →
    [player+0x788]->vt[0x18]) независимо от UI (в v9.2 cid вырос 0x03→0x04 между
    срабатываниями — контейнер закрывался на сервере). Подавление raise не меняет пакеты.
  * Реализация: хук showScreenHook на 0xac9dc8c; g_suppressInventoryUi взводится перед
    g_openInventory и гаснет в хуке при первом проглоченном raise ИНВЕНТАРНОЙ модели
    (только isInventoryModel), на выходах Opening (модель/таймаут/чужая), в
    resetTransientState и в disable-сбросе; null-модель (закрытие) и чужие модели
    проходят насквозь. Лог «container screen raise suppressed», в open-логе «screen
    hidden». Ожидание: экран не мелькает, сервер не видит разницы.

## Статус
- [x] Триггер, дескрипторы, containerId, слоты, билдер запроса — CONFIRMED
- [x] getOffhand/setOffhand/isTotem/getEquippedTotem — CONFIRMED
- [x] count u8 @ +0x22; SlotInfo slot = raw index; ответы сервера 0xaaf877c — CONFIRMED
- [x] NOTES.md / EVIDENCE.md / STATE.md обновлены
- [x] autototem_core.h (чистая логика, 21 тест в tests/autototem_core_test.cpp)
- [x] autototem.cpp переписан (хуки tick/actorEvent/response, state machine, ретраи, логи)
- [x] android.yml: шаг native core tests (g++, все tests/*_test.cpp)
- [x] Фантомный тотем: корень найден (модели применяют ответ только при открытом экране),
      фикс Inventory::setItem(+0x68 thunk 0xac7c368) + EMPTY_ITEM 0xecb0518 — написан
- [x] «Тотем только при открытии инвентаря»: корень — тот же (зеркало не узнаёт назначение),
      фикс зеркала назначения — v1 (базовый Player::setOffhandSlot 0xac9c694) не обновлял
      руку (нет события экипировки); v2 — LocalPlayer::setOffhandSlot 0x654933c (слот 80:
      0xac9c694 + sendPlayerItemEquipped 0xab5408c) — в игре НЕ обновил руку; v3 — найден
      настоящий механизм: первая рука обновляется событием через [player+0x788]->vt+0x18
      (ctor 0x8e9a3c4, containerId 0x77), а не записью кэша; v3 (запись кэша без события) —
      провален в игре; v5 — копия кэша (как v3) + нотифай тика 1:1 — написан
- [ ] CI зелёный? (проверяет пользователь)
- [x] v9.2 протестирован в игре: лог разобран (EVIDENCE §22) — Place без открытого экрана
      отвергается (50), с открытым экраном ваниль получает 0; модель инвентаря опознана
- [x] v9.3 протестирован в игре: ПОДТВЕРЖДЕНО ПОЛЬЗОВАТЕЛЕМ — мод сам открывает инвентарь,
      тотем ставится в левую руку, экран закрывается. Перенос работает (4146223, CI success).
- [ ] Дополнительные сценарии v9.3/v9.4: повторные срабатывания подряд; пользовательский
      инвентарь, открытый вручную (мод не закрывает); чужой сундук (мод ждёт, не шлёт)
- [x] v9.4 протестирован в игре: подавление сработало (обе попытки — `container screen
      raise suppressed`, Place result=0, тотем в руке, close), но экран МЕЛЬКАЕТ —
      вывод §23 опровергнут: 0xac9dc8c — нотифай слушателям, не показ (EVIDENCE §24)
- [x] Найден настоящий источник экрана (EVIDENCE §24): ContainerOpenPacket-обработчик —
      лямбда 0x6751a7c главного потока; инвентарная ветка type 0xff → CI vt[0x638] →
      CraftingScreenController (ctor 0x5924ba0), модель создаётся ВНУТРИ его ctor —
      модель без экрана не получить. Протокол: windowId в Place не участвует, close без
      модели не шлётся (нужен свой: ctor 0x8ebcd84 + [player+0x788]->vt[0x18])
- [x] v9.5 написан (полностью скрытое открытие): хук 0x6751a7c проглатывает инвентарное
      событие (one-shot, только type 0xff + accept), сигнал готовности — g_serverOpenSeq
      вместо модели, скрытый close собственным пакетом, липкий откат на видимый путь
      при ERROR от сервера; [ ] протестировать в игре: экран не мелькает вообще, тотем
      в руке, свой ручной инвентарь и чужой сундук открываются как обычно
- [ ] Автокликер (ветка `autoclicker`)

## Правила проекта
- Всё «CONFIRMED» = адрес + дизасм/декомпиляция + объяснение. Кандидаты из старого кода — гипотезы.
- Не писать «работает», пока пользователь не подтвердил в игре.
- APK из CI не скачивать; сборка через GitHub Actions Android CI.
- Ответы по-русски.
- Этапы из промта: 1) AutoTotem (все 9 случаев), 2) CI, 3) автокликер (ветка autoclicker от autototem-rebuild).
