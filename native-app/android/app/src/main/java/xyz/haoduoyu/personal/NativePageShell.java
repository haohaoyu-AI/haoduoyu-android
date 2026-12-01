package xyz.haoduoyu.personal;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Native module layout with a shared heading, settings and bottom navigation. */
public final class NativePageShell {
    public interface Callbacks { void onSettings(View anchor); void onNavigate(String tab); }
    public final FrameLayout host, viewport;
    public final LinearLayout root, content, navigation, headingRow;
    public final ScrollView scroll;
    public final Button settingsButton;
    public final TextView heading;
    private final Activity activity;
    private final FrameLayout fullscreen;
    private View expandedView;
    private ViewGroup previousParent;
    private ViewGroup.LayoutParams previousParams;
    private int previousIndex;
    private boolean keyboardVisible;
    private int insetLeft, insetTop, insetRight, insetBottom, imeBottom;

    public NativePageShell(Activity activity, String selectedTab, Callbacks callbacks) {
        this.activity=activity;
        host=new FrameLayout(activity);host.setBackground(WorkbenchTheme.backdrop(activity));
        root=new LinearLayout(activity);root.setOrientation(LinearLayout.VERTICAL);
        host.addView(root,new FrameLayout.LayoutParams(-1,-1));
        headingRow=new LinearLayout(activity);headingRow.setGravity(Gravity.CENTER_VERTICAL);
        headingRow.setPadding(dp(16),dp(24),dp(16),dp(22));
        heading=text("",26,WorkbenchTheme.INK);heading.setTypeface(Build.VERSION.SDK_INT>=28?Typeface.create(Typeface.create("sans-serif",Typeface.NORMAL),650,false):Typeface.create("sans-serif",Typeface.BOLD));heading.setLetterSpacing(-.4f/26);heading.setIncludeFontPadding(false);
        if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        heading.setMinHeight(dp(48));
        headingRow.addView(heading,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));
        settingsButton=button("");settingsButton.setContentDescription("设置");settingsButton.setPadding(dp(11),dp(11),dp(11),dp(11));
        settingsButton.setBackground(WorkbenchTheme.surface(activity,0x9effffff,22,true));
        settingsButton.setCompoundDrawables(null,icon("settings",WorkbenchTheme.MUTED,20),null,null);
        settingsButton.setOnClickListener(v->callbacks.onSettings(settingsButton));
        headingRow.addView(settingsButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        root.addView(headingRow,new LinearLayout.LayoutParams(-1,-2));
        viewport=new FrameLayout(activity);root.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
        scroll=new ScrollView(activity);scroll.setFillViewport(false);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);
        viewport.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        content=new LinearLayout(activity);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(16),0,dp(16),dp(24));
        scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        navigation=new LinearLayout(activity);navigation.setPadding(dp(4),dp(4),dp(4),dp(4));
        GradientDrawable background=WorkbenchTheme.surface(activity,0xebfffaf5,20,true);
        background.setCornerRadii(new float[]{dp(20),dp(20),dp(20),dp(20),0,0,0,0});navigation.setBackground(background);navigation.setElevation(dp(2));
        for(NativeModuleCatalog.Entry item:NativeModuleCatalog.mobile()){
            boolean selected=item.id.equals(NativeModuleCatalog.normalize(selectedTab));Button tab=button(item.label);tab.setTag("native_tab_"+item.id);tab.setTextSize(12);
            tab.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(tab.getContext(),selected?WorkbenchTheme.ACCENT:WorkbenchTheme.MUTED));tab.setSelected(selected);tab.setGravity(Gravity.CENTER);tab.setPadding(dp(4),dp(4),dp(4),dp(4));
            tab.setCompoundDrawables(null,icon(item.icon,selected?WorkbenchTheme.ACCENT:WorkbenchTheme.MUTED,18),null,null);tab.setCompoundDrawablePadding(dp(4));tab.setContentDescription(item.label);
            tab.setOnClickListener(v->callbacks.onNavigate(item.id));navigation.addView(tab,new LinearLayout.LayoutParams(0,navHeight(),1));
        }
        root.addView(navigation,new LinearLayout.LayoutParams(-1,navHeight()+dp(8)));
        fullscreen=new FrameLayout(activity);fullscreen.setBackgroundColor(activity.getColor(R.color.color_background));fullscreen.setVisibility(View.GONE);host.addView(fullscreen,new FrameLayout.LayoutParams(-1,-1));
        if(Build.VERSION.SDK_INT>=30){activity.getWindow().setDecorFitsSystemWindows(false);host.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());insetLeft=bars.left;insetTop=bars.top;insetRight=bars.right;insetBottom=bars.bottom;imeBottom=insets.getInsets(WindowInsets.Type.ime()).bottom;
            setKeyboardVisible(insets.isVisible(WindowInsets.Type.ime()));applyInsets();return insets;
        });} else {host.setFitsSystemWindows(true);host.getViewTreeObserver().addOnGlobalLayoutListener(()->{
            android.graphics.Rect visible=new android.graphics.Rect();host.getWindowVisibleDisplayFrame(visible);
            if(host.getRootView().getHeight()>0)setKeyboardVisible(host.getRootView().getHeight()-visible.bottom>dp(180));
        });}
    }
    public void setHeading(String value){heading.setText(value);}
    public void addHeadingAction(View action){headingRow.addView(action,headingRow.indexOfChild(settingsButton),new LinearLayout.LayoutParams(-2,-2));}
    public void setKeyboardVisible(boolean visible){keyboardVisible=visible;navigation.setVisibility(visible?View.GONE:View.VISIBLE);}
    public boolean isKeyboardVisible(){return keyboardVisible;}
    private void applyInsets(){root.setPadding(insetLeft,insetTop,insetRight,keyboardVisible?imeBottom:0);navigation.setPadding(dp(4),dp(4),dp(4),dp(4)+insetBottom);navigation.getLayoutParams().height=navHeight()+dp(8)+insetBottom;fullscreen.setPadding(insetLeft,insetTop,insetRight,keyboardVisible?imeBottom:insetBottom);}
    public boolean isFullscreen(){return expandedView!=null;}
    /** Reparents the actual editor; text, composing spans, selection and scroll remain the same objects. */
    public void setFullscreen(View editor,boolean expanded){
        if(expanded==isFullscreen())return;
        if(expanded){previousParent=(ViewGroup)editor.getParent();previousIndex=previousParent.indexOfChild(editor);previousParams=editor.getLayoutParams();previousParent.removeView(editor);expandedView=editor;fullscreen.addView(editor,new FrameLayout.LayoutParams(-1,-1));fullscreen.setVisibility(View.VISIBLE);root.setVisibility(View.GONE);}
        else {View actual=expandedView;fullscreen.removeView(actual);previousParent.addView(actual,previousIndex,previousParams);expandedView=null;fullscreen.setVisibility(View.GONE);root.setVisibility(View.VISIBLE);}
        editor.requestLayout();
    }
    private int navHeight() { return dp(68) + Math.round(dp(40)*Math.max(0f,activity.getResources().getConfiguration().fontScale-1f)); }
    public int dp(int value){return WorkbenchTheme.dp(activity,value);}
    public TextView text(String value,int size,int color){TextView view=new TextView(activity);view.setText(value);view.setTextSize(size);view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),color));return view;}
    public Button button(String value){Button view=new Button(activity);view.setText(value);view.setTextSize(13);WorkbenchTheme.button(view);return view;}
    public Drawable icon(String name,int color,int size){Drawable icon=WorkbenchTheme.icon(activity,name,color);icon.setBounds(0,0,dp(size),dp(size));return icon;}
}
