package org.levimc.launcher.ui.activities;

import android.app.Activity;
import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.app.ActivityOptionsCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.minecraft.MinecraftVersionCompatibility;
import org.levimc.launcher.util.PersonalizationManager;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.dialogs.CustomAlertDialog;
import org.levimc.launcher.ui.dialogs.InstallProgressDialog;
import org.levimc.launcher.util.ApkImportManager;
import org.levimc.launcher.util.InstanceBackupManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class InstancesActivity extends BaseActivity {
    public static final String EXTRA_RESTORE_BACKUP_ON_OPEN = "restore_backup_on_open";

    private static final int FILTER_ALL = 0;
    private static final int FILTER_CUSTOM = 1;
    private static final int SORT_NEWEST = 0;
    private static final int SORT_OLDEST = 1;
    private static final int SORT_NAME = 2;
    private static final int SORT_INSTALLED = 3;
    private static final int REQUEST_BATCH_BACKUP_STORAGE = 4301;
    private static final int CARD_GLASS_ALPHA_LIGHT = 48;
    private static final int CARD_GLASS_ALPHA_DARK = 58;
    private static final int CARD_OUTLINE_ALPHA_LIGHT = 90;
    private static final int CARD_OUTLINE_ALPHA_DARK = 86;
    private static final int CARD_TEXT_PRIMARY_LIGHT = Color.rgb(27, 31, 35);
    private static final int CARD_TEXT_SECONDARY_LIGHT = Color.rgb(68, 75, 82);
    private static final int CARD_TEXT_SECONDARY_DARK = Color.rgb(224, 228, 232);

    private VersionManager versionManager;
    private RecyclerView recyclerView;
    private InstanceCardAdapter adapter;
    private TextView filterAll, filterCustom;
    private TextView instanceCountBadge;
    private EditText searchInput;
    private View sortButton;
    private TextView sortLabel;
    private View emptyView;
    private int currentSort = SORT_NEWEST;
    private int currentFilter = FILTER_ALL;
    private List<GameVersion> allVersions = new ArrayList<>();

    private ApkImportManager apkImportManager;
    private InstanceBackupManager backupManager;
    private InstallProgressDialog restoreProgressDialog;
    private InstallProgressDialog batchBackupProgressDialog;
    private TextView batchBackupButton;
    private List<GameVersion> pendingBatchBackupVersions = new ArrayList<>();
    private List<String> batchBackupPaths = new ArrayList<>();
    private List<String> batchBackupFailures = new ArrayList<>();
    private int batchBackupIndex;
    private ActivityResultLauncher<Intent> apkImportResultLauncher;
    private ActivityResultLauncher<Intent> backupImportResultLauncher;
    private boolean firstResume = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_instances);
        setupNavBar();

        versionManager = VersionManager.get(this);

        apkImportManager = new ApkImportManager(this, null);
        backupManager = new InstanceBackupManager(this);
        apkImportManager.setOnImportCompleteListener(() -> {
            versionManager.loadAllVersions();
            loadVersions();
            applyFilters();
        });
        apkImportResultLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (apkImportManager != null)
                        apkImportManager.handleActivityResult(result.getResultCode(), result.getData());
                }
        );

        backupImportResultLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK
                            && result.getData() != null
                            && result.getData().getData() != null) {
                        restoreBackup(result.getData().getData());
                    }
                }
        );

        recyclerView = findViewById(R.id.instances_recycler);
        filterAll = findViewById(R.id.filter_all);
        filterCustom = findViewById(R.id.filter_custom);
        instanceCountBadge = findViewById(R.id.instance_count_badge);
        searchInput = findViewById(R.id.search_input);
        sortButton = findViewById(R.id.sort_button);
        sortLabel = findViewById(R.id.sort_label);
        emptyView = findViewById(R.id.instances_empty);

        int spanCount = 1;
        GridLayoutManager layoutManager = new GridLayoutManager(this, 1);
        recyclerView.setLayoutManager(layoutManager);

        int spacing = (int) (10 * getResources().getDisplayMetrics().density);
        recyclerView.addItemDecoration(new GridSpacingDecoration(spanCount, spacing));

        loadVersions();

        GameVersion selectedVersion = versionManager.getSelectedVersion();
        adapter = new InstanceCardAdapter(allVersions, selectedVersion);
        recyclerView.setAdapter(adapter);

        adapter.setOnItemClickListener(version -> {
            versionManager.selectVersion(version);
            adapter.setSelectedVersion(version);
            adapter.notifyDataSetChanged();
        });

        setupFilterTabs();
        setupSearch();
        setupSort();
        setupImportButton();
        setupBackupImportButton();
        setupBatchBackupButton();
        updateCount();
        handleBackupOpenIntent(getIntent());

        DynamicAnim.applyPressScaleRecursively(findViewById(android.R.id.content));
        recyclerView.post(() -> DynamicAnim.staggerRecyclerChildren(recyclerView));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleBackupOpenIntent(intent);
    }

    private int calculateSpanCount() {
        float displayWidth = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density;
        float cardMinWidth = 240f;
        float padding = 40f;
        int count = (int) ((displayWidth - padding) / cardMinWidth);
        return Math.max(2, count);
    }

    private void loadVersions() {
        allVersions.clear();
        List<GameVersion> installed = versionManager.getInstalledVersions();
        List<GameVersion> custom = versionManager.getCustomVersions();
        if (installed != null) allVersions.addAll(installed);
        if (custom != null) allVersions.addAll(custom);

        Collections.sort(allVersions, (a, b) -> {
            String va = a.versionCode != null ? a.versionCode : "";
            String vb = b.versionCode != null ? b.versionCode : "";
            return vb.compareTo(va);
        });
    }

    private void setupFilterTabs() {
        updateFilterUI();

        filterAll.setOnClickListener(v -> {
            currentFilter = FILTER_ALL;
            updateFilterUI();
            applyFilters();
        });
        filterCustom.setOnClickListener(v -> {
            currentFilter = FILTER_CUSTOM;
            updateFilterUI();
            applyFilters();
        });
    }

    private void updateFilterUI() {
        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();
        if (accent == 0) accent = ContextCompat.getColor(this, R.color.primary);
        float density = getResources().getDisplayMetrics().density;
        TextView[] tabs = {filterAll, filterCustom};
        for (int i = 0; i < tabs.length; i++) {
            boolean selected = (i == currentFilter);
            tabs[i].setSelected(selected);
            if (selected) {
                GradientDrawable thumb = new GradientDrawable();
                thumb.setShape(GradientDrawable.RECTANGLE);
                thumb.setColor(accent);
                thumb.setCornerRadius(100 * density);
                tabs[i].setBackground(thumb);
                tabs[i].setTextColor(pm.getOnAccentColor(accent));
                tabs[i].setTypeface(null, android.graphics.Typeface.BOLD);
            } else {
                tabs[i].setBackground(null);
                tabs[i].setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
                tabs[i].setTypeface(null, android.graphics.Typeface.NORMAL);
            }
        }
    }

    private void setupSort() {
        if (sortButton == null) return;
        updateSortLabel();
        sortButton.setOnClickListener(v -> {
            android.widget.PopupMenu menu = new android.widget.PopupMenu(this, v);
            menu.getMenu().add(0, SORT_NEWEST, 0, R.string.sort_version_newest);
            menu.getMenu().add(0, SORT_OLDEST, 1, R.string.sort_version_oldest);
            menu.getMenu().add(0, SORT_NAME, 2, R.string.sort_name_az);
            menu.getMenu().add(0, SORT_INSTALLED, 3, R.string.sort_installed_first);
            menu.setOnMenuItemClickListener(item -> {
                currentSort = item.getItemId();
                updateSortLabel();
                applyFilters();
                return true;
            });
            menu.show();
        });
    }

    private void updateSortLabel() {
        if (sortLabel == null) return;
        int res;
        switch (currentSort) {
            case SORT_OLDEST: res = R.string.sort_version_oldest; break;
            case SORT_NAME: res = R.string.sort_name_az; break;
            case SORT_INSTALLED: res = R.string.sort_installed_first; break;
            default: res = R.string.sort_version_newest; break;
        }
        sortLabel.setText(res);
    }

    private java.util.Comparator<GameVersion> buildComparator() {
        switch (currentSort) {
            case SORT_OLDEST:
                return (x, y) -> compareVersionCodes(x.versionCode, y.versionCode);
            case SORT_NAME:
                return (x, y) -> sortName(x).compareToIgnoreCase(sortName(y));
            case SORT_INSTALLED:
                return (x, y) -> {
                    if (x.isInstalled != y.isInstalled) return x.isInstalled ? -1 : 1;
                    return compareVersionCodes(y.versionCode, x.versionCode);
                };
            default:
                return (x, y) -> compareVersionCodes(y.versionCode, x.versionCode);
        }
    }

    private static String sortName(GameVersion v) {
        if (v.displayName != null && !v.displayName.isEmpty()) return v.displayName;
        return v.versionCode != null ? v.versionCode : "";
    }

    private static int compareVersionCodes(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        try {
            return MinecraftVersionCompatibility.compareVersions(a, b);
        } catch (IllegalArgumentException ignored) {
            // Non-Minecraft labels are still sorted with the legacy fallback.
            String[] pa = a.split("[^0-9]+");
            String[] pb = b.split("[^0-9]+");
            int n = Math.max(pa.length, pb.length);
            for (int i = 0; i < n; i++) {
                long x = parseNumber(i < pa.length ? pa[i] : "");
                long y = parseNumber(i < pb.length ? pb[i] : "");
                if (x != y) return Long.compare(x, y);
            }
            return a.compareToIgnoreCase(b);
        }
    }

    private static long parseNumber(String s) {
        try {
            return s.isEmpty() ? 0L : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private void setupSearch() {
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                applyFilters();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
    }

    private void setupImportButton() {
        TextView btnImport = findViewById(R.id.btn_import_apk);
        if (btnImport == null) return;
        btnImport.setVisibility(View.VISIBLE);
        btnImport.setSelected(true);
        btnImport.setOnClickListener(v -> startApkFilePicker());
    }

    private void setupBackupImportButton() {
        TextView btnImportBackup = findViewById(R.id.btn_import_backup);
        if (btnImportBackup == null) return;
        btnImportBackup.setVisibility(View.VISIBLE);
        btnImportBackup.setSelected(true);
        btnImportBackup.setOnClickListener(v -> startBackupImportPicker());
    }

    private void setupBatchBackupButton() {
        batchBackupButton = findViewById(R.id.btn_batch_backup);
        if (batchBackupButton == null) return;
        batchBackupButton.setVisibility(View.VISIBLE);
        batchBackupButton.setSelected(true);
        batchBackupButton.setOnClickListener(v -> showBatchBackupSelection());
    }

    private void applyAccentButtonStyle(TextView button) {
        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();
        if (accent != 0) {
            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
            gd.setShape(GradientDrawable.RECTANGLE);
            gd.setColor(accent);
            gd.setCornerRadius(20 * getResources().getDisplayMetrics().density);
            button.setBackground(gd);
            button.setTextColor(pm.getOnAccentColor(accent));
        }
    }

    private void startApkFilePicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        String[] mimeTypes = {"application/vnd.android.package-archive", "application/octet-stream", "application/zip"};
        intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
        apkImportResultLauncher.launch(intent);
    }

    private void startBackupImportPicker() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        String[] mimeTypes = {
                "application/zip",
                "application/x-zip",
                "application/x-zip-compressed",
                "application/octet-stream"
        };
        intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes);
        backupImportResultLauncher.launch(intent);
    }

    private void restoreBackup(android.net.Uri backupUri) {
        restoreProgressDialog = new InstallProgressDialog(this);
        restoreProgressDialog.setTitleText(getString(R.string.instance_restore_title));
        restoreProgressDialog.setStatusText(getString(R.string.instance_restore_in_progress));
        restoreProgressDialog.setProgress(0);
        restoreProgressDialog.show();

        backupManager.restore(backupUri, new InstanceBackupManager.RestoreCallback() {
            @Override
            public void onStarted() {
                if (restoreProgressDialog != null) {
                    restoreProgressDialog.setProgress(0);
                    restoreProgressDialog.setStatusText(getString(R.string.instance_restore_in_progress));
                }
            }

            @Override
            public void onProgress(int progress) {
                if (restoreProgressDialog != null) {
                    restoreProgressDialog.setProgress(progress);
                }
            }

            @Override
            public void onSuccess(String restoredName) {
                finishRestoreProgress();
                versionManager.loadAllVersions();
                loadVersions();
                if (adapter != null) {
                    adapter.setSelectedVersion(versionManager.getSelectedVersion());
                    applyFilters();
                }
                new CustomAlertDialog(InstancesActivity.this)
                        .setTitleText(getString(R.string.instance_restore_success_title))
                        .setMessage(getString(R.string.instance_restore_success_message, restoredName))
                        .setPositiveButton(getString(R.string.confirm), null)
                        .show();
            }

            @Override
            public void onError(String message) {
                finishRestoreProgress();
                new CustomAlertDialog(InstancesActivity.this)
                        .setTitleText(getString(R.string.instance_restore_failed_title))
                        .setMessage(getString(R.string.instance_restore_failed_message, message))
                        .setPositiveButton(getString(R.string.confirm), null)
                        .show();
            }
        });
    }

    private void showBatchBackupSelection() {
        versionManager.loadAllVersions();
        loadVersions();
        if (allVersions.isEmpty()) {
            new CustomAlertDialog(this)
                    .setTitleText(getString(R.string.instance_batch_backup_title))
                    .setMessage(getString(R.string.instance_batch_backup_no_instances))
                    .setPositiveButton(getString(R.string.confirm), null)
                    .show();
            return;
        }

        List<GameVersion> selectableVersions = new ArrayList<>(allVersions);
        boolean[] selected = new boolean[selectableVersions.size()];
        for (int i = 0; i < selected.length; i++) {
            selected[i] = true;
        }

        CustomAlertDialog[] dialogRef = new CustomAlertDialog[1];
        Runnable updateBackupButton = () -> updateBatchBackupDialogButton(dialogRef[0], selected);
        View content = createBatchBackupSelectionView(selectableVersions, selected, updateBackupButton);
        CustomAlertDialog dialog = new CustomAlertDialog(this)
                .setTitleText(getString(R.string.instance_batch_backup_title))
                .setCustomView(content)
                .setUseHubStyle(true)
                .setHeaderIcon(R.drawable.ic_action_backup)
                .setBlurBackground(true)
                .setPositiveButton(getString(R.string.backup), v -> {
                    List<GameVersion> versionsToBackup = collectSelectedVersions(selectableVersions, selected);
                    if (versionsToBackup.isEmpty()) {
                        Toast.makeText(this, R.string.instance_batch_backup_no_selection, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    startBatchBackupWithPermissionCheck(versionsToBackup);
                })
                .setNegativeButton(getString(R.string.cancel), null);
        dialogRef[0] = dialog;
        dialog.show();
        updateBatchBackupDialogButton(dialog, selected);
    }

    private View createBatchBackupSelectionView(List<GameVersion> versions, boolean[] selected, Runnable onSelectionChanged) {
        float density = getResources().getDisplayMetrics().density;
        int horizontalPadding = (int) (2 * density);
        int rowVerticalPadding = (int) (10 * density);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(horizontalPadding, 0, horizontalPadding, 0);

        TextView message = new TextView(this);
        message.setText(R.string.instance_batch_backup_select_message);
        message.setTextColor(android.graphics.Color.rgb(220, 232, 242));
        message.setTextSize(14);
        message.setLineSpacing(0f, 1.08f);
        message.setFontFeatureSettings("kern");
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        messageParams.bottomMargin = (int) (14 * density);
        container.addView(message, messageParams);

        CheckBox selectAll = new CheckBox(this);
        selectAll.setText(R.string.instance_batch_backup_select_all);
        selectAll.setTextColor(getResources().getColor(R.color.on_surface, getTheme()));
        selectAll.setTextSize(14);
        selectAll.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        selectAll.setGravity(android.view.Gravity.CENTER_VERTICAL);
        selectAll.setChecked(true);
        selectAll.setMinHeight((int) (52 * density));
        selectAll.setPadding((int) (14 * density), rowVerticalPadding,
                (int) (14 * density), rowVerticalPadding);
        selectAll.setBackgroundResource(R.drawable.hub_dialog_select_all);
        applyCheckBoxTheme(selectAll);
        LinearLayout.LayoutParams selectAllParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        selectAllParams.bottomMargin = (int) (12 * density);
        container.addView(selectAll, selectAllParams);

        View divider = new View(this);
        divider.setBackgroundColor(getResources().getColor(R.color.divider, getTheme()));
        divider.setAlpha(0.35f);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, (int) density));
        dividerParams.bottomMargin = (int) (8 * density);
        container.addView(divider, dividerParams);

        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(list, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT
        ));

        com.google.android.material.switchmaterial.SwitchMaterial[] switches =
                new com.google.android.material.switchmaterial.SwitchMaterial[versions.size()];
        boolean[] updatingAll = {false};
        for (int i = 0; i < versions.size(); i++) {
            int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setMinimumHeight((int) (56 * density));
            row.setPadding((int) (14 * density), rowVerticalPadding,
                    (int) (12 * density), rowVerticalPadding);
            row.setBackgroundResource(R.drawable.hub_dialog_choice);
            row.setSelected(true);

            TextView label = new TextView(this);
            label.setText(getVersionLabel(versions.get(i)));
            label.setTextColor(getResources().getColor(R.color.on_surface, getTheme()));
            label.setTextSize(14);
            label.setSingleLine(false);
            label.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            labelParams.setMarginEnd((int) (12 * density));
            row.addView(label, labelParams);

            com.google.android.material.switchmaterial.SwitchMaterial item =
                    new com.google.android.material.switchmaterial.SwitchMaterial(this);
            item.setChecked(true);
            item.setContentDescription(getVersionLabel(versions.get(i)));
            row.addView(item, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            item.setOnCheckedChangeListener((buttonView, isChecked) -> {
                selected[index] = isChecked;
                row.setSelected(isChecked);
                if (updatingAll[0]) return;
                updatingAll[0] = true;
                selectAll.setChecked(areAllSelected(selected));
                updatingAll[0] = false;
                if (onSelectionChanged != null) {
                    onSelectionChanged.run();
                }
            });
            row.setOnClickListener(v -> item.setChecked(!item.isChecked()));
            switches[i] = item;
            LinearLayout.LayoutParams itemParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            itemParams.bottomMargin = (int) (8 * density);
            list.addView(row, itemParams);
        }

        selectAll.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingAll[0]) return;
            updatingAll[0] = true;
            for (int i = 0; i < switches.length; i++) {
                selected[i] = isChecked;
                switches[i].setChecked(isChecked);
            }
            updatingAll[0] = false;
            if (onSelectionChanged != null) {
                onSelectionChanged.run();
            }
        });

        int rowHeight = (int) (64 * density);
        int maxHeight = (int) (300 * density);
        int minHeight = (int) (104 * density);
        int listHeight = Math.min(maxHeight, Math.max(minHeight, versions.size() * rowHeight));
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                listHeight
        );
        scrollParams.topMargin = (int) (6 * density);
        container.addView(scrollView, scrollParams);
        return container;
    }

    private void applyCheckBoxTheme(CheckBox checkBox) {
        PersonalizationManager pm = new PersonalizationManager(this);
        int accent = pm.getAccentColor();
        if (accent == 0) {
            accent = getResources().getColor(R.color.primary, getTheme());
        }
        int unchecked = getResources().getColor(R.color.text_secondary, getTheme());
        int disabled = Color.argb(88, Color.red(unchecked), Color.green(unchecked), Color.blue(unchecked));
        ColorStateList tint = new ColorStateList(
                new int[][]{
                        new int[]{-android.R.attr.state_enabled},
                        new int[]{android.R.attr.state_checked},
                        new int[]{}
                },
                new int[]{disabled, accent, unchecked}
        );
        checkBox.setButtonTintList(tint);
    }

    private void updateBatchBackupDialogButton(CustomAlertDialog dialog, boolean[] selected) {
        if (dialog == null || dialog.getPositiveButton() == null) return;
        boolean hasSelection = false;
        if (selected != null) {
            for (boolean item : selected) {
                if (item) {
                    hasSelection = true;
                    break;
                }
            }
        }
        dialog.getPositiveButton().setEnabled(hasSelection);
        dialog.getPositiveButton().setAlpha(hasSelection ? 1f : 0.55f);
    }

    private List<GameVersion> collectSelectedVersions(List<GameVersion> versions, boolean[] selected) {
        List<GameVersion> result = new ArrayList<>();
        for (int i = 0; i < versions.size() && i < selected.length; i++) {
            if (selected[i]) {
                result.add(versions.get(i));
            }
        }
        return result;
    }

    private boolean areAllSelected(boolean[] selected) {
        if (selected == null || selected.length == 0) return false;
        for (boolean item : selected) {
            if (!item) return false;
        }
        return true;
    }

    private void startBatchBackupWithPermissionCheck(List<GameVersion> versionsToBackup) {
        pendingBatchBackupVersions = new ArrayList<>(versionsToBackup);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_BATCH_BACKUP_STORAGE);
            return;
        }
        startBatchBackup();
    }

    private void startBatchBackup() {
        if (pendingBatchBackupVersions == null || pendingBatchBackupVersions.isEmpty()) {
            return;
        }
        batchBackupIndex = 0;
        batchBackupPaths = new ArrayList<>();
        batchBackupFailures = new ArrayList<>();
        setBatchBackupButtonEnabled(false);

        batchBackupProgressDialog = new InstallProgressDialog(this);
        batchBackupProgressDialog.setTitleText(getString(R.string.instance_batch_backup_title));
        batchBackupProgressDialog.setStatusText(getString(
                R.string.instance_batch_backup_in_progress,
                getVersionLabel(pendingBatchBackupVersions.get(0)),
                1,
                pendingBatchBackupVersions.size()
        ));
        batchBackupProgressDialog.setProgress(0);
        batchBackupProgressDialog.show();

        runNextBatchBackup();
    }

    private void runNextBatchBackup() {
        if (batchBackupIndex >= pendingBatchBackupVersions.size()) {
            finishBatchBackup();
            return;
        }

        GameVersion current = pendingBatchBackupVersions.get(batchBackupIndex);
        String currentLabel = getVersionLabel(current);
        int currentNumber = batchBackupIndex + 1;
        int total = pendingBatchBackupVersions.size();

        backupManager.backup(current, new InstanceBackupManager.BackupCallback() {
            @Override
            public void onStarted() {
                updateBatchBackupProgress(0, currentLabel, currentNumber, total);
            }

            @Override
            public void onProgress(int progress) {
                updateBatchBackupProgress(progress, currentLabel, currentNumber, total);
            }

            @Override
            public void onSuccess(String displayPath) {
                batchBackupPaths.add(displayPath);
                batchBackupIndex++;
                runNextBatchBackup();
            }

            @Override
            public void onError(String message) {
                batchBackupFailures.add(currentLabel + ": " + firstNonEmpty(message, getString(R.string.instance_backup_failed_title)));
                batchBackupIndex++;
                runNextBatchBackup();
            }
        });
    }

    private void updateBatchBackupProgress(int instanceProgress, String instanceName, int currentNumber, int total) {
        if (batchBackupProgressDialog == null) return;
        int clampedProgress = Math.max(0, Math.min(100, instanceProgress));
        int overallProgress = ((currentNumber - 1) * 100 + clampedProgress) / Math.max(1, total);
        batchBackupProgressDialog.setProgress(overallProgress);
        batchBackupProgressDialog.setStatusText(getString(
                R.string.instance_batch_backup_in_progress,
                instanceName,
                currentNumber,
                total
        ));
    }

    private void finishBatchBackup() {
        finishBatchBackupProgress();

        String savedLines = joinLines(batchBackupPaths);
        String failedLines = joinLines(batchBackupFailures);
        CustomAlertDialog resultDialog = new CustomAlertDialog(this);
        if (batchBackupPaths.isEmpty()) {
            resultDialog
                    .setTitleText(getString(R.string.instance_batch_backup_failed_title))
                    .setMessage(getString(R.string.instance_batch_backup_failed_message, failedLines))
                    .setPositiveButton(getString(R.string.confirm), null)
                    .show();
        } else if (batchBackupFailures.isEmpty()) {
            resultDialog
                    .setTitleText(getString(R.string.instance_batch_backup_success_title))
                    .setMessage(getString(R.string.instance_batch_backup_success_message,
                            batchBackupPaths.size(), savedLines))
                    .setPositiveButton(getString(R.string.confirm), null)
                    .show();
        } else {
            resultDialog
                    .setTitleText(getString(R.string.instance_batch_backup_partial_title))
                    .setMessage(getString(R.string.instance_batch_backup_partial_message,
                            batchBackupPaths.size(), batchBackupFailures.size(), savedLines, failedLines))
                    .setPositiveButton(getString(R.string.confirm), null)
                    .show();
        }

        pendingBatchBackupVersions = new ArrayList<>();
        batchBackupIndex = 0;
    }

    private void finishBatchBackupProgress() {
        if (batchBackupProgressDialog != null && batchBackupProgressDialog.isShowing()) {
            batchBackupProgressDialog.dismiss();
        }
        batchBackupProgressDialog = null;
        setBatchBackupButtonEnabled(true);
    }

    private void setBatchBackupButtonEnabled(boolean enabled) {
        if (batchBackupButton == null) return;
        batchBackupButton.setEnabled(enabled);
        batchBackupButton.setAlpha(enabled ? 1f : 0.55f);
    }

    private String getVersionLabel(GameVersion version) {
        if (version == null) {
            return getString(R.string.minecraft);
        }
        String primary = firstNonEmpty(version.displayName, version.directoryName, version.versionCode, getString(R.string.minecraft));
        String secondary = firstNonEmpty(version.versionCode, version.directoryName);
        if (!secondary.isEmpty() && !primary.contains(secondary)) {
            return primary + " (" + secondary + ")";
        }
        return primary;
    }

    private String joinLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) return "";
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) continue;
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append("- ").append(line.trim());
        }
        return builder.toString();
    }

    private String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private void handleBackupOpenIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_RESTORE_BACKUP_ON_OPEN, false)) {
            return;
        }
        android.net.Uri uri = intent.getData();
        intent.removeExtra(EXTRA_RESTORE_BACKUP_ON_OPEN);
        setIntent(intent);
        if (uri != null) {
            restoreBackup(uri);
        }
    }

    private void finishRestoreProgress() {
        if (restoreProgressDialog != null && restoreProgressDialog.isShowing()) {
            restoreProgressDialog.dismiss();
        }
        restoreProgressDialog = null;
    }

    private void applyFilters() {
        String query = searchInput.getText().toString().trim().toLowerCase();
        List<GameVersion> filtered = new ArrayList<>();

        for (GameVersion v : allVersions) {
            if (currentFilter == FILTER_CUSTOM && v.isInstalled) continue;

            if (!query.isEmpty()) {
                String name = v.displayName != null ? v.displayName.toLowerCase() : "";
                String code = v.versionCode != null ? v.versionCode.toLowerCase() : "";
                String dir = v.directoryName != null ? v.directoryName.toLowerCase() : "";
                if (!name.contains(query) && !code.contains(query) && !dir.contains(query)) {
                    continue;
                }
            }

            filtered.add(v);
        }

        Collections.sort(filtered, buildComparator());
        adapter.updateData(filtered);
        updateCount();
    }

    private void updateCount() {
        if (instanceCountBadge != null && adapter != null) {
            instanceCountBadge.setText(String.valueOf(adapter.getItemCount()));
        }
        if (emptyView != null && adapter != null) {
            emptyView.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
        }
    }

    private void showManageDialog(GameVersion version) {
        List<String> items = new ArrayList<>();
        items.add(getString(R.string.hub_rename));
        items.add(getString(R.string.hub_backup_one));
        // Versions installed on the phone itself cannot be deleted from the launcher.
        if (!version.isInstalled) items.add(getString(R.string.hub_delete));
        new android.app.AlertDialog.Builder(this)
                .setTitle(version.versionCode != null ? version.versionCode : version.directoryName)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == 0) showRenameDialog(version);
                    else if (which == 1) startBatchBackupWithPermissionCheck(
                            new ArrayList<>(java.util.Collections.singletonList(version)));
                    else confirmDelete(version);
                })
                .show();
    }

    private void showRenameDialog(GameVersion version) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(version.displayName);
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.hub_rename)
                .setView(input)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> versionManager.renameVersion(version,
                        input.getText().toString(), new VersionManager.OnRenameVersionCallback() {
                            @Override public void onRenameCompleted(boolean success) { refreshAfterChange(null); }
                            @Override public void onRenameFailed(Exception e) { refreshAfterChange(e); }
                        }))
                .show();
    }

    private void confirmDelete(GameVersion version) {
        new android.app.AlertDialog.Builder(this)
                .setMessage(getString(R.string.hub_delete_confirm,
                        version.versionCode != null ? version.versionCode : version.directoryName))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.hub_delete, (d, which) -> versionManager.deleteCustomVersion(version,
                        new VersionManager.OnDeleteVersionCallback() {
                            @Override public void onDeleteCompleted(boolean success) { refreshAfterChange(null); }
                            @Override public void onDeleteFailed(Exception e) { refreshAfterChange(e); }
                        }))
                .show();
    }

    private void refreshAfterChange(Exception error) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (error != null) Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
            versionManager.loadAllVersions();
            loadVersions();
            applyFilters();
        });
    }

    private void setupNavBar() {
        setActiveNavTab(R.id.nav_tab_instances);
        findViewById(R.id.nav_tab_instances).setOnClickListener(v -> {});
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (firstResume) {
            firstResume = false;
        } else {
            versionManager.loadAllVersions();
            loadVersions();
        }
        setupImportButton();
        setupBackupImportButton();
        setupBatchBackupButton();
        applyFilters();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_BATCH_BACKUP_STORAGE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startBatchBackup();
            } else {
                pendingBatchBackupVersions = new ArrayList<>();
                Toast.makeText(this, R.string.storage_permission_not_granted, Toast.LENGTH_SHORT).show();
            }
        }
    }

    private static class GridSpacingDecoration extends RecyclerView.ItemDecoration {
        private final int spanCount;
        private final int spacing;

        GridSpacingDecoration(int spanCount, int spacing) {
            this.spanCount = spanCount;
            this.spacing = spacing;
        }

        @Override
        public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
            int position = parent.getChildAdapterPosition(view);
            int column = position % spanCount;
            outRect.left = column * spacing / spanCount;
            outRect.right = spacing - (column + 1) * spacing / spanCount;
            if (position >= spanCount) {
                outRect.top = spacing;
            }
        }
    }

    private static class InstanceCardAdapter extends RecyclerView.Adapter<InstanceCardAdapter.VH> {
        private List<GameVersion> versions;
        private GameVersion selectedVersion;
        private OnItemClickListener listener;

        interface OnItemClickListener {
            void onClick(GameVersion version);
        }

        void setOnItemClickListener(OnItemClickListener l) {
            this.listener = l;
        }

        InstanceCardAdapter(List<GameVersion> versions, GameVersion selected) {
            this.versions = new ArrayList<>(versions);
            this.selectedVersion = selected;
        }

        void setSelectedVersion(GameVersion v) {
            this.selectedVersion = v;
        }

        void updateData(List<GameVersion> newVersions) {
            this.versions = new ArrayList<>(newVersions);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_instance_card, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            GameVersion v = versions.get(position);
            Context ctx = holder.itemView.getContext();
            boolean isSelected = selectedVersion != null && selectedVersion.directoryName != null
                    && selectedVersion.directoryName.equals(v.directoryName);
            holder.versionCode.setText(v.versionCode != null ? v.versionCode : v.directoryName);
            String name = v.displayName != null && !v.displayName.isEmpty() ? v.displayName : "";
            holder.displayName.setText(isSelected ? ctx.getString(R.string.hub_selected) : name);
            holder.manage.setOnClickListener(iv -> {
                if (ctx instanceof InstancesActivity) ((InstancesActivity) ctx).showManageDialog(v);
            });
            holder.play.setOnClickListener(iv -> {
                if (listener != null) listener.onClick(v);
                ctx.startActivity(new android.content.Intent(ctx, MainActivity.class)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("hub_play", true));
            });

            holder.itemView.setOnClickListener(iv -> {
                if (listener != null) listener.onClick(v);
            });

            DynamicAnim.applyPressScale(holder.itemView);
        }

        private static GradientDrawable pill(float density, int color) {
            GradientDrawable pill = new GradientDrawable();
            pill.setShape(GradientDrawable.RECTANGLE);
            pill.setCornerRadius(100 * density);
            pill.setColor(color);
            return pill;
        }

        private static boolean isDarkMode(Context context) {
            int nightModeFlags = context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK;
            return nightModeFlags == Configuration.UI_MODE_NIGHT_YES;
        }

        private static GradientDrawable makeTagBackground(Context context, int color) {
            GradientDrawable tagBg = new GradientDrawable();
            tagBg.setShape(GradientDrawable.RECTANGLE);
            tagBg.setColor(Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)));
            tagBg.setCornerRadius(4 * context.getResources().getDisplayMetrics().density);
            return tagBg;
        }

        @Override
        public int getItemCount() {
            return versions.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final TextView versionCode, displayName;
            final View play, manage;

            VH(View v) {
                super(v);
                versionCode = v.findViewById(R.id.card_version_code);
                displayName = v.findViewById(R.id.card_display_name);
                play = v.findViewById(R.id.card_play);
                manage = v.findViewById(R.id.card_manage);
            }
        }
    }
}
