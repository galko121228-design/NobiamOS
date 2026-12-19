#pragma once

#include <functional>
#include <string>

namespace pl::runtime {

void ConfigureGameHooks(std::string rulesPath, std::string minecraftVersion);
void InitGameHooks();

bool IsPauseMenuOpen();
bool IsHudScreenOpen();
bool IsShowingMenu();
bool ShouldForceGlobalModMenu();
bool IsAttackHookAvailable();

void SetAttackCallback(std::function<void()> callback);
void ClearAttackCallback();

} // namespace pl::runtime
