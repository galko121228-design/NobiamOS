package org.levimc.launcher.core.mods.inbuilt;

import android.app.Activity;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.Window;
import android.view.WindowManager;

import org.levimc.launcher.core.mods.inbuilt.nativemod.FpsMod;

/** Game-activity controller. A display vote is a request to Android, not a measured FPS value. */
public final class FpsUnlock {
    private static final String TAG = "FpsUnlock";
    private final Activity activity;
    private boolean enabled;
    private boolean nativeReady;
    private boolean requestedWindow;
    private int originalMode;
    private float originalRate;
    private Surface votedSurface;
    private float votedRate;

    public FpsUnlock(Activity activity) {
        this.activity = activity;
    }

    /** Run on the UI thread; call before GameActivity creates the renderer when already enabled. */
    public void setEnabled(boolean enable, SurfaceHolder holder) {
        if (enable != enabled) {
            enabled = enable;
            if (enable && !nativeReady) {
                nativeReady = FpsMod.initUnlock();
                if (!nativeReady) Log.w(TAG, "EGL hooks unavailable; keeping Bedrock options and Android display request");
            }
            if (nativeReady) FpsMod.nativeSetUnlock(enable);
        }
        applyDisplayVote(holder);
    }

    public void onSurfaceChanged(SurfaceHolder holder, int width, int height) {
        FpsMod.setGameSurface(holder.getSurface(), width, height);
        applyDisplayVote(holder);
    }

    public void close(SurfaceHolder holder) {
        setEnabled(false, holder);
        onSurfaceDestroyed();
    }

    public void onSurfaceDestroyed() {
        votedSurface = null;
        votedRate = 0f;
        FpsMod.setGameSurface(null, 0, 0);
    }

    @SuppressWarnings("deprecation")
    private void applyDisplayVote(SurfaceHolder holder) {
        try {
            Window window = activity.getWindow();
            WindowManager.LayoutParams lp = window.getAttributes();
            if (!enabled) {
                if (requestedWindow) {
                    lp.preferredDisplayModeId = originalMode;
                    lp.preferredRefreshRate = originalRate;
                    window.setAttributes(lp);
                    requestedWindow = false;
                }
                voteSurface(holder, 0f);
                return;
            }

            Display display = Build.VERSION.SDK_INT >= 30 ? activity.getDisplay() : null;
            if (display == null) display = activity.getWindowManager().getDefaultDisplay();
            if (display == null) return;
            Display.Mode current = display.getMode();
            Display.Mode best = current;
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()
                        && mode.getRefreshRate() > best.getRefreshRate()) best = mode;
            }
            if (!requestedWindow) {
                originalMode = lp.preferredDisplayModeId;
                originalRate = lp.preferredRefreshRate;
                requestedWindow = true;
            }
            // API 31+: prefer a refresh-rate vote over a forced (possibly non-seamless) mode switch.
            int modeId = Build.VERSION.SDK_INT < 31 ? best.getModeId() : 0;
            float hz = best.getRefreshRate();
            if (lp.preferredDisplayModeId != modeId || lp.preferredRefreshRate != hz) {
                lp.preferredDisplayModeId = modeId;
                lp.preferredRefreshRate = hz;
                window.setAttributes(lp);
                Log.i(TAG, "Display currently " + current.getRefreshRate() + " Hz; requested " + hz + " Hz");
            }
            voteSurface(holder, hz);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not set game display refresh rate", e);
        }
    }

    private void voteSurface(SurfaceHolder holder, float hz) {
        if (Build.VERSION.SDK_INT < 30) return;
        Surface surface = hz == 0f ? votedSurface : holder != null ? holder.getSurface() : null;
        if (surface == null || !surface.isValid()) return;
        if (votedSurface == surface && votedRate == hz) return;
        if (Build.VERSION.SDK_INT >= 31) {
            surface.setFrameRate(hz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
        } else {
            surface.setFrameRate(hz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        }
        votedSurface = hz > 0f ? surface : null;
        votedRate = hz;
    }
}
