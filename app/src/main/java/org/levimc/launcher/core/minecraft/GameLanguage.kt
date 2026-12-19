package org.levimc.launcher.core.minecraft

import android.content.Intent
import android.util.Log
import java.io.File
import java.util.Locale

/**
 * Makes the launched Minecraft use Russian.
 *
 * Bedrock reads its UI language from `game_language` in `games/com.mojang/minecraftpe/options.txt`
 * and only falls back to the Java default locale on the very first run (no options file yet).
 * So we do both: set the process default locale (covers a fresh install) and rewrite the line in any
 * existing options.txt (covers an install that already saved `en_US`).
 */
object GameLanguage {
    private const val TAG = "GameLanguage"
    private const val OPTION_KEY = "game_language"
    const val RUSSIAN = "ru_RU"
    private const val OPTIONS_PATH = "games/com.mojang/minecraftpe/options.txt"

    @JvmStatic
    fun applyRussian(launchIntent: Intent) {
        try {
            Locale.setDefault(Locale("ru", "RU"))
        } catch (error: Throwable) {
            Log.w(TAG, "Could not set default locale", error)
        }

        // Internal and external storage each have their own options.txt; the game picks one, so update both.
        val roots = listOfNotNull(
            launchIntent.getStringExtra(MinecraftLauncher.EXTRA_STORAGE_FILES_DIR),
            launchIntent.getStringExtra(MinecraftLauncher.EXTRA_STORAGE_EXTERNAL_FILES_DIR)
        ).filter { it.isNotBlank() }.distinct()

        for (root in roots) {
            val optionsFile = File(root, OPTIONS_PATH)
            if (!optionsFile.isFile) continue
            try {
                setLanguageInOptions(optionsFile, RUSSIAN)
            } catch (error: Throwable) {
                // Never block a launch over a language preference.
                Log.w(TAG, "Could not update ${optionsFile.absolutePath}", error)
            }
        }
    }

    /** Rewrites only the `game_language` line; every other line stays byte-for-byte as the game wrote it. */
    @JvmStatic
    fun setLanguageInOptions(optionsFile: File, language: String): Boolean {
        val original = optionsFile.readText(Charsets.UTF_8)
        val newline = if (original.contains("\r\n")) "\r\n" else "\n"
        val lines = original.split(newline).toMutableList()

        var found = false
        var changed = false
        for (i in lines.indices) {
            val line = lines[i]
            if (line.startsWith("$OPTION_KEY:")) {
                found = true
                val replacement = "$OPTION_KEY:$language"
                if (line.trim() != replacement) {
                    lines[i] = replacement
                    changed = true
                }
            }
        }
        if (!found) {
            // Keep a trailing newline intact: options.txt normally ends with one, leaving a last empty element.
            val insertAt = if (lines.isNotEmpty() && lines.last().isEmpty()) lines.size - 1 else lines.size
            lines.add(insertAt, "$OPTION_KEY:$language")
            changed = true
        }
        if (changed) {
            optionsFile.writeText(lines.joinToString(newline), Charsets.UTF_8)
        }
        return changed
    }
}
