# REPORT — аудит и исправление AutoTotem (Minecraft 1.21.80, libminecraftpe.so)

Ветка: `autototem-audit` (от `fd030bd`).
Обозначения: **ПОДТВЕРЖДЕНО** = RVA + инструкции + объяснение; **ГИПОТЕЗА**; **НЕ ДОКАЗАНО**.
Ghidra VA = ELF RVA + `0x100000`; ниже все адреса — ELF RVA. Полный журнал — в `FINDINGS.md`.

## 1. Причина

### E. Хук стоял не на той функции — ПОДТВЕРЖДЕНО, исправлено (главная причина, шаг 9)

Мод хукал слот 224 (`0x700/8`, RVA `0x65424ec`) vtable `LocalPlayer` и считал его тиком.
Дизассемблер показал, что это переопределение
`LocalPlayer::setContainerManagerModel(std::shared_ptr<ContainerManagerModel>)`:
`0x65424ec` вызывает базовый `Player::setContainerManagerModel 0xac8bde8` (в `0x6542598`),
копирует `shared_ptr` `[x19+0x568]` через `0xac9dc34`, уведомляет `[x19+0x788]`
(vtable+0x18); в `0xac8bde8` лежат строки `'Player.cpp'`,
`'mContainerManagerSubscribers'`, `'void Player::setContainerManagerModel(...)'`.
В обычной игре этот сеттер не вызывается каждый тик, поэтому после фиксов A/B `trySwapTotem`
перестал запускаться и лог-панель была пуста. Почему раньше в логе была строка A: сеттер
контейнера всё же вызывается при входе в мир/смене UI — тогда старый хук один раз срабатывал и
из-за бага A писал `"No totem of undying found in inventory"`.

Настоящий тик — слот 25 (`0xc8/8`), RVA `0x6540bf4` (размер `0xd50`):
- пролог: `str d8,[sp,#-0x70]!; stp x29,x30,[sp,#0x10]; add x29,sp,#0x10; stp x28,x27,[sp,#0x20];
  stp x26,x25,[sp,#0x30]; stp x24,x23,[sp,#0x40]; stp x22,x21,[sp,#0x50]; stp x20,x19,[sp,#0x60];
  sub sp,sp,#0x270; mrs x25,tpidr_el0; mov x19,x0; ldr x8,[x25,#0x28]; stur x8,[x29,#-0x20];
  ldrb w8,[x0,#0xdc8]` (48-байтный префикс встречается в бинарнике 1 раз);
- цепочка базовых вызовов: `0x6540bf4` → `0x6540cb4: bl 0xac87ffc` (Player slot 25) →
  `0xac8824c: bl 0xaecaf60` (Mob slot 25) → `0xaecafa4: bl 0xaf68c60` (Actor slot 25);
- дренаж очереди запросов: `0x65416b8: ldr x0,[x19,#0x9e8]; 0x65416bc: bl 0xaaf80dc`
  (`ItemStackNetManagerClient::sendPending`);
- `x1` не используется как аргумент (первая запись в `x1` — `0x6540c90: mov x1,x0`), сигнатура
  только `this`;
- ранние выходы `0x6540c54`/`0x6540c60` → `0x65417bc` (эпилог) минуют `sendPending`; наш хук
  вызывается на входе тика, вызывает оригинал и затем `trySwapTotem`.

Исправление в `autototem.cpp`: `kLocalPlayerTickVtableSlot = 0xc8 / sizeof(void*)` (= 25),
`kLocalPlayerTickRva = 0x6540bf4`, новый 48-байтный `kTickEntry`, обновлены комментарии.
Остальные требования (fail closed, CAS, helpers до хука, оригинал всегда и один раз, 500 мс,
finish на каждом пути, логи по смене состояния) сохранены.

### A. Тотем не распознавался — ПОДТВЕРЖДЕНО, исправлено

`readStdString` в `autototem.cpp` читал long-строку libc++ `std::string` наоборот: считал,
что по `+8` лежит указатель на данные, а по `+16` — длина. На самом деле в libc++ наоборот:
`+8` — размер, `+16` — указатель.

Доказательство (`0x5397fac` / `0xe0907f4`, разбор `std::string`):

