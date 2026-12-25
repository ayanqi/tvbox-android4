package com.tvbox.android44.feature.platformlive;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.tvbox.android44.R;
import com.tvbox.android44.common.FocusScaler;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.ui.AspectImageView;
import com.tvbox.android44.data.local.PlatformLiveFavorites;
import com.tvbox.android44.domain.model.PlatformLive;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 平台直播通用行/网格适配器。 */
public class PlatformAdapters {

    private PlatformAdapters() {
    }

    /** 房间网格（16:9 封面，按 site+roomId 去重保持顺序）。 */
    public static final class RoomAdapter extends RecyclerView.Adapter<RoomAdapter.Holder> {

        public interface OnRoomClick {
            void onRoomClick(PlatformLive.Room room);
        }

        private final List<PlatformLive.Room> rooms = new ArrayList<PlatformLive.Room>();
        private final Set<String> keys = new HashSet<String>();
        private final OnRoomClick click;
        private final PlatformLiveFavorites favorites;
        private final OnRoomClick favoriteClick;
        private boolean favoritesMode;

        public RoomAdapter(OnRoomClick click, PlatformLiveFavorites favorites, OnRoomClick favoriteClick) {
            this.click = click;
            this.favorites = favorites;
            this.favoriteClick = favoriteClick;
            setHasStableIds(true);
            setStateRestorationPolicy(StateRestorationPolicy.PREVENT_WHEN_EMPTY);
        }

        @Override public long getItemId(int position) {
            return PageFocusState.stableId(rooms.get(position).dedupeKey());
        }

        /** 返回新增条数（分页去重）。 */
        public int appendRooms(List<PlatformLive.Room> list) {
            int added = 0;
            for (PlatformLive.Room r : list) {
                if (keys.add(r.dedupeKey())) {
                    rooms.add(r);
                    added++;
                }
            }
            if (added > 0) {
                notifyItemRangeInserted(rooms.size() - added, added);
            }
            return added;
        }

        public void clear() {
            replaceRooms(java.util.Collections.emptyList(), false);
        }

        public void replaceRooms(List<PlatformLive.Room> list, boolean favoritesMode) {
            rooms.clear();
            keys.clear();
            this.favoritesMode = favoritesMode;
            for (PlatformLive.Room room : list) {
                if (keys.add(room.dedupeKey())) rooms.add(room);
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_room, parent, false);
            ((AspectImageView) v.findViewById(R.id.room_cover)).setRatio(AspectImageView.RATIO_COVER);
            FocusScaler.attach(v);
            v.setFocusableInTouchMode(false);
            return new Holder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull final Holder holder, int position) {
            final PlatformLive.Room r = rooms.get(position);
            holder.title.setText(r.title == null || r.title.isEmpty() ? r.roomId : r.title);
            holder.anchor.setText(favoritesMode ? r.anchorName : (r.living ? "直播中" : "未开播")
                    + (r.anchorName == null || r.anchorName.isEmpty() ? "" : " · " + r.anchorName)
                    + (r.viewers >= 0 ? " · " + formatCount(r.viewers) : ""));
            if (r.coverUrl != null && !r.coverUrl.isEmpty()) {
                Glide.with(holder.cover.getContext())
                        .load(r.coverUrl)
                        .centerCrop()
                        .placeholder(R.drawable.poster_placeholder)
                        .into(holder.cover);
            } else {
                Glide.with(holder.cover.getContext()).clear(holder.cover);
                holder.cover.setImageResource(R.drawable.poster_placeholder);
            }
            holder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    click.onRoomClick(r);
                }
            });
            bindFavorite(holder, r);
            holder.favorite.setOnClickListener(view -> {
                favoriteClick.onRoomClick(r);
                bindFavorite(holder, r);
            });
        }

        private void bindFavorite(Holder holder, PlatformLive.Room room) {
            boolean saved = favorites.contains(room);
            holder.favorite.setText(saved ? "\u2605" : "\u2606");
            holder.favorite.setContentDescription(holder.favorite.getResources().getText(
                    saved ? R.string.platform_favorite_remove : R.string.platform_favorite_add));
        }

        private static String formatCount(int n) {
            if (n >= 10000) {
                return String.format(java.util.Locale.CHINA, "%.1f万", n / 10000f);
            }
            return String.valueOf(n);
        }

        @Override
        public int getItemCount() {
            return rooms.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final AspectImageView cover;
            final TextView title;
            final TextView anchor;
            final TextView favorite;

            Holder(View itemView) {
                super(itemView);
                cover = itemView.findViewById(R.id.room_cover);
                title = itemView.findViewById(R.id.room_title);
                anchor = itemView.findViewById(R.id.room_anchor);
                favorite = itemView.findViewById(R.id.room_favorite);
            }
        }
    }
}
