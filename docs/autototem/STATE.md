# STATE — AutoTotem Rebuild

## Meta
- Branch: `autototem-rebuild`
- Binary: `libminecraftpe.so` (1.21.80, ELF RVA)
- Notes: `docs/autototem/NOTES.md` (живой журнал), `docs/autototem/EVIDENCE.md` (доказательства)

## Status: MIRROR FIX v5 (CACHE +0xc70 + CONTAINER-CHANGED NOTIFY) WRITTEN, WAITING FOR CI + IN-GAME TEST
- [x] Триггер CONFIRMED: LocalPlayer::handleActorEvent (slot 70, 0x654a460), 0x41; tick (slot 25,
      0x6540bf4) доказан (Level::tick 0xb4bdfe8 → vt[+0xc8]).
- [x] Offhand getter CONFIRMED: 0xaf736fc; getSelected 0xac48f3c (флаг +0xb0 → EMPTY 0xecb0518);
      isItem 0xb9e2b60 + HashedString тотема [0xeb6d1a0] / щита [0xeb6ca68] (проверка по хэшу).
- [x] Инвентарь: Inventory+0x140/+0x148, stride 0x98; selected u32 @ PlayerInventory+0x10;
      count u8 @ ItemStack+0x22.
- [x] Слот-адресация: cid 28 slot=idx (0..8), cid 29 slot=RAW idx (9..35, НЕ idx-9),
      offhand cid 34 slot 1 — подтверждено сериализацией 0xabb25cc; регресс-тест на idx-9 есть.
- [x] Запрос: guard 0xab04034 / addAction 0xab04094 / finish 0xab0405c; requestId i32 @ request+8;
      проверка непустого вектора действий после addAction; makeSwap УДАЛЁН из дизайна.
- [x] Ответ: хук handleItemStackResponse 0xaaf877c (вызов из 0x66f84a8, x1=packet+0x30);
      элемент stride 0x30: result u8 @0, requestId u32 @+0x10; network-поток пишет только атомики.
- [x] «Игрок сам в инвентаре» — детект невозможен (пакетов нет, сервер не проверяет) →
      НЕ реализуется; щит/предметы без срабатывания не трогаются. Конфликт с прежним
      «триггер только 0x41» задокументирован (EVIDENCE §2): idle-путь ставит тотем в пустую
      offhand раз в 200 мс.
- [x] `autototem_core.h` — чистая логика выбора источника/слота; 21 кейс в
      `tests/autototem_core_test.cpp` (маппинг слотов, Wait/stale, щит→main-hand, idle,
      invalid selected, amount=1, selectedWasTotem).
- [x] `autototem.cpp` переписан: хуки tick + handleActorEvent + response; state machine
      (pending 1000 мс, response timeout 2500 мс, cooldown 400 мс, idle 200 мс, kMaxRetries=2);
      логи `LeviAutoTotem` по этапам; fail closed на любом несовпадении entry-байтов/хэшей.