```
ldp  x10, x9, [x1, #8]     ; x10 = [str+8] = size, x9 = [str+16] = data ptr
ldrb w8, [x1]              ; первый байт: бит 0 = признак long
tst  w8, #1
lsr  x8, w8, #1            ; short: size = first >> 1
csinc x1, x9, x1, ne       ; long: data = x9, short: data = str+1
csel x2, x8, x10, eq       ; long: size = x10, short: size = x8
```

Мод же брал `ptr = [str+8]` (это размер, т.е. `0x17`) и `len = [str+16]` (это адрес в куче,
огромное число) → `len >= cap` → `readStdString` всегда false → `isTotemItem` всегда false →
`"No totem of undying found in inventory"` даже при тотеме в инвентаре. Это ровно строка A из
лога пользователя.

Исправление: `len = load<size_t>(str, 8)`, `ptr = load<const void*>(str, 16)`, комментарий
обновлён.

### B. Флаг менеджера читался как 8 байт — ПОДТВЕРЖДЕНО как ошибка кода, исправлено

Проверка была `load<uintptr_t>(mgr, 8) == 0`, т.е. читались байты `+8..+15`. Но `mgr+9` — это
всегда `1` (признак клиента), он задаётся в конструкторе `0xaaf3514`:
`strb w3,[x0,#8]; strb w2,[x0,#9]`, и `0xaaf47a8` вызывает его с `w2 = 1`.

Настоящий флаг отправки — один байт `+8`: виртуальный `0xaaf3bb0` (vtable+0x10):
`ldrb w0,[x0,#8]; ret`. Его же проверяет `sendPending 0xaaf80dc`:
`ldr x8,[x0]; ldr x8,[x8,#0x10]; blr x8; tbz w0,#0,...`, и при нуле очередь молча
удаляется (`0xaaf8190: str xzr,[x19,#0x68]`), пакет не уходит.

Из-за 8-байтового чтения проверка `!= 0` проходила всегда (за счёт `+9 = 1`) и не защищала от
`+8 == 0`.

Исправление: `load<uint8_t>(mgr, 8) == 0`; при срабатывании — лог
`"ItemStackNetManagerClient cannot send requests (flag +8 is off)"`.

Вклад B в исходный симптом — **ГИПОТЕЗА**: реально ли `+8 == 0` в игровом процессе, логом не
подтверждено; после исправления это будет видно в логе.

### C. Сервер отклоняет запрос — НЕ НАЙДЕНО как причина

Сверка с эталоном (`0xabaac54`) показала, что мод формирует ровно тот же
`ItemStackRequestActionSwap` и через те же функции: `0xab04034` (guard/begin), `0xabb2a0c`
(factory swap), `0xab04094` (addRequestAction → `0xaaf82a4`), `0xab0405c` (finish →
`0xaaf76b8` → `0xaaf77c4`, очередь `[mgr+0x68]`). `ContainerId` (hotbar 28 / inventory 29 /
offhand 34, слот 1), `SlotInfo`, payload `stack+0x80` (`0xaaf23c8`, `0xb9fa624`) совпадают с
ванильными. Расхождений, объясняющих отказ, не найдено. Если после фикса A+B в логе будет
`"Sent swap request"`, а тотем не перенесётся — это признак C (сервер/состояние), и это будет
видно по логу.

### D. Сервер принял, клиент не обновился — признано маловероятной причиной

- **ПОДТВЕРЖДЕНО**: принятый ответ обрабатывается `0xaaf877c` → `0xaaf9288` → `0xaac25a4`,
  который вызывает виртуальный `setItem` (vtable+0x68) **backing-контейнера**
  `[SparseContainerClient+0x150]` (`0xaac26c0: ldr x0,[x22,#0x150]; mov w1,w20; mov x2,x19;
  ldr x8,[x0]; ldr x8,[x8,#0x68]; blr x8`), с проверкой `slot < size()`.
