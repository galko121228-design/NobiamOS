package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.TextView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.minecraft.MinecraftActivity;
import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;
import org.levimc.launcher.core.mods.inbuilt.nativemod.CameraPerspectiveMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.FreelookMod;

public class FreelookOverlay extends BaseOverlayButton {
    private static final String TAG = "FreelookOverlay";
    private static final long TAP_TOGGLE_MS = 350L;
    private static final float DEGREES_PER_DP = 0.45f;
    // +1: finger right = camera turns right, finger down = look down.
    private static final float YAW_SIGN = 1f;
    private static final float PITCH_SIGN = 1f;
    // Only a finger that goes down in the right half of the screen drives the
    // camera orbit; everything else (movement joystick, D-pad, buttons) still
    // reaches the game, and movement keeps using the player's real yaw.
    private static final float LOOK_ZONE_MIN_X = 0.5f;

    private boolean isActive = false;
    private boolean initialized = false;
    private boolean pendingActivate = false;
    private boolean compatibilityWarningLogged = false;
    private boolean initScheduled = false;
    private int initAttempts = 0;

    // Quick tap toggles a sticky session; holding the button works while held.
    private boolean stickyActive = false;
    private boolean pressWasSticky = false;
    private long pressStartTime = 0L;
    private boolean keyHeld = false;

    private boolean perspectiveReady = false;
    private TextView badge;

    private int lookPointerId = -1;
    private float lastLookX = 0f;
    private float lastLookY = 0f;

    private final Handler handler = new Handler(Looper.getMainLooper());

    public FreelookOverlay(Activity activity) {
        super(activity);
    }

    @Override
    protected String getModId() {
        return ModIds.FREELOOK;
    }

    @Override
    protected int getIconResource() {
        return isActive ? R.drawable.ic_freelook_enabled : R.drawable.ic_freelook_disabled;
    }

    @Override
    public void show(int startX, int startY) {
        if (!initialized) {
            initializeNative();
        }
        super.show(startX, startY);
    }

    public void initializeForKeyboard() {
        if (!initialized) {
            initializeNative();
        }
    }

    private void initializeNative() {
        if (initScheduled || initialized) return;
        if (!MinecraftVersionCompatibility.hasFreelookProfile()) {
            if (!compatibilityWarningLogged) {
                compatibilityWarningLogged = true;
                Log.w(TAG, "Freelook 1.21.80 render-camera profile is not available for Minecraft "
                        + MinecraftVersionCompatibility.getCurrentVersion()
                        + "; native freelook initialization was skipped to avoid an unsafe hook");
            }
            return;
        }
        initScheduled = true;
        handler.postDelayed(() -> {
            initScheduled = false;
            if (initialized) return;
            initAttempts++;
            if (FreelookMod.init()) {
                initialized = true;
                ensurePerspectiveReady();
                Log.i(TAG, "Freelook native initialized successfully");
                if (pendingActivate) {
                    pendingActivate = false;
                    activateNative();
                }
                updateButtonState(isActive);
            } else {
                Log.e(TAG, "Failed to initialize freelook native, attempt " + initAttempts);
                if (initAttempts < 8) {
                    initializeNative();
                }
            }
        }, initAttempts == 0 ? 1000 : 3000);
    }

    private boolean ensurePerspectiveReady() {
        if (!perspectiveReady) {
            perspectiveReady = CameraPerspectiveMod.isInitialized() || CameraPerspectiveMod.init();
            if (!perspectiveReady) {
                Log.w(TAG, "third-person view hook unavailable; Freelook stays in the current view");
            }
        }
        return perspectiveReady;
    }

    @Override
    protected boolean isHoldButton() {
        return true;
    }

    @Override
    protected void onButtonPressStart() {
        pressStartTime = SystemClock.uptimeMillis();
        pressWasSticky = stickyActive;
        if (!isActive) {
            setActive(true);
        }
    }

    @Override
    protected void onButtonPressEnd() {
        long heldMs = SystemClock.uptimeMillis() - pressStartTime;
        if (heldMs < TAP_TOGGLE_MS) {
            stickyActive = !pressWasSticky;
        } else {
            stickyActive = pressWasSticky;
        }
        setActive(stickyActive);
    }

