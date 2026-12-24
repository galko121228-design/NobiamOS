# Auto Clicker — рабочий журнал (ветка `autoclicker`)

## Цель (формулировка пользователя)
Функция в клиенте: включаешь — мод сам кликает (атакует), не включена — не кликает.
Плавающая кнопка на экране как тумблер + настройки «от скольких до скольких CPS»
(слайдеры 1..20, плавный разгон от min к max после включения).

## Текущий статус: v1 написана, ожидает CI и теста в игре

- [x] Реверс пути атаки «как кнопка» (см. EVIDENCE.md).
- [x] Архитектура выбрана: захват CI через хук `CI::getLocalPlayer` + Java-планировщик
      на main looper + нативный вызов press-рутины `0x5efa140(CI)` (полный путь кнопки).
- [x] Native `autoclicker.cpp`: fail-closed верификация (tick entry → base; CI vtable
      данные; entry-байты getLocalPlayer/press/action), хук захвата (атомики),
      `nativeClick` с freshness-гейтом 500 мс + ревалидацией vtable.
- [x] Правка autototem: install-проверка entry-байтов getLocalPlayer/sender заменена на
      проверку данных vtable (слоты +0x108/+0xa48) — порядок установки модулей больше
      не влияет на верификацию (inline-хук меняет entry, но не слоты vtable).
- [x] Java: `AutoClickerMod` (планировщик + разгон 3 с + гейт геймплейного HUD),
      слайдеры Min/Max CPS (префы, clamp 1..20, default 5/10), `AutoClickerOverlay`
      (кнопка-тумблер, иконка зелёная/серая), интеграция в ModIds / Provider /
      OverlayManager / MinecraftActivity / CMakeLists / strings / drawables.
- [x] CPS Display: `AttackCpsTracker.notifySyntheticAttack()` считает клики мода;
      пока мод активен, edge-pairing poll приостановлен (иначе фантомная спарка с
      пальцами джойстика и фантомный holdPointerId).
- [x] Статические проверки (check_autoclicker.py): баланс скобок, non-ASCII, PRIxPTR — ok.
- [ ] CI собрать (ветка `autoclicker`, GitHub Actions).
- [ ] Тест в игре (см. «Критерии приёмки» ниже). До подтверждения — «работает» НЕ писать.

## Критерии приёмки (тест в игре)
1. Мод включён в меню → в мире с мобом в прицеле мод атакует сам; CPS Display показывает
   разгон от min к max.
2. Тап по плавающей кнопке → мгновенная остановка (иконка серая); повторный тап → снова
   кликает (зелёная).
3. В паузе/меню мод не кликает (гейт HUD + нативные гейты press-рутины).
4. Слайдеры применяются на лету (менять min/max во включенном состоянии).
5. Выход из мира/дисконнект → клики прекращаются (freshness 500 мс).
6. Logcat (теги `AutoClicker` / `AutoClickerMod`): «AutoClicker hooked: base=…»,
   «click #N (ci=…)».

## Ключевые адреса (RVA 1.21.80)
| Что | RVA |
|---|---|
| LocalPlayer::tick (для вычисления base; не хукаем) | 0x6540bf4 |
| ClientInstance vtable (данные) | 0xe5f65a0 |
| CI::getLocalPlayer (хук захвата; vtable +0x108) | 0x5f0f440 |
| CI::getSender (валидация; vtable +0xa48) | 0x5f2a594 |
| Attack press routine (вызываем на клик) | 0x5efa140 |
| Shared attack action handler (хук attackhook, CPS) | 0x5efd0b4 |

## Открытые вопросы
- Если press-рутина окажется «пер-кадровой» (hold), а не «пер-нажатию» — на тесте
  увидим неверный CPS/поведение; запасной путь — ручной рецепт гейтов + 0x5efd0b4
  (расписан в EVIDENCE.md §3).
