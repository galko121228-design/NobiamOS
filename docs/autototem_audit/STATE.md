# STATE

- Ветка: `autototem-audit` (от `fd030bd`).
- Коммиты: `523e632` (шаг 9: хук на слот 25 / `0x6540bf4`), `d20d859` (docs после CI), `1e48d8a` (диагностика: логи на всех тихих путях init — версия/loadLibrary/setEnabled; Android CI зелёный, run 50988897177).
- Текущий шаг: Шаг 9 — ручной ре-аудит после пустого лога LogPanel. Код исправлен, docs
  обновлены; `Android CI` на `523e632` зелёный (run 50973402006,
  https://github.com/galko121228-design/NobiamOS/actions/runs/50973402006). Ожидается проверка
  пользователем на устройстве.

## Сделано
- PROMPT.md, PLAN.md, FINDINGS.md, REPORT.md, STATE.md; эталон `0xabaac54` и цепочка до `setItem`
  backing-контейнера (FINDINGS §1).
- A (`60af448`): `readStdString` — long-строка: `len=[str+8]`, `ptr=[str+16]`.
- B (`60af448`): `load<uint8_t>(mgr,8) == 0` вместо 8-байтового чтения.
- Логи причин 0..12 по смене состояния (тег `LeviAutoTotem`).
- LogPanel (`800bf9d`): `LogPanel.java` без изменений, показ в `MinecraftActivity.onResume`,
  скрытие в `onPause`/`onDestroy`; панель показала «Пока пусто».
- Шаг 9 (ПОДТВЕРЖДЕНО дизассемблером):
  - старый хук стоял на слоте 224 (`0x700/8`, `0x65424ec`) — это
    `LocalPlayer::setContainerManagerModel(std::shared_ptr<ContainerManagerModel>)`, не тик;
    поэтому после фикса A лог пуст (сеттер контейнера в обычной игре не вызывается каждый тик);
  - настоящий `LocalPlayer::tick` — слот 25 (`0xc8/8`, `0x6540bf4`); 48-байтный пролог
    (`str d8,[sp,#-0x70]! ...`) уникален в бинарнике; `sendPending` вызывается внутри тика в
    `0x65416bc`; цепочка `0x6540bf4` → `0xac87ffc` → `0xaecaf60` → `0xaf68c60`;
  - `autototem.cpp`: `kLocalPlayerTickVtableSlot = 0xc8/sizeof(void*)`, `kLocalPlayerTickRva =
    0x6540bf4`, новый 48-байтный `kTickEntry`, комментарии обновлены;
  - повторно подтверждены: `PlayerInventory` ctor `0xac48080`/dtor `0xac480d8`
    (`+0x18` embedded ItemStack, `+0xb8` Inventory*, `[Player+0x580]` из `0xac82360`);
    `0xabb25cc`/`0xab7c4c8` SlotInfo; hotbar 28 offset 0, inventory 29 offset 9, offhand 34 slot 1;
    `sendPending` обнуляет `[mgr+0x68]`; xref `"minecraft:totem_of_undying"` ведёт в статическую
    таблицу HashedString `0xb99cf88` (Item+0xb0 подтверждён косвенно).
- Java-обвязка включения перепроверена (логически связна, правок не требует).
- `1e48d8a` (диагностика): добавлены логи на все тихие пути в Java (`init`, `setEnabled`,
  `InbuiltModsNative.loadLibrary`) — чтобы в logcat появился хотя бы один `LeviAutoTotem` при
  любом раскладе (версия, либа, init).

## Недоказанное / риски
- Вклад B (`mgr+8 == 0` в реальной игре) не подтверждён логом.
- GlossHook (закрытый `libGlossHook.a`) на прологе с pre-index `str d8,[sp,#-0x70]!` на
  устройстве не проверялся: при отказе будет `Failed to install LocalPlayer::tick hook...`.
- Соответствие wire-ContainerId 34 обёртке id 1..4 в `handleItemStackResponse` и запись именно в
  `PlayerInventory+0x18` не прослежены; сам факт `setItem` backing-контейнера подтверждён.
- Приём запроса сервером (C) не проверялся.
- Повторные отправки раз в 500 мс, пока ответ сервера не пришёл (требование «один запрос за раз,
  кулдаун 500 мс»).

## Следующее
- Пользователь ставит APK из зелёного CI (`1e48d8a`/run 50988897177) и проверяет:
  `/give @s totem_of_undying 3`; `/damage @s 100 entity_attack`; перезайти в мир; тотем из
  хотбара и из инвентаря; затем сервер.
- Если снова нет результата/лога — снять `LOG`/logcat (`adb logcat -s LeviAutoTotem`) и при
  необходимости добавить резервный файловый лог (`filesDir`) и/или `--pid` в LogPanel.

## Важно
- `AUTO_TOTEM_NOTES_RU.md` в репозитории имеет повреждённую кодировку — не источник доказательств.
- Не писать «работает», пока пользователь не подтвердит.
