# Auto Clicker — доказательная база (libminecraftpe.so 1.21.80)

Все адреса — RVA. Дизассемблер: capstone (dis_win.py), vtable-данные восстановлены из
R_AARCH64_RELATIVE релокаций (find_ci_vtable.py / vt_scan2.py / vtinfo.py).

## §1. Путь атаки «как кнопка» и клик-рецепт v2

Press-рутина `0x5efa140(CI)` (vtable-метод ClientInstance на нажатие кнопки атаки)
заканчивается следующим фрагментом (дизассембл, снят целиком):

```
0x5efa1a0  mov x0, x19; mov w1, #0x44; ldr x8,[x8,#0xaf0]; blr x8   ; press-state 0x44
0x5efa1b0  ldr x8,[x19]; mov x0,x19; ldr x8,[x8,#0xa28]; blr x8     ; x20 = CI->vt[0xa28]()
0x5efa1c0  ldr x8,[x19]; mov x20,x0                                  ;   (0x5f2a218: ldr x0,[x0,#0x198]; ret
0x5efa1c8  mov x0,x19; ldr x8,[x8,#0x618]; blr x8                   ;    → x20 = *(CI+0x198))
0x5efa1d4  cbz x0, …; ldr x8,[x0]; mov x21,x0                        ; x21 = CI->vt[0x618]()
0x5efa1e0  ldr x8,[x8,#0xa10]; blr x8                                ; x22 = x21->vt[0xa10]() = source
0x5efa1e8  ldr x8,[x21]; mov x22,x0
0x5efa1f0  mov x0,x21; ldr x8,[x8,#0xa18]; blr x8                   ; x3  = x21->vt[0xa18]() = context
0x5efa1fc  mov x3,x0
0x5efa200  mov x0,x19; mov x1,x20; mov x2,x22
0x5efa20c  bl 0x5efd0b4                                              ; handler(CI, x20, source, context)
```

BL-байты на 0x5efa20c: `aa 0b 00 94` (проверено: imm26=0xbaa, 0x5efa20c + 0xbaa*4 =
0x5efd0b4). Этот BL — статический код внутри press-рутины, его никто не хукает →
используется как hook-immune верификация обработчика (entry-байты самого 0x5efd0b4
принадлежат хуку attackhook и не проверяются).

Слоты CI vtable подтверждены релокациями (vtable 0xe5f65a0):
0x108→0x5f0f440, 0xa48→0x5f2a594, 0x618→0x5f1dc48, 0xa10→0x5f25688, 0xa18→0x5f29e84,
0xa28→0x5f2a218, 0xaf0→0x5f2a238, 0xaf8→0x5f2a220, 0xaa0→0x5f2ab00, 0x108→…

## §2. Почему прямой вызов 0x5efd0b4 безопасен и не «зажимает» кнопку

- `0x5efd0b4` (671 инструкция, разобрана целиком) читает action id ТОЛЬКО из аргумента
  x1 по смещению 0 (биты 6/3/7/0 значения выбирают ветки), НИГДЕ не читает `[CI+0x198]`
  и не обращается к input-state напрямую. → передаём `int32_t actionId = 0x44` на стеке.
- Press-рутина перед вызовом делает `CI->vt[0xaf0](0x44)` — меняет input-state (кнопка
  «нажимается»). Мы этот вызов НЕ делаем: физическая кнопка атаки не нажимается и не
  зажимается, авто-свингов от «удержания» не появляется.
- Отдельные ветки внутри 0x5efd0b4 сами зовут vt[0xaf0](0x10/0x11)/vt[0xaf8] — это его
  штатная логика при обработке действия, она и нужна (как при реальном нажатии).
- source=x2 (поля +0x18/+0x1c/+0x20/+0x50/+0x6c), context=x3 (+0x50/+0x51/+0x54) —
  берём теми же геттерами, что и игра (vt[0x618]/vt[0xa10]/vt[0xa18]), без кэширования
  (геттеры возвращают актуальные объекты уровня).

