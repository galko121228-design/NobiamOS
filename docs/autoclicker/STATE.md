# Auto Clicker — рабочий журнал (ветка `autoclicker`)

## Цель (формулировка пользователя)
Модуль «Автокликер» в мод-меню: тумблер в меню = модуль включён (плавающая кнопка видна);
тап по кнопке = armed ON/OFF (без удержания); подсветка ON акцентным цветом приложения;
настройки min/max CPS (случайный CPS в диапазоне на каждый клик, без разгона); кнопка
перетаскивается (drag ≠ тап), позиция сохраняется; клики — игровое действие (удар) из
игрового потока, кнопка атаки не нажимается/не зажимается сама; во время автокликов можно
свободно играть; не кликает в инвентаре/чате/паузе/мод-меню и при сворачивании; клики
попадают в счётчик CPS; ровный интервал; UI-поток не блокируется; без root/Accessibility.

## Архитектура v2 (переработка v1 целиком)

- **Драйвер — цепной хук `LocalPlayer::tick`** (vtable слот 25, 20 tps, игровой поток —
  тот же, где работает autototem; доказано в игре). Один тик = максимум один клик →
  диапазон 1..20 CPS. GlossHook строит цепочку detour'ов: хуки autototem и автокликера
  сосуществуют, порядок установки не важен.
- **Клик = прямой вызов `0x5efd0b4(CI, &actionId=0x44, source, context)`** из тика.
  source/context = `CI->vt[0x618]()->vt[0xa10]()/vt[0xa18]()` — те же объекты, что
  передаёт путь кнопки атаки (0x5efa1c8..0x5efa1f8). Press-рутина 0x5efa140 НЕ
  вызывается → input-state (vt[0xaf0], *(CI+0x198)) не трогается, кнопка атаки не
  «зажимается», игрок сохраняет полный контроль.
- **Планировщик в native (атомики)**: перед каждым кликом случайный целый CPS из
  [min,max]; `nextClickAt += 1000/cps` мс; при отставании (лаг) — ресинк без bursts;
  сброс расписания при остановке. Ramp v1 удалён.
- **Флаг синтетики** `gSyntheticAttackDepth` (общий заголовок `common/synthetic_attack.h`,
  inline-атомар в одном libinbuiltmods.so): атака идёт через детур attackhook — его хуки
  (swing + action) при флаге не инкрементят общий sequence; Java опрашивает собственный
  счётчик автокликера (`nativeGetClickCount`) и кормит AttackCpsTracker напрямую.
- **Захват CI** — хук `CI::getLocalPlayer` (слот 0x108): атомарные store указателя +
  timestamp; ревалидация по vtable-слотам и freshness 500 мс перед каждым кликом.
- **Гейт (fail closed)**: `updateHud` (10 Гц) пушит `nativeSetGate` только при
  `resumed && !hudEditorMode && !launcherControlsHidden && isModActive && !modMenu &&
  isConfirmedGameplayHudStrict() && !isKeyboardInputActive()`; без фолбэка
  «shouldForceGlobalModMenu → true». `onPause`/`hideAllOverlays` → armed=OFF + gate=OFF.
- **Разделение состояния**: тумблер меню (persisted) = существование кнопки; armed
  (runtime, кнопка) = работает ли движок; при выключении модуля armed сбрасывается.

## Верификация (fail closed, порядок установки не важен)

- Base якорь автокликера — entry-байты `CI::getLocalPlayer` (единственный хук — наш
  собственный; проверка до установки).
- Тик проверяется по ДАННЫМ vtable (слот 25 == base+0x6540bf4): autototem мог уже
  переписать entry цепочкой GlossHook — слоты vtable не переписываются никогда.
- Обработчик 0x5efd0b4 проверяется через BL-связь: байты `aa 0b 00 94` на base+0x5efa20c
  (статический код внутри press-рутины, никем не хукается) → цель base+0x5efd0b4.
  Entry-байты самого обработчика НЕ проверяются: attackhook легитимно его хукает.
- Симметричная правка autototem: base теперь от entry `handleActorEvent` 0x654a460
  (никем не хукается), тик — по vtable-данным (раньше entry-байты тика).
- CI vtable данные: +0x108/+0xa48 (валидация CI) и +0x618/+0xa10/+0xa18 (путь клика).

