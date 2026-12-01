package xyz.haoduoyu.personal;

import android.content.Context;
import android.database.DataSetObserver;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import org.json.JSONObject;

/** The header and empty state scroll with the records. Only dated todo rows accept swipes. */
final class WorkbenchList extends RecyclerView {
    interface Swipe { void apply(JSONObject row, boolean right); }
    final LinearLayoutManager layout;
    BaseAdapter records;

    WorkbenchList(Context context) {
        super(context);
        layout = new LinearLayoutManager(context);
        setLayoutManager(layout);
    }

    void bind(View header, View footer, BaseAdapter source, Swipe swipe) {
        records = source;
        Adapter<ViewHolder> rows = new Adapter<ViewHolder>() {
            @Override public int getItemCount() { return records.getCount() + 2; }
            @Override public int getItemViewType(int pos) {
                return pos == 0 ? 1 : pos == getItemCount() - 1 ? 2 : 0;
            }
            @Override public ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                FrameLayout box = new FrameLayout(getContext());
                box.setLayoutParams(new LayoutParams(-1, -2));
                if (type != 0) {
                    View child = type == 1 ? header : footer;
                    if (child.getParent() != null) ((ViewGroup)child.getParent()).removeView(child);
                    box.addView(child);
                }
                return new ViewHolder(box) {};
            }
            @Override public void onBindViewHolder(ViewHolder holder, int position) {
                if (getItemViewType(position) != 0) return;
                FrameLayout box = (FrameLayout)holder.itemView;
                View existing = box.getChildAt(0);
                View row = records.getView(position - 1, existing, box);
                if (existing == null) box.addView(row);
            }
        };
        setAdapter(rows);
        source.registerDataSetObserver(new DataSetObserver() {
            @Override public void onChanged() { rows.notifyDataSetChanged(); }
        });
        new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
            @Override public boolean onMove(RecyclerView view, ViewHolder from, ViewHolder to) { return false; }
            @Override public int getSwipeDirs(RecyclerView view, ViewHolder holder) {
                JSONObject item = record(holder);
                return item != null && "todo".equals(item.optString("source")) ? super.getSwipeDirs(view, holder) : 0;
            }
            private JSONObject record(ViewHolder holder) {
                int i = holder.getBindingAdapterPosition() - 1;
                return i >= 0 && i < records.getCount() ? (JSONObject) records.getItem(i) : null;
            }
            @Override public void onSwiped(ViewHolder holder, int direction) {
                JSONObject row = record(holder);
                rows.notifyDataSetChanged();
                if (row != null) swipe.apply(row, direction == ItemTouchHelper.RIGHT);
            }
        }).attachToRecyclerView(this);
    }

    int getFirstVisiblePosition() { return Math.max(0, layout.findFirstVisibleItemPosition()); }
    void setSelection(int pos) { layout.scrollToPositionWithOffset(pos, 0); }
}
