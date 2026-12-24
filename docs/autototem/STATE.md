# STATE — AutoTotem Rebuild

## Meta
- Branch: `autototem-rebuild`
- Binary: `libminecraftpe.so` (1.21.80, ELF RVA)
- Notes: `docs/autototem/NOTES.md` (живой журнал), `docs/autototem/EVIDENCE.md` (доказательства)

## Status: v9.5 (truly hidden open: the whole inventory ContainerOpen event 0x6751a7c is swallowed — no controller, no model, no screen) WRITTEN, WAITING FOR CI + IN-GAME TEST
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
- [x] v5 в игре: рука по-прежнему обновляется только при открытии инвентаря →
      **НАСТОЯЩИЙ КОРЕНЬ НАЙДЕН (EVIDENCE §12)**: очередь исходящих запросов mgr+0x68
      отправляется ТОЛЬКО sendPending 0xaaf80dc, а он вызывается лишь из тика ЗА
      экран-гейтами 0x6540c50/0xc5c (и из событийных container-close путей). При
      закрытом экране запрос мода лежал в очереди неотправленным: ответа не было,
      зеркала v1–v5 не выполнялись. Ваниль не страдает — она не создаёт запросов при
      закрытом экране.
- [x] Фикс v6: sendRequest после успешного finish сам вызывает g_drain(mgr) (0xaaf80dc;
      при флаге mgr+8==0 очередь бы уничтожалась, но этот флаг уже проверен выше).
      Плюс диагностика: таймстампы t= на срабатывание/запрос/drain/ответ; heartbeat
      1 Гц в тике с состоянием экран-гейтов (0xc40b27c/0xc3d2e94 от player+8).
- [x] v6: CI зелёный (a3b7d13), тест в игре — «Не работает»: drain выполняется, ответ
      OK приходит, но сервер при ЗАКРЫТОМ экране отклоняет запрос к InventoryContainer
      в 49/50 случаев (подтверждено заметками baritone §26.60: нужно зеркало
      inventory-key — InteractPacket action 6; прямой вызов openInventory не подходит).
      Вывод: единственный надёжный путь — открывать инвентарь тем же путём, что кнопка.
- [x] v7 разработан по плану пользователя: state machine в тике
      (Scan → Opening → ContainerWait → AwaitingResponse):
      * открытие — inventory-key handler 0x5ef60ac(CI, 0) (CI = [player+0xc40],
        валидируется по vt[0x108]=0x5f0f440 и vt[0xa48]=0x5f2a594; сам проверяет
        CI vt[0x5c0], 0xac90450(player)) → InteractPacket(action 6, runtimeId);
      * контейнер — сервер присылает ContainerOpenPacket → [player+0x568] появляется
        HudContainerManagerModel (тип u8 @ +0x51 == 0x1f); ждём kContainerSettleTicks=3
        (как baritone advanceInventoryOpen), re-plan, отправка Place (sendRequest как в v6);
      * закрытие — ТОЛЬКО свой экран: g_ownedManager (модель, появившаяся после НАШЕГО
        открытия) и вызов LocalPlayer vt[0x700] = 0x65424ec (drain очереди →
        ContainerClosePacket(type 0xf7, id из model->vt[0x10]) → очистка +0x568/+0x570
        через 0xac8bde8 → нотифай UI [player+0x578]); слот +0x700 дополнительно сверяется
        через resolveVtableFunction при установке хуков;
      * пользовательский инвентарь (0x568 != 0 до нашего открытия, тип 0x1f) — только
        перенос, БЕЗ открытия/закрытия; чужой контейнер (тип != 0x1f) — ждём (idle-скан
        вернётся), ничего не шлём и не закрываем;
      * таймаут kStepTimeoutMs=1000 на каждый шаг (открытие, settle+send, ответ);
        kGiveUpBackoffMs=1000 после исчерпания ретраев; при отключении мода свой экран
        закрывается; entry-байты 0x5ef60ac (48) / 0x65424ec (32) / 0x5f0f440 (16) /
        0x5f2a594 (8) проверяются до установки хуков (fail closed).
