# STATE — AutoTotem Rebuild

## Meta
- Branch: `autototem-rebuild`
- Binary: `libminecraftpe.so` (1.21.80, ELF RVA)
- Notes: `docs/autototem/NOTES.md` (живой журнал), `docs/autototem/EVIDENCE.md` (доказательства)

## Status: CODE WRITTEN, WAITING FOR CI + IN-GAME TEST
- [x] Триггер CONFIRMED: LocalPlayer::handleActorEvent (slot 70, 0x654a460), 0x41.
- [x] Offhand getter/setter CONFIRMED: 0xaf736fc / 0xaf736f4.
- [x] isTotem CONFIRMED: 0xb9e2b60 + HashedString [0xeb6d1a0] (hash 0x4f6f857bc820ff04).
- [x] Инвентарь: Inventory+0x140/+0x148, stride 0x98; маппинг слотов cid 28 (0..8), cid 29 (idx 9..35 → slot idx-9).
- [x] Запрос: makePlace 0xabb2934 / makeSwap 0xabb2a0c, guard/add/finish.
- [x] `autototem.cpp` переписан с нуля (хуки tick + handleActorEvent, pending-окно, Place/Swap по состоянию offhand).
- [ ] CI Android CI (зелёный?)
- [ ] Тест в игре по 9 сценариям (только на устройстве)
- [ ] Автокликер (ветка `autoclicker` от `autototem-rebuild`)

## Implementation summary
- Хук 1: LocalPlayer::tick (slot 25, 0x6540bf4) → разбор pending.
- Хук 2: LocalPlayer::handleActorEvent (slot 70, 0x654a460): eventId&0xff == 0x41 → pending 1000 мс.
- tryRefill: offhand = getOffhand(self); isTotem(offhand) → ждать; иначе поиск тотема в 36 слотах;
  offhand пуст (handle null) → Place(amount=count, src→offhand); иначе Swap(src↔offhand); cooldown 500 мс.
- Все хелперы верифицируются по entry-байтам; totem HashedString проверяется по хэшу; иначе fail closed.
- Логи: tag `LeviAutoTotem` (событие, отправка Place/Swap, причины отказа).

## Next
1. push ветки `autototem-rebuild`, дождаться Android CI.
2. Пользователь ставит APK (собирает сам/из CI-артефакта), тестирует 9 сценариев, присылает logcat `LeviAutoTotem`.
3. По логам поправить (если нужно): порядок/окно, amount, отказ сервера.
4. Затем ветка `autoclicker` (CPS-модуль: 1..20, ramp 2 сек, сброс на мин, только в игре).
