package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.util.Log;

import org.levimc.launcher.core.auth.MsftAccountStore;
import org.levimc.launcher.core.minecraft.MinecraftLauncher;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.List;

/** Finds the nickname of the local player so the tab list can highlight and rate their card. */
final class LocalPlayerName {
    private static final String TAG = "LeviTabList";

    private LocalPlayerName() {
    }

    /** The launcher account's nickname, else the offline name from options.txt, else null. */
    static String resolve(Activity activity) {
        try {
            List<MsftAccountStore.MsftAccount> accounts = MsftAccountStore.list(activity);
            MsftAccountStore.MsftAccount chosen = null;
            for (MsftAccountStore.MsftAccount a : accounts) {
                if (a.active) {
                    chosen = a;
                    break;
                }
            }
            if (chosen == null && !accounts.isEmpty()) chosen = accounts.get(0);
            if (chosen != null) {
                if (chosen.minecraftUsername != null && !chosen.minecraftUsername.isEmpty()) {
                    return chosen.minecraftUsername;
                }
                if (chosen.xboxGamertag != null && !chosen.xboxGamertag.isEmpty()) {
                    return chosen.xboxGamertag;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "nickname lookup failed", e);
        }
        return offlineName(activity);
    }

    static boolean sameName(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }

    private static String offlineName(Activity activity) {
        String[] roots = {
                activity.getIntent().getStringExtra(MinecraftLauncher.EXTRA_STORAGE_EXTERNAL_FILES_DIR),
                activity.getIntent().getStringExtra(MinecraftLauncher.EXTRA_STORAGE_FILES_DIR)
        };
        for (String root : roots) {
            if (root == null || root.isEmpty()) continue;
            File options = new File(root, "games/com.mojang/minecraftpe/options.txt");
            if (!options.isFile()) continue;
            try (BufferedReader reader = new BufferedReader(new FileReader(options))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("mp_username:")) {
                        String name = line.substring("mp_username:".length()).trim();
                        if (!name.isEmpty()) return name;
                    }
                }
            } catch (IOException e) {
                Log.w(TAG, "options.txt read failed", e);
            }
        }
        return null;
    }
}