- [x] Тест v7.1 (cffdc9e): «инвентарь сам открывается, тотем не переносится, экран не
      закрывается» → КОРЕНЬ НАЙДЕН (EVIDENCE §16): мод ждал модель инвентаря (тип 0x1f)
      в [player+0x568], а её там не бывает — Hud-модель создаётся один раз в init игрока
      (0xac823a0 → [+0x790]); +0x568 пишут только открывашки чужих контейнеров.
      Opening таймаутился, а открытый модом экран никто не закрывал.
- [x] Фикс v8: Opening = settle 3 тика без ожидания модели; любая модель в +0x568 =
      чужой экран (не трогаем, не закрываем); g_weOpenedScreen — закрывается только экран,
      поднятый модом (0x65424ec → 0xac8bde8 → 0xac9dc8c работает и с нулевой моделью);
      таймаут/отказ → свой экран закрывается; «гейты тика == 1 и модели нет» → экран
      уже открыт пользователем → перенос без открытия/закрытия (после 2 таймаутов такой
      прямой отправки гейтам не верим и открываем экран сами).
- [x] Флаг mgr+8 константен (EVIDENCE §17): ставится при создании менеджера
      (0x653f4b0 ← 0x670dedc), полным сканом .text других писателей нет.
- [x] Тест v8 (2f33526, CI success): «вообще ничего не происходит». Гипотеза: гейты
      показали «экран открыт» при закрытом → прямая отправка → сервер ERROR, а счётчик
      недоверия рос только по таймаутам → цикл без открытия. Фикс v8.1: ERROR прямой
      отправки тоже наращивает g_directTimeouts; в лог решения добавлены gates=%d%d
      failedDirect=%d/%d.
- [x] Тест v8.1 (ff3ba0a, CI success): «тотем сносится, инвентарь сразу открывается,
      тотем в левую руку не ставится» — машина состояний доходит до отправки, перенос
      не проходит. Последний рабочий перенос — v5 (98dc232): тотем вставал в руку при
      открытом инвентаре (см. NOTES, разбор механики v5).
- [x] Фикс v9 — порт механики v5: sendRequest только ставит запрос в очередь mgr+0x68
      (ручной g_drain убран; тик сам зовёт sendPending 0xaaf80dc на 0x65416bc за
      экран-гейтами — проверено байтами; резервный ручной drain через 5 тиков с логом);
      после OK экран держится ещё kCloseDelayTicks=3 тика, чтобы гейт-блок тика сам
      обновил кэш руки +0xc70 и стрелял render-нотифай (проверенный путь v5), и только
      потом закрывается (состояние kStateHandoff=24 «Transfer accepted; the tick is
      updating the hand»).
- [x] Тест v9 (636ce9e, CI success): «фантома нет, инвентарь открывается, тотем не
      ставится». Фантома нет → источник очищен → перенос на сервере ПРОШЁЛ (OK).
      Сломано последнее звено — видимая рука: applyMirror выходил ДО своих шагов 3-4
      (кэш +0xc70 + render-нотифай) по ветке «источник уже не зеркалит тотем» —
      при открытом экране ответ применяет сама игра; а кэш руки не обновляет никто.
- [x] Фикс v9.1: refreshVisibleHand(self) — кэш руки + нотифай, действует только при
      тотеме в offhand (безопасно всегда); вызывается в раннем выходе applyMirror и
      на каждом тике отсчёта закрытия (самозаживление независимо от того, кто записал
      offhand и выполнился ли гейт-блок тика).
- [x] CI зелёный для v9.1 (26d8fb1, run 51492480380).
- [x] Тест v9.1 в игре: «тотем НЕ ставится» + уточнение пользователя: тотем ОСТАЛСЯ в
      инвентаре — переноса нет вообще. Прежняя трактовка теста v9 («фантома нет» =
      «источник очищен = сервер принял») была ОШИБОЧНОЙ: фантома нет потому, что не
      было и переноса. Сломано НЕ рендер руки, а звено до него: запрос/ответ.
      Дополнительные данные того же теста:
      * idle-цикл: при тотемах в инвентаре и пустой offhand мод гонял экран циклом
        «открыть → не поставить → заново» — т.е. и idle-путь не переносит;
      * РУЧНОЙ драг тотема в offhand ВО ВРЕМЯ мод-открытого экрана ПРОШЁЛ и закрепился
        → сервер ЗНАЕТ об открытом экране (InteractPacket открытия доходит/применяется),
        экран полностью функционален, ванильные ItemStackRequest-ы на нём принимаются.