    @Override
    protected void onButtonClick() {
        // Press/release handling above supports both tap-toggle and hold.
    }

    /** Physical key: each press toggles the sticky Freelook session. */
    public void onKeyDown() {
        if (keyHeld) return;
        keyHeld = true;
        stickyActive = !stickyActive;
        setActive(stickyActive);
    }

    public void onKeyUp() {
        keyHeld = false;
    }

    private void setActive(boolean wantActive) {
        if (wantActive == isActive) return;
        if (wantActive && !initialized) {
            pendingActivate = true;
            initializeNative();
            return;
        }
        if (wantActive) {
            activateNative();
        } else {
            deactivateNative();
        }
    }

    private void activateNative() {
        if (!initialized || isActive) return;
        isActive = true;
        lookPointerId = -1;
        // Snapshot the real player rotation as the starting orbit angles.
        FreelookMod.nativeOnKeyDown();
        if (ensurePerspectiveReady()) {
            // Third person back while active; the game's own perspective option
            // is left untouched and resumes as soon as the flag is cleared.
            CameraPerspectiveMod.nativeSetFreelookView(true);
        }
        showBadge();
        updateButtonState(true);
    }

    private void deactivateNative() {
        pendingActivate = false;
        lookPointerId = -1;
        if (!isActive) {
            updateButtonState(false);
            return;
        }
        isActive = false;
        if (initialized) {
            FreelookMod.nativeOnKeyUp();
        }
        releaseView();
        updateButtonState(false);
    }

    /** Gives the view back to the game and removes the "free look" badge. */
    private void releaseView() {
        if (perspectiveReady) {
            CameraPerspectiveMod.nativeSetFreelookView(false);
        }
        hideBadge();
    }

