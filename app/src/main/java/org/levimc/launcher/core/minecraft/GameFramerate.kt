package org.levimc.launcher.core.minecraft

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Bedrock reads these options at launch. Never edit a live game's options file. */
object GameFramerate {
    private const val TAG = "GameFramerate"
    private const val OPTIONS_PATH = "games/com.mojang/minecraftpe/options.txt"
    private const val PREFS = "fps_unlock_options_backup"
    const val KEY_MAX_FPS = "gfx_max_framerate"
    const val KEY_VSYNC = "gfx_vsync"
    const val KEY_FRAME_PACING = "frame_pacing_enabled"
    const val UNLOCKED_MAX_FPS = "0" // Bedrock's documented Unlimited value, not 999.
    const val UNLOCKED_VSYNC = "0"
    private val targets = mapOf(KEY_MAX_FPS to UNLOCKED_MAX_FPS, KEY_VSYNC to UNLOCKED_VSYNC,
        KEY_FRAME_PACING to "0")
    private val lines = Regex("(?m)^(\uFEFF?)(${targets.keys.joinToString("|")}):([^\\r\\n]*)")

    @JvmStatic
    fun isEnabled(context: Context): Boolean =
        InbuiltModManager.getInstance(context).isFpsUnlockEnabled

    @JvmStatic
    fun syncWithMod(context: Context, launchIntent: Intent) {
        val enabled = isEnabled(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val roots = listOfNotNull(
            launchIntent.getStringExtra(MinecraftLauncher.EXTRA_STORAGE_FILES_DIR),
            launchIntent.getStringExtra(MinecraftLauncher.EXTRA_STORAGE_EXTERNAL_FILES_DIR)
        ).filter { it.isNotBlank() }.distinct()
        var found = false
        for (root in roots) {
            val file = File(root, OPTIONS_PATH)
            try {
                if (!file.isFile) continue
                found = true
                syncFile(file, prefs, enabled)
            } catch (error: Exception) {
                Log.w(TAG, "Could not update ${file.absolutePath}; continuing launch", error)
            }
        }
        if (enabled && !found) Log.i(TAG, "No options.txt yet; using engine defaults and runtime display request")
    }

    private fun syncFile(file: File, prefs: SharedPreferences, enabled: Boolean) {
        val prefix = "${file.absolutePath}|"
        val old = targets.keys.mapNotNull { key -> prefs.getString(prefix + key, null)?.let { key to it } }.toMap()
        if (!enabled && old.isEmpty()) return
        val original = file.readText(Charsets.UTF_8)
        if (enabled) {
            val previous = mutableMapOf<String, String>()
            val updated = unlockText(original, previous)
            // Record newly encountered keys and user changes before applying the override again.
            // The obsolete value 999 must not replace a known original from an older build.
            val changes = previous.filterNot { (key, value) ->
                key == KEY_MAX_FPS && value == "999" && key in old
            }.filter { (key, value) -> old[key] != value }
            if (changes.isNotEmpty()) {
                val edit = prefs.edit()
                changes.forEach { (key, value) -> edit.putString(prefix + key, value) }
                if (!edit.commit()) throw IOException("Could not save original FPS settings")
            }
            if (updated != original) writeAtomic(file, updated)
            val present = lines.findAll(original).map { it.groupValues[2] }.toSet()
            Log.i(TAG, "FPS options ${if (updated == original) "unchanged" else "updated"}: " +
                "${file.absolutePath}; keys present: ${present.joinToString()}")
        } else {
            val updated = restoreText(original, old)
            if (updated != original) writeAtomic(file, updated)
            val edit = prefs.edit().remove(prefix + "saved")
            old.keys.forEach { edit.remove(prefix + it) }
            if (!edit.commit()) throw IOException("Could not clear restored FPS settings backup")
        }
    }

    private fun writeAtomic(file: File, text: String) {
        val temp = Files.createTempFile(file.toPath().parent, ".fps-options-", ".tmp")
        try {
            temp.toFile().outputStream().use {
                it.write(text.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun rewrite(text: String, transform: (String, String) -> String?): String =
        lines.replace(text) { line ->
            val (bom, key, raw) = line.destructured
            val value = raw.trim()
            val replacement = transform(key, value)
            if (replacement == null || replacement == value) line.value
            else if (value.isEmpty()) "$bom$key:$raw$replacement"
            else "$bom$key:${raw.takeWhile { it.isWhitespace() }}$replacement${raw.takeLastWhile { it.isWhitespace() }}"
        }

    @JvmStatic
    fun unlockText(text: String, previous: MutableMap<String, String>): String =
        rewrite(text) { key, value ->
            val target = targets.getValue(key)
            if (value != target) previous[key] = value
            target
        }

    @JvmStatic
    fun restoreText(text: String, originals: Map<String, String>): String =
        rewrite(text) { key, value ->
            if (value == targets.getValue(key) || (key == KEY_MAX_FPS && value == "999")) originals[key]
            else null
        }
}
