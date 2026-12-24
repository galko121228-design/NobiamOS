# Auto Clicker — заметки по реализации (v2)

## Компоненты
- `cpp/inbuiltmods/src/common/synthetic_attack.h` — общий inline-атомар
  `gSyntheticAttackDepth`: >0, пока автокликер гонит синтетическую атаку через
  общий обработчик (одна libinbuiltmods.so — оба модуля видят одну переменную).
- `cpp/inbuiltmods/src/autoclicker/autoclicker.cpp` — нативный движок: хук захвата
  CI::getLocalPlayer (слот 0x108), цепной хук LocalPlayer::tick (слот 25, игровой
  поток, 20 tps) с планировщиком (случайный CPS из [min,max] перед каждым кликом,
  next += interval, ресинк без bursts) и прямым вызовом
  `0x5efd0b4(CI, &0x44, source, context)`; собственный атомарный счётчик кликов.
- `cpp/inbuiltmods/src/attackhook/attackhook.cpp` — при `gSyntheticAttackDepth != 0`
  оба счётных хука (swing + action) не инкрементят общий sequence.
- `cpp/inbuiltmods/src/autototem/autototem.cpp` — симметричная правка: base от entry
  handleActorEvent (0x654a460, слот 0x230), тик проверяется по vtable-данным.
- `nativemod/AutoClickerMod.java` — мост: `setArmed` (кнопка), `setGate` (гейт из
  updateHud), `syncRange` (слайдеры), `consumeClickDelta`/`resetClickCounter` (poll
  счётчика для CPS Display); установка хука асинхронная, после установки пушит всё
  накопленное состояние.
- `overlay/AutoClickerOverlay.java` — плавающая кнопка: тап = armed ON/OFF (runtime),
  подсветка акцентом (PersonalizationManager), free-drag + долгое нажатие (слайдер).
- `overlay/BaseOverlayButton.java` — `isFreeDragEnabled()`: drag вне HUD editor в
  WM-пути (fallback-путь умел всегда), drag ≠ tap (OverlayTap), позиция сохраняется.
- `overlay/InbuiltOverlayManager.java` — гейт `updateAutoClickerGate()` в updateHud
  (10 Гц, по изменению, лог AutoClickerModGate), сброс gate в setResumed(false),
  handleModToggle: выключение модуля → disarm.
- `core/minecraft/MinecraftActivity.kt` — applyAutoClickerPreference (не дизармит на
  resume), onPause/stop → setArmed(false).

## Семантика состояния
- Тумблер меню (persisted) = существование плавающей кнопки. Движок им НЕ запускается.
- Плавающая кнопка = runtime armed (не persisted): тап вкл/выкл, всегда стартует OFF;
  форс-сброс при выключении модуля, onPause, stopInbuiltModServices.
- Гейт (runtime) = «сейчас можно кликать»: только confirmed gameplay HUD без меню,
  чата, редактора, скрытых контролов и клавиатуры. Клик = armed && gate.

## Гейты клика (слои)
1. Java updateHud (10 Гц): `resumed && overlaysEnabled && !hudEditorMode &&
   !launcherControlsHidden && isModActive(AUTO_CLICKER) && !modMenu.isMenuShowing()
   && isConfirmedGameplayHudStrict() && !isKeyboardInputActive()` — без
   shouldForceGlobalModMenu-фолбэка (fail closed).
2. Native freshness: захват CI свежее 500 мс + ревалидация vtable (0x108/0xa48).
3. Native armed/gate атомики; случайный CPS ∈ [min,max] перед каждым кликом.

## Правка autototem (важно!)
Автокликер ставит ВТОРОЙ хук на LocalPlayer::tick (GlossHook-цепочка). Чтобы порядок
установки модулей не mattered: у autototem base теперь считается от entry-байтов
handleActorEvent (никем не хукается), а тик сверяется по данным vtable
(слот 25 == base+0x6540bf4) — inline-хук меняет entry функции, но не слоты vtable.
У автокликера зеркально: base от entry getLocalPlayer (его единственный хук — он сам),
тик и обработчик — по vtable-данным и BL-связи (0x5efa20c «aa 0b 00 94» → 0x5efd0b4).

## Логи (logcat)
- `AutoClicker`: «AutoClicker hooked: base=… getLocalPlayer=… tick=… action=… (bl=…)»;
  «armed=…»/«gate=…»/«range=[…,…]» (сеттеры); «clicks started/stopped (tid=…)»;
  «click #N (ci=…, tid=…)» (первые 3 и далее каждый 25-й); «ClientInstance captured»;
  ошибки верификации — LOGE.
- `AutoClickerMod`: «armed=…», «gate=…», «native hook ready».
- `AutoClickerModGate`: причина allow/refuse при каждом изменении гейта.

## Известные ограничения
- Профиль только 1.21.80 (hasAutoClickerProfile), иначе мод не ставится (fail closed).
- Максимум 20 CPS (тиковая сетка драйвера = частота тика игры).
- Клик квантуется по тикам (шаг 50 мс): интервал точный, момент клика — в пределах
  тика; средняя скорость выдерживается точно, догоняющих всплесков нет.
- В контексте «не MinecraftActivity» (теоретический fallback-путь) движок не
  запускается — гейт никто не открывает (fail closed).
- Строки только EN (как у freelook/auto_totem; фолбэк на дефолтную локаль).