- [x] Следствие: код построения запроса идентичен v5 (проверено дифом 98dc232 ↔ HEAD);
      очередь отправляется (mgr+8==1 у пользователя, §9/§17; тик зовёт sendPending
      0xaaf80dc на 0x65416bc, при [mgr+8]==1 очередь отправляется, ==0 — уничтожается).
      Значит остаются: (а) сервер отвечает ERROR на наш запрос (netId/cid/slot/тайминг),
      (б) ответа нет вовсе. Различить может ТОЛЬКО лог.
- [x] НАЙДЕНО (забытое): в приложении УЖЕ ЕСТЬ внутриигровая панель логов — плавающая
      кнопка LOG (MinecraftActivity.onResume → LogPanel.show, commit 800bf9d), фильтр
      «Тотем» ловит LeviAutoTotem и крэши, есть «Копировать». Пользователь не знал.
      → следующая диагностика: прочитать лог прямо в игре, БЕЗ новой сборки.
- [ ] ПРОСИТЬ ПОЛЬЗОВАТЕЛЯ: воспроизвести отказ (проще всего idle: тотемы в инвентаре,
      offhand пустая), нажать LOG → «Тотем» → последние строки (или «Копировать»).
      Решающее дерево по строкам:
      * «Response for request #N: ERROR result=X» → декод X (0 OK / 3 ScreenStackError /
        4 InvalidContainerSlot / 5 InvalidRequest / 6 ExpectedItemNetIdMismatch /
        7 CannotAttachToInventory) → чинить причину (гипотеза №1: 6 — устаревший netId
        при экране, открытом модом из тика);
      * «no ItemStackResponse for request #N within 1000 ms» → запрос не доходит/ответ
        не приходит: смотреть «still queued after 5 ticks: drained manually» (тик не
        отправил — почему гейты/флаг) и «Request #N Place» (был ли запрос вообще);
      * «Response ... OK» + тотем остался → ответ не применяется клиентом (другая дорога);
      * строк «Request #N Place» нет вовсе → машина состояний не доходит до отправки
        (искать «ERROR»/«state»-строки выше по логу: gates=, flag +8, guard, queue).
- [x] Тест v7 (2d31206): «Не работает, экран даже не мелькает, тотем не ставится и при
      открытом пользователем инвентаре» → КОРЕНЬ НАЙДЕН И ИСПРАВЛЕН: isReadable
      (dl_iterate_phdr по библиотекам) не видит heap-объекты; им проверяли CI, модель
      контейнера и listener → обе новые проверки всегда false → v7 была no-op
      (EVIDENCE §15). Фикс: heapVtableOf (валидация через vtable объекта, она в
      библиотеке) + validContainerModel (слоты vtable модели +0x10→0xabd8c1c,
      +0x20→0xabd8c2c — подтверждено дампами Hud И Chest vtable). Логика v7 не менялась.
- [x] Лог v9.1 из LOG-панели разобран (EVIDENCE §18–§21):
      * наш Place уходит (ручной drain после 5 тиков), сервер отвечает ERROR result=50 =
        FailedToValidateDstSlot: источник (cid 28 slot 1) валиден, отвергнут dst
        (cid 34 slot 1, offhand); формат ответа (result u8 @0, requestId @+0x10) верен;
      * гейты тика: 01 при нашем экране (тик не дренит очередь), 11 при пользовательском;
      * после открытия инвентаря модом в [player+0x568] висит модель с type=0xff (не
        Hud-тип 0x1f) → мод считает экран чужим и ждёт; §16 («модели нет вовсе») в этой
        части опровергнут логом;
      * разобраны SlotInfo/Place-action/ctor 0xab00834, фабрики Place/Take/Swap, ванильный
        билдер 0xabaac54, модель слотов 0xabb25cc, Offhand/Inventory-модели (offhand
        vt+0xb8=1 → slot 1, cid 0x22), база ContainerManagerModel 0xabe2f38, справочник
        PocketMine (Take/Place = transferItems, 49/50).