    private void showBadge() {
        if (badge != null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            float density = activity.getResources().getDisplayMetrics().density;
            TextView tv = new TextView(activity);
            tv.setText("free look");
            tv.setTextColor(0xFFFFFFFF);
            tv.setTextSize(12f);
            tv.setPadding((int) (8 * density), (int) (4 * density),
                    (int) (8 * density), (int) (4 * density));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x99000000);
            bg.setCornerRadius(8 * density);
            tv.setBackground(bg);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = (int) (12 * density);
            lp.y = (int) (12 * density);
            lp.token = activity.getWindow().getDecorView().getWindowToken();
            windowManager.addView(tv, lp);
            badge = tv;
        } catch (Exception e) {
            Log.w(TAG, "could not show free look badge", e);
        }
    }

    private void hideBadge() {
        if (badge == null) return;
        try {
            windowManager.removeView(badge);
        } catch (Exception ignored) {
        }
        badge = null;
    }

    /**
     * Drags of the "look" finger orbit the render camera and are removed from
     * the event stream, so the game never sees them and the player's real
     * rotation is left untouched. Every other finger (joystick, D-pad,
     * buttons) is forwarded to the game.
     *
     * The look finger is the first finger that goes down in the right half of
     * the screen. Its delta is measured from the previous event of that same
     * finger; lastLook is re-seeded on touch down and the pointer is dropped on
     * touch up, so a stopped finger means a stopped camera and releasing the
     * finger never leaves the camera drifting.
     *
     * @return true if the event was handled here (swallowed or forwarded without
     *         the look finger); false if it does not involve the look finger and
     *         the caller should process it as usual.
     */
    public boolean handleTouchEvent(MotionEvent event) {
        if (!isActive || !initialized) return false;
        final int action = event.getActionMasked();
        final int actionIndex = event.getActionIndex();
        int excludeId = lookPointerId;

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (lookPointerId == -1 && isInLookZone(event.getX(actionIndex))) {
                    lookPointerId = event.getPointerId(actionIndex);
                    lastLookX = event.getX(actionIndex);
                    lastLookY = event.getY(actionIndex);
                    excludeId = lookPointerId;
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int index = lookPointerId == -1 ? -1 : event.findPointerIndex(lookPointerId);
                if (index >= 0) {
                    float x = event.getX(index);
                    float y = event.getY(index);
                    float dx = x - lastLookX;
                    float dy = y - lastLookY;
                    lastLookX = x;
                    lastLookY = y;
                    if (dx != 0f || dy != 0f) {
                        float density = activity.getResources().getDisplayMetrics().density;
                        if (!(density > 0f)) density = 1f;
                        int sensitivity = Math.max(10, Math.min(300,
                                InbuiltModManager.getInstance(activity).getFreelookSensitivity()));
                        float scale = DEGREES_PER_DP * (sensitivity / 100f) / density;
                        // Horizontal drag changes only yaw, vertical only pitch.
                        FreelookMod.nativeAddDelta(dx * scale * YAW_SIGN, dy * scale * PITCH_SIGN);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP: {
                if (lookPointerId != -1 && event.getPointerId(actionIndex) == lookPointerId) {
                    lookPointerId = -1;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                lookPointerId = -1;
                break;
            default:
                break;
        }

        if (excludeId == -1) {
            return false;
        }
        return forwardWithout(event, excludeId);
    }

    private boolean isInLookZone(float x) {
        float width = activity.getResources().getDisplayMetrics().widthPixels;
        return x >= width * LOOK_ZONE_MIN_X;
    }

    /**
     * Sends a copy of the event without the pointer {@code excludeId} to the
     * game, with action and pointer index rewritten so the game sees a
     * consistent stream.
     */
    private boolean forwardWithout(MotionEvent event, int excludeId) {
        final int count = event.getPointerCount();
        int kept = 0;
        for (int i = 0; i < count; i++) {
            if (event.getPointerId(i) != excludeId) kept++;
        }
        if (kept == 0) return true; // only the look finger: swallow
        if (!(activity instanceof MinecraftActivity)) return true;

        final int masked = event.getActionMasked();
        final int actionIndex = event.getActionIndex();
        int newAction = masked;
        switch (masked) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (event.getPointerId(actionIndex) == excludeId) {
                    newAction = MotionEvent.ACTION_MOVE; // only the look finger changed
                } else {
                    boolean down = masked == MotionEvent.ACTION_DOWN
                            || masked == MotionEvent.ACTION_POINTER_DOWN;
                    if (kept == 1) {
                        newAction = down ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP;
                    } else {
                        int newIndex = 0;
                        for (int i = 0; i < actionIndex; i++) {
                            if (event.getPointerId(i) != excludeId) newIndex++;
                        }
                        newAction = (down ? MotionEvent.ACTION_POINTER_DOWN
                                : MotionEvent.ACTION_POINTER_UP)
                                | (newIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
                    }
                }
                break;
            }
            default:
                break;
        }

        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[kept];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[kept];
        int j = 0;
        for (int i = 0; i < count; i++) {
            if (event.getPointerId(i) == excludeId) continue;
            props[j] = new MotionEvent.PointerProperties();
            coords[j] = new MotionEvent.PointerCoords();
            event.getPointerProperties(i, props[j]);
            event.getPointerCoords(i, coords[j]);
            j++;
        }
        MotionEvent out = MotionEvent.obtain(event.getDownTime(), event.getEventTime(),
                newAction, kept, props, coords, event.getMetaState(), event.getButtonState(),
                event.getXPrecision(), event.getYPrecision(), event.getDeviceId(),
                event.getEdgeFlags(), event.getSource(), event.getFlags());
        try {
            ((MinecraftActivity) activity).dispatchTouchEventToGame(out);
        } finally {
            out.recycle();
        }
        return true;
    }

    private void updateButtonState(boolean active) {
        if (overlayView instanceof ImageButton) {
            ImageButton btn = (ImageButton) overlayView;
            float userOpacity = getButtonOpacity();
            btn.setAlpha(userOpacity);
            btn.setImageResource(active ? R.drawable.ic_freelook_enabled
                    : R.drawable.ic_freelook_disabled);
        }
    }

    @Override
    public void hide() {
        stickyActive = false;
        keyHeld = false;
        pendingActivate = false;
        lookPointerId = -1;
        if (isActive) {
            isActive = false;
            if (initialized) {
                FreelookMod.nativeOnKeyUp();
            }
            updateButtonState(false);
        }
        releaseView();
        super.hide();
    }

    public boolean isActive() {
        return isActive;
    }

    public boolean isInitialized() {
        return initialized;
    }

    @Override
    public void applyConfigurationChanges() {
        super.applyConfigurationChanges();
        updateButtonState(isActive);
    }
}
