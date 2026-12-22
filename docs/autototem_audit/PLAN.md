# PLAN — аудит AutoTotem (1.21.80)

Статусы: [ ] не начато, [~] в работе, [x] выполнено.

## Шаг 0. Память и план
- Вопрос: сохранены ли PROMPT/PLAN/FINDINGS/STATE.
- Где: `docs/autototem_audit/`.
- Доказательство: файлы закоммичены в ветку `autototem-audit`.
- [x] PROMPT.md записан.
- [x] autototem.cpp и AutoTotemMod.java прочитаны.
- [x] PLAN.md записан.
- [x] FINDINGS.md, STATE.md, REPORT.md записаны.

## Шаг 1. Эталон ванильного переноса в offhand
- Вопрос: как сама игра кладёт предмет в offhand от UI-действия до отправки ItemStackRequest и локального изменения инвентаря.
- Где: `0xabaac54` (UI swap), далее вызовы `ItemStackRequestBuilder`/`ItemStackNetManagerClient` (`0xab04034/0xab04094/0xab0405c`, `0xabb2a0c`), `PlayerInventory`/`Inventory`/`ItemStack`, обработка ответа сервера.
- Доказательство: RVA + дизассемблерные инструкции + цепочка вызовов от UI до отправки и применения/отклонения; зафиксировано в FINDINGS.md §1.
- [x] Цепочка UI swap → guard → action → add → finish → очередь → sendPending → ответ → setItem прослежена.
- [x] Обработка ответа: `0xaaf877c` → `0xaaf9288` → `0xaac25a4` → `setItem` backing-контейнера `[+0x150]`.

## Шаг 2. Таблица сравнения мод vs ваниль
- Вопрос: где мод расходится с эталоном на каждом шаге.
- Где: autototem.cpp + результаты шага 1.
- Доказательство: таблица `шаг | ваниль | мод | расхождение` в FINDINGS.md §3.
- [x] Таблица составлена (расхождения A, B, отсутствие локального предсказания, диагностика).

## Шаг 3. Доказать используемые модом сущности
- Вопрос: подтверждены ли tick vtable slot/RVA, Item name offset, ItemStack handle, PlayerInventory/Inventory offsets, mgr offsets +8/+0x60/+0x68, SlotInfo layout, helper signatures/ownership, ContainerId 28/29/34, слот offhand 1, net-id payload, accept/reject.
- Где: libminecraftpe.so (RVA + инструкции), vtinfo.py/dis64.py.
- Доказательство: каждый пункт помечен ПОДТВЕРЖДЕНО (RVA+инструкции) / ГИПОТЕЗА / НЕ НАЙДЕНО в FINDINGS.md §2.
- [x] Все пункты проверены и внесены в таблицу §2.

## Шаг 4. Объяснение симптома
- Вопрос: какое расхождение объясняет «автототем не работает», а какое не объясняет.
- Где: FINDINGS.md §4.
- Доказательство: список расхождений с объяснением влияния на A/B/C/D.
- [x] A — ПОДТВЕРЖДЕНО (объясняет симптом), B — ошибка кода (вклад ГИПОТЕЗА), C — НЕ НАЙДЕНО, D — не причина (остаточная недоказанная деталь зафиксирована).
- [x] Уточнено D: backing id 1 = `Inventory*` (`0xac9a8b4`→`0xac49110`→`[PlayerInventory+0xb8]`), id 2/3/4 — через `0xac41868(Player+8)` и `[Player+0x848]`; маппинг ContainerId 34 → обёртка и запись в `PlayerInventory+0x18` не доказаны (FINDINGS.md §1 D, §6).

## Шаг 5. Реализация исправлений
- Вопрос: повторить эталон, не изобретая путь; сохранить fail-closed, CAS, байт-верификацию, один begin/finish, кулдаун 500 мс, лог причины при смене состояния.
- Где: autototem.cpp, при необходимости AutoTotemMod.java/Java.
- Доказательство: diff, сборка CI.
- [x] A: `readStdString` (size +8, data +16).
- [x] B: `load<uint8_t>(mgr, 8) == 0`.
- [x] Логи причины при каждом return по смене состояния (коды 0..12).
- [x] Остальные требования (одна установка, байт-верификация, порядок тика, один запрос, 500 мс, finish) сохранены.

## Шаг 6. Если доказать нельзя — диагностика
- Вопрос: достаточно ли логов, чтобы различить A/B/C/D по логу пользователя.
- Где: autototem.cpp.
- Доказательство: перечень лог-строк и как их читать (REPORT.md §3, §5).
- [x] Перечень кодов 0..12 и схема чтения лога внесены в REPORT.md.

