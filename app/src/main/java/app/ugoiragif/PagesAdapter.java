package app.ugoiragif;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

/** 橫向滑動多張圖用的 ViewPager2 adapter（下載預覽、紀錄卡片、全螢幕瀏覽共用）。 */
final class PagesAdapter extends RecyclerView.Adapter<PagesAdapter.VH> {

    interface Binder {
        /** 把第 position 張圖載入到 image；載入中可以顯示 loading */
        void bind(ImageView image, ProgressBar loading, int position);
    }

    interface OnPageClick {
        void onClick(int position);
    }

    private final int count;
    private final Binder binder;
    /** null = 不顯示勾選框 */
    private final boolean[] checked;
    private final Runnable onCheckedChanged;
    private final OnPageClick onClick;

    PagesAdapter(int count, Binder binder, boolean[] checked, Runnable onCheckedChanged, OnPageClick onClick) {
        this.count = count;
        this.binder = binder;
        this.checked = checked;
        this.onCheckedChanged = onCheckedChanged;
        this.onClick = onClick;
    }

    static final class VH extends RecyclerView.ViewHolder {
        final ImageView image;
        final ProgressBar loading;
        final CheckBox check;

        VH(View v) {
            super(v);
            image = v.findViewById(R.id.page_image);
            loading = v.findViewById(R.id.page_loading);
            check = v.findViewById(R.id.page_check);
        }
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_page, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        binder.bind(h.image, h.loading, position);
        if (checked != null && count > 1) {
            h.check.setVisibility(View.VISIBLE);
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(checked[position]);
            h.check.setOnCheckedChangeListener((b, isChecked) -> {
                int p = h.getBindingAdapterPosition();
                if (p == RecyclerView.NO_POSITION) return;
                checked[p] = isChecked;
                if (onCheckedChanged != null) onCheckedChanged.run();
            });
        } else {
            h.check.setVisibility(View.GONE);
        }
        if (onClick != null) {
            h.image.setOnClickListener(v -> {
                int p = h.getBindingAdapterPosition();
                if (p != RecyclerView.NO_POSITION) onClick.onClick(p);
            });
        } else {
            h.image.setOnClickListener(null);
            h.image.setClickable(false);
        }
    }

    @Override
    public int getItemCount() {
        return count;
    }
}
