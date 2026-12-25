# NoRender — заметки по реверсу (libminecraftpe.so 1.21.80)

## Эффекты

- Компонент эффектов моба: `0xaf84268(Mob*)` → возвращает ptr компонента;
  в компоненте `[0]`=begin, `[8]`=end вектора записей, stride 0x80,
  индекс = id эффекта. Активность записи: `entry[0] != *(u32*)0xec98170`
  (проверка `0xab84adc`); сигнал лежит в .bss (rela 0xeb6ca08 → 0xec98170).
- id эффекта: `0xab7daa8` = `ldr w0,[x0,#8]; ret`.
- Синглтоны MobEffect (.bss): тошнота (9) 0xec97f68, слепота (15) 0xec97f98,
  night_vision (16) 0xec97fa0, тьма (30) 0xec98008.
- Все потребители слепоты/тьмы/тошноты в клиентском коде опрашивают
  hasEffect (0xaf65ca4) / getEffect (0xaf65d1c); прямых читателей вектора
  записей для этих id в рендере не найдено. Возможный запасной вариант —
  гашение записей в тик-хуке (entry[0] = *0xec98170), v1 не используется.

## Туман

- renderFog 0x7459ea4 — метод LRP-подобного рендер-объекта (x0 = this,
  сохраняется в x19), вызывается напрямую из slot9 0x7459b68 ← 0x5f125b8.
- LRP-поля: target +0x1050/+0x1058/+0x1060/+0x1068 (инициализация в
  конструкторе 0x7471a0c: 4.0f/4.0f, остальное 0), current
  +0x1054/+0x105c/+0x1064/+0x106c (копируются в renderFog);
  фактор эффектов +0xf30/+0xf34 (0x7475abc), сглаживание +0x107c (лимит
  +0xd14), цвет +0x1258..+0x1294 (0x7475bf4), region fog [x19+0x12e8],
  [x19+0xa30] (level/camera), [x19+0x11c8]/+0x11d0 (лямбда vtable 0xe6fd98),
  [x19+0x1178] (vtable+0xb00), бленд через 0x712b564/0x70b49cc (+0xe8c).
- В 0x074-регионе писатели target-полей +0x1050..+0x1068 не найдены (кроме
  конструктора и копии в renderFog) — туманные дистанции, судя по всему,
  приезжают извне (PerFrameConstants / погода / биом) и в v1 не нужны.

## Константы кадра (план Б, если ранний return не уберёт туман)

- Глобал 0xec1b338 → объект ~0x590 (аллокация+init в 0x5f796xx, запись
  [0xec1b338] на 0x5f796b4); конструктор класса 0xd1eccd0.
- Подъобъект хэндлов +0x248 (функция 0xd1ee4b4): map в [+0x248+8], ключи по
  хэшам строк; TIME→+0x10, VIEW_POS→+0x18, FOG_COLOR→+0x20, FOG_CONTROL→+0x28,
  RENDER_DISTANCE→+0x30 (т.е. в объекте: FOG_COLOR = [parent+0x268],
  FOG_CONTROL = [parent+0x270]). Lookup 0xd1f791c, type-check 0xd1f7444
  (FOG_COLOR/FOG_CONTROL — тип 2, RENDER_DISTANCE — тип 1, TIME — тип 4).
- Пример int-сеттера константы: 0xd1eeefc (x0 = parent+0x318, x1 = хэндл,
  x2 = &значение; `x8=[x0+0x38]; w10=[x2]; x9=[x8+0x30]; if (*x9 != w10)
  { *x9 = w10; [x8+0x29]=1 }`), использование из 0x7418604 и 0x73a7a78.
  Float-сеттер — 0xd1eeed8 (s0 = значение; вызовы 0x5e09c94/0x73a7a78),
  vec-сеттеры ищутся рядом (0xd1eee00–0xd1ef000).

## Инструменты

`disrange.py <addr_hex> <len_hex>`; `blfind.py <target>`; `ufield.py <lo> <hi>
<prefix>`; `relafind.py addend|offset <val>`; `vtrel.py <lo> <hi>`. Все скрипты
в `F:\Users\1\AppData\Local\Temp\opencode\`, цель — `F:\Users\1\Desktop\libminecraftpe.so`.
