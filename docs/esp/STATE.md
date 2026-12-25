# ESP — встроенный модуль (ветка `autoclicker`)

## Что делает

Рисует поверх игры (отдельное окно-оверлей) для каждого **чужого игрока**, о
котором клиент знает: ник, 4 слота брони (цвет по материалу) и бокс тела.
Видно сквозь блоки — оверлей композитится над всем кадром игры.

- Ник читается из рендерера тега (renderer+0x10, libc++ std::string).
- Броня — `ActorEquipmentComponent::getItem(actor, 0..3)` (RVA 0xb0730c8),
  материал — по id-строке внутри объекта Item («diamond_helmet», ...).
- Бокс тела — оценка: высота тега × 6.2, ширина = 0.42 × высота (таг сам
  уменьшается с дистанцией → всё масштабируется с расстоянием).
- Только RTTI «6Player»: свой игрок («11LocalPlayer») и мобы исключаются;
  неизвестные типы логируются (один раз на тип, тег LeviEsp).

## Архитектура v1

Хук `HudNameTagRenderer::render` (vtable slot 17 «15NameTagRenderer», RVA
0x5e0c8f0) — та же функция, что у nametag-иконки (мульти-хуки цепочкой,
как у autototem+autoclicker на LocalPlayer::tick). Игра сама делает
проекцию мир→экран и сглаживание: после orig читаем прямоугольник тега из
6-го аргумента. Записи протухают за 250 мс — игрок скрылся из рендера
(за камерой, пауза) → надпись исчезает.

Ограничение v1: игрок на присяде/под невидимостью — ваниль не рисует тег →
нет записи. Расширение (свой конвейер: список игроков из тика + якоря
`FUN_06958810`/NDC `actor+0x31c` из хука 0x5f0c904) — в планах (v2).
Вариант B (3D-модели сквозь блоки, отключение depth-теста в RHI) —
отдельное большое исследование, отложено.

## Верификация (fail closed)

- Резолв render-слота через vtable + проверка entry-байтов (общие с
  nametag-модулем); getItem — по сигнатуре armor-модуля + проверка 44
  entry-байтов. Несовпадение → модуль не ставится (fail closed).
- Один install на процесс (`g_installAttempted` CAS).
- На рендер-потоке только чтения + вызов getItem (тот же вызов, что делает
  HUD брони; обёрнут в try/catch на разбор мира).
- Писатель (render-поток) берёт mutex try_lock; читатель (UI-поток) —
  короткий lock в `nativeFillEsp`.

## Java

`EspMod.java` (init/setEnabled/ретраи, по образцу NametagMod),
`EspOverlay.java` (окно TYPE_APPLICATION_PANEL not-touchable, цикл
Choreographer, отрисовка текст/квадраты/бокс; suspend при вводе текста —
по образцу NametagOverlay), обвязка: `ModIds.ESP`, провайдер (без
оверлей-кнопки), InbuiltOverlayManager (toggle + restore persisted),
`MinecraftActivity.applyEspPreference()/ensureEspOverlay()` (refreshModMenu,
onPause setActive(false), stopInbuiltModServices, onDestroy — везде
выключение fail closed), `MinecraftVersionCompatibility.hasEspProfile()`
(1.21.80 only), CMake, строки.

## Статус

- [x] Натив + Java + обвязка написаны.
- [x] Сборка в CI (ветка `autoclicker`, commit 72b4ebc — success).
- [ ] Проверка в игре: ники/броня/боксы чужих игроков сквозь стены,
  масштаб по дистанции, нет лишних сущностей, свой игрок не показывается,
  выключение убирает всё. **До подтверждения — «не работает».**
- [ ] Если игроки не отображаются: смотреть logcat LeviEsp — там будет
  RTTI-имя реального класса чужих игроков (ожидаю «6Player») и/или ошибки
  резолва.