- [x] `android.yml`: шаг «Run native core tests» (g++ -Isrc, все tests/*_test.cpp, после Upload APK).
- [x] Тест в игре: тотем автоматически ставится в offhand (подтверждено пользователем);
      найден баг «фантомный тотем» в слоте-источнике.
- [x] Фантомный тотем: корень найден (слот-инфы ответа применяются только к container-моделям
      контекста запроса — при закрытом экране их нет, EVIDENCE §8), фикс написан:
      после OK — Inventory::setItem(srcIndex, EMPTY_ITEM) через thunk 0xac7c368 (vt+0x68),
      с проверками идентичности playerInv/inventory, границ вектора и «слот всё ещё тотем»;
      EMPTY_ITEM 0xecb0518 рантайм-валидируется (vtable 0xe982d28, count=0).
- [x] «Тотем ставится только при открытии инвентаря»: тот же корень (зеркало не узнаёт
      назначение: слот-инфы ответа применяются лишь к моделям экрана, которых при закрытом
      экране нет; флаг mgr+8 == 1 у пользователя — запрос уходит и принимается, EVIDENCE §9).
      Фикс v1 (8a05d02, базовый Player::setOffhandSlot 0xac9c694) — тест в игре: фантома
      нет, но тотем в руке без открытия инвентаря не появлялся: базовый метод пишет storage
      без события экипировки. Фикс v2: LocalPlayer::setOffhandSlot 0x654933c (vtable-слот 80:
      0xac9c694 + PlayerEventCoordinator::sendPlayerItemEquipped 0xab5408c — событие
      обновляет видимую руку; тот же путь, что при локальной экипировке через экран).
      Hotbar — Inventory::setItem 0xac7c368 с src-стеком; перезапись запрещена, если слот
      назначения не Empty/Totem.
- [x] v2 в игре: фантома нет, НО рука без инвентаря не обновилась → найден настоящий
      механизм видимой руки: LocalPlayer::tick каждое обновление (блок 0x65411d0..0x654129c)
      сравнивает кэш видимой руки Player+0xc70 с getOffhandSlot (operator!= 0xba007fc) и при
      отличии копирует инвентарный стак в кэш (ItemStack::operator= 0xb9dd710) + нотифай
      0x8e9a3c4(..., slot=1, containerId=0x77). Первая рука рендерит из ЭТОГО кэша, а не из
      инвентаря. Блок стоит ЗА гейтами 0x6540c50/0xc5c (presence-check'и, при неудаче выход
      на 0x65417bc) — без открытого экрана кэш не обновляется вообще. Этим объясняются и v1,
      и v2: инвентарь писался, а кэш — нет; инвентарь при открытии показывал тотем,
      потому что экран читает инвентарь/ресинк контейнеров.
      Фикс v3: applyMirror после записи инвентаря сам копирует свежий getOffhandSlot в
      +0xc70 через 0xb9dd710 (ровно шаг тика; только для dst=offhand).
- [x] v3 в игре: рука БЕЗ открытия инвентаря всё ещё не обновилась → кэш-записи
      недостаточно. Пере-разбор показал: тик после копирования кэша стреляет СОБЫТИЕМ
      «container changed» (ctor 0x8e9a3c4, containerId 0x77, ctx-геттер 0xaf62f68) в
      слушателя [player+0x788]->vt+0x18 — именно оно триггерит рендер руки (тот же
      паттерн в 3+ местах тика; после dispatch dtor события нет). v3 событие не стрелял.
- [x] Фикс v5: applyMirror шаг 4 — после кэш-записи реплицировать notify тика 1:1:
      ctx=0xaf62f68(player); event=0x8e9a3c4(buf,ctx,fresh,1,0,0x77);
      [player+0x788]->vt[0x18](&buf). Fail closed (listener/vtable/dispatch/ctx
      проверяются), буфер 0x98 alignas(16), entry-валидация обеих функций (EVIDENCE §11).
- [ ] CI зелёный? (сборка — только через GitHub Actions, локально нет NDK/g++)
- [ ] Тест фиксов в игре (чек-лист EVIDENCE §10: тотем сразу в левой руке без открытия
      инвентаря; пустой слот-источник; предмет кладётся/выбрасывается; повторные
      срабатывания не ломаются)
- [ ] Автокликер (ветка `autoclicker` от `autototem-rebuild`)

## Implementation summary
- Хук 1: LocalPlayer::tick (slot 25) — вся логика в игровом потоке: снятие ответа (seq),
  таймауты, retry-бюджет, idle-скан, чтение offhand/инвентаря, план из autototem_core.h, отправка.
- Хук 2: LocalPlayer::handleActorEvent (slot 70): eventId&0xff == 0x41 → окно 1000 мс.
- Хук 3: handleItemStackResponse (0xaaf877c): до orig — bounded-чтение вектора, атомики.
- Рука = offhand, если там тотем (Wait — обновление ещё не пришло), иначе при щите/иных
  предметах и при осевшем main-hand тотеме — refill выбранного слота (cid 28 slot=selected,
  источник никогда не selected, занятый слот не трогаем). Пустая offhand без срабатывания —
  idle-постановка тотема. Все решения — planRefill(), покрыто тестами.
- Хелперы (getOffhand/getSelected/isItem/place/guard/finish/add/payload/netId/setItem/
  setOffhand) и оба HashedString верифицируются по entry-байтам/хэшу; любое несовпадение →
  fail closed.
- Зеркало ответа (applyMirror на OK, game thread): назначение (offhand через
  LocalPlayer::setOffhandSlot 0x654933c = vtable-слот 80: базовый 0xac9c694 при флаге
  mgr!=0 пишет локально; hotbar через
  Inventory::setItem 0xac7c368) → очистка источника через Inventory::setItem(src,
  EMPTY_ITEM); слот назначения трогается только пока он Empty (уже Totem — не трогаем;
  иное — выходим) → для offhand: копия свежего getOffhandSlot в кэш видимой руки
  Player+0xc70 через ItemStack::operator= 0xb9dd710 (тот же шаг, что делает тик в
  0x65411d0) + событие «container changed» (ctor 0x8e9a3c4, containerId 0x77) через
  слушателя [player+0x788]->vt[0x18] — точная репликация notify тика 0x65411fc, без
  него рендер руки не обновляется (доказано v3).
- Логи: хуки → срабатывание → запрос (cid, slot, netId, requestId) → статус ответа
  (OK/ERROR/timeout, retry N/2, giving up) → «Mirrored ... into the offhand/hotbar slot» →
  «Cleared the ghost totem ...» → «Refreshed the offhand hand cache ...» →
  «Fired the offhand container-changed notification».

## Next
1. push ветки `autototem-rebuild`, дождаться Android CI (native core tests + APK).
2. Пользователь проверяет оба фикса (EVIDENCE §10): тотем сразу в левой руке без открытия
   инвентаря; слот-источник после авто-постановки пуст, предмет кладётся/выбрасывается,
   повторные срабатывания работают.
3. Если тотем всё ещё не появляется без инвентаря — логи `LeviAutoTotem` (особенно
   «Mirrored the totem ...» / «Offhand mirror skipped ...» / «Source slot %d no longer
   mirrors a totem»).
4. Затем ветка `autoclicker` (CPS 1..20 с разгоном, атака тем же путём, что и кнопка —
   образец attackhook.cpp slot 112 swing).
