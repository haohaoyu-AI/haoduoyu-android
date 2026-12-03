package xyz.haoduoyu.personal;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;

/** Website palette roles resolve to the current Android surface and text resources. */
public final class WorkbenchTheme {
    public static final int BACKGROUND=0xffeee7e2, INK=0xff24323f, MUTED=0xff62646b;
    public static final int ACCENT=0xffa44e38, ACCENT_MUTED=0xfff7e2d7, SURFACE=0xe8fffcfa;
    private WorkbenchTheme(){}
    public static int dp(Context context,int value){return Math.round(value*context.getResources().getDisplayMetrics().density);}
    public static GradientDrawable surface(Context context,int color,int radius,boolean border){
        GradientDrawable value=new GradientDrawable();value.setColor(color == SURFACE || (color & 0xffffff) == 0xffffff && color != 0x00ffffff ? context.getColor(R.color.color_surface) : color(context,color));value.setCornerRadius(radius==16 ? context.getResources().getDimension(R.dimen.radius_panel) : dp(context,radius));
        if(border)value.setStroke(dp(context,1),context.getColor(R.color.color_outline));return value;
    }
    public static Drawable input(Context context,int fill) {
        GradientDrawable normal=surface(context,fill,12,true);
        GradientDrawable focus=surface(context,fill,12,false);
        focus.setStroke(dp(context,2),context.getColor(R.color.color_primary));
        StateListDrawable outline=new StateListDrawable();
        outline.addState(new int[]{android.R.attr.state_focused},focus);
        outline.addState(new int[]{},normal);
        return outline;
    }
    public static void button(Button view){
        Context context=view.getContext();view.setAllCaps(false);view.setTextColor(color(context,INK));view.setStateListAnimator(null);
        view.setMinWidth(0);view.setMinimumWidth(0);view.setMinHeight(dp(context,48));view.setMinimumHeight(dp(context,48));
        view.setPadding(dp(context,10),dp(context,6),dp(context,10),dp(context,6));
        StateListDrawable states=new StateListDrawable();states.addState(new int[]{android.R.attr.state_selected},surface(context,ACCENT_MUTED,14,false));states.addState(new int[]{},surface(context,0x00ffffff,14,false));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25a44e38),states,null));
    }
    public static int color(Context context, int original) {
        int id;
        switch (original) {
            case 0xfffaf6f1: case 0x82efe6e1: case 0x59f1e2d7: case 0xebfffaf5: case 0xfff8f4f0: case SURFACE: id=R.color.color_surface; break;
            case BACKGROUND: id=R.color.color_background; break;
            case INK: id=R.color.color_text; break;
            case MUTED: id=R.color.color_text_secondary; break;
            case ACCENT: id=R.color.color_primary; break;
            case ACCENT_MUTED: id=R.color.color_primary_muted; break;
            default: return original;
        }
        return context.getColor(id);
    }
    public static Drawable backdrop(Context context) {
        return new android.graphics.drawable.ColorDrawable(context.getColor(R.color.color_background));
    }
    public static Drawable todoDivider(Context context){return new Drawable(){final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);@Override public void draw(Canvas c){Rect b=getBounds();paint.setColor(context.getColor(R.color.color_outline));paint.setStrokeWidth(dp(context,1));c.drawLine(b.left+dp(context,32),b.bottom-.5f,b.right-dp(context,32),b.bottom-.5f,paint);}@Override public void setAlpha(int alpha){}@Override public void setColorFilter(ColorFilter filter){}@Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}};}
    public static Drawable checkbox(Context context,boolean complete) {
        Drawable icon = context.getDrawable(complete ? R.drawable.ic_task_complete : R.drawable.ic_task_open);
        return new android.graphics.drawable.InsetDrawable(icon, dp(context,12));
    }
    public static Drawable icon(Context context,String name,int color) {
        int resource;
        switch (name) {
            case "decision": resource=R.drawable.ic_decision; break;
            case "more": resource=R.drawable.ic_more; break;
            case "search": resource=R.drawable.ic_search; break;
            case "sync": resource=R.drawable.ic_sync; break;
            case "offline": resource=R.drawable.ic_offline; break;
            case "clock": resource=R.drawable.ic_clock; break;
            case "conflict": resource=R.drawable.ic_conflict; break;
            case "check": resource=R.drawable.ic_check; break;
            case "trash": resource=R.drawable.ic_trash; break;
            case "calendar": resource=R.drawable.ic_calendar; break;
            case "mic": resource=R.drawable.ic_mic; break;
            case "phone": resource=R.drawable.ic_phone; break;
            case "web": resource=R.drawable.ic_web; break;
            case "down": resource=R.drawable.ic_down; break;
            case "edit": resource=R.drawable.ic_edit; break;
            case "todo": resource=R.drawable.ic_todo; break;
            case "notes": resource=R.drawable.ic_notes; break;
            case "ideas": resource=R.drawable.ic_ideas; break;
            case "reminders": resource=R.drawable.ic_reminders; break;
            case "review": resource=R.drawable.ic_review; break;
            case "settings": resource=R.drawable.ic_settings; break;
            case "chevron": resource=R.drawable.ic_chevron; break;
            case "add": resource=R.drawable.ic_add; break;
            default: resource=R.drawable.ic_notes;
        }
        Drawable icon=context.getDrawable(resource).mutate();
        icon.setTint(color(context,color));
        int size=dp(context,"chevron".equals(name)?12:22);
        icon.setBounds(0,0,size,size);
        return icon;
    }
}
