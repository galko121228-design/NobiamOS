package org.levimc.launcher.ui.activities;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.levimc.launcher.R;
import org.levimc.launcher.core.content.ContentManager;
import org.levimc.launcher.core.content.ContentImporter;
import org.levimc.launcher.core.content.ResourcePackItem;
import org.levimc.launcher.core.content.ResourcePackManager;
import org.levimc.launcher.core.content.StructureExtractor;
import org.levimc.launcher.core.content.WorldItem;
import org.levimc.launcher.core.content.WorldManager;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.databinding.ActivityContentListBinding;
import org.levimc.launcher.settings.FeatureSettings;
import org.levimc.launcher.ui.adapter.ResourcePacksAdapter;
import org.levimc.launcher.ui.adapter.StructuresAdapter;
import org.levimc.launcher.ui.adapter.WorldsAdapter;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.ui.dialogs.CustomAlertDialog;
import org.levimc.launcher.util.LauncherStorage;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class ContentListActivity extends BaseActivity {

    public static final String EXTRA_CONTENT_TYPE = "content_type";
    public static final String EXTRA_WORLDS_DIRECTORY = "worlds_directory";
    public static final String EXTRA_CURRENT_STORAGE_TYPE = "current_storage_type";
    public static final int TYPE_WORLDS = 0;
    public static final int TYPE_RESOURCE_PACKS = 2;
    public static final int TYPE_BEHAVIOR_PACKS = 3;

    private ActivityContentListBinding binding;
    private ContentManager contentManager;
    private ContentImporter contentImporter;
    private VersionManager versionManager;
    private int contentType;
    private File worldsDirectory;
    private FeatureSettings.StorageType currentStorageType;

    private WorldsAdapter worldsAdapter;
    private ResourcePacksAdapter packsAdapter;

    private ActivityResultLauncher<Intent> exportLauncher;
    private ActivityResultLauncher<Intent> exportPackLauncher;
    private ActivityResultLauncher<Intent> importLauncher;
    private ActivityResultLauncher<Intent> customFlatWorldLauncher;
    private ActivityResultLauncher<Intent> structureExportLauncher;
    private WorldItem pendingExportWorld;
    private ResourcePackItem pendingExportPack;
    private WorldItem pendingStructureExportWorld;
    private StructureExtractor.StructureInfo pendingStructureInfo;
    private StructureExtractor structureExtractor;

    private List<WorldItem> allWorlds = new ArrayList<>();
    private List<ResourcePackItem> allPacks = new ArrayList<>();
    
    private org.levimc.launcher.ui.dialogs.LoadingDialog progressDialog;

    private void showProgressDialog(String message) {
        if (progressDialog == null) {
            progressDialog = new org.levimc.launcher.ui.dialogs.LoadingDialog(this);
        }
        progressDialog.show();
        progressDialog.setMessage(message);
    }

    private void hideProgressDialog() {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityContentListBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        DynamicAnim.applyPressScaleRecursively(binding.getRoot());

        contentType = getIntent().getIntExtra(EXTRA_CONTENT_TYPE, TYPE_WORLDS);
        // Only the three supported content sections are exposed in the launcher UI.
        // Unknown/legacy section requests safely fall back to Worlds.
        if (contentType != TYPE_WORLDS
                && contentType != TYPE_RESOURCE_PACKS
                && contentType != TYPE_BEHAVIOR_PACKS) {
            contentType = TYPE_WORLDS;
        }
        contentManager = ContentManager.getInstance(this);
        versionManager = VersionManager.get(this);
        
        String storageTypeStr = getIntent().getStringExtra(EXTRA_CURRENT_STORAGE_TYPE);
        if (storageTypeStr != null) {
            currentStorageType = parseStorageType(storageTypeStr);
        } else {
            SharedPreferences prefs = getSharedPreferences("content_management", MODE_PRIVATE);
            String savedType = prefs.getString("storage_type", "INTERNAL");
            currentStorageType = parseStorageType(savedType);
        }

        setupActivityResultLaunchers();
        contentImporter = new ContentImporter(this);
        setupUI();
        setupObservers();
        loadContent();
    }

    private void setupActivityResultLaunchers() {
        importLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                Intent data = result.getData();
                List<Uri> uris = new ArrayList<>();
                if (data.getClipData() != null) {
                    for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                        Uri uri = data.getClipData().getItemAt(i).getUri();
                        if (uri != null) uris.add(uri);
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
                if (!uris.isEmpty()) handleImport(uris);
            }
        );

        exportLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null && pendingExportWorld != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        exportWorld(pendingExportWorld, uri);
                    }
                }
                pendingExportWorld = null;
            }
        );

        exportPackLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null && pendingExportPack != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        exportPack(pendingExportPack, uri);
                    }
                }
                pendingExportPack = null;
            }
        );

        customFlatWorldLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK) {
                    loadContent();
                }
            }
        );

        structureExportLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null && pendingStructureExportWorld != null && pendingStructureInfo != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        exportStructureToFile(pendingStructureExportWorld, pendingStructureInfo, uri);
                    }
                }
                pendingStructureExportWorld = null;
                pendingStructureInfo = null;
            }
        );

        structureExtractor = new StructureExtractor(this);
    }

    private void setupUI() {
        int[] tabIds = {R.id.hub_tab_w, R.id.hub_tab_r, R.id.hub_tab_b};
        int[] types = {TYPE_WORLDS, TYPE_RESOURCE_PACKS, TYPE_BEHAVIOR_PACKS};
        for (int i = 0; i < 3; i++) {
            TextView tab = findViewById(tabIds[i]);
            int type = types[i];
            if (type == contentType) { tab.setBackgroundResource(R.drawable.hub_tab_active); tab.setTextColor(0xFFFFFFFF); continue; }
            tab.setOnClickListener(v -> {
                startActivity(new android.content.Intent(getIntent()).putExtra(EXTRA_CONTENT_TYPE, type));
                finish();
            });
        }
        boolean packs = contentType == TYPE_RESOURCE_PACKS, behavior = contentType == TYPE_BEHAVIOR_PACKS;
        // Resource packs: the flat block trio is 104x65 (mockup); the other empty states keep their 170x120 art.
        binding.contentEmpty.setCompoundDrawablesWithIntrinsicBounds(null, packs
                ? org.levimc.launcher.ui.views.HubScene.drawable(getResources(), "cy", 104, 65)
                : org.levimc.launcher.ui.views.HubScene.drawable(getResources(), behavior ? "cr" : "island", 170, 120), null, null);
        if (packs) {
            // Mockup: icon top y=377, title baseline y=488, i.e. the block sits ~29px below the panel centre.
            ((android.widget.FrameLayout.LayoutParams) binding.contentEmpty.getLayoutParams()).topMargin = 59;
        }
        if (behavior || packs || contentType == TYPE_WORLDS) {
            // Empty state: big bold title, lighter subtitle (as in the design).
            String[] lines = getString(behavior ? R.string.hub_empty_b : packs ? R.string.hub_empty_r : R.string.hub_empty_w).split("\n", 2);
            android.text.SpannableStringBuilder empty = new android.text.SpannableStringBuilder(lines[0]);
            empty.setSpan(new android.text.style.AbsoluteSizeSpan(36, false), 0, empty.length(), 0);
            android.graphics.Typeface display = getResources().getFont(R.font.hub_display);
            if (display != null) empty.setSpan(new android.text.style.TypefaceSpan(display), 0, empty.length(), 0);
            empty.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFFFFF), 0, empty.length(), 0);
            if (lines.length > 1) {
                int from = empty.length() + 1;
                empty.append('\n').append(lines[1]);
                empty.setSpan(new android.text.style.AbsoluteSizeSpan(24, false), from, empty.length(), 0);
            }
            binding.contentEmpty.setText(empty);
        } else {
            binding.contentEmpty.setTypeface(null, android.graphics.Typeface.BOLD);
        }
        if (behavior || packs || contentType == TYPE_WORLDS) {
            // Left panel description: worlds / resource packs reuse the behavior-pack info view.
            if (!behavior) {
                binding.behaviorPacksInfo.setText(packs ? R.string.hub_desc_r : R.string.hub_desc_w);
                binding.behaviorPacksInfo.setVisibility(View.VISIBLE);
            }
        }
        ((org.levimc.launcher.ui.views.HubScene.Glass) binding.contentPanel).radius = 40f;
        if (contentType == TYPE_WORLDS) {
            // Mockup: island y 318..433 (121x115), title baseline y 471, button y 520..568 below the text.
            android.graphics.drawable.Drawable island = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.hub_island);
            if (island != null) {
                island.setBounds(0, 0, 121, 115);
                binding.contentEmpty.setCompoundDrawables(null, island, null, null);
            }
            binding.contentEmpty.setCompoundDrawablePadding(3);
            ((android.widget.FrameLayout.LayoutParams) binding.contentEmpty.getLayoutParams()).bottomMargin = 18;
        }
        // Import files directly from the selected content list.
        binding.hubImport.setVisibility(View.VISIBLE);
        binding.hubImport.setOnClickListener(v -> startImport());

        String worldsPath = getIntent().getStringExtra(EXTRA_WORLDS_DIRECTORY);
        if (worldsPath != null) {
            worldsDirectory = new File(worldsPath);
        } else {
            worldsDirectory = getWorldsDirectoryForType(currentStorageType);
        }

        switch (contentType) {
            case TYPE_WORLDS:
                binding.customFlatButton.setVisibility(View.VISIBLE);
                setupWorldsRecyclerView();
                break;
            case TYPE_RESOURCE_PACKS:
                setupPacksRecyclerView();
                break;
            case TYPE_BEHAVIOR_PACKS:
                binding.behaviorPacksInfo.setVisibility(View.VISIBLE);
                setupPacksRecyclerView();
                break;
        }

        binding.customFlatButton.setOnClickListener(v -> openCustomFlatWorld());

        setupSearchFilter();
    }

    private void setupSearchFilter() {
        binding.searchEditText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                filterContent(s.toString());
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
    }

    private void startImport() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        importLauncher.launch(Intent.createChooser(intent, getString(R.string.import_content_title)));
    }

    private void handleImport(List<Uri> uris) {
        GameVersion currentVersion = versionManager != null ? versionManager.getSelectedVersion() : null;
        if (currentVersion == null) {
            Toast.makeText(this, R.string.not_found_version, Toast.LENGTH_SHORT).show();
            return;
        }

        File gameDataDir = getGameDataDirForType(currentStorageType);
        if (gameDataDir == null) {
            Toast.makeText(this, R.string.not_found_version, Toast.LENGTH_SHORT).show();
            return;
        }

        File worldsDir = new File(gameDataDir, "minecraftWorlds");
        File resourcePacksDir = new File(gameDataDir, "resource_packs");
        File behaviorPacksDir = new File(gameDataDir, "behavior_packs");
        File skinPacksDir = new File(gameDataDir, "skin_packs");

        showProgressDialog(getString(R.string.importing_content));
        contentImporter.importContent(uris, resourcePacksDir, behaviorPacksDir, skinPacksDir, worldsDir,
            new ContentImporter.ImportCallback() {
                @Override
                public void onSuccess(String message) {
                    runOnUiThread(() -> {
                        hideProgressDialog();
                        Toast.makeText(ContentListActivity.this, message, Toast.LENGTH_SHORT).show();
                        contentManager.refreshContent();
                        loadContent();
                    });
                }

                @Override
                public void onError(String error) {
                    runOnUiThread(() -> {
                        hideProgressDialog();
                        Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                    });
                }

                @Override
                public void onProgress(int progress) {
                    // ContentImporter reports progress; the modal dialog remains visible until completion.
                }
            });
    }

    private void filterContent(String query) {
        String lowerQuery = query.toLowerCase().trim();

        if (contentType == TYPE_WORLDS) {
            if (lowerQuery.isEmpty()) {
                worldsAdapter.updateWorlds(allWorlds);
            } else {
                List<WorldItem> filtered = allWorlds.stream()
                    .filter(world -> world.getWorldName().toLowerCase().contains(lowerQuery))
                    .collect(Collectors.toList());
                worldsAdapter.updateWorlds(filtered);
            }
        } else {
            if (lowerQuery.isEmpty()) {
                packsAdapter.updateResourcePacks(allPacks);
            } else {
                List<ResourcePackItem> filtered = allPacks.stream()
                    .filter(pack -> pack.getPackName().toLowerCase().contains(lowerQuery))
                    .collect(Collectors.toList());
                packsAdapter.updateResourcePacks(filtered);
            }
        }
    }

    private void setupWorldsRecyclerView() {
        worldsAdapter = new WorldsAdapter();
        worldsAdapter.setOnWorldActionListener(new WorldsAdapter.OnWorldActionListener() {
            @Override
            public void onWorldExport(WorldItem world) {
                startWorldExport(world);
            }

            @Override
            public void onWorldDelete(WorldItem world) {
                showDeleteWorldDialog(world);
            }

            @Override
            public void onWorldBackup(WorldItem world) {
                backupWorld(world);
            }

            @Override
            public void onWorldExtractStructures(WorldItem world) {
                showExtractStructuresDialog(world);
            }

            @Override
            public void onWorldTransfer(WorldItem world) {
                showTransferWorldDialog(world);
            }
        });

        binding.contentRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        binding.contentRecyclerView.setAdapter(worldsAdapter);
        watchEmpty(worldsAdapter);
        binding.contentRecyclerView.post(() -> DynamicAnim.staggerRecyclerChildren(binding.contentRecyclerView));
    }

    private void setupPacksRecyclerView() {
        packsAdapter = new ResourcePacksAdapter();
        packsAdapter.setOnResourcePackActionListener(new ResourcePacksAdapter.OnResourcePackActionListener() {
            @Override
            public void onResourcePackDelete(ResourcePackItem pack) {
                showDeletePackDialog(pack);
            }

            @Override
            public void onResourcePackTransfer(ResourcePackItem pack) {
                showTransferPackDialog(pack);
            }

            @Override
            public void onResourcePackExport(ResourcePackItem pack) {
                startPackExport(pack);
            }
        });

        binding.contentRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        binding.contentRecyclerView.setAdapter(packsAdapter);
        watchEmpty(packsAdapter);
        binding.contentRecyclerView.post(() -> DynamicAnim.staggerRecyclerChildren(binding.contentRecyclerView));
    }


    private void setupObservers() {
        switch (contentType) {
            case TYPE_WORLDS:
                contentManager.getWorldsLiveData().observe(this, worlds -> {
                    allWorlds = worlds != null ? worlds : new ArrayList<>();
                    if (worldsAdapter != null) {
                        filterContent(binding.searchEditText.getText().toString());
                    }
                    showLoading(false);
                });
                break;
            case TYPE_RESOURCE_PACKS:
                contentManager.getResourcePacksLiveData().observe(this, packs -> {
                    allPacks = packs != null ? packs : new ArrayList<>();
                    if (packsAdapter != null) {
                        filterContent(binding.searchEditText.getText().toString());
                    }
                    showLoading(false);
                });
                break;
            case TYPE_BEHAVIOR_PACKS:
                contentManager.getBehaviorPacksLiveData().observe(this, packs -> {
                    allPacks = packs != null ? packs : new ArrayList<>();
                    if (packsAdapter != null) {
                        filterContent(binding.searchEditText.getText().toString());
                    }
                    showLoading(false);
                });
                break;
        }
    }

    private void applyStorageDirectories() {
        File base = getGameDataDirForType(currentStorageType);
        if (base == null) return;
        contentManager.setStorageDirectories(
                new File(base, "minecraftWorlds"),
                new File(base, "resource_packs"),
                new File(base, "behavior_packs"),
                new File(base, "skin_packs"),
                new File(base, "Screenshots"),
                new File(base, "minecraftpe"));
    }

    private void loadContent() {
        applyStorageDirectories();
        showLoading(true);
        switch (contentType) {
            case TYPE_WORLDS:
                contentManager.refreshWorlds();
                break;
            case TYPE_RESOURCE_PACKS:
                contentManager.refreshResourcePacks();
                break;
            case TYPE_BEHAVIOR_PACKS:
                contentManager.refreshBehaviorPacks();
                break;
        }
    }

    private void showLoading(boolean show) {
        binding.loadingOverlay.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void startWorldExport(WorldItem world) {
        pendingExportWorld = world;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, world.getName() + ".mcworld");
        exportLauncher.launch(intent);
    }

    private void exportWorld(WorldItem world, Uri uri) {
        showProgressDialog(getString(R.string.exporting_world));
        contentManager.exportWorld(world, uri, new WorldManager.WorldOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }

    private void startPackExport(ResourcePackItem pack) {
        pendingExportPack = pack;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, pack.getPackName() + ".mcpack");
        exportPackLauncher.launch(intent);
    }

    private void exportPack(ResourcePackItem pack, Uri uri) {
        showProgressDialog(getString(R.string.exporting_pack));
        contentManager.exportResourcePack(pack, uri, new ResourcePackManager.PackOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }

    private void backupWorld(WorldItem world) {
        showProgressDialog(getString(R.string.backing_up_world));
        contentManager.backupWorld(world, new WorldManager.WorldOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }

    private void showDeleteWorldDialog(WorldItem world) {
        new CustomAlertDialog(this)
            .setTitleText(getString(R.string.delete_world))
            .setMessage(getString(R.string.confirm_delete_world))
            .setPositiveButton(getString(R.string.dialog_positive_delete), v -> deleteWorld(world))
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }

    private void deleteWorld(WorldItem world) {
        showProgressDialog(getString(R.string.deleting_world));
        contentManager.deleteWorld(world, new WorldManager.WorldOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }

    private void showDeletePackDialog(ResourcePackItem pack) {
        int titleResId;
        int messageResId;

        if (contentType == TYPE_BEHAVIOR_PACKS) {
            titleResId = R.string.delete_behavior_pack;
            messageResId = R.string.confirm_delete_behavior_pack;
        } else {
            titleResId = R.string.delete_resource_pack;
            messageResId = R.string.confirm_delete_resource_pack;
        }

        new CustomAlertDialog(this)
            .setTitleText(getString(titleResId))
            .setMessage(getString(messageResId))
            .setPositiveButton(getString(R.string.dialog_positive_delete), v -> deletePack(pack))
            .setNegativeButton(getString(R.string.cancel), null)
            .show();
    }

    private void deletePack(ResourcePackItem pack) {
        showProgressDialog(getString(R.string.deleting_pack));
        contentManager.deleteResourcePack(pack, new ResourcePackManager.PackOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, message, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    hideProgressDialog();
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }


    private void openCustomFlatWorld() {
        if (worldsDirectory == null || !worldsDirectory.exists()) {
            Toast.makeText(this, "Worlds directory not available", Toast.LENGTH_SHORT).show();
            return;
        }
        
        Intent intent = new Intent(this, CustomFlatWorldActivity.class);
        intent.putExtra(CustomFlatWorldActivity.EXTRA_WORLDS_DIRECTORY, worldsDirectory.getAbsolutePath());
        customFlatWorldLauncher.launch(intent);
    }

    private void showExtractStructuresDialog(WorldItem world) {
        File worldFile = world.getFile();
        if (worldFile == null || !worldFile.exists()) {
            Toast.makeText(this, "World directory not found", Toast.LENGTH_SHORT).show();
            return;
        }

        binding.loadingOverlay.setVisibility(View.VISIBLE);

        structureExtractor.loadStructures(worldFile, new StructureExtractor.StructureListCallback() {
            @Override
            public void onComplete(List<StructureExtractor.StructureInfo> structures) {
                runOnUiThread(() -> {
                    binding.loadingOverlay.setVisibility(View.GONE);
                    if (structures.isEmpty()) {
                        showNoStructuresFoundDialog();
                    } else {
                        showStructureSelectionDialog(world, structures);
                    }
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    binding.loadingOverlay.setVisibility(View.GONE);
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showNoStructuresFoundDialog() {
        new CustomAlertDialog(this)
            .setTitleText(getString(R.string.no_structures_found_title))
            .setMessage(getString(R.string.no_structures_found_message))
            .setPositiveButton(getString(R.string.dialog_positive_ok), null)
            .show();
    }

    private void showStructureSelectionDialog(WorldItem world, List<StructureExtractor.StructureInfo> structures) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_structure_list, null);
        
        TextView structureCount = dialogView.findViewById(R.id.structure_count);
        RecyclerView recyclerView = dialogView.findViewById(R.id.structures_recycler_view);
        
        structureCount.setText(getString(R.string.structures_found_count, structures.size()));
        
        StructuresAdapter adapter = new StructuresAdapter();
        adapter.setStructures(structures);
        
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);
        
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.structures_found_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .create();
        
        adapter.setOnStructureExportListener(structure -> {
            dialog.dismiss();
            startStructureExport(world, structure);
        });
        
        dialog.show();

        org.levimc.launcher.util.PersonalizationManager structPm = new org.levimc.launcher.util.PersonalizationManager(this);
        int structAccent = structPm.getAccentTextColor();
        if (structAccent != 0) {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(structAccent);
        }
    }

    private void startStructureExport(WorldItem world, StructureExtractor.StructureInfo structure) {
        pendingStructureExportWorld = world;
        pendingStructureInfo = structure;
        
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/octet-stream");
        intent.putExtra(Intent.EXTRA_TITLE, structure.getFileName());
        structureExportLauncher.launch(intent);
    }

    private void exportStructureToFile(WorldItem world, StructureExtractor.StructureInfo structure, Uri uri) {
        binding.loadingOverlay.setVisibility(View.VISIBLE);

        structureExtractor.exportSingleStructure(structure, uri, new StructureExtractor.ExtractionCallback() {

            @Override
            public void onComplete(int extractedCount, String outputPath) {
                runOnUiThread(() -> {
                    binding.loadingOverlay.setVisibility(View.GONE);
                    Toast.makeText(ContentListActivity.this,
                            getString(R.string.structure_exported, structure.getName()),
                            Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    binding.loadingOverlay.setVisibility(View.GONE);
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void showTransferWorldDialog(WorldItem world) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_transfer_content, null);
        RadioGroup radioGroup = dialogView.findViewById(R.id.storage_radio_group);
        RadioButton radioInternal = dialogView.findViewById(R.id.radio_internal);
        RadioButton radioExternal = dialogView.findViewById(R.id.radio_external);
        RadioButton radioVersionIsolationInternal = dialogView.findViewById(R.id.radio_version_isolation_internal);
        RadioButton radioVersionIsolation = dialogView.findViewById(R.id.radio_version_isolation);
        radioVersionIsolationInternal.setText(getString(R.string.storage_version_isolation) + " (" + getString(R.string.storage_internal) + ")");
        radioVersionIsolation.setText(getString(R.string.storage_version_isolation) + " (" + getString(R.string.storage_external) + ")");

        switch (currentStorageType) {
            case INTERNAL -> radioInternal.setEnabled(false);
            case EXTERNAL -> radioExternal.setEnabled(false);
            case VERSION_ISOLATION_INTERNAL -> radioVersionIsolationInternal.setEnabled(false);
            case VERSION_ISOLATION, VERSION_ISOLATION_EXTERNAL -> radioVersionIsolation.setEnabled(false);
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.transfer_content)
            .setView(dialogView)
            .setPositiveButton(R.string.transfer, (d, which) -> {
                int selectedId = radioGroup.getCheckedRadioButtonId();
                FeatureSettings.StorageType targetType = null;
                
                if (selectedId == R.id.radio_internal) {
                    targetType = FeatureSettings.StorageType.INTERNAL;
                } else if (selectedId == R.id.radio_external) {
                    targetType = FeatureSettings.StorageType.EXTERNAL;
                } else if (selectedId == R.id.radio_version_isolation_internal) {
                    targetType = FeatureSettings.StorageType.VERSION_ISOLATION_INTERNAL;
                } else if (selectedId == R.id.radio_version_isolation) {
                    targetType = FeatureSettings.StorageType.VERSION_ISOLATION_EXTERNAL;
                }

                if (targetType != null && targetType != currentStorageType) {
                    transferWorld(world, targetType);
                }
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
        
        org.levimc.launcher.util.PersonalizationManager twPm = new org.levimc.launcher.util.PersonalizationManager(this);
        int twAccent = twPm.getAccentTextColor();
        if (twAccent != 0) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(twAccent);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(twAccent);
        } else {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getResources().getColor(R.color.accent_text, getTheme()));
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(getResources().getColor(R.color.accent_text, getTheme()));
        }
    }

    private void showTransferPackDialog(ResourcePackItem pack) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_transfer_content, null);
        RadioGroup radioGroup = dialogView.findViewById(R.id.storage_radio_group);
        RadioButton radioInternal = dialogView.findViewById(R.id.radio_internal);
        RadioButton radioExternal = dialogView.findViewById(R.id.radio_external);
        RadioButton radioVersionIsolationInternal = dialogView.findViewById(R.id.radio_version_isolation_internal);
        RadioButton radioVersionIsolation = dialogView.findViewById(R.id.radio_version_isolation);
        radioVersionIsolationInternal.setText(getString(R.string.storage_version_isolation) + " (" + getString(R.string.storage_internal) + ")");
        radioVersionIsolation.setText(getString(R.string.storage_version_isolation) + " (" + getString(R.string.storage_external) + ")");

        switch (currentStorageType) {
            case INTERNAL -> radioInternal.setEnabled(false);
            case EXTERNAL -> radioExternal.setEnabled(false);
            case VERSION_ISOLATION_INTERNAL -> radioVersionIsolationInternal.setEnabled(false);
            case VERSION_ISOLATION, VERSION_ISOLATION_EXTERNAL -> radioVersionIsolation.setEnabled(false);
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
            .setTitle(R.string.transfer_content)
            .setView(dialogView)
            .setPositiveButton(R.string.transfer, (d, which) -> {
                int selectedId = radioGroup.getCheckedRadioButtonId();
                FeatureSettings.StorageType targetType = null;
                
                if (selectedId == R.id.radio_internal) {
                    targetType = FeatureSettings.StorageType.INTERNAL;
                } else if (selectedId == R.id.radio_external) {
                    targetType = FeatureSettings.StorageType.EXTERNAL;
                } else if (selectedId == R.id.radio_version_isolation_internal) {
                    targetType = FeatureSettings.StorageType.VERSION_ISOLATION_INTERNAL;
                } else if (selectedId == R.id.radio_version_isolation) {
                    targetType = FeatureSettings.StorageType.VERSION_ISOLATION_EXTERNAL;
                }

                if (targetType != null && targetType != currentStorageType) {
                    transferPack(pack, targetType);
                }
            })
            .setNegativeButton(R.string.cancel, null)
            .show();
        
        org.levimc.launcher.util.PersonalizationManager tpPm = new org.levimc.launcher.util.PersonalizationManager(this);
        int tpAccent = tpPm.getAccentTextColor();
        if (tpAccent != 0) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(tpAccent);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(tpAccent);
        } else {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getResources().getColor(R.color.accent_text, getTheme()));
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(getResources().getColor(R.color.accent_text, getTheme()));
        }
    }

    private void transferWorld(WorldItem world, FeatureSettings.StorageType targetType) {
        File targetDir = getWorldsDirectoryForType(targetType);
        if (targetDir == null) {
            Toast.makeText(this, getString(R.string.transfer_failed), Toast.LENGTH_SHORT).show();
            return;
        }

        showLoading(true);
        contentManager.transferWorld(world, targetDir, new WorldManager.WorldOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    showLoading(false);
                    Toast.makeText(ContentListActivity.this, getString(R.string.transfer_success), Toast.LENGTH_SHORT).show();
                    loadContent();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    showLoading(false);
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }

    private void transferPack(ResourcePackItem pack, FeatureSettings.StorageType targetType) {
        File targetDir = getPackDirectoryForType(targetType,
                pack.isBehaviorPack() ? "behavior_packs" : "resource_packs");
        if (targetDir == null) {
            Toast.makeText(this, getString(R.string.transfer_failed), Toast.LENGTH_SHORT).show();
            return;
        }

        showLoading(true);
        contentManager.transferResourcePack(pack, targetDir, new ResourcePackManager.PackOperationCallback() {
            @Override
            public void onSuccess(String message) {
                runOnUiThread(() -> {
                    showLoading(false);
                    Toast.makeText(ContentListActivity.this, getString(R.string.transfer_success), Toast.LENGTH_SHORT).show();
                    loadContent();
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    showLoading(false);
                    Toast.makeText(ContentListActivity.this, error, Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onProgress(int progress) {}
        });
    }

    private File getWorldsDirectoryForType(FeatureSettings.StorageType storageType) {
        File gameDataDir = getGameDataDirForType(storageType);
        return gameDataDir == null ? null : new File(gameDataDir, "minecraftWorlds");
    }

    private File getPackDirectoryForType(FeatureSettings.StorageType storageType, String packType) {
        File gameDataDir = getGameDataDirForType(storageType);
        return gameDataDir == null ? null : new File(gameDataDir, packType);
    }

    private File getGameDataDirForType(FeatureSettings.StorageType storageType) {
        GameVersion currentVersion = versionManager.getSelectedVersion();
        if (currentVersion == null) return null;
        FeatureSettings.StorageType resolvedType = LauncherStorage.normalizeContentStorageType(
                storageType,
                currentVersion.versionIsolation
        );
        return LauncherStorage.getContentGameDataDir(this, currentVersion.getStorageProfileId(), resolvedType);
    }

    private FeatureSettings.StorageType parseStorageType(String value) {
        try {
            return FeatureSettings.StorageType.valueOf(value);
        } catch (Exception ignored) {
            return FeatureSettings.StorageType.INTERNAL;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadContent();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (structureExtractor != null) {
            structureExtractor.shutdown();
        }
        if (contentImporter != null) {
            contentImporter.shutdown();
        }
        hideProgressDialog();
    }

    /** Shows "nothing here" instead of a bare screen when the list has no items. */
    private void watchEmpty(androidx.recyclerview.widget.RecyclerView.Adapter<?> adapter) {
        Runnable update = () -> binding.contentEmpty.setVisibility(
                adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
        adapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() { update.run(); }
            @Override public void onItemRangeInserted(int start, int count) { update.run(); }
            @Override public void onItemRangeRemoved(int start, int count) { update.run(); }
        });
        binding.contentEmpty.postDelayed(update, 800);
    }
}
