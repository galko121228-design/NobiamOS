package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.core.mods.inbuilt.UnifiedMod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Module pills: tap toggles, long-press selects without toggling, star pins to the quick rail. */
public class ModMenuAdapter extends RecyclerView.Adapter<ModMenuAdapter.ModViewHolder> {

    private static final int COLOR_STAR_ON = 0xFFFFB547;
    private static final int COLOR_STAR_OFF = 0xFF7C8396;
    private static final int COLOR_TEXT_ON = 0xFFFFFFFF;
    private static final int COLOR_TEXT_OFF = 0xFFD5D9E6;
    private static final int COLOR_ICON_OFF = 0xFF9AA1B5;

    private final List<UnifiedMod> items = new ArrayList<>();
    private final Map<String, Boolean> toggleStates = new HashMap<>();
    private final Map<String, Boolean> favoriteStates = new HashMap<>();
    private String selectedKey;
    private OnModActionListener listener;

    public interface OnModActionListener {
        void onToggle(UnifiedMod mod, boolean enabled);
        void onConfig(UnifiedMod mod);
        void onFavoriteChanged(UnifiedMod mod, boolean favorite);
        void onSelect(UnifiedMod mod);
    }

    public void setOnModActionListener(OnModActionListener listener) {
        this.listener = listener;
    }

    public void setSelectedKey(String key) {
        String old = selectedKey;
        selectedKey = key;
        for (int i = 0; i < items.size(); i++) {
            String k = items.get(i).getStableKey();
            if (k.equals(old) || k.equals(key)) notifyItemChanged(i);
        }
    }

    public void updateMods(List<UnifiedMod> mods, Set<String> favoriteKeys) {
        items.clear();
        items.addAll(mods);
        for (UnifiedMod mod : mods) {
            toggleStates.put(mod.getStableKey(), mod.isEnabled());
            favoriteStates.put(mod.getStableKey(),
                    favoriteKeys != null && favoriteKeys.contains(mod.getStableKey()));
        }
        notifyDataSetChanged();
    }

    /** Kept for the grid's span lookup; pills have no group headers any more. */
    public boolean isGroupHeader(int position) {
        return false;
    }

    @NonNull
    @Override
    public ModViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_mod_menu_card, parent, false);
        return new ModViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ModViewHolder holder, int position) {
        UnifiedMod mod = items.get(position);
        String key = mod.getStableKey();

        holder.name.setText(mod.getName());
        holder.icon.setImageResource(mod.getSource() == UnifiedMod.Source.INBUILT
                ? ModIconHelper.getModIcon(mod.getId()) : R.drawable.ic_modules);
        holder.icon.setColorFilter(null);

        boolean enabled = toggleStates.getOrDefault(key, false);
        boolean favorite = favoriteStates.getOrDefault(key, false);
        applyState(holder, enabled, key.equals(selectedKey));
        applyFavorite(holder, favorite);

        holder.itemView.setOnClickListener(v -> {
            boolean newState = !toggleStates.getOrDefault(key, false);
            toggleStates.put(key, newState);
            applyState(holder, newState, true);
            if (listener != null) listener.onToggle(mod, newState);
        });
        holder.itemView.setOnLongClickListener(v -> {
            if (listener != null) listener.onSelect(mod);
            return true;
        });
        holder.favoriteBtn.setOnClickListener(v -> {
            boolean fav = !favoriteStates.getOrDefault(key, false);
            favoriteStates.put(key, fav);
            applyFavorite(holder, fav);
            if (listener != null) listener.onFavoriteChanged(mod, fav);
        });
    }

    private void applyFavorite(ModViewHolder holder, boolean favorite) {
        holder.favoriteBtn.setImageTintList(ColorStateList.valueOf(favorite ? COLOR_STAR_ON : COLOR_STAR_OFF));
        holder.favoriteBtn.setContentDescription(holder.favoriteBtn.getContext().getString(
                favorite ? R.string.mod_menu_unfavorite : R.string.mod_menu_favorite));
    }

    private void applyState(ModViewHolder holder, boolean enabled, boolean selected) {
        int bg = selected ? (enabled ? R.drawable.bg_hud_pill_on_selected : R.drawable.bg_hud_pill_selected)
                : (enabled ? R.drawable.bg_hud_pill_on : R.drawable.bg_hud_pill_idle);
        holder.itemView.setBackgroundResource(bg);
        int accent = ContextCompat.getColor(holder.itemView.getContext(), R.color.overlay_accent2);
        holder.icon.setImageTintList(ColorStateList.valueOf(enabled ? accent : COLOR_ICON_OFF));
        holder.name.setTextColor(enabled || selected ? COLOR_TEXT_ON : COLOR_TEXT_OFF);
        holder.favoriteBtn.setAlpha(enabled || selected ? 1f : 0.9f);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ModViewHolder extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name;
        final ImageButton favoriteBtn;

        ModViewHolder(View itemView) {
            super(itemView);
            icon = itemView.findViewById(R.id.mod_card_icon);
            name = itemView.findViewById(R.id.mod_card_name);
            favoriteBtn = itemView.findViewById(R.id.mod_card_favorite);
        }
    }
}