- **ПОДТВЕРЖДЕНО**: обёртки игрока создаются в `0xaaf482c` (вызов из `0xaaf71c4`, vtable+0x58):
  id 1 — backing `Inventory*` (`0xac9a8b4: ldr x0,[x0,#0x580]; b 0xac49110`; `0xac49110:
  ldr x0,[x0,#0xb8]; ret`), id 2 и id 3 — через `0xac41868(Player+8)` (`[рез+8]` / `[рез]`),
  id 4 — `[Player+0x848]`.
- **НЕ ДОКАЗАНО**: какая из обёрток id 1..4 соответствует wire-`ContainerId 34` (offhand) и что
  её backing `setItem` пишет именно `PlayerInventory+0x18`; типы backing'ов id 2/3/4 не
  установлены.
- Локального предсказания (`0xabb2730`) мод не делает; оно меняет клиентскую модель/колбэки UI,
  а не `PlayerInventory`/`Inventory` (реальный инвентарь меняет ответ сервера). Отсутствие
  предсказания не мешает приёму и применению ответа — только визуально инвентарь обновится
  после RTT.

Код мода в пути запроса не отличается от ванильного UI-swap: те же функции, те же данные,
привязку запроса к контейнерам выполняет сам менеджер игры. Поэтому D не является дефектом мода;
остаточная неопределённость — только в нашем понимании внутреннего маппинга контейнеров.

## 2. Ключевые доказательства (RVA + инструкции)

| Что | RVA | Инструкции / факт |
|---|---|---|
| `LocalPlayer::tick` (vtable slot 25 = `0xc8/8`) | `0x6540bf4` | пролог `str d8,[sp,#-0x70]! ...`; 48-байтный префикс сверяется при установке (уникален); `0x65416b8: ldr x0,[x19,#0x9e8]; 0x65416bc: bl 0xaaf80dc`; цепочка `0xac87ffc` → `0xaecaf60` → `0xaf68c60` |
| Слот 224 = `setContainerManagerModel` (не тик) | `0x65424ec` | вызывает базовый `0xac8bde8` в `0x6542598`, копирует `shared_ptr [x19+0x568]`, уведомляет `[x19+0x788]`; строки `Player.cpp`/`mContainerManagerSubscribers` |
| `PlayerInventory` / offhand / `Inventory` | `[self+0x580]`, `+0x18`, `+0xb8` | ctor `0xac48080`: `add x0,x20,#0x18; bl 0xb9f7ba0`, `[x20+0xb8]=Inventory*`; dtor `0xac480d8`; `0xac82340`/`0xac82360`; `Inventory+0x140` — вектор `ItemStack` stride `0x98` (`0xaaef0dc`: `mov w9,#0x98; umaddl x0,w1,w9,x8`) |
| `Item` имя | `Item+0xb0` | `Item+0xa8` HashedString, `std::string` по `+0xb0`; строка `"minecraft:totem_of_undying"` в `.rodata` `0x25dddf8` |
| libc++ `std::string` | `0x5397fac` / `0xe0907f4` | `ldp x10,x9,[x1,#8]; ldrb w8,[x1]; tst w8,#1; ...` (см. A) |
| Флаг `mgr+8`, `mgr+9` | `0xaaf3514`, `0xaaf3bb0`, `0xaaf80dc` | `strb w3,[x0,#8]; strb w2,[x0,#9]`; `ldrb w0,[x0,#8]; ret`; `sendPending` при 0 удаляет очередь |
| Builder/очередь | `0xaaf73d4`, `0xaaf74dc`, `0xaaf76b8`, `0xaaf77c4` | guard active = `[mgr+0x60]==0`; builder 0x48 байт, vtable `0xe882ab0`; очередь `[mgr+0x68]` (0x18 байт при создании) |
| Guard мода | `0xab04034` | `str x1,[x0]; ldr x8,[x1,#0x60]; cmp x8,#0; cset w9,eq; strb w9,[x0,#8]; cbz x8,...; ... b 0xaaf74dc` — совпадает с `0xaaf73d4`/`0xaaf73f0` |
| finish | `0xab0405c` | `ldrb w8,[x0,#8]; cbz w8,...; ldr x0,[x19]; bl 0xaaf76b8; ...` |
| addRequestAction | `0xab04094` → `0xaaf82a4` | `0xaaf40a0(mgr, action)` проверка; действие добавляется в builder `[mgr+0x60]+0x38` |
| swap factory | `0xabb2a0c` → `0xab01620` | `mov w0,#0x60; bl 0xe41f750; ... bl 0xab01620` |
| `SlotInfo` (0x28) | `0xabb25cc`, `0xab00834` | `+0` containerId, `+4` rawId, `+8` hasValue, `+0xc` slot, `+0x10..+0x23` payload, `+0x20` variant |
| ContainerId | `0x5308928`, `0xabe7f60`, `0xab7c698`, `0xabd985c` | hotbar 28 offset 0; inventory 29 offset 9 (`0xaaef0d4`); offhand 34, слот 1 |
| Ответ сервера | `0xaaf877c` → `0xaaf9288` → `0xaac25a4` | `setItem` backing-контейнера `[+0x150]` (см. D) |

