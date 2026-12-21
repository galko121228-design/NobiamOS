package org.levimc.launcher.core.mods.inbuilt.nativemod;

import android.util.Log;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native attack sequence source for the CPS counter on the verified 1.21.80 profile.
 *
 * The native hook only increments an atomic sequence counter on LocalPlayer::swing.
 * Java polls it from the overlay thread and applies the button-press edge filter there.
 * Installation is queued off the UI thread because resolving the vtable scans the whole
 * game library; the module fails closed when the byte-verified hook cannot be installed.
 */
public final class AttackCpsMod {
    private static final String TAG = "AttackCpsMod";

    private static final AtomicBoolean installQueued = new AtomicBoolean(false);
    private static volatile boolean installFinished;
    private static volatile boolean hookAvailable;

    private AttackCpsMod() {
    }

    public static boolean isProfileSupported() {
        return MinecraftVersionCompatibility.hasAttackCpsProfile();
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
                Log.e(TAG, "Failed to initialize native attack hook", t);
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

    /** Monotonic sequence of native attack/swing calls; unsigned 32-bit value. */
    public static int getAttackSequence() {
        if (!isHookAvailable()) return 0;
        try {
            return nativeGetAttackSequence();
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    public static native boolean nativeEnsureHook(boolean verifyV1_21_80Profile);
    public static native boolean nativeIsHookAvailable();
    public static native int nativeGetAttackSequence();
}
