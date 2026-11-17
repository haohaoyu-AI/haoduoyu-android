package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Small native wrapping row for current review controls; no horizontal clipping at 320dp. */
public final class NativeReviewFlowLayout extends ViewGroup {
    private final int gap;
    public NativeReviewFlowLayout(Context context,int gap){super(context);this.gap=gap;}
    @Override protected void onMeasure(int w,int h){int width=MeasureSpec.getSize(w),limit=Math.max(0,width-getPaddingLeft()-getPaddingRight()),x=0,y=0,line=0;
        for(int i=0;i<getChildCount();i++){View child=getChildAt(i);if(child.getVisibility()==GONE)continue;measureChild(child,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST),h);
            if(x>0&&x+child.getMeasuredWidth()>limit){y+=line+gap;x=0;line=0;}x+=child.getMeasuredWidth()+gap;line=Math.max(line,child.getMeasuredHeight());}
        setMeasuredDimension(resolveSize(width,w),resolveSize(y+line+getPaddingTop()+getPaddingBottom(),h));}
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){int x=getPaddingLeft(),y=getPaddingTop(),line=0,limit=r-l-getPaddingRight();
        for(int i=0;i<getChildCount();i++){View child=getChildAt(i);if(child.getVisibility()==GONE)continue;if(x>getPaddingLeft()&&x+child.getMeasuredWidth()>limit){y+=line+gap;x=getPaddingLeft();line=0;}
            child.layout(x,y,x+child.getMeasuredWidth(),y+child.getMeasuredHeight());x+=child.getMeasuredWidth()+gap;line=Math.max(line,child.getMeasuredHeight());}}
    @Override protected LayoutParams generateDefaultLayoutParams(){return new LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT);}
}
