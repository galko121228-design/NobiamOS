package org.levimc.launcher.ui.activities;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import org.levimc.launcher.ui.views.HubStage;
import android.view.animation.AccelerateDecelerateInterpolator;

import androidx.interpolator.view.animation.LinearOutSlowInInterpolator;

import org.levimc.launcher.R;
import org.levimc.launcher.databinding.ActivitySplashBinding;
import org.levimc.launcher.preloader.PreloaderSignatureRulesManager;
import org.levimc.launcher.util.LauncherStorage;
import org.levimc.launcher.util.PersonalizationManager;

import java.util.Locale;

@SuppressLint("CustomSplashScreen")
public class SplashActivity extends BaseActivity {

    @Override
    protected boolean shouldSkipNavBar() { return true; }

    private ActivitySplashBinding binding;
    private boolean navigated = false;
    private ObjectAnimator progressAnimator;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        syncSystemLocale();
        super.onCreate(savedInstanceState);
        binding = ActivitySplashBinding.inflate(getLayoutInflater());
        if (new PersonalizationManager(this).hasBackgroundImage()) {
            // The user's own wallpaper replaces the hub sky, like on every other screen.
            binding.hubScene.setVisibility(View.GONE);
            binding.getRoot().setBackground(null);
        }
        setContentView(new HubStage(this, binding.getRoot()));

        applySplashTheme();

        binding.splashCardHost.setAlpha(0f);
        binding.splashCardHost.setScaleX(0.96f);
        binding.splashCardHost.setScaleY(0.96f);
        binding.imgLogo.setAlpha(0f);
        binding.imgLogo.setScaleX(0.8f);
        binding.imgLogo.setScaleY(0.8f);
        binding.tvAppName.setAlpha(0f);
        binding.tvAppName.setTranslationY(20f);
        binding.tvTagline.setAlpha(0f);
        binding.tvTagline.setTranslationY(20f);
        binding.splashProgressBlock.setAlpha(0f);
        binding.loadingBar.setProgress(0);

        warmUpStorageAndVersions();

        binding.getRoot().post(this::startSplashSequence);
    }

    private void warmUpStorageAndVersions() {
        Context appContext = getApplicationContext();
        new Thread(() -> {
            LauncherStorage.ensureNoMedia(appContext);
        }, "launcher-storage-warmup").start();
        PreloaderSignatureRulesManager.refreshOnLauncherStart(appContext);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (progressAnimator != null) progressAnimator.cancel();
    }

    private void startSplashSequence() {
        binding.splashCardHost.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(450)
            .setInterpolator(new LinearOutSlowInInterpolator())
            .start();

        binding.imgLogo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(500)
            .setStartDelay(200)
            .setInterpolator(new LinearOutSlowInInterpolator())
            .start();

        binding.tvAppName.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(400)
            .setStartDelay(350)
            .setInterpolator(new LinearOutSlowInInterpolator())
            .start();

        binding.tvTagline.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(400)
            .setStartDelay(450)
            .setInterpolator(new LinearOutSlowInInterpolator())
            .start();

        binding.splashProgressBlock.postDelayed(() -> {
            binding.splashProgressBlock.animate().alpha(1f).setDuration(300).start();
            startLoadingAnimation();
        }, 600);
    }

    /** Progress fill and percent follow the chosen accent; everything else is the shared glass look. */
    private void applySplashTheme() {
        int accent = resolveAccentColor();
        binding.loadingBar.setProgressTintList(ColorStateList.valueOf(accent));
        binding.tvPercent.setTextColor(accent);
    }

    private int resolveAccentColor() {
        int accent = new PersonalizationManager(this).getAccentColor();
        return accent != 0 ? accent : getColor(R.color.primary);
    }

    private void startLoadingAnimation() {
        progressAnimator = ObjectAnimator.ofInt(binding.loadingBar, "progress", 0, 100);
        progressAnimator.setDuration(2200);
        progressAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        progressAnimator.addUpdateListener(animation ->
            binding.tvPercent.setText(animation.getAnimatedValue() + "%"));
        progressAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                navigateToMain();
            }
        });
        progressAnimator.start();
    }

    private void navigateToMain() {
        if (navigated) return;
        navigated = true;

        binding.getRoot().animate()
            .alpha(0f)
            .setDuration(300)
            .withEndAction(() -> {
                Intent intent = new Intent(SplashActivity.this, MainActivity.class);
                startActivity(intent);
                finish();
                overridePendingTransition(0, 0);
            })
            .start();
    }

    private void syncSystemLocale() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                android.app.LocaleManager localeManager = getSystemService(android.app.LocaleManager.class);
                if (localeManager != null) {
                    android.os.LocaleList appLocales = localeManager.getApplicationLocales();
                    android.os.LocaleList systemLocales = localeManager.getSystemLocales();
                    if (!appLocales.isEmpty()) {
                        localeManager.setApplicationLocales(android.os.LocaleList.getEmptyLocaleList());
                    }
                    if (!systemLocales.isEmpty()) {
                        Locale.setDefault(systemLocales.get(0));
                    }
                }
            } catch (Exception ignored) {}
        }
    }
}
