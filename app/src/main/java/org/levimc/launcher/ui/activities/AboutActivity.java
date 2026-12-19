package org.levimc.launcher.ui.activities;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;

import org.levimc.launcher.R;
import org.levimc.launcher.ui.animation.DynamicAnim;

public class AboutActivity extends BaseActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);
        setupNavBar();
        setupLinks();

        DynamicAnim.applyPressScaleRecursively(findViewById(android.R.id.content));
    }

    private void setupLinks() {
        setupLinkButton(R.id.btn_telegram, "https://t.me/NobiamOS");
        setupLinkButton(R.id.btn_github, getString(R.string.nobiam_repository_url));
    }
    @Override
    protected void onResume() {
        super.onResume();
        setActiveNavTab(R.id.nav_tab_about);
    }
    private void setupNavBar() {
        setActiveNavTab(R.id.nav_tab_about);
    }

    private void setupLinkButton(int viewId, String url) {
        TextView btn = findViewById(viewId);
        if (btn == null) return;
        btn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {}
        });
        DynamicAnim.applyPressScale(btn);
    }
}
