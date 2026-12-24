package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AttackCpsMod;
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoClickerMod;
import org.levimc.launcher.preloader.PreloaderInput;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared CPS counter for the HUD panel and the Keystrokes overlay.
 *
 * Only attack-button presses are counted:
 *  - touch: a native attack/swing event is accepted only when it can be paired with a new,
 *    unused pointer-down edge. While that pointer stays held, further auto-swings are ignored.
 *    Other fingers (movement, look, jump, etc.) never produce a count, and without a
 *    confirmed native hook touch input is not guessed at all (fail closed).
 *  - mouse: only the primary (left) button press edge is counted directly; secondary
 *    presses and native events caused while the mouse is active are ignored.
 *  - Auto Clicker: synthetic clicks are dispatched by the native engine on the game
 *    thread (attackhook.cpp skips them through the shared synthetic flag), so the
 *    native module counts them in its own counter and the tracker polls that delta
 *    directly - no touch edge is needed and none is fabricated.
 *
 * Raw input edges are observed before any consumer can swallow the event, while native
 * events are polled from the sequence counter on the overlay's own lightweight timer.
 */
public final class AttackCpsTracker {
    private static final long CPS_WINDOW_MS = 1000L;
    private static final long TAP_HISTORY_MS = 300L;
    private static final long MOUSE_NATIVE_SUPPRESS_MS = 150L;
    private static final long LEGACY_CHECK_INTERVAL_MS = 500L;
    private static final int MAX_TAPS = 32;
    private static final int MAX_EVENTS_PER_POLL = 16;

    private static final class TapRecord {
        final int pointerId;
        final long order;
        final long downAt;
        boolean used;

        TapRecord(int pointerId, long order, long downAt) {
            this.pointerId = pointerId;
            this.order = order;
            this.downAt = downAt;
        }
    }

    private static final Object LOCK = new Object();
    private static final ArrayDeque<Long> clickTimes = new ArrayDeque<>();
    private static final ArrayDeque<TapRecord> unusedTaps = new ArrayDeque<>();
    private static final Set<Integer> activePointers = new HashSet<>();
    private static final AtomicInteger legacyPending = new AtomicInteger();
    private static final Runnable LEGACY_ATTACK_LISTENER = AttackCpsTracker::onLegacyNativeAttack;

    private static volatile boolean active;
    private static boolean hudActive;
    private static boolean keystrokesActive;

    private static long tapOrder;
    private static int holdPointerId = -1;
    private static boolean mousePrimaryDown;
    private static long mouseActivityAt;
    private static long lastCountedAt;

    private static boolean sequenceSynced;
    private static long lastSequence;

    private static boolean legacyHookRegistered;
    private static long nextLegacyCheckAt;

    private AttackCpsTracker() {
    }

    static void setHudActive(boolean enabled) {
        synchronized (LOCK) {
            if (hudActive == enabled) return;
            hudActive = enabled;
            refreshActiveLocked();
        }
    }

    static void setKeystrokesActive(boolean enabled) {
        synchronized (LOCK) {
            if (keystrokesActive == enabled) return;
            keystrokesActive = enabled;
            refreshActiveLocked();
        }
    }

    private static void refreshActiveLocked() {
        boolean next = hudActive || keystrokesActive;
        if (next == active) return;
        active = next;
        clickTimes.clear();
        unusedTaps.clear();
        activePointers.clear();
        holdPointerId = -1;
        tapOrder = 0L;
        mousePrimaryDown = false;
        mouseActivityAt = 0L;
        lastCountedAt = 0L;
        sequenceSynced = false;
        lastSequence = 0L;
        legacyPending.set(0);
        nextLegacyCheckAt = 0L;
        // Do not replay synthetic Auto Clicker attacks from before this view.
        AutoClickerMod.resetClickCounter();
        if (active) ensureHookLocked(SystemClock.uptimeMillis());
    }

