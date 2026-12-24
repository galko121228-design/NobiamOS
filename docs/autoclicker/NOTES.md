# Auto Clicker — заметки по реализации

## Компоненты
- `app/src/main/cpp/inbuiltmods/src/autoclicker/autoclicker.cpp` — нативный модуль:
  захват CI (хук 0x5f0f440), `nativeClick` → press-рутина 0x5efa140(CI), fail-closed
  верификация всех адресов.
- `nativemod/AutoClickerMod.java` — планировщик (main looper): разгон min→max за 3 с,
  гейт геймплейного HUD (как Quick Drop), вызов nativeClick, отчёт в CPS-трекер.
- `overlay/AutoClickerOverlay.java` — плавающая кнопка-тумблер (иконки
  ic_autoclicker_enabled/disabled — зелёное/серое перекрестие).
- Интеграция: ModIds.AUTO_CLICKER, InbuiltModuleProvider (слайдеры auto_clicker_min_cps /
  auto_clicker_max_cps), InbuiltModManager (префы, clamp 1..20, дефолты 5/10),
  InbuiltOverlayManager (show/hide + applyAutoClickerState), MinecraftActivity
  (applyAutoClickerPreference, onPause/stop), MinecraftVersionCompatibility
  (hasAutoClickerProfile), CMakeLists.

## Семантика тумблера
- Переключатель в меню модов = добавление мода: показывает/прячет кнопку И
  запускает/останавливает движок кликов (persisted).
- Плавающая кнопка = тот же persisted-тумблер: тап меняет
  InbuiltModManager.setInbuiltModEnabled + applyAutoClickerState (кнопка остаётся на
  экране в обоих состояниях, иконка отражает состояние через tick()).
- После перезапуска с включенным модом клики возобновляются (restorePersisted →
  handleModToggle → applyAutoClickerPreference).

## Гейты клика (три слоя)
1. Java: isGameplayHudActive() — hud screen открыт, меню/пауза закрыты (fallback
   shouldForceGlobalModMenu → true, как у Quick Drop).
2. Native freshness: с момента последнего захвата CI прошло < 500 мс.
3. Native гейты самой press-рутины 0x5efa140 (внутренние проверки экранов игры);
   при их провале рутина сама шлёт сброс action — это штатный путь отпускания кнопки.

## Правка autototem (важно!)
В autototem.cpp install-проверка entry-байтов getLocalPlayer/getSender заменена на
проверку данных vtable (kCiVtableRva = 0xe5f65a0). Причина: наш хук на getLocalPlayer
меняет entry-байты; без правки autototem, устанавливаясь после автокликера, fail closed.
Порядок установки модулей теперь не влияет на верификацию обоих.

## Разгон CPS
currentCps(now) = min + (max−min)·min(1, (now−rampStart)/3000 мс); интервал следующего
клика = 1000/currentCps. max<=min → константный min. Диапазон изменений применяется
на лету (syncRange после каждого слайдера; значения читаются на каждом тике).

## Логи (logcat)
- `AutoClicker`: «hooked: base=… getLocalPlayer=… press=… action=…»; «click #N (ci=…)»
  (первые 5 и далее каждый 25-й); ошибки верификации — LOGE.
- `AutoClickerMod`: ошибки инициализации нативной библиотеки.

## Известные ограничения
- Профиль только 1.21.80 (hasAutoClickerProfile), иначе мод не появляется/не ставится.
- Пока мод активен, ручные нажатия кнопки атаки не учитываются CPS Display
  (edge-pairing приостановлен, считаются только клики мода) — осознанный компромисс,
  чтобы фантомная спарка не ломала счётчик (см. EVIDENCE §6).
- Строки только EN (как у freelook/auto_totem; фолбэк на дефолтную локаль).
