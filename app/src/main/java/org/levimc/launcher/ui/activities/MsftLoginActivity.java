package org.levimc.launcher.ui.activities;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.http.SslError;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.util.Pair;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils;
import org.levimc.launcher.R;
import org.levimc.launcher.core.auth.MsftAccountStore;
import org.levimc.launcher.core.auth.MsftAuthManager;
import org.levimc.launcher.ui.views.HubStage;
import org.levimc.launcher.util.PersonalizationManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import coelho.msftauth.api.oauth20.OAuth20Authorize;
import coelho.msftauth.api.oauth20.OAuth20Desktop;
import coelho.msftauth.api.oauth20.OAuth20Token;
import coelho.msftauth.api.oauth20.OAuth20TokenRequestByCode;
import coelho.msftauth.api.oauth20.OAuth20Util;
import coelho.msftauth.api.xbox.XboxDevice;
import coelho.msftauth.api.xbox.XboxDeviceAuthRequest;
import coelho.msftauth.api.xbox.XboxDeviceKey;
import coelho.msftauth.api.xbox.XboxDeviceToken;
import coelho.msftauth.api.xbox.XboxTitleAuthRequest;
import coelho.msftauth.api.xbox.XboxTitleToken;
import coelho.msftauth.api.xbox.XboxToken;
import coelho.msftauth.api.xbox.XboxUserAuthRequest;
import coelho.msftauth.api.xbox.XboxXSTSAuthRequest;
import coelho.msftauth.api.APIEncoding;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Microsoft sign-in on the hub grid: status card on the left, the sign-in page in a glass frame on the right. */
public class MsftLoginActivity extends BaseActivity {

    private static final String CLIENT_ID = "0000000048183522";
    private static final String SCOPE = "service::user.auth.xboxlive.com::MBI_SSL offline_access";
    private static final String TAG = "MsftLoginActivity";

    private WebView webView;
    private TextView statusText;
    private ValueAnimator progressAnimator;
    private String themeScript;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String codeVerifier;
    private String state;
    private volatile boolean redirectHandled = false;

    @Override
    protected boolean shouldSkipNavBar() { return true; }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The sign-in form must stay put when the keyboard opens, so the window pans instead of resizing the grid.
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);

        View root = getLayoutInflater().inflate(R.layout.activity_msft_login, null);
        if (new PersonalizationManager(this).hasBackgroundImage()) {
            // The user's own wallpaper replaces the hub sky, like on every other screen.
            root.findViewById(R.id.hub_scene).setVisibility(View.GONE);
            root.setBackground(null);
        }
        setContentView(new HubStage(this, root));

        webView = root.findViewById(R.id.msft_login_webview);
        statusText = root.findViewById(R.id.msft_login_status);
        root.findViewById(R.id.msft_cancel).setOnClickListener(v -> cancelLogin());
        startProgress(root.findViewById(R.id.msft_progress_seg));

        statusText.setText(R.string.ms_login_starting);

        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();

        webView.getSettings().setJavaScriptEnabled(true);
        webView.setBackgroundColor(getColor(R.color.msft_web_bg));
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null && url.startsWith(OAuth20Util.REDIRECT_URI)) {
                    if (redirectHandled) return true;
                    redirectHandled = true;
                    handleRedirect(url);
                    return true;
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request != null && request.getUrl() != null ? request.getUrl().toString() : null;
                if (url != null && url.startsWith(OAuth20Util.REDIRECT_URI)) {
                    if (redirectHandled) return true;
                    redirectHandled = true;
                    handleRedirect(url);
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                applyPageTheme(view, url);
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                super.onPageCommitVisible(view, url);
                applyPageTheme(view, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                applyPageTheme(view, url);
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                Toast.makeText(MsftLoginActivity.this, "SSL error: " + error.toString(), Toast.LENGTH_LONG).show();
            }
        });

        codeVerifier = org.levimc.launcher.util.CryptoUtils.generateCodeVerifier();
        state = org.levimc.launcher.util.CryptoUtils.randomString(32);

        String url = MsftAuthManager.buildAuthorizeUrl(CLIENT_ID, SCOPE, org.levimc.launcher.util.CryptoUtils.urlSafeBase64(org.levimc.launcher.util.CryptoUtils.sha256(codeVerifier)), state);
        webView.loadUrl(url);
    }


    /** Only Microsoft's own sign-in hosts get the Nobiam look; any other page is left untouched. */
    private static boolean isMicrosoftSignInHost(String url) {
        if (url == null) return false;
        try {
            String host = android.net.Uri.parse(url).getHost();
            if (host == null) return false;
            host = host.toLowerCase(java.util.Locale.ROOT);
            return host.equals("login.live.com") || host.equals("account.live.com")
                    || host.equals("login.microsoftonline.com") || host.equals("login.microsoft.com")
                    || host.endsWith(".live.com") || host.endsWith(".microsoftonline.com");
        } catch (Exception e) {
            return false;
        }
    }

    /** Adds one <style> element (res/raw/msft_login_theme.css) to the sign-in page so it matches the mockup. */
    private void applyPageTheme(WebView view, String url) {
        if (view == null || !isMicrosoftSignInHost(url)) return;
        if (themeScript == null) {
            try (InputStream in = getResources().openRawResource(R.raw.msft_login_theme)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                String css = new String(out.toByteArray(), StandardCharsets.UTF_8);
                themeScript = "(function(){var id='nobiam-msft-theme';var s=document.getElementById(id);"
                        + "if(!s){s=document.createElement('style');s.id=id;"
                        + "(document.head||document.documentElement).appendChild(s);}"
                        + "s.textContent=" + JSONObject.quote(css) + ";})();";
            } catch (Exception e) {
                Log.w(TAG, "Sign-in theme not loaded", e);
                themeScript = "";
            }
        }
        if (!themeScript.isEmpty()) view.evaluateJavascript(themeScript, null);
    }

    private void cancelLogin() {
        setResult(RESULT_CANCELED);
        finish();
    }

    /** Green segment sliding along the 424px track (segment 144px, so it travels 280px). */
    private void startProgress(View segment) {
        progressAnimator = ValueAnimator.ofFloat(0f, 280f);
        progressAnimator.setDuration(1100);
        progressAnimator.setRepeatMode(ValueAnimator.REVERSE);
        progressAnimator.setRepeatCount(ValueAnimator.INFINITE);
        progressAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        progressAnimator.addUpdateListener(a -> segment.setTranslationX((float) a.getAnimatedValue()));
        progressAnimator.start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (progressAnimator != null) progressAnimator.cancel();
        executor.shutdown();
    }

    private void handleRedirect(String url) {
        try {
            OAuth20Desktop desktop = new OAuth20Desktop(url);
            String code = desktop.getCode();
            if (code == null) {
                Toast.makeText(this, R.string.ms_login_failed, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            Intent data = new Intent();
            data.putExtra("ms_auth_code", code);
            data.putExtra("ms_code_verifier", codeVerifier);
            setResult(RESULT_OK, data);
            finish();
        } catch (Exception e) {
            Toast.makeText(this, R.string.ms_login_failed, Toast.LENGTH_SHORT).show();
            finish();
        }
    }
}