## 3. Изменения

`app/src/main/cpp/inbuiltmods/src/autototem/autototem.cpp`:

1. **A**: `readStdString` — long-строка: `len = [str+8]`, `ptr = [str+16]`; короткая форма без
   изменений; лимит `cap` сохранён.
2. **B**: проверка флага — `load<uint8_t>(mgr, 8) == 0` вместо `load<uintptr_t>`.
3. **Диагностика**: каждый `return` в `trySwapTotem` пишет причину один раз при смене состояния
   (тег `LeviAutoTotem`), коды 0..12:
   - 0 `No totem of undying found in inventory`
   - 1 `Waiting for the previous request to be sent`
   - 2 `Offhand already holds a totem`
   - 3 `Failed to allocate swap action`
   - 4 `Sent swap request: totem from index <i> (container <c>, slot <s>) -> offhand`
   - 5 `ItemStackNetManagerClient cannot send requests (flag +8 is off)`
   - 6 `No ItemStackNetManagerClient yet`
   - 7 `A request is already open`
   - 8 `Cooldown between requests`
   - 9 `Player inventory is not available yet`
   - 10 `Inventory container is not available yet`
   - 11 `Inventory vector is empty or invalid` / `Inventory vector is larger than 36 stacks`
   - 12 `Request guard was not activated`
4. **E (шаг 9)**: точка хука — слот 25 (`0xc8/8`), RVA `0x6540bf4`, новый 48-байтный
   `kTickEntry`; комментарии про тик и `sendPending` исправлены (раньше ошибочно указывали
   слот 224 / `0x65424ec`).
5. Комментарии в шапке и у SlotInfo приведены к проверенным фактам.
6. Не менялись: порядок «оригинал тика первым и один раз», одна установка (мьютекс + CAS
   `g_installAttempted`), байт-верификация RVAs до хука (fail closed), отсутствие JNI/аллокаций/
   сканов в тике, один запрос за раз, кулдаун 500 мс, `finish` на каждом пути ошибки,
   отсутствие хранения игровых указателей между тиками.

`docs/autototem_audit/*`: `PROMPT.md`, `PLAN.md`, `FINDINGS.md`, `STATE.md`, `REPORT.md`.

Java-обёртка `AutoTotemMod.java` не менялась: включение — пункт меню → `setEnabled(true)` →
`nativeInit()` (профиль только 1.21.80) → `nativeSetEnabled(true)`.

### Встроенная logcat-панель (диагностика на устройстве)

- `app/src/main/java/org/levimc/launcher/core/minecraft/LogPanel.java` — файл пользователя
  (кнопка `LOG` поверх игры, собственный logcat приложения без ПК и root).
- `MinecraftActivity.kt`: `LogPanel.show(this)` в `onResume()` (если activity не завершается),
  `LogPanel.hide()` в `onPause()` и `onDestroy()`.
- Кнопка `LOG` появляется поверх игры (слева сверху, перетаскивается). Тап открывает панель:
  фильтр `Тотем` (по умолчанию: строки с `AutoTotem`, `FATAL EXCEPTION`, `Fatal signal`,
  `AndroidRuntime`) / `Всё`, кнопки `Копировать`, `Очистить`, `Закрыть`. Поток читает
  `logcat -v threadtime`; буфер 600 строк (фильтр «Тотем» — 300), обновление раз в секунду.