- [x] v9.2 написан (калибровка, поведение переноса не меняется):
      * response-хук: кольцо ВСЕХ ответов (requestId+result) + сырые 0x30 байт нашей
        записи (g_respRing/g_ownEntry; network-поток — только атомики);
      * fail-closed хуки фабрик действий place 0xabb2934, take 0xabb29a0, swap 0xabb2a0c
        (entry-байты 32/48/40 проверяются до установки): кольцо g_factRing (16×24 qword),
        лог в тике: вход (amount, src/dst SlotInfo) и собранное действие (type/hasSrc/
        hasDst/amount + обе SlotInfo); свои вызовы помечаются own=1;
      * строка «Request #N Place» печатает src И dst SlotInfo (cid/slot/rawId/hasVal/
        var/payload) и входные net-id (variant @stack+0x90, v0 @stack+0x80, count);
      * в логах модели контейнера добавлены vtable=base+0x... и cid (+0x50);
      * баннер/лог установки: «AutoTotem v9.2 hooked ... factories place/take/swap».
      check_syntax.py: ок (только предсуществующий em-dash в комментарии).
- [x] Тест v9.2 в игре (555ee77, CI success): лог разобран (EVIDENCE §22).
      * Наши Place #-11/#-13 ушли БЕЗ открытого экрана (ветка «a screen is already open
        without a container model», gates=11, [player+0x568] пуст) → result=50. Гейты 11
        и без экрана, и с инвентарём — индикатором экрана не являются.
      * Ванильный драг на открытом экране: тот же один Place (src cid=28 slot=0 → dst
        cid=34 slot=1, amount=1, type=1 hasSrc=1 hasDst=1, rawId=0 hasVal=0 var=0) →
        result=0. Схема запроса верна; нужен только открытый экран.
      * После InteractPacket action 6 через ~70 мс в [player+0x568] появляется
        CraftingContainerManagerModel: vptr base+0xe895350 (vtable 0xe895340), cid 0x03
        при первом открытии, 0x04 при втором (динамический), type=0xff.
- [x] v9.3 написан:
      * isInventoryModel: validContainerModel + modelVtableRel == 0xe895350 + type == 0xff
        (любая другая модель — чужой контейнер, в т.ч. тот же vtable с другим типом);
      * удалены ветка прямой отправки без открытого экрана, g_directTimeouts,
        kMaxDirectTimeouts и хелпер screenGatesOn (гейты — только heartbeat-лог);
      * Scan: модель инвентаря уже есть (пользовательский экран) → использовать как есть,
        g_weOpenedScreen=false, не закрывать; чужая → waiting, ничего не слать; модели нет
        → открыть InteractPacket action 6 (g_weOpenedScreen=true);
      * Opening: ждать модель инвентаря до g_stepDeadlineMs (1000 мс); появилась → записать
        её в g_ownedManager, ContainerWait; чужая → оставить, Scan; таймаут → закрыть свой
        экран, failAttempt;
      * ContainerWait: модель инвентаря обязательна (g_ownedManager следует за ней, пока
        экран наш); пропала/чужая → Scan (свой экран → failAttempt); settle 3 тика → Place
        через очередь (тик дренит сам); лог «inventory ready» с vtable/cid/type/ours;
      * AwaitingResponse: модель инвентаря — ожидаемая (ownership сохраняется), чужая — не
        наша; пропажа модели при нашем экране сбрасывает ownership (закрывать нечего);
        успех → applyMirror → 3 тика руки → closeOwnedInventory (только если открывал мод и
        модель та же); ошибка/таймаут → closeOwnedInventory (свой) + failAttempt;
      * closeOwnedInventory: сообщение «container model changed since it was opened»;
        disable закрывает экран и при g_weOpenedScreen без модели.
- [x] CI для v9.3 (4146223, run 51552390870 — success) + тест в игре: ПОДТВЕРЖДЕНО
      ПОЛЬЗОВАТЕЛЕМ — мод сам открывает инвентарь, тотем ставится в левую руку, экран
      закрывается. Перенос работает.
- [x] Пункт 4 плана: разобран механизм показа экрана (EVIDENCE §23) — установщик модели
      0xac8bf1c СНАЧАЛА ставит модель в [player+0x568] и только ПОТОМ зовёт
      0xac9dc8c(UI-контроллер [player+0x578], &пара), где [x1] = модель (при закрытии
      0xac8bde8 модель уже обнулена → [x1]=0 → «спрятать»). ContainerClosePacket шлёт сам
      close 0x65424ec (ctor пакета 0x8ebcd84 → [player+0x788]->vt[0x18]), независимо от UI
      (доказательство: в логе v9.2 сервер выдал cid 0x03 при первом открытии и 0x04 при
      втором — контейнер закрывался). Подавление UI не меняет пакеты для сервера.