## Статус: v2 собрана (CI green), ожидает теста в игре

- [x] Реверс: рецепт 0x5efa1c8..0x5efa20c (BL на 0x5efd0b4 подтверждён дизассемблером);
      0x5efd0b4 читает action id только из *x1 (671 инстр., см. EVIDENCE §2);
      потоки: игровой = поток тика (autototem).
- [x] Native: `common/synthetic_attack.h`, `autoclicker.cpp` v2 (драйвер-тик, прямой
      вызов, планировщик, счётчик), правка `attackhook.cpp` (флаг), правка autototem
      (якорь handleActorEvent + тик по vtable-данным).
- [x] Java: `AutoClickerMod` = мост (setArmed/setGate/syncRange/consumeClickDelta);
      `AttackCpsTracker` без паузы edge-pairing, poll синтетики; `AutoClickerOverlay`
      armed-тумблер + акцентная подсветка; `BaseOverlayButton.isFreeDragEnabled()`
      (drag вне HUD editor в WM-пути, как уже было в fallback-пути); гейт в
      `InbuiltOverlayManager.updateHud` + сброс в setResumed(false); onPause → disarm;
      `MinecraftActivity.applyAutoClickerPreference` не дизармит при простом resume.
- [x] Статические проверки (check_autoclicker.py): баланс скобок, non-ASCII — ok.
- [x] CI собрал APK (ветка `autoclicker`, коммит e777d55; правка после первого
      падения: effectively-final локали в setRange-лямбде).
- [ ] Тест в игре (см. «Критерии приёмки» ниже). До подтверждения — «работает» НЕ писать.

## Критерии приёмки (тест в игре)
1. Тумблер меню → кнопка видна; тап по кнопке → подсветка акцентом + клики; повторный
   тап → остановка (серая).
2. 10 CPS / 10 с ≈ 100 ударов (счёт по мобам/логам «click #N»), случайный CPS в [min,max]
   без разгона; слайдеры применяются на лету.
3. Кнопка атаки НЕ нажимается/не зажимается сама; во время автокликов можно свободно
   играть (перемещение, поворот, ломание).
4. Инвентарь/чат/пауза/мод-меню → клики прекращаются мгновенно; вернулся в HUD →
   продолжаются (гейт 10 Гц, лог AutoClickerModGate).
5. Сворачивание (onPause) → клики прекращаются; возврат — armed остаётся OFF (безопасно).
6. CPS Display считает клики автокликера (без пауз edge-pairing, без фантомов от
   пальцев джойстика).
7. Drag кнопки перемещает (позиция сохраняется), тап — не перемещает; долгое нажатие —
   слайдер настроек (размер/прозрачность/замок).
8. Autototem продолжает работать при любом порядке включения модулей (общий хук тика).
9. Logcat: `AutoClicker hooked: base=… tick=… action=… (bl=…)`, «clicks started/stopped
   (tid=…)» — tid совпадает с tid тика autototem (игровой поток).

## Ключевые адреса (RVA 1.21.80)
| Что | RVA |
|---|---|
| LocalPlayer::tick (драйвер; vtable слот 25 = 0xc8/8; цепочка с autototem) | 0x6540bf4 |
| LocalPlayer::handleActorEvent (якорь autototem; слот 0x230) | 0x654a460 |
| ClientInstance vtable (данные) | 0xe5f65a0 |
| CI::getLocalPlayer (хук захвата; vtable +0x108) | 0x5f0f440 |
| CI::getSender (валидация CI; +0xa48) | 0x5f2a594 |
| CI source-holder getter (+0x618) | 0x5f1dc48 |
| Holder::source getter (+0xa10) | 0x5f25688 |
| Holder::context getter (+0xa18) | 0x5f29e84 |
| Attack press routine (НЕ вызываем; BL-сайт внутри на +0xc0) | 0x5efa140 |
| BL «aa 0b 00 94» → action handler (верификация обработчика) | 0x5efa20c |
| Shared attack action handler (вызываем напрямую; хук attackhook) | 0x5efd0b4 |

## Открытые вопросы
- Нет. Клик-путь доказан; при провале теста в игре — смотреть логи gate/tid и
  поведение CPS-счётчика.