## §3. Драйвер: LocalPlayer::tick (игровой поток, 20 tps)

- Игровой поток установлен эмпирически: autototem's тик-хук живёт на tid, отличном от
  main looper'а; action-handler attackhook выполняется на том же tid, что и тик.
  Значит планировщик в хуке тика гонит клики строго с игрового потока.
- 20 tps ⇒ максимум один клик на тик ⇒ диапазон 1..20 CPS (совпадает с лимитом слайдеров).
- `0x60a0978` (кандидат-драйвер рендер-пути) отвергнут: не доказано, что renderCamera
  исполняется на игровом потоке; 0x66f338c отвергнут: это специализированная сетевая
  функция (NetworkIdentifier + пакет), а не общая очередь главного потока.
- Хук цепочкой: pl::memory::hook (GlossHook) ведёт `std::set<HookElement>` с
  приоритетами и rebuildChain — несколько detour на одну функцию поддерживаются;
  каждый вызывает свой orig. autototem (тик) + автокликер (тик) сосуществуют.
- Порядок установки не важен благодаря разделению верификации:
  - автокликер: base от entry getLocalPlayer (никто, кроме нас, его не хукает);
    тик — по vtable-данным (entry мог быть переписан autototem раньше нас);
  - autototem: base от entry handleActorEvent 0x654a460 (слот 0x230, никто не хукает);
    тик — по vtable-данным (entry мог быть переписан нами раньше него).

## §4. Захват ClientInstance: хук CI::getLocalPlayer

- `0x5f0f440` — CI::getLocalPlayer, vtable слот +0x108 (релокации: подтверждено).
- Прямых BL-вызовов нет — только vtable-dispatch → inline-хук безопасен.
- Entry 16 байт: `ff 43 01 d1 fd 7b 03 a9 fd c3 00 91 f3 23 00 f9` — верифицируется
  перед установкой (мы — единственный хук этой функции).
- Хук: атомарные store указателя + timestamp + ревалидация по слотам 0x108/0xa48;
  freshness 500 мс перед каждым кликом (в геймплее getLocalPlayer зовётся каждый кадр;
  после выхода из мира CI считается просроченным и не разыменовывается).

## §5. Потоки и безопасность

- Хук тика: две atomic-loads (armed/gate) на пустом ходу; планировщик и клики —
  только на игровом потоке; JNI-сеттеры — атомарные store'ы.
- Клик: ревалидация vtable CI + freshness; vtCall-геттеры через heapVtableOf
  (isReadable-гейт); вокруг вызова — gSyntheticAttackDepth++/-- (RAII-подобно).
- Случайный CPS: xorshift32 на игровом потоке (сид — монотонные часы^tid), интервал
  1000/cps мс; next += interval; при now >= next+interval — ресинк (без burst).
- fail closed: единственная попытка установки на процесс; несовпавшая сигнатура →
  мод не ставится; armed/gate по умолчанию false; гейт пушится только из updateHud
  при строгом подтверждении геймплейного HUD (без shouldForceGlobalModMenu-фолбэка).

## §6. CPS Display и синтетика

- attackhook инкрементит общий g_attackSequence на 0x5efd0b4(action 0x44/0x60) и на
  LocalPlayer::swing. Java-трекер парит нативные события только с реальными touch-down
  краями → синтетика без тача не считается, а «припаривание» к пальцу джойстика дало бы
  фантомный holdPointerId (проблема v1, решалась приостановкой poll).
- v2: attackhook при `gSyntheticAttackDepth != 0` НЕ инкрементит sequence (оба хука);
  автокликер ведёт собственный атомарный счётчик; Java опрашивает его дельту
  (AutoClickerMod.consumeClickDelta) в pollNativeAttacksLocked и кормит addClickLocked
  напрямую. Пауза edge-pairing удалена. Базлайн счётчика ресинкается при активации
  CPS-вида (refreshActiveLocked → resetClickCounter).