- Права в манифесте не добавлялись: читается logcat своего приложения (как в существующем
  `LogcatOverlay`).

## 4. Что не доказано

- Вклад B в исходный симптом (`mgr+8 == 0` в реальной игре) — не подтверждён логом.
- Не проверено на устройстве, что закрытый GlossHook (`libGlossHook.a`) корректно релоцирует
  пролог `0x6540bf4` с pre-index инструкцией `str d8,[sp,#-0x70]!` (стандартное сохранение
  callee-saved FP-регистра). При отказе `pl::memory::hook` вернёт ошибку, в логе будет
  `Failed to install LocalPlayer::tick hook...`.
- Ранние выходы тика `0x6540c54`/`0x6540c60` → `0x65417bc` минуют `sendPending`; если запрос уже
  в очереди `[mgr+0x68]`, мод ждёт следующего полного тика (проверка `+0x68 == 0`) — безопасно.
- `Item+0xb0` как std::string имени подтверждён косвенно: прямой xref строки
  `"minecraft:totem_of_undying"` ведёт в статическую таблицу HashedString (`0xb99cf88`), а не в
  конструктор Item; `HashedString` = hash + `std::string`.
- Соответствие wire-`ContainerId 34` (offhand) обёртке id 1..4 в `handleItemStackResponse` и
  запись принятого ответа именно в `PlayerInventory+0x18` — не доказано (см. D); сам факт
  вызова `setItem` в backing-контейнер и backing id 1 = `Inventory*` — доказаны.
- Приём запроса конкретным сервером (C) не проверялся.
- Пока ответ сервера не пришёл, после 500 мс кулдауна мод может повторить тот же swap
  (исходный слот ещё не изменился) — это поведение следует из требований «один запрос за раз,
  кулдаун 500 мс»; после принятого ответа в offhand уже тотем → состояние 2, отправка стоп.

## 5. Как проверить (тест пользователя)

Сборка: APK из зелёного GitHub Actions (`Android CI`) для ветки `autototem-audit`.

1. Зайти в мир (один игрок или сервер), включить AutoTotem в меню модов.
2. Логи: в игре нажать плавающую кнопку `LOG` (слева сверху), фильтр `Тотем` (или `Всё`) →
   `Копировать` и прислать скопированный текст (тег `LeviAutoTotem`). На устройстве без ПК;
   при желании — обычный `adb logcat -s LeviAutoTotem`.
3. `/give @s totem_of_undying 3` — тотем должен сам перейти в offhand (слот щита).
4. `/damage @s 100 entity_attack` — после срабатывания тотема следующий тотем должен снова
   встать в offhand.
5. Перезайти в мир и убедиться, что тотем остаётся в offhand.
6. Повторить с тотемом в хотбаре и отдельно с тотемом в основном инвентаре (не в хотбаре).
7. Затем проверить на сервере (не одиночная игра).

Как читать лог:

- нет `AutoTotem hooked LocalPlayer::tick` → установка/версия (в логе будет `Failed to resolve…`,
  `did not match…`, `was already attempted…` или предупреждение Java о неподдерживаемой версии);
- панель пуста при включённом в мире AutoTotem → либо хук не установился (смотреть фильтр `Всё`
  и обычный logcat), либо logcat не читается на устройстве; при установленном хуке на тике мод
  обязан хотя бы раз написать одно из состояний (0, 2, 4, 5, 6, 7, 8, 9, 10, 11, 12);
- `No totem of undying found in inventory` при тотеме в инвентаре → A (не должно встречаться);
- после `hooked` тишина или `flag +8 is off` → B;
- `Sent swap request: …` есть, а тотем не переносится → C (сервер/состояние);
- сервер перенёс, а видно только после перезахода → D;
- `Offhand already holds a totem` в начале — тотем уже в offhand, всё в порядке.

## 6. Сборка

- Ветка `autototem-audit`, коммиты после `fd030bd` (шаг 9 — `523e632`: исправление точки хука).
- Проверка: GitHub Actions `Android CI` на push ветки: `523e632` — success (run 50973402006,
  https://github.com/galko121228-design/NobiamOS/actions/runs/50973402006).
