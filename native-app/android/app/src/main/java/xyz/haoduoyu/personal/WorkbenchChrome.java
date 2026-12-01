package xyz.haoduoyu.personal;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.android.material.bottomsheet.BottomSheetDialog;

final class WorkbenchChrome {
    private WorkbenchChrome() {}
    static int dp(Context c,int n) {return WorkbenchTheme.dp(c,n);}
    static void iconButton(Button button,String name,String description,int color) {
        button.setText("");
        button.setPadding(0,0,0,0);
        button.setContentDescription(description);
        Drawable icon=WorkbenchTheme.icon(button.getContext(),name,color);
        LayerDrawable centered=new LayerDrawable(new Drawable[]{icon});
        int size=dp(button.getContext(),24);
        centered.setLayerSize(0,size,size);
        centered.setLayerGravity(0,Gravity.CENTER);
        button.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x20888888),centered,null));
    }
    static Drawable navIcon(Context c,String name,boolean selected) {
        Drawable icon=WorkbenchTheme.icon(c,name,selected?WorkbenchTheme.ACCENT:WorkbenchTheme.MUTED);
        LayerDrawable result=new LayerDrawable(new Drawable[]{WorkbenchTheme.surface(c,selected?WorkbenchTheme.ACCENT_MUTED:Color.TRANSPARENT,20,false),icon});
        result.setLayerSize(1,dp(c,22),dp(c,22)); result.setLayerGravity(1,Gravity.CENTER);
        result.setBounds(0,0,dp(c,48),dp(c,30));
        return result;
    }
    static Drawable tab(Context c,boolean selected) {
        GradientDrawable line=WorkbenchTheme.surface(c,selected?WorkbenchTheme.ACCENT:Color.TRANSPARENT,2,false);
        LayerDrawable layers=new LayerDrawable(new Drawable[]{line});
        layers.setLayerSize(0,dp(c,32),dp(c,3));
        layers.setLayerGravity(0,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        return layers;
    }
    static Drawable capsule(Context context) {
        return new android.graphics.drawable.InsetDrawable(WorkbenchTheme.surface(context,WorkbenchTheme.SURFACE,20,true),0,dp(context,8),0,dp(context,8));
    }
    static void primary(Button b) {
        Context c=b.getContext(); WorkbenchTheme.button(b);
        b.setTextColor(c.getColor(R.color.color_on_primary));
        b.setBackground(WorkbenchTheme.surface(c,WorkbenchTheme.ACCENT,24,false));
    }
    static LinearLayout panel(Activity a,String title) {
        LinearLayout panel=new LinearLayout(a);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(a,24),dp(a,8),dp(a,24),dp(a,24));
        View handle=new View(a);handle.setBackground(WorkbenchTheme.surface(a,WorkbenchTheme.MUTED,4,false));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(a,36),dp(a,4));
        lp.gravity=Gravity.CENTER_HORIZONTAL;lp.bottomMargin=dp(a,16);panel.addView(handle,lp);
        TextView heading=new TextView(a);heading.setText(title);heading.setTextSize(22);heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        heading.setTextColor(a.getColor(R.color.color_text));heading.setPadding(0,0,0,dp(a,16));
        if(android.os.Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        panel.addView(heading);return panel;
    }
    static BottomSheetDialog sheet(Activity a,LinearLayout content,String title) {
        BottomSheetDialog dialog=new BottomSheetDialog(a);
        ScrollView scroller=new ScrollView(a);scroller.addView(content);
        dialog.setContentView(scroller); dialog.setTitle(title);
        android.widget.FrameLayout sheet=dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if(sheet!=null){
            GradientDrawable face=WorkbenchTheme.surface(a,WorkbenchTheme.SURFACE,24,false);
            float radius=dp(a,24);face.setCornerRadii(new float[]{radius,radius,radius,radius,0,0,0,0});
            sheet.setBackground(face);
        }
        dialog.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        return dialog;
    }
}
