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
import org.levimc.launcher.core.mods.inbuilt.model.MacroEntry;

import java.util.ArrayList;
import java.util.List;

/** Editor for the user-defined macro buttons: add, edit and delete. */
public final class MacroEditorDialog {
    private MacroEditorDialog() {}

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

            TextView hint = text(activity.getString(R.string.macros_dialog_hint), 11.5f, 0xFFA9B0C2);
            hint.setLineSpacing(0, 1.15f);
            root.addView(hint, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView add = button(activity.getString(R.string.macros_add_button), 12f, 0xFFA9D68B);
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
                    .setTitle(R.string.macros_dialog_title)
                    .setView(scroll)
                    .setNegativeButton(R.string.macros_close, null)
                    .create();
            dialog.show();
            style(dialog);
            renderList();
        }

        void renderList() {
            if (listContainer == null) return;
            listContainer.removeAllViews();
            List<MacroEntry> macros = store.getMacros();
            if (macros.isEmpty()) {
                TextView empty = text(activity.getString(R.string.macros_empty), 12f, 0xFFA9B0C2);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(8), dp(18), dp(8), dp(18));
                listContainer.addView(empty, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return;
            }
            for (int i = 0; i < macros.size(); i++) {
                final int index = i;
                final MacroEntry macro = macros.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.bg_hud_card);
                row.setPadding(dp(10), dp(8), dp(8), dp(8));
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> showEditor(index, macro));

                LinearLayout info = new LinearLayout(activity);
                info.setOrientation(LinearLayout.VERTICAL);
                TextView label = text(macro.label, 13f, 0xFFF2F4FA);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                TextView action = text(macro.action, 11f, 0xFFA9B0C2);
                action.setSingleLine(true);
                action.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(label, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                actionParams.topMargin = dp(2);
                info.addView(action, actionParams);
                LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                infoParams.setMarginEnd(dp(8));
                row.addView(info, infoParams);

                TextView edit = rowButton(activity.getString(R.string.edit), 0xFFF2F4FA);
                edit.setOnClickListener(v -> showEditor(index, macro));
                row.addView(edit, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));

                TextView delete = rowButton(activity.getString(R.string.delete), 0xFFFF8A80);
                LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
                deleteParams.setMarginStart(dp(6));
                delete.setOnClickListener(v -> confirmDelete(index, macro));
                row.addView(delete, deleteParams);

                LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowParams.bottomMargin = dp(6);
                listContainer.addView(row, rowParams);
            }
        }

        void showEditor(int editIndex, MacroEntry existing) {
            LinearLayout form = new LinearLayout(activity);
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(dp(20), dp(8), dp(20), dp(4));

            EditText labelInput = field(R.string.macros_label_hint);
            labelInput.setFilters(new InputFilter[]{
                    new InputFilter.LengthFilter(MacroEntry.MAX_LABEL_LENGTH)});
            if (existing != null) labelInput.setText(existing.label);
            form.addView(labelInput, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            EditText actionInput = field(R.string.macros_action_hint);
            actionInput.setFilters(new InputFilter[]{
                    new InputFilter.LengthFilter(MacroEntry.MAX_ACTION_LENGTH)});
            if (existing != null) {
                actionInput.setText(existing.action);
                actionInput.setSelection(actionInput.getText().length());
            }
            LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            actionParams.topMargin = dp(10);
            form.addView(actionInput, actionParams);

            TextView help = text(activity.getString(R.string.macros_action_help), 10.5f, 0xFFA9B0C2);
            help.setLineSpacing(0, 1.12f);
            LinearLayout.LayoutParams helpParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            helpParams.topMargin = dp(6);
            form.addView(help, helpParams);

            AlertDialog dialog = new AlertDialog.Builder(activity,
                    androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle(existing == null ? R.string.macros_add_title : R.string.macros_edit_title)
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
                        String action = MacroEntry.sanitizeAction(actionInput.getText().toString());
                        if (action.trim().isEmpty()) {
                            actionInput.setError(activity.getString(R.string.macros_action_required));
                            return;
                        }
                        String label = MacroEntry.sanitizeLabel(labelInput.getText().toString(), action);
                        List<MacroEntry> macros = new ArrayList<>(store.getMacros());
                        if (editIndex >= 0 && editIndex < macros.size()) {
                            MacroEntry old = macros.get(editIndex);
                            macros.set(editIndex, new MacroEntry(old.id, label, action));
                        } else {
                            String id = MacroEntry.newId();
                            while (containsId(macros, id)) id = MacroEntry.newId();
                            macros.add(new MacroEntry(id, label, action));
                        }
                        store.saveMacros(macros);
                        if (overlayManager != null) overlayManager.refreshMacroOverlays();
                        dialog.dismiss();
                        renderList();
                    }));
            dialog.show();
            style(dialog);
        }

        void confirmDelete(int index, MacroEntry macro) {
            AlertDialog dialog = new AlertDialog.Builder(activity,
                    androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                    .setTitle(R.string.macros_delete_title)
                    .setMessage(activity.getString(R.string.macros_delete_message, macro.label))
                    .setPositiveButton(R.string.delete, (d, which) -> {
                        List<MacroEntry> macros = new ArrayList<>(store.getMacros());
                        if (index >= 0 && index < macros.size() && macro.id.equals(macros.get(index).id)) {
                            macros.remove(index);
                        } else {
                            for (int i = macros.size() - 1; i >= 0; i--) {
                                if (macro.id.equals(macros.get(i).id)) macros.remove(i);
                            }
                        }
                        store.saveMacros(macros);
                        if (overlayManager != null) overlayManager.refreshMacroOverlays();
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

        private static boolean containsId(List<MacroEntry> macros, String id) {
            for (MacroEntry macro : macros) {
                if (id.equals(macro.id)) return true;
            }
            return false;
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