## Шаг 7. Коммит, CI, отчёт
- Вопрос: коммит в `autototem-audit`, зелёный Android CI, REPORT.md с причиной/доказательствами/изменениями/недоказанным/тестом пользователя.
- Где: git, GitHub Actions, `docs/autototem_audit/REPORT.md`.
- Доказательство: SHA коммита, ссылка/статус CI, REPORT.md.
- [x] REPORT.md написан.
- [x] Коммит и push `60af448`/`7cbac11`, `Android CI` зелёный (run 50938578972 / 50939542986).

## Шаг 8. Встроенная logcat-панель (по запросу пользователя после «Не работает(»)
- Причина изменения плана: пользователь не смог прислать лог, попросил добавить в проект
  logcat-панель (`LogPanel.java`), закоммитить, запушить и собрать.
- Где: `app/src/main/java/org/levimc/launcher/core/minecraft/LogPanel.java`,
  `MinecraftActivity.kt` (`onResume`/`onPause`/`onDestroy`), `docs/autototem_audit/*`.
- Доказательство: файл в проекте, вызовы в `MinecraftActivity.kt`, зелёный `Android CI`.
- [x] `LogPanel.java` добавлен без изменений (как вложил пользователь).
- [x] `LogPanel.show(this)` в `onResume`, `LogPanel.hide()` в `onPause`/`onDestroy`.
- [x] REPORT/STATE обновлены; коммит `800bf9d` и push; `Android CI` зелёный (run 50950998026).

## Шаг 9. Ручной ре-аудит после пустого лога LogPanel (без опоры на лог)
- Причина изменения плана: после коммитов `60af448` (фиксы A/B) и `800bf9d` (LogPanel) пользователь
  сообщил «Не работает(», а панель `LOG` показывает «Пока пусто» — лога с устройства нет, и по
  логу нельзя различить A/B/C/D. Поэтому проведён повторный ручной реверс-аудит бинарника,
  начиная с точки хука, и дозавершены проверки сущностей мода.
- Вопрос: на той ли функции стоит хук (`LocalPlayer::tick`), и совпадают ли все сущности мода с
  ванилью (Item name, ItemStack handle, PlayerInventory offhand, SlotInfo, ContainerId/слоты).
- Где: `libminecraftpe.so` (LocalPlayer vtable `0xe624fa8`, `0x6540bf4`, `0x65424ec`,
  `0xac8bde8`, `0xac87ffc`, `0xaecaf60`, `0xaf68c60`, `0xab7c4c8`, `0xabb25cc`, `0xac48080`),
  `app/src/main/cpp/inbuiltmods/src/autototem/autototem.cpp`.
- Доказательство: RVA + дизассемблер + цепочка вызовов — в `FINDINGS.md` §7.
- [x] Установлено (ПОДТВЕРЖДЕНО): слот 224 (`0x700/8`, `0x65424ec`) — переопределение
  `LocalPlayer::setContainerManagerModel(shared_ptr<ContainerManagerModel>)`, не тик; настоящий
  тик — слот 25 (`0xc8/8`, `0x6540bf4`). Этим объясняется пустой лог: после фикса A сеттер
  контейнера в обычной игре не вызывается.
- [x] `autototem.cpp`: `kLocalPlayerTickVtableSlot = 0xc8/8`, `kLocalPlayerTickRva = 0x6540bf4`,
  новый 48-байтный `kTickEntry` (пролог `str d8,[sp,#-0x70]! ...`), комментарии обновлены.
- [x] Дозавершены проверки: цепочка тика `0x6540bf4` → `0xac87ffc` → `0xaecaf60` → `0xaf68c60`,
  `sendPending` в тике `0x65416bc`; `PlayerInventory` ctor `0xac48080`/dtor `0xac480d8`
  (`+0x18` embedded ItemStack, `+0xb8` Inventory*); `0xabb25cc`/`0xab7c4c8` SlotInfo;
  HashedString-таблица `0xb99cf88`.
- [x] Коммит `523e632`, push, `Android CI` зелёный (run 50973402006), FINDINGS/STATE/REPORT
  обновлены.
- [ ] Тест пользователя на устройстве.

## Журнал изменений плана
- 2026-12-22: в шаг 4 добавлено уточнение D (разбор `0xaaf482c`, `0xac49110`, `0xac41868`, `0xaac25a4`, `0xaaf9288`) — причина: в исходном плане D был помечен как непрослеженный; после сжатия контекста найденные факты нужно было либо подтвердить, либо явно оставить как НЕ ДОКАЗАНО. Также в шаг 0 добавлена фиксация FINDINGS/STATE/REPORT.
- 2026-12-22: добавлен шаг 9 (ручной ре-аудит после пустого лога LogPanel, без опоры на лог) — причина: после фиксов A/B лог-панель пуста, лога с устройства нет, различить A/B/C/D по логу нельзя; реверс-аудит показал, что хук стоит на `LocalPlayer::setContainerManagerModel` (слот 224, `0x65424ec`), а настоящий тик — слот 25 (`0x6540bf4`).
