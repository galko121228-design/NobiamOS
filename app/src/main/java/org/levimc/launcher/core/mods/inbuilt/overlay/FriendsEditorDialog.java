package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager;
import org.levimc.launcher.core.mods.inbuilt.model.FriendNames;

import java.util.ArrayList;
import java.util.List;

/** Editor for the friends list: add, rename and remove the nicknames ESP marks as friends. */
public final class FriendsEditorDialog {
    private FriendsEditorDialog() {
    }

    public static void show(Activity activity, InbuiltOverlayManager overlayManager) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        new Controller(activity, overlayManager).show();
    }

    private static final class Controller {
        private final Activity activity;
        private final InbuiltOverlayManager overlayManager;
        private final InbuiltModManager store;
        private LinearLayout listContainer;

        Controller(Activity activity, InbuiltOverlayManager overlayManager) {
            this.activity = activity;
            this.overlayManager = overlayManager;
            this.store = InbuiltModManager.getInstance(activity);
        }

        void show() {
            ScrollView scroll = new ScrollView(activity);
            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(18), dp(6), dp(18), dp(4));
            scroll.addView(root);

            TextView hint = text(activity.getString(R.string.friends_dialog_hint), 11.5f, 0xFFA9B0C2);
            hint.setLineSpacing(0, 1.15f);
            root.addView(hint, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView add = button(activity.getString(R.string.friends_add_button), 12f, 0xFFA9D68B);
            add.setBackgroundResource(R.drawable.bg_hud_pill_on);
            LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
            addParams.topMargin = dp(10);
            root.addView(add, addParams);
            add.setOnClickListener(v -> showEditor(-1, null));

            listContainer = new LinearLayout(activity);
            listContainer.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            listParams.topMargin = dp(10);
            root.addView(listContainer, listParams);

            AlertDialog dialog = new AlertDialog.Builder(activity,
                    androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle(R.string.friends_dialog_title)
                    .setView(scroll)
                    .setNegativeButton(R.string.friends_close, null)
                    .create();
            dialog.show();
            style(dialog);
            renderList();
        }

        void renderList() {
            if (listContainer == null) return;
            listContainer.removeAllViews();
            List<String> friends = store.getFriends();
            if (friends.isEmpty()) {
                TextView empty = text(activity.getString(R.string.friends_empty), 12f, 0xFFA9B0C2);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(8), dp(18), dp(8), dp(18));
                listContainer.addView(empty, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return;
            }
            for (int i = 0; i < friends.size(); i++) {
                final int index = i;
                final String name = friends.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.bg_hud_card);
                row.setPadding(dp(10), dp(8), dp(8), dp(8));
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> showEditor(index, name));

                TextView label = text(name, 13f, 0xFF5CF06A);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                infoParams.setMarginEnd(dp(8));
                row.addView(label, infoParams);

                TextView edit = rowButton(activity.getString(R.string.edit), 0xFFF2F4FA);
                edit.setOnClickListener(v -> showEditor(index, name));
                row.addView(edit, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));

                TextView delete = rowButton(activity.getString(R.string.delete), 0xFFFF8A80);
                LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
                deleteParams.setMarginStart(dp(6));
                delete.setOnClickListener(v -> confirmDelete(index, name));
                row.addView(delete, deleteParams);

                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowParams.bottomMargin = dp(6);
                listContainer.addView(row, rowParams);
            }
        }

        void showEditor(int editIndex, String existing) {
            LinearLayout form = new LinearLayout(activity);
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(dp(20), dp(10), dp(20), dp(4));

            EditText nameInput = field(R.string.friends_nickname_hint);
            nameInput.setFilters(new InputFilter[]{
                    new InputFilter.LengthFilter(FriendNames.MAX_LENGTH)});
            if (existing != null) {
                nameInput.setText(existing);
                nameInput.setSelection(nameInput.getText().length());
            }
            form.addView(nameInput, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            AlertDialog dialog = new AlertDialog.Builder(activity,
                    androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle(existing == null ? R.string.friends_add_title : R.string.friends_edit_title)
                    .setView(form)
                    .setPositiveButton(R.string.save, null)
                    .setNegativeButton(R.string.cancel, null)
                    .create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(v -> {
                        if (activity.isFinishing() || activity.isDestroyed()) {
                            dialog.dismiss();
                            return;
                        }
                        String name = FriendNames.sanitize(nameInput.getText().toString());
                        String key = FriendNames.key(name);
                        if (key.isEmpty()) {
                            nameInput.setError(activity.getString(R.string.friends_name_required));
                            return;
                        }
                        List<String> friends = new ArrayList<>(store.getFriends());
                        for (int i = 0; i < friends.size(); i++) {
                            if (i == editIndex) continue;
                            if (key.equals(FriendNames.key(friends.get(i)))) {
                                nameInput.setError(activity.getString(R.string.friends_duplicate));
                                return;
                            }
                        }
                        if (editIndex >= 0 && editIndex < friends.size()) {
                            friends.set(editIndex, name);
                        } else {
                            friends.add(name);
                        }
                        store.saveFriends(friends);
                        if (overlayManager != null) overlayManager.onFriendsChanged();
                        dialog.dismiss();
                        renderList();
                    }));
            dialog.show();
            style(dialog);
        }

        void confirmDelete(int index, String name) {
            AlertDialog dialog = new AlertDialog.Builder(activity,
                    androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle(R.string.friends_delete_title)
                    .setMessage(activity.getString(R.string.friends_delete_message, name))
                    .setPositiveButton(R.string.delete, (d, which) -> {
                        List<String> friends = new ArrayList<>(store.getFriends());
                        if (index >= 0 && index < friends.size()
                                && FriendNames.key(name).equals(FriendNames.key(friends.get(index)))) {
                            friends.remove(index);
                        } else {
                            String key = FriendNames.key(name);
                            for (int i = friends.size() - 1; i >= 0; i--) {
                                if (key.equals(FriendNames.key(friends.get(i)))) friends.remove(i);
                            }
                        }
                        store.saveFriends(friends);
                        if (overlayManager != null) overlayManager.onFriendsChanged();
                        renderList();
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .create();
            dialog.show();
            style(dialog);
            if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xFFFF8A80);
            }
        }

        private EditText field(int hintRes) {
            EditText input = new EditText(activity);
            input.setHint(hintRes);
            input.setHintTextColor(0xFF7E8799);
            input.setTextSize(13f);
            input.setTextColor(0xFFF2F4FA);
            input.setBackgroundResource(R.drawable.bg_hud_search);
            input.setPadding(dp(10), dp(8), dp(10), dp(8));
            input.setSingleLine(true);
            return input;
        }

        private TextView text(String value, float sizeSp, int color) {
            TextView t = new TextView(activity);
            t.setText(value);
            t.setTextSize(sizeSp);
            t.setTextColor(color);
            t.setTypeface(null, android.graphics.Typeface.BOLD);
            return t;
        }

        private TextView button(String value, float sizeSp, int color) {
            TextView t = text(value, sizeSp, color);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(10), 0, dp(10), 0);
            t.setBackgroundResource(R.drawable.bg_hud_btn);
            t.setClickable(true);
            t.setFocusable(true);
            return t;
        }

        private TextView rowButton(String value, int color) {
            TextView t = button(value, 11.5f, color);
            t.setMinWidth(dp(52));
            t.setMinHeight(dp(32));
            return t;
        }

        private void style(AlertDialog dialog) {
            Window window = dialog.getWindow();
            if (window != null) window.setBackgroundDrawableResource(R.drawable.bg_hud_popup);
            if (dialog.getButton(AlertDialog.BUTTON_NEGATIVE) != null) {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(0xFFA9D68B);
            }
            if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(0xFFA9D68B);
            }
        }

        private int dp(int value) {
            return Math.round(value * activity.getResources().getDisplayMetrics().density);
        }
    }
}
