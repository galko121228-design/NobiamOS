# NoRender — встроенный модуль (ветка `autoclicker`)

## Что делает

Убирает визуальный туман и экранные эффекты слепоты, тьмы и тошноты:

- **No Fog**: туман (обычный, подводный, лавовый, биомный) не должен отображаться.
- **No Blindness/Darkness**: слепота (id 15) и тьма (id 30) не должны затемнять экран.
- **No Nausea**: тошнота (id 9) не должна действовать на экран (повороты/качание).

Игровая логика не меняется: эффекты остаются на игроке, таймеры идут, в память
игры модуль не пишет. При выключении — полный pass-through в оригинальные
функции.

## Архитектура v1 (текущая)

Три хука (GlossHook, fail closed, один install на процесс):

- **`renderFog` RVA 0x7459ea4** — ранний `return` при `enabled`. Это проход
  кадра, который считает фактор/цвет тумана и выставляет константы кадра
  (FOG_CONTROL/FOG_COLOR); пропускаем его целиком.
- **`Mob::hasEffect` RVA 0xaf65ca4** — при `enabled` и id эффекта 9/15/30
  отвечает `false`.
- **`Mob::getEffect` RVA 0xaf65d1c** — при `enabled` и id 9/15/30 отвечает
  `nullptr`.

id эффекта читается по смещению +8 в MobEffect — ровно как в геттере игры
(RVA 0xab7daa8: `ldr w0, [x0, #8]; ret`).

Все найденные потребители слепоты/тьмы/тошноты (предикаты зрения, камера,
view bobbing, HUD, lightmap) опрашивают эффекты через hasEffect/getEffect —
хуки их закрывают.

## Верификация (fail closed)

- База образа — из динамического загрузчика (`dl_iterate_phdr`), затем
  проверка ELF-магии и точных entry-префиксов всех трёх хукаемых функций и
  id-геттера (байты в `norender.cpp`). Несовпадение → модуль не ставится.
- Один install на процесс (`g_installAttempted` CAS), откат уже поставленных
  хуков при ошибке.
- На игровых потоках — только атомарные загрузки и чтение u32 по +8;
  JNI-сеттер — только атомарный store.

## Java-обвязка

`ModIds.NO_RENDER`, `NoRenderMod.java` (по образцу FullbrightMod, ретраи
инсталла), `InbuiltModuleProvider` (пункт меню, без плавающей кнопки и
оверлеев), `InbuiltOverlayManager.handleModToggle` + restore persisted,
`MinecraftActivity.applyNoRenderPreference()` (refreshModMenu, onPause,
stopInbuiltModServices — везде выключение fail closed), профиль
`MinecraftVersionCompatibility.hasNoRenderProfile()` — только 1.21.80.

## Статус

- [x] Нативный модуль `norender.cpp` написан.
- [x] Java-обвязка, строки, CMakeLists.
- [x] Сборка в CI (ветка `autoclicker`, commit 4eea19f, run 51762279253 — success).
- [ ] Проверка в игре: туман исчезает; слепота/тьма/тошнота не действуют на
  экран; при выключении всё возвращается. **До подтверждения в игре модуль
  считается «не работает».**
- [ ] Если туман остаётся после раннего return — туман ставится из другого
  места (не из renderFog): следующий шаг — перехват записи констант кадра
  FOG_CONTROL/FOG_COLOR (глобал 0xec1b338 → +0x248, хэндлы FOG_COLOR
  [+0x268] / FOG_CONTROL [+0x270], сеттеры около 0xd1ee000–0xd1ef000) или
  подмена значений в LRP-полях тумана (+0x1050..+0x1068 target /
  +0x1054..+0x106c current).
