package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.os.Looper;
import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Auto Clicker for the verified 1.21.80 / 1.26.60 profiles - Java bridge.
 *
 * The native side owns the whole click engine: a chain hook on
 * LocalPlayer::tick schedules the clicks on the game thread (a random CPS from
 * the configured [min,max] range before every click) and calls the shared
 * attack action handler directly. This Java side is only a lightweight bridge:
 * it pushes the runtime state (armed toggle from the floating button, the
 * gameplay gate computed by the overlay manager at ~10 Hz, and the configured
 * CPS range) and polls the monotonic native click counter so the shared attack
 * CPS tracker can display the synthetic clicks.
 *
 * Fail closed: the native scheduler only clicks while armed AND the gameplay
 * gate are both set, and every setter degrades to a no-op when the native hook
 * is unavailable - the stored state is pushed once the install completes.
 */
public final class AutoClickerMod {
    private static final String TAG = "AutoClickerMod";

    private static final AtomicBoolean installQueued = new AtomicBoolean(false);
    private static volatile boolean installFinished;
    private static volatile boolean hookAvailable;

    /** Runtime armed state (floating button tap). Not persisted: starts OFF. */
    private static volatile boolean armed;
    /** Gameplay gate from the overlay manager (fail closed without it). */
    private static volatile boolean gate;
    /** Configured range mirror, re-pushed to native when the install completes. */
    private static volatile int minCps = InbuiltModManager.DEFAULT_AUTO_CLICKER_MIN_CPS;
    private static volatile int maxCps = InbuiltModManager.DEFAULT_AUTO_CLICKER_MAX_CPS;

    /** Last native counter value seen by {@link #consumeClickDelta()} (tracker lock). */
    private static long lastNativeClickCount;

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
                if (ok) {
                    // The setters above may have run before the hook existed.
                    pushRuntimeState();
                    Log.i(TAG, "native hook ready");
                } else if (armed) {
                    // Fail closed: without the native engine the armed state
                    // must not stay on (the floating button follows isArmed()).
                    armed = false;
                    Log.w(TAG, "native hook unavailable - disarmed");
                }
            }
        });
    }

    public static boolean isHookAvailable() {
        return installFinished && hookAvailable;
    }

    /** True while the click scheduler is armed (the floating button state). */
    public static boolean isArmed() {
        return armed;
    }

    /**
     * Arms or stops the click scheduler (a tap on the floating button, or a
     * forced stop when the module is disabled / the game is paused).
     */
    public static void setArmed(boolean value) {
        if (armed == value) return;
        armed = value;
        if (value) ensureHookAsync();
        runNative(() -> nativeSetArmed(value), "setArmed");
        Log.i(TAG, "armed=" + value);
    }

    /**
     * Gameplay gate (the overlay manager): true only while the confirmed
     * gameplay HUD is open and no menu, chat, editor or hidden-controls state
     * interferes. Pushed on change only, about 10 Hz.
     */
    public static void setGate(boolean value) {
        if (gate == value) return;
        gate = value;
        runNative(() -> nativeSetGate(value), "setGate");
        Log.i(TAG, "gate=" + value);
    }

    /** Pushes the persisted min/max range (clamped 1..20) into the scheduler. */
    public static void syncRange(InbuiltModManager manager) {
        int min = clampCps(manager.getAutoClickerMinCps());
        int max = clampCps(manager.getAutoClickerMaxCps());
        if (max < min) max = min;
        final int safeMin = min;
        final int safeMax = max;
        minCps = safeMin;
        maxCps = safeMax;
        runNative(() -> nativeSetRange(safeMin, safeMax), "setRange");
    }

    /** Resynchronises the click counter baseline (a CPS view just became active). */
    public static void resetClickCounter() {
        lastNativeClickCount = currentNativeClickCount();
    }

    /**
     * Synthetic clicks fired by the native scheduler since the last call -
     * the native engine runs on the game thread, so the CPS tracker polls the
     * counter on its own timer. Called under the tracker lock.
     */
    public static int consumeClickDelta() {
        long count = currentNativeClickCount();
        long delta = (count - lastNativeClickCount) & 0xFFFFFFFFL;
        lastNativeClickCount = count;
        if (delta <= 0) return 0;
        return (int) Math.min(delta, 32);
    }

    private static long currentNativeClickCount() {
        if (!isProfileSupported() || !isHookAvailable()) return lastNativeClickCount;
        try {
            return nativeGetClickCount() & 0xFFFFFFFFL;
        } catch (UnsatisfiedLinkError e) {
            return lastNativeClickCount;
        }
    }

    /** Re-pushes the full runtime state after a successful native install. */
    private static void pushRuntimeState() {
        try {
            nativeSetArmed(armed);
            nativeSetGate(gate);
            nativeSetRange(minCps, maxCps);
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "pushRuntimeState unavailable: " + e.getMessage());
        }
    }

    private static void runNative(Runnable call, String what) {
        if (!isHookAvailable()) return;  // pushed later by pushRuntimeState()
        try {
            call.run();
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, what + " unavailable: " + e.getMessage());
        }
    }

    private static int clampCps(int value) {
        return Math.max(InbuiltModManager.AUTO_CLICKER_CPS_MIN,
                Math.min(InbuiltModManager.AUTO_CLICKER_CPS_MAX, value));
    }

    public static native boolean nativeEnsureHook(boolean verifyV1_21_80Profile);
    public static native boolean nativeIsInitialized();
    public static native void nativeSetArmed(boolean armed);
    public static native void nativeSetGate(boolean gate);
    public static native void nativeSetRange(int minCps, int maxCps);
    public static native int nativeGetClickCount();
}
