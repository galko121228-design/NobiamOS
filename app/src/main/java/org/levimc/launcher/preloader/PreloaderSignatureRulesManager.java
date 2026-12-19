package org.levimc.launcher.preloader;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONException;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class PreloaderSignatureRulesManager {
    private static final String TAG = "PreloaderSigs";
    private static final String ASSET_RULES = "preloader/preloader_signature_rules_source.json";
    private static final String REMOTE_URL = "https://raw.githubusercontent.com/galko121228-design/NobiamHub/main/"
            + "resources/preloader/preloader_signature_rules_source.json";
    private static final String CACHE_FILE = "nobiam_github_preloader_rules.json";
    private static final String RULES_FILE = "nobiam_effective_preloader_rules.json";
    private static final int MAX_BYTES = 256 * 1024;
    private static final AtomicBoolean refreshing = new AtomicBoolean();
    private static final OkHttpClient client = new OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .build();

    private PreloaderSignatureRulesManager() {}

    public static void refreshOnLauncherStart(Context context) {
        Context app = context.getApplicationContext();
        if (!refreshing.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                Request request = new Request.Builder().url(REMOTE_URL).build();
                try (Response response = client.newCall(request).execute()) {
                    ResponseBody body = response.body();
                    if (!response.isSuccessful() || body == null || body.contentLength() > MAX_BYTES) {
                        Log.w(TAG, "Preloader rules request rejected: HTTP " + response.code());
                        return;
                    }
                    byte[] downloaded = readLimited(body.byteStream());
                    PreloaderRulesDocument.validate(decode(downloaded));
                    writeIfChanged(new AtomicFile(new File(app.getNoBackupFilesDir(), CACHE_FILE)), downloaded);
                }
            } catch (IOException | JSONException e) {
                Log.w(TAG, "Keeping last valid or bundled Preloader rules", e);
            } finally {
                refreshing.set(false);
            }
        }, "nobiam-preloader-rules").start();
    }

    public static synchronized File getRulesFile(Context context) {
        if (context == null) return null;
        File dir = context.getNoBackupFilesDir();
        AtomicFile effective = new AtomicFile(new File(dir, RULES_FILE));
        try (InputStream asset = context.getAssets().open(ASSET_RULES)) {
            String bundled = decode(readLimited(asset));
            String remote = null;
            AtomicFile cache = new AtomicFile(new File(dir, CACHE_FILE));
            try (InputStream input = cache.openRead()) {
                remote = decode(readLimited(input));
            } catch (IOException ignored) {
                // First launch or no readable download: fall back to the bundled rules.
            }
            String merged;
            try {
                merged = PreloaderRulesDocument.merge(bundled, remote);
            } catch (JSONException invalidCache) {
                merged = PreloaderRulesDocument.merge(bundled, null);
            }
            byte[] data = merged.getBytes(StandardCharsets.UTF_8);
            writeIfChanged(effective, data);
            return effective.getBaseFile();
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Preloader rules could not be prepared", e);
            return null;
        }
    }

    private static synchronized void writeIfChanged(AtomicFile target, byte[] bytes) throws IOException {
        try {
            if (Arrays.equals(bytes, target.readFully())) return;
        } catch (IOException ignored) {
            // No usable previous file.
        }
        FileOutputStream stream = target.startWrite();
        try {
            stream.write(bytes);
            stream.getFD().sync();
        } catch (IOException e) {
            target.failWrite(stream);
            throw e;
        }
        target.finishWrite(stream);
        if (!Arrays.equals(bytes, target.readFully())) throw new IOException("Could not commit Preloader rules");
    }

    private static String decode(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > MAX_BYTES) throw new IOException("Preloader rules exceed size limit");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}
