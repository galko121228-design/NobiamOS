package org.levimc.launcher.ui.adapter;

import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import org.levimc.launcher.R;
import org.levimc.launcher.ui.animation.DynamicAnim;
import org.levimc.launcher.util.PersonalizationManager;

import java.util.ArrayList;
import java.util.List;

public class QuickLaunchAdapter extends RecyclerView.Adapter<QuickLaunchAdapter.ViewHolder> {

    public enum ActionType {
        HOW_TO_PLAY,
        SERVERS_TAB,
        PROFILE_SCREEN,
        STORE_HOME,
        MINECOIN_OFFERS,
        MARKETPLACE_PASS,
        CONNECT_SERVER,
        ADD_SERVER,
        REALM_INVITE,
        LOAD_WORLD,
        SLASH_COMMAND,
        CUSTOM_URI
    }

    /** Tiles are grouped by what they do; each group has its own tonal colour pair. */
    public enum Category { EXPLORE, STORE, MULTIPLAYER, ADVANCED }

    public static Category categoryOf(ActionType type) {
        switch (type) {
            case HOW_TO_PLAY:
            case SERVERS_TAB:
            case PROFILE_SCREEN:
                return Category.EXPLORE;
            case STORE_HOME:
            case MINECOIN_OFFERS:
            case MARKETPLACE_PASS:
                return Category.STORE;
            case CONNECT_SERVER:
            case ADD_SERVER:
            case REALM_INVITE:
                return Category.MULTIPLAYER;
            default:
                return Category.ADVANCED;
        }
    }

    @StringRes
    public static int categoryLabel(Category c) {
        switch (c) {
            case STORE:       return R.string.ql_cat_store;
            case MULTIPLAYER: return R.string.ql_cat_multiplayer;
            case ADVANCED:    return R.string.ql_cat_advanced;
            default:          return R.string.ql_cat_explore;
        }
    }

    /** Container colour for a category, or 0 for EXPLORE, which follows the user's accent. */
    @ColorRes
    static int bgOf(Category c) {
        switch (c) {
            case STORE:       return R.color.ql_store_bg;
            case MULTIPLAYER: return R.color.ql_net_bg;
            case ADVANCED:    return R.color.ql_adv_bg;
            default:          return 0;
        }
    }

    @ColorRes
    static int fgOf(Category c) {
        switch (c) {
            case STORE:       return R.color.ql_store_fg;
            case MULTIPLAYER: return R.color.ql_net_fg;
            case ADVANCED:    return R.color.ql_adv_fg;
            default:          return 0;
        }
    }

    /** Paints an icon tile, its glyph and (optionally) a label in the category colours. */
    public static void styleTile(View tile, ImageView icon, TextView tag, ActionType type) {
        Category c = categoryOf(type);
        if (tag != null) tag.setText(categoryLabel(c));
        if (bgOf(c) == 0) return;
        android.content.Context ctx = tile.getContext();
        int bg = ContextCompat.getColor(ctx, bgOf(c));
        int fg = ContextCompat.getColor(ctx, fgOf(c));
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(14f * ctx.getResources().getDisplayMetrics().density);
        tile.setBackground(d);
        icon.setImageTintList(ColorStateList.valueOf(fg));
        if (tag != null) tag.setTextColor(fg);
    }

    /** Direct tiles go straight to a Minecraft screen (after a confirmation); the rest open a form first. */
    static boolean isDirect(ActionType type) {
        switch (type) {
            case HOW_TO_PLAY:
            case SERVERS_TAB:
            case PROFILE_SCREEN:
            case STORE_HOME:
            case MINECOIN_OFFERS:
                return true;
            default:
                return false;
        }
    }

    public static class QuickLaunchItem {
        public final String title;
        public final String description;
        public final ActionType actionType;
        public final Category headerFor;

        /** Section header. */
        public QuickLaunchItem(String title, Category headerFor) {
            this.title = title;
            this.description = null;
            this.actionType = null;
            this.headerFor = headerFor;
        }

        public boolean isHeader() { return actionType == null; }

        public QuickLaunchItem(String title, String description, ActionType actionType) {
            this.title = title;
            this.description = description;
            this.actionType = actionType;
            this.headerFor = null;
        }
    }

    private static final int TYPE_TILE = 0;
    private static final int TYPE_HEADER = 1;

