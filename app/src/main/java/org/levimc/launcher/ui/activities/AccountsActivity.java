package org.levimc.launcher.ui.activities;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.auth.MsftAccountStore;
import org.levimc.launcher.core.auth.MsftAuthManager;
import org.levimc.launcher.ui.adapter.AccountsAdapter;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.dialogs.LoadingDialog;
import org.levimc.launcher.ui.dialogs.MaxHeightRecyclerView;
import org.levimc.launcher.util.AccountTextUtils;
import org.levimc.launcher.util.PersonalizationManager;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;

import android.util.Pair;

import coelho.msftauth.api.oauth20.OAuth20Token;

public class AccountsActivity extends BaseActivity {

    private TextView gamertagText;
    private TextView privilegesText;
    private TextView xuidText;
    private View profileContentContainer;
    private View emptyStateContainer;
    private Button emptySignInButton;
    private View bottomAddButton;
    private RecyclerView accountsRecyclerView;
    private View rightCardContainer;

    private final AccountsAdapter adapter = new AccountsAdapter();
    private ActivityResultLauncher<Intent> loginLauncher;
    private ExecutorService executor = Executors.newSingleThreadExecutor();
    private LoadingDialog loadingDialog;
    private final AtomicBoolean loginResultHandled = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_accounts);


        gamertagText = findViewById(R.id.gamertag_text);
        privilegesText = findViewById(R.id.privileges_text);
        xuidText = findViewById(R.id.xuid_text);
        profileContentContainer = findViewById(R.id.profile_content);
        emptyStateContainer = findViewById(R.id.empty_state_container);
        emptySignInButton = findViewById(R.id.add_another_button);
        accountsRecyclerView = findViewById(R.id.accounts_recycler_view);
        bottomAddButton = findViewById(R.id.bottom_add_button);
        rightCardContainer = findViewById(R.id.right_card_container);
        applyAccountAccent();

        loginLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                String code = result.getData().getStringExtra("ms_auth_code");
                String codeVerifier = result.getData().getStringExtra("ms_code_verifier");
                if (code != null && codeVerifier != null) {
                    if (!loginResultHandled.compareAndSet(false, true)) {
                        refreshUI();
                        return;
                    }
                    loadingDialog = org.levimc.launcher.util.DialogUtils.ensure(this, loadingDialog);
                    org.levimc.launcher.util.DialogUtils.showWithMessage(loadingDialog, getString(R.string.ms_login_exchanging));

                    executor.execute(() -> {
                        OkHttpClient client = new OkHttpClient();
                        try {
                            OAuth20Token token = MsftAuthManager.exchangeCodeForToken(client, MsftAuthManager.DEFAULT_CLIENT_ID, code, codeVerifier, MsftAuthManager.DEFAULT_SCOPE + " offline_access");

                            runOnUiThread(() -> org.levimc.launcher.util.DialogUtils.showWithMessage(loadingDialog, getString(R.string.ms_login_auth_xbox_device)));
                            MsftAuthManager.XboxAuthResult xbox = MsftAuthManager.performXboxAuth(client, token, this);

                            runOnUiThread(() -> org.levimc.launcher.util.DialogUtils.showWithMessage(loadingDialog, getString(R.string.ms_login_fetch_minecraft_identity)));
                            Pair<String, String> nameAndXuid = MsftAuthManager.fetchMinecraftIdentity(client, xbox.xstsToken());
                            String minecraftUsername = nameAndXuid != null ? nameAndXuid.first : null;
                            String xuid = nameAndXuid != null ? nameAndXuid.second : null;
                            MsftAuthManager.saveAccount(this, token, xbox.gamertag(), minecraftUsername, xuid, xbox.avatarUrl());

                            runOnUiThread(() -> {
                                if (loadingDialog.isShowing()) loadingDialog.dismiss();
                                Toast.makeText(this, getString(R.string.ms_login_success, (minecraftUsername != null ? minecraftUsername : getString(R.string.not_signed_in))), Toast.LENGTH_SHORT).show();
                                refreshUI();
                            });
                        } catch (Exception e) {
                            runOnUiThread(() -> {
                                if (loadingDialog != null && loadingDialog.isShowing()) loadingDialog.dismiss();
                                Toast.makeText(this, getString(R.string.ms_login_failed_detail, e.getMessage()), Toast.LENGTH_LONG).show();
                                refreshUI();
                            });
                        }
                    });
                    return;
                }
            }
            refreshUI();
        });

        View.OnClickListener addAction = v -> {
            loginResultHandled.set(false);
            Intent i = new Intent(this, MsftLoginActivity.class);
            loginLauncher.launch(i);
        };
        if (bottomAddButton != null) bottomAddButton.setOnClickListener(addAction);
        if (bottomAddButton != null) DynamicAnim.applyPressScale(bottomAddButton);

        final AccountsAdapter.OnAccountActionListener accountActions = new AccountsAdapter.OnAccountActionListener() {
            @Override
            public void onSetActive(MsftAccountStore.MsftAccount account) {
                MsftAccountStore.setActive(AccountsActivity.this, account.id);

                boolean withinSevenDays = AccountTextUtils.isRecentlyUpdated(account, 7);

                if (withinSevenDays) {
                    runOnUiThread(() -> {
                        org.levimc.launcher.util.DialogUtils.dismissQuietly(loadingDialog);
                        String statusName = AccountTextUtils.displayNameOrNotSigned(AccountsActivity.this, account);
                        Toast.makeText(AccountsActivity.this, getString(R.string.ms_login_success, statusName), Toast.LENGTH_SHORT).show();
                        refreshUI();
                    });
                    return;
                }

                loadingDialog = org.levimc.launcher.util.DialogUtils.ensure(AccountsActivity.this, loadingDialog);
                org.levimc.launcher.util.DialogUtils.showWithMessage(loadingDialog, getString(R.string.ms_login_auth_xbox_device));

                executor.execute(() -> {
                    OkHttpClient client = new OkHttpClient();
                    try {
                        MsftAuthManager.XboxAuthResult xbox = MsftAuthManager.refreshAndAuth(client, account, AccountsActivity.this);

                        Pair<String, String> nameAndXuid = MsftAuthManager.fetchMinecraftIdentity(client, xbox.xstsToken());
                        String minecraftUsername = nameAndXuid != null ? nameAndXuid.first : null;
                        String xuid = nameAndXuid != null ? nameAndXuid.second : null;
                        MsftAccountStore.addOrUpdate(AccountsActivity.this, account.msUserId, account.refreshToken, xbox.gamertag(), minecraftUsername, xuid, xbox.avatarUrl());
                        MsftAccountStore.setActive(AccountsActivity.this, account.id);

                        runOnUiThread(() -> {
                            org.levimc.launcher.util.DialogUtils.dismissQuietly(loadingDialog);
                            String statusName = minecraftUsername != null ? minecraftUsername : getString(R.string.not_signed_in);
                            Toast.makeText(AccountsActivity.this, getString(R.string.ms_login_success, statusName), Toast.LENGTH_SHORT).show();
                            refreshUI();
                        });
                    } catch (Exception e) {
                        runOnUiThread(() -> {
                            org.levimc.launcher.util.DialogUtils.dismissQuietly(loadingDialog);
                                Toast.makeText(AccountsActivity.this, getString(R.string.ms_login_failed_detail, e.getMessage()), Toast.LENGTH_LONG).show();
                                refreshUI();
                        });
                    }
                });
            }

            @Override
            public void onDelete(MsftAccountStore.MsftAccount account) {
                MsftAccountStore.remove(AccountsActivity.this, account.id);
                Toast.makeText(AccountsActivity.this, R.string.ms_delete, Toast.LENGTH_SHORT).show();
                refreshUI();
            }
        };
        adapter.setOnAccountActionListener(accountActions);

        if (emptySignInButton != null) {
            emptySignInButton.setOnClickListener(addAction);
            DynamicAnim.applyPressScale(emptySignInButton);
        }
        View refreshBtn = findViewById(R.id.btn_refresh_account);
        if (refreshBtn != null) {
            refreshBtn.setOnClickListener(v -> {
                MsftAccountStore.MsftAccount active = getActiveAccount();
                if (active != null) accountActions.onSetActive(active);
            });
            DynamicAnim.applyPressScale(refreshBtn);
        }
        View signOutBtn = findViewById(R.id.btn_sign_out);
        if (signOutBtn != null) {
            signOutBtn.setOnClickListener(v -> {
                MsftAccountStore.MsftAccount active = getActiveAccount();
                if (active != null) accountActions.onDelete(active);
            });
            DynamicAnim.applyPressScale(signOutBtn);
        }

        accountsRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        accountsRecyclerView.setAdapter(adapter);
        if (accountsRecyclerView instanceof MaxHeightRecyclerView) {
            ((MaxHeightRecyclerView) accountsRecyclerView).setMaxHeight(220);
        }
        accountsRecyclerView.post(() -> DynamicAnim.staggerRecyclerChildren(accountsRecyclerView));

        refreshUI();
    }

    private void applyAccountAccent() {
        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();
        if (accent == 0) accent = getColor(R.color.primary);
        if (emptySignInButton != null) {
            emptySignInButton.setBackgroundTintList(ColorStateList.valueOf(accent));
            emptySignInButton.setTextColor(pm.getOnAccentColor(accent));
        }
    }

    private MsftAccountStore.MsftAccount getActiveAccount() {
        List<MsftAccountStore.MsftAccount> list = MsftAccountStore.list(this);
        for (MsftAccountStore.MsftAccount a : list) if (a.active) return a;
        return null;
    }



    private void refreshUI() {
        MsftAccountStore.MsftAccount active = getActiveAccount();
        List<MsftAccountStore.MsftAccount> list = MsftAccountStore.list(this);
        boolean hasActiveAccount = active != null;

        if (hasActiveAccount) {
            gamertagText.setText(AccountTextUtils.displayNameOrNotSigned(this, active));
            privilegesText.setText(getString(R.string.accounts_active_privilege));
            String xuid = active.xuid != null ? active.xuid.trim() : "";
            xuidText.setText(xuid.isEmpty() ? "" : "XUID " + xuid);
        } else {
            gamertagText.setText(getString(R.string.not_signed_in));
            privilegesText.setText("");
            xuidText.setText("");
        }

        if (profileContentContainer != null) {
            profileContentContainer.setVisibility(hasActiveAccount ? View.VISIBLE : View.GONE);
        }
        if (emptyStateContainer != null) {
            emptyStateContainer.setVisibility(hasActiveAccount ? View.GONE : View.VISIBLE);
        }
        if (rightCardContainer != null) rightCardContainer.setVisibility(View.VISIBLE);

        adapter.updateAccounts(list);
    }

    @Override
    protected void onPostCreate(@androidx.annotation.Nullable android.os.Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        DynamicAnim.enterFromSides(findViewById(R.id.accounts_recycler_view), rightCardContainer);
    }
}
