# AUTO TOTEM DIAGNOSTIC REPORT

## 1. ISSUE SUMMARY
- **Problem**: AutoTotem module leaves no logcat output (LogPanel shows "Пока пусто") even when enabled in-game and world loaded.
- **Symptom**: No "LeviAutoTotem" log messages, no state codes (0-12) appear in logcat.
- **Root Cause**: Hook was installed on wrong vtable slot (224 instead of 25), which is `LocalPlayer::setContainerManagerModel`, not `LocalPlayer::tick`.

## 2. ROOT CAUSE ANALYSIS
### 2.1 Primary Issue (Confirmed via Ghidra/Disassembly)
- **Wrong Slot**: `kLocalPlayerTickVtableSlot = 0x700/8 = 224` (slot 224) instead of correct `0xc8/8 = 25` (slot 25).
- **Verification**: Ghidra showed slot 224 is `LocalPlayer::setContainerManagerModel(std::shared_ptr<ContainerManagerModel>)` (0x65424ec), not tick.
- **Correct Slot**: Slot 25 (`0xc8/8`) → `LocalPlayer::tick` at RVA `0x6540bf4` (48-byte prefix, unique in binary).

### 2.2 Secondary Issues (Confirmed via Code Analysis)
- **A. `readStdString` Bug (Lines 271-294)**:
  - Incorrect: `len = [str+16]`, `ptr = [str+8]`
  - Correct: `len = [str+8]`, `ptr = [str+16]`
  - Cause: libc++ `std::string` stores size at +8, pointer at +16 (opposite of short form).
  - Impact: `isTotemItem()` always returned `false` → "No totem of undying found in inventory" (State 0).

- **B. Flag Check Bug (Lines 351-356)**:
  - Incorrect: `load<uintptr_t>(mgr, 8) == 0`
  - Correct: `load<uint8_t>(mgr, 8) == 0`
  - Cause: `mgr+9` is always `1` (client flag), `mgr+8` is actual sendPending flag.

## 3. KEY CODE CHANGES
### 3.1 autototem.cpp (Lines 59-62, 72-84, 345-466)
- **Slot Fix**: `kLocalPlayerTickVtableSlot = 0xc8 / sizeof(void *)` (25) instead of `0x700/8 = 224`
- **RVA Fix**: `kLocalPlayerTickRva = 0x6540bf4` (tick) instead of `0x65424ec` (setContainerManagerModel)
- **kTickEntry Array**: New 48-byte prefix (`str d8,[sp,#-0x70]!`) matching actual tick prologue
- **State Logging**: All `setStateAndLog()` calls now include descriptive messages (State codes 0-12)

### 3.2 Java Side (AutoTotemMod.java)
- **Logging Additions**:
  - Line 44: `Log.w(TAG, "auto totem: failed to load inbuiltmods library")` on loadLibrary failure
  - Line 60: `Log.w(TAG, "setEnabled: unsupported version " + MinecraftVersionCompatibility.getCurrentVersion())` on version check
- **Version Check Fix**: Removed ambiguous version string, now logs actual current version

### 3.3 InbuiltModsNative.java
- **Logging Fix**: Line 13 changed to `android.util.Log.w("LeviAutoTotem", "loadLibrary failed: " + e.getMessage())`

## 3.4 Documentation Updates
- **FINDINGS.md**: Added §7 (full breakdown of step 9), updated §2 table, added §4 (unproven items)
- **REPORT.md**: Added §1 E (hook on wrong function), updated §2 table, added §3 §4 §5 §6 §7
- **STATE.md**: Updated to include commit 1e48d8a (diag logging), updated CI status (run 50988897177)
- **PLAN.md**: Added Step 9 details and audit documentation

## 4. VERIFICATION STATUS
### 4.1 CI Status
- **Android CI**: Green for commit `1e48d8a` (run 50988897177)
- **Run URL**: https://github.com/galko121228-design/NobiamOS/actions/runs/50988897177

### 4.2 Verification Steps for User
1. **Install APK** from green CI build (50988897177)
2. **Enable AutoTotem** in-game menu
3. **Enter world** (single player or server)
4. **Open LogPanel** (click LOG button, filter "Тотем" or "Всё")
5. **Run tests**:
   - `/give @s totem_of_undying 3` → totem should move to offhand
   - `/damage @s 100 entity_attack` → next tick totem should reappear in offhand
   - Re-enter world → verify persistence
6. **Check logcat**:
   - Look for "LeviAutoTotem" tag
   - Verify at least one state message appears (e.g., "Sent swap request", "Offhand already holds a totem")

## 5. VERIFICATION RESULTS
- **CI Passed**: All builds green (50988897177, 50974151664, 50973402006)
- **Code Verified**: 
  - Slot 25 (tick) confirmed via vtable analysis
  - 48-byte tick prefix verified as unique in binary
  - State logging verified via `setStateAndLog()` calls
- **Still Unverified**: 
  - Real-world logcat output from user device (pending)
  - GlossHook compatibility on device (closed-source `libGlossHook.a`)

## 6. NEXT STEPS
1. User installs APK from CI run 50988897177
2. User enables AutoTotem and tests via `/give` and `/damage` commands
3. User provides logcat output showing at least one "LeviAutoTotem" message
4. If still failing, investigate:
   - `AutoTotemMod.setEnabled(true)` called?
   - `InbuiltOverlayManager.handleModToggle()` executes?
   - `MinecraftActivity.applyAutoTotemPreference()` executes?
   - `MinecraftVersionCompatibility.getCurrentVersion()` returns "1.21.80"?