    public boolean isHeader(int position) {
        return position >= 0 && position < items.size() && items.get(position).isHeader();
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position).isHeader() ? TYPE_HEADER : TYPE_TILE;
    }

    public interface OnActionClickListener {
        void onActionClick(ActionType actionType);
    }

    private List<QuickLaunchItem> items = new ArrayList<>();
    private OnActionClickListener listener;

    /** One distinct line glyph per action, so tiles are recognisable at a glance. */
    @DrawableRes
    public static int iconFor(ActionType type) {
        switch (type) {
            case HOW_TO_PLAY:       return R.drawable.ic_ql_help;
            case SERVERS_TAB:       return R.drawable.ic_ql_server;
            case PROFILE_SCREEN:    return R.drawable.ic_ql_profile;
            case STORE_HOME:        return R.drawable.ic_ql_store;
            case MINECOIN_OFFERS:   return R.drawable.ic_ql_coin;
            case MARKETPLACE_PASS:  return R.drawable.ic_ql_pass;
            case CONNECT_SERVER:    return R.drawable.ic_ql_connect;
            case ADD_SERVER:        return R.drawable.ic_ql_add;
            case REALM_INVITE:      return R.drawable.ic_ql_realm;
            case LOAD_WORLD:        return R.drawable.ic_ql_world;
            case SLASH_COMMAND:     return R.drawable.ic_ql_command;
            case CUSTOM_URI:
            default:                return R.drawable.ic_ql_uri;
        }
    }

    public void setOnActionClickListener(OnActionClickListener listener) {
        this.listener = listener;
    }

    public void updateItems(List<QuickLaunchItem> newItems) {
        this.items = newItems != null ? newItems : new ArrayList<>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_HEADER) {
            return new ViewHolder(inflater.inflate(R.layout.item_quick_launch_header, parent, false), true);
        }
        return new ViewHolder(inflater.inflate(R.layout.item_quick_launch, parent, false), false);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        QuickLaunchItem item = items.get(position);
        holder.bind(item);

        // Tiles are bound after the activity-level accent pass ran, so repaint each one.
        PersonalizationManager pm = new PersonalizationManager(holder.itemView.getContext());
        pm.applyAccentToView(holder.itemView, holder.itemView.getContext());
        // Category colours go on last so the accent pass does not wash them out.
        holder.paintCategory(item);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    class ViewHolder extends RecyclerView.ViewHolder {
        private TextView titleText;
        private TextView descriptionText;
        private TextView tagText;
        private ImageView iconView;
        private ImageView goView;
        private View iconTile;
        private TextView headerText;
        private View headerDot;

        ViewHolder(@NonNull View itemView, boolean header) {
            super(itemView);
            if (header) {
                headerText = itemView.findViewById(R.id.ql_h_text);
                headerDot = itemView.findViewById(R.id.ql_h_dot);
                return;
            }
            titleText = itemView.findViewById(R.id.title_text);
            descriptionText = itemView.findViewById(R.id.description_text);
            tagText = itemView.findViewById(R.id.tag_text);
            iconView = itemView.findViewById(R.id.qa_icon);
            iconTile = itemView.findViewById(R.id.qa_icon_tile);
            goView = itemView.findViewById(R.id.qa_go);
            DynamicAnim.applyPressScale(itemView, 0.97f);
        }

        void bind(QuickLaunchItem item) {
            if (item.isHeader()) {
                headerText.setText(item.title);
                return;
            }
            titleText.setText(item.title);
            descriptionText.setText(item.description);
            iconView.setImageResource(iconFor(item.actionType));
            goView.setImageResource(isDirect(item.actionType) ? R.drawable.ic_ql_arrow : R.drawable.ic_ql_form);

            itemView.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onActionClick(item.actionType);
                }
            });
        }

        void paintCategory(QuickLaunchItem item) {
            if (item.isHeader()) {
                int fgRes = fgOf(item.headerFor);
                if (fgRes != 0 && headerDot.getBackground() != null) {
                    headerDot.setBackgroundTintList(ColorStateList.valueOf(
                            ContextCompat.getColor(itemView.getContext(), fgRes)));
                }
                return;
            }
            Category kind = categoryOf(item.actionType);
            android.graphics.drawable.GradientDrawable tile = new android.graphics.drawable.GradientDrawable();
            tile.setCornerRadius(22);
            tile.setColor(kind == Category.EXPLORE ? 0xFF7BDB68 : kind == Category.STORE ? 0xFFFFC857 : kind == Category.MULTIPLAYER ? 0xFF5AC8FF : 0xFFFF8FBA);
            iconTile.setBackground(tile);
            iconTile.setBackgroundTintList(null);
            iconView.setImageTintList(ColorStateList.valueOf(0xFF132A3D));
            goView.setImageTintList(ColorStateList.valueOf(tile.getColor().getDefaultColor()));
            tagText.setVisibility(View.GONE); // the section header already names the group
        }
    }
}
