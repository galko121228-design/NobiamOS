package org.levimc.launcher.core.mods.inbuilt.nativemod;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs native hook installation off the UI thread. Resolving signatures scans the whole game
 * library, which freezes the HUD and the game's touch handling when done on the main thread.
 * A single thread also serialises the Armor and Potion installs so they never race each other.
 */
public final class NativeInitWorker {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "inbuilt-native-init");
        thread.setDaemon(true);
        return thread;
    });

    private NativeInitWorker() {
    }

    public static void run(Runnable task) {
        EXECUTOR.execute(task);
    }
}
