#include "pl/runtime/GameHooks.h"

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "pl/Logger.hpp"
#include "pl/memory/Hook.hpp"
#include "pl/memory/Signature.hpp"
#include "pl/memory/Vtable.hpp"
#include "pl/runtime/GameHookRules.h"

namespace pl::runtime {
namespace {

std::atomic_bool g_isPauseMenuOpen{false};
std::atomic_bool g_isHudScreenOpen{false};
std::atomic_bool g_isShowingMenu{false};
std::atomic_bool g_forceGlobalModMenu{true};
std::atomic_bool g_attackHookAvailable{false};
std::once_flag g_gameHooksOnce;
std::atomic_bool g_swingHookActive{false};
std::atomic_int g_swingLogBudget{40};

using AttackCallbackFn = std::function<void()>;
static AttackCallbackFn g_attackCallback;
static std::mutex g_attackCallbackMutex;

void (*orig_PauseMenuDtor)(void *) = nullptr;
void hook_PauseMenuDtor(void *_this) {
  g_isPauseMenuOpen.store(false, std::memory_order_relaxed);
  if (orig_PauseMenuDtor) {
    orig_PauseMenuDtor(_this);
  }
}

void (*orig_PauseMenuOpen)(void *) = nullptr;
void hook_PauseMenuOpen(void *_this) {
  g_isPauseMenuOpen.store(true, std::memory_order_relaxed);
  if (orig_PauseMenuOpen) {
    orig_PauseMenuOpen(_this);
  }
}

void (*orig_HudScreenDtor)(void *) = nullptr;
void hook_HudScreenDtor(void *_this) {
  g_isHudScreenOpen.store(false, std::memory_order_relaxed);
  if (orig_HudScreenDtor) {
    orig_HudScreenDtor(_this);
  }
}

void (*orig_HudScreenOpen)(void *) = nullptr;
void hook_HudScreenOpen(void *_this) {
  g_isHudScreenOpen.store(true, std::memory_order_relaxed);
  if (orig_HudScreenOpen) {
    orig_HudScreenOpen(_this);
  }
}

bool (*orig_isShowingMenu)(void *) = nullptr;
bool hook_isShowingMenu(void *_this) {
  bool res = false;
  if (orig_isShowingMenu) {
    res = orig_isShowingMenu(_this);
  }
  g_isShowingMenu.store(res, std::memory_order_relaxed);
  return res;
}

void (*orig_GameModeAttack)(void *, void *) = nullptr;
void hook_GameModeAttack(void *_this, void *entity) {
  // When the LocalPlayer::swing hook is active it already counts every click
  // (air, block, entity), so counting attacks here too would double count.
  if (!g_swingHookActive.load(std::memory_order_relaxed)) {
    std::lock_guard<std::mutex> lock(g_attackCallbackMutex);
    if (g_attackCallback) {
      g_attackCallback();
    }
  }
  if (orig_GameModeAttack) {
    orig_GameModeAttack(_this, entity);
  }
}

// LocalPlayer::swing(ActorSwingSource) -> bool. Called for every swing of the
// local player: hit on entity, swing in air, mining a block.
bool (*orig_LocalPlayerSwing)(void *, int) = nullptr;
bool hook_LocalPlayerSwing(void *_this, int source) {
  if (g_swingLogBudget.load(std::memory_order_relaxed) > 0) {
    g_swingLogBudget.fetch_sub(1, std::memory_order_relaxed);
    preloaderLogger.info("LocalPlayer::swing source={}", source);
  }
  {
    std::lock_guard<std::mutex> lock(g_attackCallbackMutex);
    if (g_attackCallback) {
      g_attackCallback();
    }
  }
  return orig_LocalPlayerSwing ? orig_LocalPlayerSwing(_this, source) : false;
}

uintptr_t ResolveResult(
    const std::unordered_map<std::string, uintptr_t> &results,
    const std::string &signature) {
  auto it = results.find(signature);
  return it == results.end() ? 0 : it->second;
}

bool InstallHook(uintptr_t target, pl::memory::FuncPtr detour,
                 pl::memory::FuncPtr *original,
                 const char *name) {
  if (!target) {
    preloaderLogger.warn("Preloader hook target is missing: {}", name);
    return false;
  }

  if (pl::memory::hook(reinterpret_cast<pl::memory::FuncPtr>(target), detour,
                       original) != 0) {
    preloaderLogger.warn("Failed to install Preloader hook: {}", name);
    return false;
  }
  return true;
}

} // namespace

void ConfigureGameHooks(std::string rulesPath, std::string minecraftVersion) {
  ConfigureGameHookRules(std::move(rulesPath), std::move(minecraftVersion));
  g_forceGlobalModMenu.store(true, std::memory_order_relaxed);
}

void InitGameHooks() {
  std::call_once(g_gameHooksOnce, [] {
    g_forceGlobalModMenu.store(true, std::memory_order_relaxed);
    auto signatures = LoadConfiguredGameHookSignatures();
    if (!signatures) {
      return;
    }

    std::vector<std::string> requestedSignatures{
        signatures->pauseMenuDtor, signatures->pauseMenuOpen,
        signatures->hudScreenDtor, signatures->hudScreenOpen};
    if (!signatures->isShowingMenu.empty()) {
      requestedSignatures.push_back(signatures->isShowingMenu);
    }
    auto results = pl::memory::resolveSignatures(
        requestedSignatures, "libminecraftpe.so");

    uintptr_t pauseDtor = ResolveResult(results, signatures->pauseMenuDtor);
    uintptr_t pauseOpen = ResolveResult(results, signatures->pauseMenuOpen);
    uintptr_t hudDtor = ResolveResult(results, signatures->hudScreenDtor);
    uintptr_t hudOpen = ResolveResult(results, signatures->hudScreenOpen);
    uintptr_t isShowingMenuAddr = 0;
    if (signatures->isShowingMenuVtableIndex) {
      isShowingMenuAddr = pl::memory::resolveVtableFunction(
          "14ClientInstance", *signatures->isShowingMenuVtableIndex,
          "libminecraftpe.so");
    } else if (!signatures->isShowingMenu.empty()) {
      isShowingMenuAddr = ResolveResult(results, signatures->isShowingMenu);
    }

    bool hooksReady = true;
    hooksReady &= InstallHook(pauseDtor,
                              (pl::memory::FuncPtr)hook_PauseMenuDtor,
                              (pl::memory::FuncPtr *)&orig_PauseMenuDtor,
                              "PauseMenuDtor");
    hooksReady &= InstallHook(pauseOpen,
                              (pl::memory::FuncPtr)hook_PauseMenuOpen,
                              (pl::memory::FuncPtr *)&orig_PauseMenuOpen,
                              "PauseMenuOpen");
    hooksReady &= InstallHook(hudDtor,
                              (pl::memory::FuncPtr)hook_HudScreenDtor,
                              (pl::memory::FuncPtr *)&orig_HudScreenDtor,
                              "HudScreenDtor");
    hooksReady &= InstallHook(hudOpen,
                              (pl::memory::FuncPtr)hook_HudScreenOpen,
                              (pl::memory::FuncPtr *)&orig_HudScreenOpen,
                              "HudScreenOpen");
    hooksReady &= InstallHook(isShowingMenuAddr,
                              (pl::memory::FuncPtr)hook_isShowingMenu,
                              (pl::memory::FuncPtr *)&orig_isShowingMenu,
                              "isShowingMenu");

    if (!signatures->gameModeAttack.empty()) {
      std::vector<std::string> atkSigs{signatures->gameModeAttack};
      auto atkResults = pl::memory::resolveSignatures(atkSigs, "libminecraftpe.so");
      uintptr_t atkAddr = ResolveResult(atkResults, signatures->gameModeAttack);
      if (atkAddr) {
        bool atkOk = InstallHook(atkAddr,
                                 (pl::memory::FuncPtr)hook_GameModeAttack,
                                 (pl::memory::FuncPtr *)&orig_GameModeAttack,
                                 "GameModeAttack");
        g_attackHookAvailable.store(atkOk, std::memory_order_relaxed);
        if (atkOk) {
          preloaderLogger.info("GameModeAttack hook installed successfully");
        }
      } else {
        preloaderLogger.warn("GameModeAttack signature not found in libminecraftpe.so");
      }
    }

    if (!signatures->localPlayerSwing.empty()) {
      std::vector<std::string> swingSigs{signatures->localPlayerSwing};
      auto swingResults =
          pl::memory::resolveSignatures(swingSigs, "libminecraftpe.so");
      uintptr_t swingAddr =
          ResolveResult(swingResults, signatures->localPlayerSwing);
      if (swingAddr) {
        bool swingOk = InstallHook(
            swingAddr, (pl::memory::FuncPtr)hook_LocalPlayerSwing,
            (pl::memory::FuncPtr *)&orig_LocalPlayerSwing, "LocalPlayerSwing");
        if (swingOk) {
          g_swingHookActive.store(true, std::memory_order_relaxed);
          g_attackHookAvailable.store(true, std::memory_order_relaxed);
          preloaderLogger.info("LocalPlayerSwing hook installed successfully");
        }
      } else {
        preloaderLogger.warn(
            "LocalPlayerSwing signature not found in libminecraftpe.so");
      }
    }

    if (!hooksReady) {
      preloaderLogger.warn(
          "Preloader runtime data is not fully usable; forcing global Mod Menu");
      return;
    }

    g_forceGlobalModMenu.store(false, std::memory_order_relaxed);
  });
}

bool IsPauseMenuOpen() {
  return g_isPauseMenuOpen.load(std::memory_order_relaxed);
}

bool IsHudScreenOpen() {
  return g_isHudScreenOpen.load(std::memory_order_relaxed);
}

bool IsShowingMenu() {
  return g_isShowingMenu.load(std::memory_order_relaxed);
}

bool ShouldForceGlobalModMenu() {
  return g_forceGlobalModMenu.load(std::memory_order_relaxed);
}

bool IsAttackHookAvailable() {
  return g_attackHookAvailable.load(std::memory_order_relaxed);
}

void SetAttackCallback(AttackCallbackFn callback) {
  std::lock_guard<std::mutex> lock(g_attackCallbackMutex);
  g_attackCallback = std::move(callback);
}

void ClearAttackCallback() {
  std::lock_guard<std::mutex> lock(g_attackCallbackMutex);
  g_attackCallback = nullptr;
}

} // namespace pl::runtime