- [x] v9.4 написан:
      * хук showScreenHook на 0xac9dc8c (entry-байты сверены, fail closed);
      * g_suppressInventoryUi взводится в Scan прямо перед g_openInventory и гаснет
        самопроизвольно в хуке при первом проглоченном raise ИНВЕНТАРНОЙ модели (только
        isInventoryModel), на выходах Opening (модель/таймаут/чужая), в resetTransientState
        и в disable-сбросе — зацикливание подавления исключено;
      * чужая модель при взведённом флаге проходит насквозь (экран чужого контейнера
        показывается), закрытие (null-модель) проходит насквозь;
      * если raise не дошёл до хука, страховочный сброс флага в Opening при появлении
        модели (в худшем случае экран мелькнёт — как в v9.3, не ошибка);
      * лог: «container screen raise suppressed (inventory model 0x…): the inventory stays
        hidden»; в open-логе добавлено «screen hidden».
- [x] v9.4 протестирован в игре (CI success, run 51564406246): подавление сработало
      (в логе обеих попыток `container screen raise suppressed (inventory model …)`,
      Place result=0, тотем в руке, close) — но экран ПО-ПРЕЖНЕМУ МЕЛЬКАЛ. Вывод §23
      опровергнут: `0xac9dc8c` — нотифай слушателям, а не показ (см. EVIDENCE §24).
- [x] Найден настоящий источник экрана (EVIDENCE §24): обработчик ContainerOpenPacket
      (лямбда `0x6751a7c` главного потока, инвентарная ветка type 0xff → CI vt[0x638])
      создаёт CraftingScreenController, а модель создаётся ВНУТРИ его ctor — отделить
      модель от экрана нельзя. Протокольный анализ: запрос Place не содержит windowId
      (только enum-контейнеры), модель — лишь клиентский сигнал готовности; v9.2 доказал,
      что без экрана/модели запрос доходит до сервера (result=50 был ошибкой сервера —
      InteractPacket тогда не слался). Close `0x65424ec` без модели НЕ шлёт пакет —
      нужен свой close (ctor пакета `0x8ebcd84(this, wid, 0xf7, 0)` + диспетчер
      `[player+0x788]->vt[0x18]`).
- [x] v9.5 написан:
      * хук containerOpenHook на `0x6751a7c` (entry-байты сверены, fail closed): при
        взведённом g_hiddenOpen проглатывает ТОЛЬКО инвентарное событие (type 0xff +
        accept-байт +0x70 != 0), запоминает windowId (+0x34) и поднимает g_serverOpenSeq
        — сигнал готовности вместо модели; чужой windowType и reject-события проходят
        насквозь; флаг one-shot (гаснет на любом событии);
      * Opening (hidden): ждёт seq-бамп; чужая модель → abandon (экран не трогаем);
        таймаут → disarm + retry;
      * ContainerWait (hidden): без проверок модели (её нет by design), settle 3 тика,
        чужая модель → abandon; NothingToDo/None/timeout/Failed → sendHiddenClose;
      * AwaitingResponse (hidden): OK → applyMirror + refreshVisibleHand каждый тик
        отсчёта kCloseDelayTicks (гейтовый блок тика без экрана не работает — ручной
        drain 0xaaf80dc основной путь, как в v9.2); финал — sendHiddenClose вместо
        ванильного close; ERROR → ЛИПКИЙ g_hiddenFallback (все последующие попытки —
        видимый путь v9.4) + sendHiddenClose + failAttempt;
      * sendHiddenClose: g_drain (sendPending) → стековый ContainerClosePacket через
        0x8ebcd84(wid, 0xf7, 0) → dispatch слушателем [player+0x788] vt[0x18] (тот же
        валидируемый слот, что в refreshVisibleHand);
      * disable посреди скрытой попытки шлёт скрытый close (серверный контейнер не
        утекает); resetTransientState чистит все скрытые флаги;
      * баннер «AutoTotem v9.5 hooked … openSwallow=0x6751a7c closePacket=0x8ebcd84».
