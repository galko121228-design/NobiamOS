#pragma once
#include <mutex>
#include "pl/legacy/Gloss.h"

// Several inbuilt mods hook through Gloss; make sure it is initialised exactly once per process.
inline void glossInitOnce() {
    static std::once_flag flag;
    std::call_once(flag, [] { GlossInit(true); });
}