    private static void ensureHookLocked(long now) {
        if (MinecraftVersionCompatibility.hasAttackCpsProfile()) {
            AttackCpsMod.ensureHookAsync();
            return;
        }
        if (legacyHookRegistered) return;
        if (now < nextLegacyCheckAt) return;
        nextLegacyCheckAt = now + LEGACY_CHECK_INTERVAL_MS;
        if (PreloaderInput.isAttackHookAvailable()) {
            PreloaderInput.registerAttackCallback(LEGACY_ATTACK_LISTENER);
            legacyHookRegistered = true;
            legacyPending.set(0);
            nextLegacyCheckAt = 0L;
        }
    }

    private static void onLegacyNativeAttack() {
        if (!active) return;
        legacyPending.updateAndGet(value -> value < 64 ? value + 1 : value);
    }

    /**
     * Observes every raw touch event before Freelook/preloader can consume it.
     * Mouse-sourced events are routed through the mouse edge path instead.
     */
    static void onTouchEvent(MotionEvent event) {
        if (event == null) return;
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            onMouseEvent(event);
            return;
        }
        synchronized (LOCK) {
            if (!active) return;
            long now = SystemClock.uptimeMillis();
            pollNativeAttacksLocked(now);
            handleTouchLocked(event, now);
        }
    }

    private static void handleTouchLocked(MotionEvent event, long now) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int pointerId = event.getPointerId(event.getActionIndex());
                if (activePointers.add(pointerId)) {
                    // A finger put down while the attack pointer is still held is not a new
                    // attack press (holding auto-swings); do not leave it as a future candidate.
                    boolean attackHoldStillDown =
                            holdPointerId >= 0 && activePointers.contains(holdPointerId);
                    if (!attackHoldStillDown) {
                        tapOrder++;
                        unusedTaps.addLast(new TapRecord(pointerId, tapOrder, now));
                        while (unusedTaps.size() > MAX_TAPS) {
                            unusedTaps.removeFirst();
                        }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int pointerId = event.getPointerId(event.getActionIndex());
                activePointers.remove(pointerId);
                if (holdPointerId == pointerId) holdPointerId = -1;
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                activePointers.clear();
                holdPointerId = -1;
                break;
            default:
                break;
        }
    }

    /**
     * Observes physical mouse button events. Only the primary button press edge counts;
     * secondary presses only suppress native events. Idempotent for duplicate delivery.
     */
    static void onMouseEvent(MotionEvent event) {
        if (event == null) return;
        synchronized (LOCK) {
            if (!active) return;
            long now = SystemClock.uptimeMillis();
            pollNativeAttacksLocked(now);

            int action = event.getActionMasked();
            int actionButton = event.getActionButton();
            int buttonState = event.getButtonState();
            boolean mouseSource = event.isFromSource(InputDevice.SOURCE_MOUSE);
            boolean primaryButton = actionButton == MotionEvent.BUTTON_PRIMARY
                    || (actionButton == 0 && (buttonState & MotionEvent.BUTTON_PRIMARY) != 0);
            boolean buttonAction = action == MotionEvent.ACTION_BUTTON_PRESS
                    || action == MotionEvent.ACTION_BUTTON_RELEASE;
            boolean primaryPress = (action == MotionEvent.ACTION_BUTTON_PRESS && primaryButton)
                    || (action == MotionEvent.ACTION_DOWN && mouseSource
                    && (buttonState & MotionEvent.BUTTON_PRIMARY) != 0);
            boolean primaryRelease = (action == MotionEvent.ACTION_BUTTON_RELEASE && primaryButton)
                    || (action == MotionEvent.ACTION_UP && mouseSource && mousePrimaryDown);

            if (primaryPress) {
                mouseActivityAt = now;
                if (!mousePrimaryDown) {
                    mousePrimaryDown = true;
                    addClickLocked(now);
                }
            } else if (primaryRelease) {
                mouseActivityAt = now;
                mousePrimaryDown = false;
            } else if (buttonAction) {
                mouseActivityAt = now;
            }
        }
    }

    static void pollNativeAttacks() {
        synchronized (LOCK) {
            if (!active) return;
            pollNativeAttacksLocked(SystemClock.uptimeMillis());
        }
    }

    private static void pollNativeAttacksLocked(long now) {
        ensureHookLocked(now);

        // Synthetic Auto Clicker clicks are real attacks without a touch edge
        // to pair with: attackhook.cpp skips them (gSyntheticAttackDepth), the
        // native engine counts them in its own counter and they are reported
        // here directly, independent of the mouse suppression below.
        pollSyntheticAttacksLocked(now);

        long delta;
        if (MinecraftVersionCompatibility.hasAttackCpsProfile()) {
            if (!AttackCpsMod.isHookAvailable()) return;
            long sequence = AttackCpsMod.getAttackSequence() & 0xFFFFFFFFL;
            if (!sequenceSynced) {
                // Do not replay attacks that happened before this CPS view became active.
                lastSequence = sequence;
                sequenceSynced = true;
                return;
            }
            delta = (sequence - lastSequence) & 0xFFFFFFFFL;
            lastSequence = sequence;
        } else {
            if (!legacyHookRegistered) return;
            delta = legacyPending.getAndSet(0);
        }
        if (delta <= 0) return;
        if (delta > MAX_EVENTS_PER_POLL) delta = MAX_EVENTS_PER_POLL;

        // Native swings caused by mouse clicks/buttons are accounted as mouse presses only.
        if (mousePrimaryDown
                || (mouseActivityAt != 0 && now - mouseActivityAt < MOUSE_NATIVE_SUPPRESS_MS)) {
            return;
        }
        processNativeEventsLocked((int) delta, now);
    }

    private static void pollSyntheticAttacksLocked(long now) {
        int delta = AutoClickerMod.consumeClickDelta();
        for (int i = 0; i < delta; i++) {
            addClickLocked(now);
        }
    }

    private static void processNativeEventsLocked(int count, long now) {
        if (count <= 0) return;
        if (holdPointerId >= 0) {
            if (activePointers.contains(holdPointerId)) {
                // Auto-swing while the same attack press is still held.
                return;
            }
            holdPointerId = -1;
        }

        List<TapRecord> unused = new ArrayList<>();
        Iterator<TapRecord> iterator = unusedTaps.iterator();
        while (iterator.hasNext()) {
            TapRecord tap = iterator.next();
            if (now - tap.downAt > TAP_HISTORY_MS) {
                iterator.remove();
                continue;
            }
            if (!tap.used) unused.add(tap);
        }
        if (unused.isEmpty()) return;

        TapRecord newest = unused.get(unused.size() - 1);
        if (activePointers.contains(newest.pointerId)) {
            // One press edge: count it once and ignore all further auto-swings until release.
            markThroughLocked(newest.order);
            holdPointerId = newest.pointerId;
            addClickLocked(now);
            return;
        }

        // The press was released before the poll: keep it in the short history, but older
        // still-held fingers (joystick/look) must never become attack presses.
        List<TapRecord> released = new ArrayList<>();
        for (TapRecord tap : unused) {
            if (!activePointers.contains(tap.pointerId)) released.add(tap);
        }
        if (released.isEmpty()) return;

        int first = Math.max(0, released.size() - count);
        TapRecord lastSelected = released.get(released.size() - 1);
        markThroughLocked(lastSelected.order);
        for (int i = first; i < released.size(); i++) {
            addClickLocked(now);
        }
    }

    private static void markThroughLocked(long order) {
        for (TapRecord tap : unusedTaps) {
            if (tap.order <= order) tap.used = true;
        }
    }

    private static void addClickLocked(long now) {
        trimClicksLocked(now);
        clickTimes.addLast(now);
        lastCountedAt = now;
    }

    private static void trimClicksLocked(long now) {
        long cutoff = now - CPS_WINDOW_MS;
        while (!clickTimes.isEmpty() && clickTimes.peekFirst() < cutoff) {
            clickTimes.removeFirst();
        }
    }

    static int getCps() {
        synchronized (LOCK) {
            trimClicksLocked(SystemClock.uptimeMillis());
            return clickTimes.size();
        }
    }

    static boolean hasActiveClicks() {
        synchronized (LOCK) {
            return !clickTimes.isEmpty();
        }
    }

    static long getLastCountedAt() {
        synchronized (LOCK) {
            return lastCountedAt;
        }
    }
}
