#pragma once

#include <atomic>
#include <cstdint>

// Shared between the Auto Clicker (producer) and the attack CPS counter hooks
// (consumer) inside libinbuiltmods.so.
//
// The Auto Clicker dispatches synthetic attacks by calling the shared touch
// attack action handler (RVA 0x5efd0b4) directly from the game thread. That
// call runs through the attackhook.cpp detours, which must not count it: a
// synthetic click has no touch edge to pair with on the Java side and is
// reported through the AutoClicker native counter instead.
//
// The depth (not a flag) survives nested re-entry: the handler itself may
// reach LocalPlayer::swing, which is hooked by the same counter.
inline std::atomic<uint32_t> gSyntheticAttackDepth{0};
