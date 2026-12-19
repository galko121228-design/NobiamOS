package org.levimc.launcher.ui.dialogs;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;

import org.levimc.launcher.R;
import org.levimc.launcher.ui.views.HubScene;
import org.levimc.launcher.ui.views.HubStage;

/**
 * "Change background" card on the 1610x720 hub grid. The dim buttons report a brightness
 * (100, 75 or 50 percent) so the caller can store it the same way the old list did.
 */
public class BackgroundDialog extends Dialog {

    public interface Listener {
        void onPickMedia();
        void onRestoreIsland();
        void onBrightness(int brightnessPercent);
    }

    private static final int[] BRIGHTNESS = {100, 75, 50};

    private final Listener listener;
    private final int currentBrightness;

    public BackgroundDialog(@NonNull Context context, int currentBrightness, @NonNull Listener listener) {
        super(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        this.currentBrightness = currentBrightness;
        this.listener = listener;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        View root = LayoutInflater.from(getContext()).inflate(R.layout.dialog_change_background, null);
        setContentView(new HubStage(getContext(), root));

        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(lp);
            }
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }

        HubScene.Glass card = root.findViewById(R.id.bgd_card);
        card.sceneBlur = false;

        root.setOnClickListener(v -> dismiss());
        root.findViewById(R.id.bgd_close).setOnClickListener(v -> dismiss());
        root.findViewById(R.id.bgd_pick).setOnClickListener(v -> {
            dismiss();
            listener.onPickMedia();
        });
        root.findViewById(R.id.bgd_restore).setOnClickListener(v -> {
            dismiss();
            listener.onRestoreIsland();
        });

        int[] ids = {R.id.bgd_dim_0, R.id.bgd_dim_25, R.id.bgd_dim_50};
        int selected = 0;
        for (int i = 1; i < BRIGHTNESS.length; i++) {
            if (Math.abs(BRIGHTNESS[i] - currentBrightness) < Math.abs(BRIGHTNESS[selected] - currentBrightness)) {
                selected = i;
            }
        }
        for (int i = 0; i < ids.length; i++) {
            View seg = root.findViewById(ids[i]);
            seg.setSelected(i == selected);
            final int brightness = BRIGHTNESS[i];
            seg.setOnClickListener(v -> {
                dismiss();
                listener.onBrightness(brightness);
            });
        }

        // One short reveal in answer to the tap that opened the card.
        root.setAlpha(0f);
        card.setScaleX(0.96f);
        card.setScaleY(0.96f);
        root.animate().alpha(1f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
    }
}
