package org.levimc.launcher.ui.activities;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;

import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.content.WorldItem;
import org.levimc.launcher.core.content.WorldManager;
import org.levimc.launcher.core.versions.GameVersion;
import org.levimc.launcher.core.versions.VersionManager;
import org.levimc.launcher.ui.adapter.QuickLaunchAdapter;
import org.levimc.launcher.util.MinecraftUriHandler;

import java.util.ArrayList;
import java.util.List;

public class QuickLaunchActivity extends BaseActivity {

    private RecyclerView quickActionsRecycler;
    private QuickLaunchAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_quick_launch);

        setupViews();
        loadQuickActions();
    }

    private void setupViews() {
        quickActionsRecycler = findViewById(R.id.quick_actions_recycler);

        // Two columns on a phone in landscape; more when there is room (tablets, foldables).
        GridLayoutManager grid = new GridLayoutManager(this, 3);
        grid.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return adapter != null && adapter.isHeader(position) ? grid.getSpanCount() : 1;
            }
        });
        quickActionsRecycler.setLayoutManager(grid);
        adapter = new QuickLaunchAdapter();
        adapter.setOnActionClickListener(this::handleQuickAction);
        quickActionsRecycler.setAdapter(adapter);
    }

    private void loadQuickActions() {
        List<QuickLaunchAdapter.QuickLaunchItem> items = new ArrayList<>();

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(QuickLaunchAdapter.categoryLabel(QuickLaunchAdapter.Category.EXPLORE)), QuickLaunchAdapter.Category.EXPLORE));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_how_to_play),
                getString(R.string.quick_launch_how_to_play_desc),
                QuickLaunchAdapter.ActionType.HOW_TO_PLAY
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_servers_tab),
                getString(R.string.quick_launch_servers_tab_desc),
                QuickLaunchAdapter.ActionType.SERVERS_TAB
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_profile),
                getString(R.string.quick_launch_profile_desc),
                QuickLaunchAdapter.ActionType.PROFILE_SCREEN
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(QuickLaunchAdapter.categoryLabel(QuickLaunchAdapter.Category.STORE)), QuickLaunchAdapter.Category.STORE));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_store_home),
                getString(R.string.quick_launch_store_home_desc),
                QuickLaunchAdapter.ActionType.STORE_HOME
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_minecoins),
                getString(R.string.quick_launch_minecoins_desc),
                QuickLaunchAdapter.ActionType.MINECOIN_OFFERS
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_marketplace_pass),
                getString(R.string.quick_launch_marketplace_pass_desc),
                QuickLaunchAdapter.ActionType.MARKETPLACE_PASS
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(QuickLaunchAdapter.categoryLabel(QuickLaunchAdapter.Category.MULTIPLAYER)), QuickLaunchAdapter.Category.MULTIPLAYER));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_connect_server),
                getString(R.string.quick_launch_connect_server_desc),
                QuickLaunchAdapter.ActionType.CONNECT_SERVER
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_add_server),
                getString(R.string.quick_launch_add_server_desc),
                QuickLaunchAdapter.ActionType.ADD_SERVER
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_realm_invite),
                getString(R.string.quick_launch_realm_invite_desc),
                QuickLaunchAdapter.ActionType.REALM_INVITE
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(QuickLaunchAdapter.categoryLabel(QuickLaunchAdapter.Category.ADVANCED)), QuickLaunchAdapter.Category.ADVANCED));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_load_world),
                getString(R.string.quick_launch_load_world_desc),
                QuickLaunchAdapter.ActionType.LOAD_WORLD
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_command),
                getString(R.string.quick_launch_command_desc),
                QuickLaunchAdapter.ActionType.SLASH_COMMAND
        ));

        items.add(new QuickLaunchAdapter.QuickLaunchItem(
                getString(R.string.quick_launch_custom_uri),
                getString(R.string.quick_launch_custom_uri_desc),
                QuickLaunchAdapter.ActionType.CUSTOM_URI
        ));

        int split = 0;
        for (int i = 1; i < items.size(); i++) if (items.get(i).isHeader() && ++split == 2) { split = i; break; }
        final int cut = split;
        TextView one = findViewById(R.id.hub_ql_1), two = findViewById(R.id.hub_ql_2);
        java.util.function.IntConsumer show = page -> {
            adapter.updateItems(new ArrayList<>(page == 0 ? items.subList(0, cut) : items.subList(cut, items.size())));
            for (TextView tab : new TextView[]{one, two}) {
                boolean on = tab == (page == 0 ? one : two);
                tab.setBackgroundResource(on ? R.drawable.hub_green : R.drawable.hub_soft);
                tab.setTextColor(on ? 0xFF10220E : 0xFFFFFFFF);
            }
        };
        one.setOnClickListener(v -> show.accept(0));
        two.setOnClickListener(v -> show.accept(1));
        show.accept(0);
    }

    private void handleQuickAction(QuickLaunchAdapter.ActionType actionType) {
        switch (actionType) {
            case HOW_TO_PLAY:
                confirmAndLaunch(R.string.quick_launch_how_to_play, R.string.quick_launch_how_to_play_desc, MinecraftUriHandler.buildShowHowToPlay());
                break;
            case SERVERS_TAB:
                confirmAndLaunch(R.string.quick_launch_servers_tab, R.string.quick_launch_servers_tab_desc, MinecraftUriHandler.buildOpenServersTab());
                break;
            case PROFILE_SCREEN:
                confirmAndLaunch(R.string.quick_launch_profile, R.string.quick_launch_profile_desc, MinecraftUriHandler.buildShowProfileScreen());
                break;
            case STORE_HOME:
                confirmAndLaunch(R.string.quick_launch_store_home, R.string.quick_launch_store_home_desc, MinecraftUriHandler.buildOpenStore());
                break;
            case MINECOIN_OFFERS:
                confirmAndLaunch(R.string.quick_launch_minecoins, R.string.quick_launch_minecoins_desc, MinecraftUriHandler.buildShowMinecoinOffers());
                break;
            case MARKETPLACE_PASS:
                showMarketplacePassDialog();
                break;
            case CONNECT_SERVER:
                showConnectServerDialog();
                break;
            case ADD_SERVER:
                showAddServerDialog();
                break;
            case REALM_INVITE:
                showRealmInviteDialog();
                break;
            case LOAD_WORLD:
                showLoadWorldDialog();
                break;
            case SLASH_COMMAND:
                showCommandDialog();
                break;
            case CUSTOM_URI:
                showCustomUriDialog();
                break;
        }
    }

    /** Accepts a bare invite code or a full https://open.minecraft.net/pocket/realms/invite/<code> link. */
    private static String extractRealmInviteCode(String input) {
        String s = input.trim();
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        return s;
    }

    /** Minecraft loads a local world by its folder name (level id); the user may type the display name. */
    private String resolveLevelId(String input) {
        WorldManager worldManager = null;
        try {
            GameVersion version = VersionManager.get(this).getSelectedVersion();
            worldManager = new WorldManager(this);
            worldManager.setCurrentVersion(version);
            for (WorldItem world : worldManager.getWorlds()) {
                String folder = world.getFile().getName();
                if (folder.equalsIgnoreCase(input) || input.equalsIgnoreCase(world.getWorldName())) {
                    return folder;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (worldManager != null) worldManager.shutdown();
        }
        return input;
    }

    /** Direct tiles used to jump into the game on a single tap; ask first so a stray tap does nothing. */
    private void confirmAndLaunch(int titleRes, int descRes, Uri uri) {
        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(titleRes))
                .setMessage(getString(descRes))
                .setPositiveButton(getString(R.string.launch), v -> launchWithUri(uri))
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    /** Puts a category-coloured icon + one-line explanation above a dialog form. */
    private View withHeader(QuickLaunchAdapter.ActionType type, int descRes, View body) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        View header = getLayoutInflater().inflate(R.layout.view_ql_dialog_header, box, false);
        android.widget.ImageView icon = header.findViewById(R.id.ql_dh_icon);
        TextView tag = header.findViewById(R.id.ql_dh_tag);
        TextView desc = header.findViewById(R.id.ql_dh_desc);
        icon.setImageResource(QuickLaunchAdapter.iconFor(type));
        QuickLaunchAdapter.styleTile(header.findViewById(R.id.ql_dh_tile), icon, tag, type);
        desc.setText(descRes);
        box.addView(header);
        box.addView(body);
        return box;
    }

    private void launchWithUri(Uri uri) {
        Intent intent = new Intent(this, IntentHandler.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(uri);
        startActivity(intent);
    }

    private void showMarketplacePassDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_marketplace_pass, null);
        Spinner tabSpinner = dialogView.findViewById(R.id.tab_spinner);
        
        String[] tabs = {"Home", "Content", "Faq", "Subscribe"};
        ArrayAdapter<String> spinnerAdapter = new ArrayAdapter<>(this, 
                android.R.layout.simple_spinner_item, tabs);
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        tabSpinner.setAdapter(spinnerAdapter);

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_marketplace_pass))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.MARKETPLACE_PASS, R.string.quick_launch_marketplace_pass_desc, dialogView))
                .setPositiveButton(getString(R.string.launch), v -> {
                    String selectedTab = tabs[tabSpinner.getSelectedItemPosition()];
                    launchWithUri(MinecraftUriHandler.buildOpenCsbPdpScreen(selectedTab));
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void showConnectServerDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_connect_server, null);
        EditText serverIpEdit = dialogView.findViewById(R.id.server_ip_edit);
        EditText serverPortEdit = dialogView.findViewById(R.id.server_port_edit);
        serverPortEdit.setText("19132");

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_connect_server))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.CONNECT_SERVER, R.string.quick_launch_connect_server_desc, dialogView))
                .setPositiveButtonWithResult(getString(R.string.connect), v -> {
                    String ip = serverIpEdit.getText().toString().trim();
                    String portStr = serverPortEdit.getText().toString().trim();
                    
                    if (TextUtils.isEmpty(ip)) {
                        Toast.makeText(this, R.string.server_ip_required, Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    
                    int port = 19132;
                    if (!TextUtils.isEmpty(portStr)) {
                        try {
                            port = Integer.parseInt(portStr);
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, R.string.invalid_port, Toast.LENGTH_SHORT).show();
                            return false;
                        }
                    }
                    if (port < 1 || port > 65535) {
                        Toast.makeText(this, R.string.invalid_port, Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    
                    launchWithUri(MinecraftUriHandler.buildConnectServer(ip, port));
                    return true;
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void showAddServerDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_add_server, null);
        EditText serverNameEdit = dialogView.findViewById(R.id.server_name_edit);
        EditText serverIpEdit = dialogView.findViewById(R.id.server_ip_edit);
        EditText serverPortEdit = dialogView.findViewById(R.id.server_port_edit);
        serverPortEdit.setText("19132");

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_add_server))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.ADD_SERVER, R.string.quick_launch_add_server_desc, dialogView))
                .setPositiveButtonWithResult(getString(R.string.add), v -> {
                    String name = serverNameEdit.getText().toString().trim();
                    String ip = serverIpEdit.getText().toString().trim();
                    String portStr = serverPortEdit.getText().toString().trim();
                    
                    if (TextUtils.isEmpty(name) || TextUtils.isEmpty(ip)) {
                        Toast.makeText(this, R.string.server_details_required, Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    
                    int port = 19132;
                    if (!TextUtils.isEmpty(portStr)) {
                        try {
                            port = Integer.parseInt(portStr);
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, R.string.invalid_port, Toast.LENGTH_SHORT).show();
                            return false;
                        }
                    }
                    if (port < 1 || port > 65535) {
                        Toast.makeText(this, R.string.invalid_port, Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    
                    launchWithUri(MinecraftUriHandler.buildAddExternalServer(name, ip, port));
                    return true;
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void showRealmInviteDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_realm_invite, null);
        EditText inviteCodeEdit = dialogView.findViewById(R.id.invite_code_edit);

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_realm_invite))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.REALM_INVITE, R.string.quick_launch_realm_invite_desc, dialogView))
                .setPositiveButton(getString(R.string.join), v -> {
                    String inviteCode = inviteCodeEdit.getText().toString().trim();
                    
                    if (TextUtils.isEmpty(inviteCode)) {
                        Toast.makeText(this, R.string.invite_code_required, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    
                    launchWithUri(MinecraftUriHandler.buildAcceptRealmInvite(extractRealmInviteCode(inviteCode)));
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void showLoadWorldDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_load_world, null);
        EditText worldNameEdit = dialogView.findViewById(R.id.world_name_edit);

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_load_world))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.LOAD_WORLD, R.string.quick_launch_load_world_desc, dialogView))
                .setPositiveButton(getString(R.string.load), v -> {
                    String worldName = worldNameEdit.getText().toString().trim();
                    
                    if (TextUtils.isEmpty(worldName)) {
                        Toast.makeText(this, R.string.world_name_required, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    
                    launchWithUri(MinecraftUriHandler.buildConnectLocalWorld(resolveLevelId(worldName)));
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void showCommandDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_slash_command, null);
        EditText commandEdit = dialogView.findViewById(R.id.command_edit);

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_command))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.SLASH_COMMAND, R.string.quick_launch_command_desc, dialogView))
                .setPositiveButton(getString(R.string.execute), v -> {
                    String command = commandEdit.getText().toString().trim();
                    
                    if (TextUtils.isEmpty(command)) {
                        Toast.makeText(this, R.string.command_required, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    
                    if (!command.startsWith("/")) {
                        command = "/" + command;
                    }
                    
                    launchWithUri(MinecraftUriHandler.buildSlashCommand(command));
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    private void showCustomUriDialog() {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_custom_uri, null);
        EditText uriEdit = dialogView.findViewById(R.id.uri_edit);
        uriEdit.setText("minecraft://");

        new org.levimc.launcher.ui.dialogs.CustomAlertDialog(this)
                .setTitleText(getString(R.string.quick_launch_custom_uri))
                .setCustomView(withHeader(QuickLaunchAdapter.ActionType.CUSTOM_URI, R.string.quick_launch_custom_uri_desc, dialogView))
                .setPositiveButton(getString(R.string.launch), v -> {
                    String uriStr = uriEdit.getText().toString().trim();
                    
                    if (TextUtils.isEmpty(uriStr) || !uriStr.regionMatches(true, 0, "minecraft:", 0, 10)) {
                        Toast.makeText(this, R.string.invalid_minecraft_uri, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    
                    try {
                        Uri uri = Uri.parse(uriStr);
                        launchWithUri(uri);
                    } catch (Exception e) {
                        Toast.makeText(this, R.string.invalid_minecraft_uri, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }
}
