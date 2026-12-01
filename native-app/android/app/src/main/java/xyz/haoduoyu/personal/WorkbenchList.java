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
    enum Action { NONE, COMPLETE, POSTPONE, DELETE }
    interface Swipe { void apply(JSONObject row, Action action); }
    static Action gesture(float dx,int width) {
        if (width <= 0 || Math.abs(dx) < width*.25f) return Action.NONE;
        if (dx > 0) return Action.COMPLETE;
        return -dx >= width*.65f ? Action.DELETE : Action.POSTPONE;
    }
    private float touchStart, travel;
    private boolean cancelled;
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN){touchStart=event.getX();cancelled=false;}
        if(event.getActionMasked()==android.view.MotionEvent.ACTION_CANCEL)cancelled=true;
        travel=event.getX()-touchStart;
        return super.dispatchTouchEvent(event);
    }
    interface Reorder {
        boolean active();
        boolean move(int from, int to);
        void save();
    }
    Reorder reorder;
    private ItemTouchHelper gestures;
    void startMoving(View child) {
        ViewHolder holder = findContainingViewHolder(child);
        if (holder != null && reorder != null && reorder.active()) gestures.startDrag(holder);
    }
    final LinearLayoutManager layout;
    BaseAdapter records;
    private int completedStart = -1;

    void setCompletedStart(int index) {
        if (index != completedStart) {
            completedStart = index;
            getAdapter().notifyDataSetChanged();
        }
    }

    int recordIndex(int adapterPosition) {
        if (adapterPosition <= 0 || completedStart >= 0 && adapterPosition == completedStart + 1) return -1;
        int index = adapterPosition - 1;
        if (completedStart >= 0 && index > completedStart) index--;
        return index < records.getCount() ? index : -1;
    }

    WorkbenchList(Context context) {
        super(context);
        layout = new LinearLayoutManager(context);
        setLayoutManager(layout);
    }

    void bind(View header, View footer, View completed, BaseAdapter source, Swipe swipe) {
        records = source;
        Adapter<ViewHolder> rows = new Adapter<ViewHolder>() {
            @Override public int getItemCount() { return records.getCount() + 2 + (completedStart < 0 ? 0 : 1); }
            @Override public int getItemViewType(int pos) {
                if (pos == 0) return 1;
                if (pos == getItemCount() - 1) return 2;
                return completedStart >= 0 && pos == completedStart + 1 ? 3 : 0;
            }
            @Override public ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
                FrameLayout box = new FrameLayout(getContext());
                box.setLayoutParams(new LayoutParams(-1, -2));
                if (type != 0) {
                    View child = type == 1 ? header : type == 2 ? footer : completed;
                    if (child.getParent() != null) ((ViewGroup)child.getParent()).removeView(child);
                    box.addView(child);
                }
                return new ViewHolder(box) {};
            }
            @Override public void onBindViewHolder(ViewHolder holder, int position) {
                if (getItemViewType(position) != 0) return;
                FrameLayout box = (FrameLayout)holder.itemView;
                View existing = box.getChildAt(0);
                View row = records.getView(recordIndex(position), existing, box);
                if (existing == null) box.addView(row);
            }
        };
        setAdapter(rows);
        source.registerDataSetObserver(new DataSetObserver() {
            @Override public void onChanged() { rows.notifyDataSetChanged(); }
        });
        gestures = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP | ItemTouchHelper.DOWN, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
            private boolean moved;
            @Override public boolean isLongPressDragEnabled() { return false; }
            @Override public int getDragDirs(RecyclerView view, ViewHolder holder) {
                return reorder != null && reorder.active() && record(holder) != null ? super.getDragDirs(view,holder) : 0;
            }
            @Override public boolean onMove(RecyclerView view, ViewHolder from, ViewHolder to) {
                int a = from.getBindingAdapterPosition(), b = to.getBindingAdapterPosition();
                if (reorder == null || !reorder.move(recordIndex(a),recordIndex(b))) return false;
                rows.notifyItemMoved(a,b);
                moved = true;
                return true;
            }
            @Override public int getSwipeDirs(RecyclerView view, ViewHolder holder) {
                JSONObject item = record(holder);
                if (reorder != null && reorder.active() || item == null || !"todo".equals(item.optString("source"))) return 0;
                return item.optBoolean("completed", item.optInt("completed") == 1) ? ItemTouchHelper.LEFT : super.getSwipeDirs(view, holder);
            }
            private JSONObject record(ViewHolder holder) {
                int i = recordIndex(holder.getBindingAdapterPosition());
                return i >= 0 && i < records.getCount() ? (JSONObject) records.getItem(i) : null;
            }
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private Action armed = Action.NONE;
            private final java.util.Map<String,Action> releases = new java.util.HashMap<>();
            private ViewHolder dragging;
            private String draggingKey;
            @Override public float getSwipeThreshold(ViewHolder holder) {return .25f;}
            @Override public float getSwipeEscapeVelocity(float defaultValue) {return Float.MAX_VALUE;}
            @Override public void onSelectedChanged(ViewHolder holder,int action) {
                if (dragging!=null && holder!=dragging) {
                    JSONObject item=record(dragging);
                    if(item!=null && item.optString("entity_id").equals(draggingKey))releases.put(draggingKey,cancelled?Action.NONE:gesture(travel,getWidth()));
                }
                armed=Action.NONE;
                dragging=action==ItemTouchHelper.ACTION_STATE_SWIPE?holder:null;
                JSONObject selected=dragging==null?null:record(dragging);
                draggingKey=selected==null?null:selected.optString("entity_id");
                super.onSelectedChanged(holder,action);
            }
            @Override public void clearView(RecyclerView view,ViewHolder holder) {
                super.clearView(view,holder);
                if (moved) { moved = false; reorder.save(); }
                JSONObject item=record(holder);
                if(item!=null)releases.remove(item.optString("entity_id"));
            }
            @Override public void onChildDraw(android.graphics.Canvas canvas, RecyclerView list, ViewHolder holder,
                    float dx, float dy, int action, boolean active) {
                if (action==ItemTouchHelper.ACTION_STATE_SWIPE && dx!=0) {
                    View row=holder.itemView;
                    Action threshold=gesture(dx,getWidth());
                    if(active && threshold!=armed) {
                        if(threshold!=Action.NONE)row.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        armed=threshold;
                    }
                    JSONObject item=record(holder);
                    Action display=active || item==null ? threshold : releases.getOrDefault(item.optString("entity_id"),threshold);
                    boolean remove=dx<0 && display==Action.DELETE;
                    int fg=getContext().getColor(dx>0?R.color.color_success:remove?R.color.color_danger:R.color.color_warning);
                    paint.setColor(getContext().getColor(dx>0?R.color.color_success_container:remove?R.color.color_danger_container:R.color.color_warning_container));
                    int left=row.getLeft(),right=row.getRight(),mid=(row.getTop()+row.getBottom())/2;
                    canvas.save();
                    canvas.clipRect(dx>0?left:right+dx,row.getTop(),dx>0?left+dx:right,row.getBottom());
                    canvas.drawRect(left,row.getTop(),right,row.getBottom(),paint);
                    android.graphics.drawable.Drawable icon=WorkbenchTheme.icon(getContext(),dx>0?"check":remove?"trash":"calendar",fg);
                    int size=WorkbenchTheme.dp(getContext(),display==Action.NONE?19:26);
                    int margin=WorkbenchTheme.dp(getContext(),16), x=dx>0?left+margin:right-margin-size;
                    icon.setBounds(x,mid-size/2,x+size,mid+size/2); icon.draw(canvas);
                    paint.setColor(fg);paint.setTextSize(getResources().getDimension(R.dimen.type_label));
                    paint.setTextAlign(dx>0?android.graphics.Paint.Align.LEFT:android.graphics.Paint.Align.RIGHT);
                    canvas.drawText(dx>0?"完成":remove?"删除":"推迟",dx>0?x+size+margin/2:x-margin/2,mid-(paint.ascent()+paint.descent())/2,paint);
                    canvas.restore();
                }
                super.onChildDraw(canvas,list,holder,dx,dy,action,active);
            }
            @Override public void onSwiped(ViewHolder holder,int direction) {
                JSONObject row=record(holder);
                Action action=row==null?null:releases.remove(row.optString("entity_id"));
                rows.notifyDataSetChanged();
                if(row!=null && action!=null && action!=Action.NONE)swipe.apply(row,action);
            }
        });
        gestures.attachToRecyclerView(this);
    }

    int getFirstVisiblePosition() { return Math.max(0, layout.findFirstVisibleItemPosition()); }
    void setSelection(int pos) { layout.scrollToPositionWithOffset(pos, 0); }
}
