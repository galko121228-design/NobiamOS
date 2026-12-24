package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.overlay.AttackCpsTracker;
import org.levimc.launcher.preloader.PreloaderInput;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Auto Clicker for the verified 1.21.80 profile.
 *
 * The native side captures the ClientInstance through a byte-verified hook on
 * ClientInstance::getLocalPlayer and runs the exact attack-button press
 * routine per click. This Java side owns the schedule: while enabled, a
 * main-looper handler fires one native click per interval, ramping the click
 * rate from minCps to maxCps after each enable, and stopping instantly when
 * disabled. Clicks are only sent while the gameplay HUD is open (the same
 * gate Quick Drop uses) and while the native hook reports a fresh,
 * validated ClientInstance.
 *
 * Every successful click is also reported to the shared attack CPS tracker so
 * the CPS display reflects the real attack rate.
 */
public final class AutoClickerMod {
    private static final String TAG = "AutoClickerMod";

    /** Time the click rate needs to ramp from min to max after each enable. */
    private static final long RAMP_DURATION_MS = 3000L;

    private static final AtomicBoolean installQueued = new AtomicBoolean(false);
    private static volatile boolean installFinished;
    private static volatile boolean hookAvailable;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static volatile boolean running;
    private static volatile int minCps = InbuiltModManager.DEFAULT_AUTO_CLICKER_MIN_CPS;
    private static volatile int maxCps = InbuiltModManager.DEFAULT_AUTO_CLICKER_MAX_CPS;
    private static long rampStartMs;

    private static final Runnable clickTick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (isGameplayHudActive()) {
                clickOnce();
            }
            handler.postDelayed(this, clickDelayMs());
        }
    };

    private AutoClickerMod() {
    }

    public static boolean isProfileSupported() {
        return MinecraftVersionCompatibility.hasAutoClickerProfile();
    }

    public static void ensureHookAsync() {
        if (!isProfileSupported() || installFinished) return;
        if (!installQueued.compareAndSet(false, true)) return;
        NativeInitWorker.run(() -> {
            boolean ok = false;
            try {
                if (InbuiltModsNative.loadLibrary()) {
                    ok = nativeEnsureHook(true);
                }
            } catch (Throwable t) {
                Log.e(TAG, "Failed to initialize native auto clicker hook", t);
            } finally {
                hookAvailable = ok;
                installFinished = true;
                installQueued.set(false);
            }
        });
    }

    public static boolean isHookAvailable() {
        return installFinished && hookAvailable;
    }

    /** True while the click scheduler is armed (the mod's toggle state). */
    public static boolean isRunning() {
        return running;
    }

    /**
     * Arms or stops the click scheduler. Arming restarts the ramp from minCps;
     * stopping cancels the pending click immediately.
     */
    public static void setEnabled(boolean enabled) {
        if (enabled) {
            ensureHookAsync();
            if (running) return;
            rampStartMs = SystemClock.uptimeMillis();
            running = true;
            handler.removeCallbacks(clickTick);
            handler.post(clickTick);
        } else {
            running = false;
            handler.removeCallbacks(clickTick);
        }
    }

    /** Pushes the persisted min/max range (clamped 1..20) into the scheduler. */
    public static void syncRange(InbuiltModManager manager) {
        int min = clampCps(manager.getAutoClickerMinCps());
        int max = clampCps(manager.getAutoClickerMaxCps());
        if (max < min) max = min;
        minCps = min;
        maxCps = max;
    }

    private static int clampCps(int value) {
        return Math.max(InbuiltModManager.AUTO_CLICKER_CPS_MIN,
                Math.min(InbuiltModManager.AUTO_CLICKER_CPS_MAX, value));
    }

    /** Current ramped rate: min at enable time, approaching max over RAMP_DURATION_MS. */
    private static int currentCps(long now) {
        int min = minCps;
        int max = maxCps;
        if (max <= min) return min;
        float progress = Math.min(1f, (now - rampStartMs) / (float) RAMP_DURATION_MS);
        return Math.round(min + (max - min) * progress);
    }

    private static long clickDelayMs() {
        return Math.round(1000.0 / currentCps(SystemClock.uptimeMillis()));
    }

    private static void clickOnce() {
        if (!isHookAvailable()) return;
        try {
            if (nativeClick()) {
                AttackCpsTracker.notifySyntheticAttack();
            }
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "nativeClick unavailable: " + e.getMessage());
        }
    }

    /**
     * Clicks are only sent while the confirmed gameplay HUD is open - the same
     * screen gate Quick Drop uses. Without a screen profile the native gates
     * inside the press routine still refuse the press outside gameplay.
     */
    private static boolean isGameplayHudActive() {
        if (PreloaderInput.shouldForceGlobalModMenu()) return true;
        return PreloaderInput.isHudScreenOpen()
                && !PreloaderInput.isShowingMenu()
                && !PreloaderInput.isPauseMenuOpen();
    }

    public static native boolean nativeEnsureHook(boolean verifyV1_21_80Profile);
    public static native boolean nativeIsInitialized();
    public static native boolean nativeClick();
}
