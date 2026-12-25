# NoRender — доказательства (libminecraftpe.so 1.21.80)

Адреса — RVA (файл = vaddr для .text; см. маппинг секций ниже). Инструменты:
capstone-дизасм `disrange.py`, сканы `ufield.py`/`blfind.py`/`relafind.py`.

## §1. Маппинг адресов

- `.text` vaddr 0x49a4d20 == file offset (исполнимый код: RVA = load-relative).
- С `.data.rel.ro` (vaddr 0xe4cb4a0) и далее файловый смещение = vaddr − 0x1000.
- Ghidra-адрес = RVA + 0x100000.

## §2. hasEffect / getEffect (RVA 0xaf65ca4 / 0xaf65d1c)

```
0x0af65ca4  stp x29,x30,[sp,#-0x20]! ; stp x20,x19,[sp,#0x10] ; mov x29,sp
0x0af65cb0  mov x20, x1                       ; x20 = MobEffect*
0x0af65cb4  bl  0xaf84268                     ; x0 = компонент эффектов (по Mob*)
0x0af65cb8  cbz x0, 0xaf65d18                 ; нет компонента -> false
0x0af65cc0  mov x0, x20 ; bl 0xab7daa8        ; id эффекта: ldr w0,[x0,#8]; ret
0x0af65cc8  ldp x8, x9, [x19]                 ; begin/end вектора записей
0x0af65cd0  cmp x9, x10, asr #7               ; границы по id*0x80
0x0af65ce0  add x0, x8, x9, lsl #7            ; entry = begin + id*0x80
0x0af65ce8  bl  0xab84adc                     ; активна ли запись: entry[0] != *0xec98170
0x0af65cf0  ldr x8,[x19]; cset w0, ne
```

`getEffect` — та же схема, но возвращает `entry` (begin + id*0x80) или 0.
Сигнатуры: `bool hasEffect(Mob*, MobEffect*)`, `void* getEffect(Mob*, MobEffect*)`.
Entry-префиксы (байты, 40 байт) зашиты в `norender.cpp`.

## §3. Потребители эффектов идут через hasEffect/getEffect

`blfind 0xaf65ca4` — 62 вызова, `blfind 0xaf65d1c` — 23 вызова. Прямых
читателей синглтонов MobEffect, минующих эти две функции, не найдено
(синглтоны: тошнота 0xec97f68, слепота 0xec97f98, night_vision 0xec97fa0,
тьма 0xec98008). Примеры потребителей слепоты/тьмы (все через hasEffect):

```
0x0747e2a0  predикат зрения: adrp x8,0xec97000; add x8,#0xf98 (синглтон слепоты)
            ldr x1,[x8]; bl 0xaf65ca4
0x07478a08  adrp x8,0xec97000; add x8,#0xf98; ldr x1,[x8]; bl 0xaf65ca4
0x07485f30  ldr x8,[0xeb6e3e8]; ldr x1,[x8]; bl 0xaf65ca4
0x07413db0  ldr x1,[0xeb68038]; bl 0xaf65ca4  (и второй эффект на 0x07413de0)
```

Тошнота: единственная ссылка на синглтон — регион регистрации (0xab7f0cc),
потребителей-прямых читателей нет — только hasEffect/getEffect.

## §4. renderFog (RVA 0x7459ea4)

Вызывается напрямую из slot9 0x7459b68 (`bl 0x7459ea4`, `x0 = [x19+0x300]`),
который вызывается из 0x5f125b8. Порядок внутри:

```
0x07459ecc  bl 0x7460358                     ; fog pre-pass (поля +0xa30/+0x43c/+0x624...)
0x07459ed0  ldr s0..s3,[x19,#0x1050..#0x1068]; копия target -> current (+0x1054..+0x106c)
0x07459ef4  bl 0x7475abc                     ; фактор эффекта (+0xf30/+0xf34)
0x07459f5c  ldr x8,[x19,#0x12e8]             ; region fog (если есть)
0x07459fb8  bl 0x7475bf4                     ; цвет тумана (→ блок +0x1258)
0x07459fc4  ldr x0,[x19,#0x11c8]             ; 0x71212ac(x0, x19+0x11d0, лямбда {vtable 0xe6fd98, x19})
0x0745a030  ldr x0,[x19,#0x1178]; vtable+0xb00  ; валидация
0x0745a078  bl 0x712b564(s0)                 ; 0x70b49cc(ptr+0xe8c,0,0x12,s0,10.0,11.5) + бленд
0x0745a17c  ret
```

Это единственный писатель FOG_CONTROL/FOG_COLOR-значений кадра, найденный в
рендер-пути (константы кадра: глобал 0xec1b338 → объект 0x590 с подъобъектом
хэндлов +0x248; строки «PerFrameConstants» 0x24b2b25, «FOG_CONTROL» 0x24b2b37,
«FOG_COLOR» 0x249c5c9, «RENDER_DISTANCE» 0x250f4c6). Ранний return хука
пропускает весь проход.

## §5. Entry-байты (зашиты в norender.cpp)

- hasEffect (40): `fd 7b be a9 f4 4f 01 a9 fd 03 00 91 f4 03 01 aa 6d 79 00 94 00 03 00 b4 f3 03 00 aa e0 03 14 aa 79 5f f0 97 68 26 40 a9`
- getEffect (40): `fd 7b be a9 f4 4f 01 a9 fd 03 00 91 f4 03 01 aa 4f 79 00 94 e0 02 00 b4 f3 03 00 aa e0 03 14 aa 5b 5f f0 97 68 26 40 a9`
- renderFog (64): `ff 83 02 d1 e8 33 00 fd fd 7b 07 a9 fd c3 01 91 f6 57 08 a9 f4 4f 09 a9 56 d0 3b d5 f3 03 00 aa c8 16 40 f9 a8 83 1e f8 23 19 00 94 60 52 50 bd e0 03 13 aa 61 5a 50 bd 62 62 50 bd 63 6a 50 bd`
- id-геттер (8): `00 08 40 b9 c0 03 5f d6`

## §6. Проверка в игре

Не выполнена. До подтверждения пользователем в игре (туман/слепота/тьма/
тошнота) модуль считается неработающим; см. STATE.md, план Б для тумана.
