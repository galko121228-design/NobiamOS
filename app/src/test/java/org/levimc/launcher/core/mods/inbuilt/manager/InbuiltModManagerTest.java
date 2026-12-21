package org.levimc.launcher.core.mods.inbuilt.manager;

import android.content.SharedPreferences;
import android.view.KeyEvent;

import org.junit.Test;
import org.levimc.launcher.core.mods.inbuilt.model.ModIds;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class InbuiltModManagerTest {
    @Test public void legacyFlagAndGenericWriteCannotOptIn() {
        Map<String, Boolean> stored = new HashMap<>();
        stored.put("inbuilt_mod_enabled_fps_unlock", true);
        var manager = new InbuiltModManager(fakePreferences(stored));
        assertFalse(manager.isFpsUnlockEnabled());
        manager.setInbuiltModEnabled(ModIds.FPS_UNLOCK, true);
        assertFalse(manager.resolveInbuiltModEnabled(ModIds.FPS_UNLOCK, true));
    }

    @Test public void explicitChoicePersistsButDisablingTheMenuRevokesIt() {
        var prefs = fakePreferences(new HashMap<>());
        var manager = new InbuiltModManager(prefs);
        manager.setFpsUnlockFromMenu(true);
        assertTrue(new InbuiltModManager(prefs).isFpsUnlockEnabled());
        manager.setModMenuEnabled(false);
        manager.setFpsUnlockFromMenu(true);
        assertFalse(manager.isFpsUnlockEnabled());
        manager.setModMenuEnabled(true);
        assertFalse(manager.isFpsUnlockEnabled());
        manager.setFpsUnlockFromMenu(true);
        assertTrue(manager.isFpsUnlockEnabled());
        manager.setFpsUnlockFromMenu(false);
        assertFalse(manager.isFpsUnlockEnabled());
    }

    @Test public void oldQuickDropPreferenceCannotActivateTheButton() {
        Map<String, Boolean> stored = new HashMap<>();
        stored.put("inbuilt_mod_enabled_quick_drop", true);
        var manager = new InbuiltModManager(fakePreferences(stored));
        manager.setInbuiltModEnabled(ModIds.QUICK_DROP, true);
        assertFalse(manager.resolveInbuiltModEnabled(ModIds.QUICK_DROP, true));
        manager.setQuickDropFromMenu(true);
        assertTrue(manager.resolveInbuiltModEnabled(ModIds.QUICK_DROP, false));
        manager.setModMenuEnabled(false);
        manager.setModMenuEnabled(true);
        assertFalse(manager.resolveInbuiltModEnabled(ModIds.QUICK_DROP, false));
    }

    @Test public void sprintCannotAccidentallyHoldDefaultDropKey() {
        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, InbuiltModManager.safeSprintKey(KeyEvent.KEYCODE_Q));
        assertEquals(KeyEvent.KEYCODE_SHIFT_LEFT, InbuiltModManager.safeSprintKey(KeyEvent.KEYCODE_SHIFT_LEFT));
    }

    private static SharedPreferences fakePreferences(Map<String, Boolean> values) {
        return proxy(SharedPreferences.class, (prefs, m, args) -> switch (m.getName()) {
            case "getBoolean" -> values.getOrDefault((String) args[0], (Boolean) args[1]);
            case "edit" -> {
                Map<String, Boolean> changes = new HashMap<>();
                yield proxy(SharedPreferences.Editor.class, (editor, action, a) -> switch (action.getName()) {
                    case "putBoolean", "remove" -> {
                        changes.put((String) a[0], a.length == 1 ? null : (Boolean) a[1]);
                        yield editor;
                    }
                    case "apply" -> {
                        changes.forEach((key, value) -> {
                            if (value == null) values.remove(key); else values.put(key, value);
                        });
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(action.getName());
                });
            }
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