- [x] CI для v9.5 + тест в игре: тотем ставится в offhand БЕЗ мелькания экрана; в логе:
      `open (hidden): sending InteractPacket action 6` → `hidden open: swallowed the
      inventory ContainerOpen event (windowId=0x…)` → `hidden inventory opened` →
      `hidden inventory ready … sending the Place request without a screen` → `OK
      (hidden)` → `hidden container closed … ContainerClosePacket sent`. Свои ручные
      инвентарь/сундук открываются как обычно (события проходят насквозь).
      ПОДТВЕРЖДЕНО ПОЛЬЗОВАТЕЛЕМ В ИГРЕ (75dd3ee, CI #101 success): тотем ставится,
      экран не мелькает. Цель AutoTotem достигнута.
- [ ] Автокликер (ветка `autoclicker` от `autototem-rebuild`) — В РАБОТЕ

## Implementation summary
- Хук 1: LocalPlayer::tick (slot 25) — вся логика в игровом потоке: снятие ответа (seq),
  таймауты, retry-бюджет, idle-скан, чтение offhand/инвентаря, план из autototem_core.h, отправка.
- Хук 2: LocalPlayer::handleActorEvent (slot 70): eventId&0xff == 0x41 → окно 1000 мс.
- Хук 3: handleItemStackResponse (0xaaf877c): до orig — bounded-чтение вектора, атомики.
- Хуки 4-6 (v9.2, калибровка): фабрики действий place 0xabb2934 / take 0xabb29a0 /
  swap 0xabb2a0c — вызывают orig и публикуют вход/действие в кольцо g_factRing
  (атомики; свои вызовы из sendRequest помечены own=1); тик печатает записи и кольцо
  ответов g_respRing. Логика переноса v9.2 не изменена.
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
- Отправка (v9): finish пушит запрос в очередь mgr+0x68; тик сам зовёт sendPending
      0xaaf80dc (0x65416bc, за экран-гейтами) — запрос уходит тем же тиком при открытом
      экране (механика v5); ручной g_drain — только резерв через 5 тиков (с логом);
      v7+: запрос ставится только при открытом (нашем или пользовательском) экране
      инвентаря; свой экран открывается 0x5ef60ac(CI,0) и закрывается 0x65424ec
      (LocalPlayer vt[0x700], только если его поднял мод — g_weOpenedScreen), после OK —
      с задержкой kCloseDelayTicks=3 тика (гейт-блок тика сам обновляет руку).
- Логи: хуки → срабатывание (t=) → «open: sending InteractPacket action 6» (t=) →
      запрос (t=, cid, slot, netId, requestId) → (резерв: «still queued after 5 ticks:
      drained manually») → статус ответа (t=, OK/ERROR/timeout, retry N/2, giving up) →
      «Transfer accepted; the tick is updating the hand» → «closed the inventory screen
      we opened» (t=) → зеркальные записи; heartbeat 1 Гц «tick alive: screenGates=%d%d».

## Next
1. Закоммитить v9.5, запушить `autototem-rebuild`, дождаться Android CI.
2. Пользователь: включить мод, тотемы в инвентаре/хотбаре, offhand пуст; дать сработать.
   Ожидаем: тотем в левой руке, экран НЕ мелькает ВООБЩЕ; в логе: `open (hidden):
   sending InteractPacket action 6` → `hidden open: swallowed the inventory
   ContainerOpen event (windowId=0x…)` → `hidden inventory opened … no screen was up` →
   `hidden inventory ready … sending the Place request without a screen` → `Response …
   OK (hidden)` → `hidden container closed (windowId=0x…): ContainerClosePacket sent`.
   Проверить также: свой ручной инвентарь открывается нормально (пока мод не качает
   тотем), чужой сундук открывается нормально, disable посреди переноса не оставляет
   открытого серверного контейнера.
3. Если сервер отверг скрытый Place (ERROR): в логе будет «the server rejected the
   hidden transfer; the visible path is used from now on» — все следующие попытки идут
   видимым путём v9.4 (мелькание, но работает). Прислать лог полностью.
4. Если экран всё же мелькает или seq-бампа нет (таймаут «the server did not confirm
   the hidden open») — прислать лог (порядок строк, есть ли swallow).
5. Затем ветка `autoclicker` от `autototem-rebuild` (CPS 1..20 с разгоном, атака тем же
   путём, что и кнопка — образец attackhook.cpp slot 112 swing).
