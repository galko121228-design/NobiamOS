# AutoTotem (Minecraft 1.21.80, NobiamOS)

## Что делает модуль

Автоматически перекладывает тотем бессмертия в offhand, если в offhand нет тотема
(пусто или после срабатывания). Модуль не меняет инвентарь напрямую: он отправляет
штатный `ItemStackRequestActionSwap` через клиентский `ItemStackNetManagerClient` —
тем же рецептом, которым пользуется ванильный UI-обработчик `0xabaac54`.

## Включение в меню

- `ModIds.AUTO_TOTEM = "auto_totem"`.
- Пункт меню в `InbuiltModuleProvider` (без overlay-кнопки и без overlay-конфигов,
  как `FULLBRIGHT`/`FPS_UNLOCK`).
- `MinecraftVersionCompatibility.hasAutoTotemProfile()` — строго 1.21.80 (build <= 99),
  иначе fail closed.
- `AutoTotemMod.java` (по образцу `FullbrightMod`): `setEnabled(true)` ставит хук в
  `NativeInitWorker` с ретраями, `nativeSetEnabled(enabled && initialized)`.
- `InbuiltOverlayManager`: `modActiveStates` + `restorePersistedInbuiltModState`,
  `handleModToggle` → `MinecraftActivity.applyAutoTotemPreference()`.
- `MinecraftActivity.kt`: `applyAutoTotemPreference()` в `refreshModMenu()`,
  `AutoTotemMod.setEnabled(false)` в `stopInbuiltModServices()` и `onPause()`.

## Нативный хук (1.21.80)

Единственный хук — тик `LocalPlayer`:

- `LocalPlayer` primary vtable, слот `0x700/8 = 224`, RVA `0x65424ec`.
- Проверяются executable-адрес и 48-байтовый префикс (`sub sp,sp,#0x80; ...;
  ldr x0,[x0,#0x9e8]; bl #0xaaf80dc; add x8,sp,#0x18`).
- Хук ставится максимум один раз (CAS `g_installAttempted`); при несовпадении
  профиля установка отменяется (fail closed).
- Детур сначала вызывает оригинал (он сам вызывает `0xaaf80dc` — отправку очереди),
  затем при `g_enabled` выполняет логику AutoTotem. JNI/аллокаций/логов в горячем
  пути нет.

### Логика на игровом потоке

1. `mgr = *(LocalPlayer + 0x9e8)` (`ItemStackNetManagerClient`).
2. Пропуск, если `mgr == 0`, `*(mgr + 8) == 0`, `*(mgr + 0x60) != 0` (открытый запрос),
   `*(mgr + 0x68) != 0` (неотправленная очередь).
3. `playerInv = *(LocalPlayer + 0x580)`; offhand-стек = `playerInv + 0x18`.
   Если в offhand уже тотем — ничего не делаем.
4. `inventory = *(playerInv + 0xb8)`; `std::vector<ItemStack>` в
   `Inventory + 0x140` (begin/end, stride `0x98`, до 36 слотов).
5. Проверка предмета: `stack+8` → handle → `[handle]` = `Item*`;
   `Item + 0xa8` — `HashedString` полного имени (`u64 hash` в `+0xa8`,
   `std::string` в `+0xb0`); сравниваем с `"minecraft:totem_of_undying"`
   (и на всякий случай с `"totem_of_undying"`). Перед чтением проверяется, что
   vtable-указатель `Item*` лежит в читаемом сегменте модуля.
6. Слоты: индекс 0..8 — hotbar (`containerId 28 = 0x1c`, `slot = idx`);
   индекс 9..35 — inventory (`containerId 29 = 0x1d`, `slot = idx`).
7. `SlotInfo` (0x28 байт) собираются вручную:
   `+0x00 containerId u8`, `+0x04 rawId i32`, `+0x08 hasValue u8`,
   `+0x0c slot u8`, `+0x10..+0x1f` payload net-id, `+0x20 variant i32 = -1`.
   Payload заполняется штатной `0xaaf23c8(&si.payload, stack + 0x80)`
   (`0xb9fa624` = `add x0,x0,#0x80; ret`) для src (тотем) и dst (offhand-стек).
8. Отправка запроса:
   - guard `0xab04034(&guard, mgr)` — `_beginRequest(mgr, 0)`;
   - factory `0xabb2a0c(src, dst)` — `unique_ptr<Action>` возвращается через
     скрытый указатель `x8` (объявлен как C++ тип с нетривиальным деструктором,
     чтобы компилятор сам передал `x8`);
   - add `0xab04094(&guard, &action)` → `addRequestAction` (`0xaaf82a4`);
   - finish `0xab0405c(&guard)` → `_endRequest` + постановка в очередь `[mgr+0x68]`.
9. Запрос уходит на следующем тике (оригинал тика вызывает `0xaaf80dc`).
10. Анти-спам: кулдаун 500 мс после отправки + ожидание, пока `[mgr+0x60]`/`[mgr+0x68]`
    не освободятся. Логи только при смене состояния и при отправке запроса.

### Адреса и байтовые проверки (ELF RVA)

База вычисляется от адреса тика: `base = tick - 0x65424ec`.

| Функция | RVA | Назначение |
|---|---|---|
| `LocalPlayer::tick` | `0x65424ec` | хук (vtable слот 224) |
| `SlotInfo` payload | `0xaaf23c8` | копия net-id payload (`out, stack+0x80`) |
| stack net-id | `0xb9fa624` | `add x0,x0,#0x80; ret` |
| request guard | `0xab04034` | `guard(out, mgr)`, `_beginRequest` |
| request finish | `0xab0405c` | `_endRequest` + очередь |
| add action | `0xab04094` | обёртка `addRequestAction` |
| swap factory | `0xabb2a0c` | `unique_ptr<ItemStackRequestActionSwap>` |

Для каждой helper-функции проверяется executable-адрес и байтовый префикс из
бинаря 1.21.80; при несовпадении — отказ установки.

## Раскладка структур (1.21.80)

- `LocalPlayer + 0x9e8` — `ItemStackNetManagerClient*`
- `LocalPlayer + 0x580` — `PlayerInventory*`
- `PlayerInventory + 0x18` — offhand `ItemStack` (встроенный)
- `PlayerInventory + 0xb8` — `Inventory*`
- `Inventory + 0x140` — `std::vector<ItemStack>` (begin/end), stride `0x98`
- `ItemStack + 0x08` — handle (`[handle]` = `Item*`)
- `ItemStack + 0x80` — часть `ItemStack` с net-id payload (`0xaaf23bc` инициализирует
  `+0x80` и `+0x90 = -1`)
- `Item + 0xd0` — `std::string` namespace (`"minecraft"`)
- `Item + 0xa8` — `HashedString` короткого имени (`std::string` в `+0xb0`)
- `Item + 0xa8` — `HashedString` полного имени: `u64 hash` в `+0xa8`, `std::string` в `+0xb0`
  (подтверждено `HashedString` ctor `0xe0907f4` и assign `0xe090a50`)
- `ItemStackNetManagerClient`: `+0x08` признак готовности, `+0x60` текущий запрос,
  `+0x68` очередь отправки

## Ограничения

- Профиль только для 1.21.80 (`hasAutoTotemProfile`), на других версиях модуль
  остаётся выключенным.
- CPS (`0x6543f10`, `0x5efd0b4`), Freelook, Zoom, Fullbright и legacy 1.26.52 не
  затрагивались; zip-архивы `pack19_20261218.zip` и `NobiamOS-redesigned-dialogs.zip`
  не изменялись.
