package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import java.util.List;
import xyz.haoduoyu.personal.R;
import xyz.haoduoyu.personal.WorkbenchTheme;

/** Horizontal axis is reading progress, vertical axis is the proportion of readers remaining. */
final class RetentionCurve extends View {
    private final List<ReportDetails.Share> points;
    private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    RetentionCurve(Context context,List<ReportDetails.Share> points){
        super(context);this.points=points;setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        int pad=WorkbenchTheme.dp(getContext(),8);float w=getWidth()-2f*pad,h=getHeight()-2f*pad;
        if(w<=0||h<=0)return;
        pen.setStrokeWidth(WorkbenchTheme.dp(getContext(),1));pen.setColor(getContext().getColor(R.color.color_outline));
        for(int i=0;i<=2;i++){float y=pad+i*h/2;canvas.drawLine(pad,y,pad+w,y,pen);}
        path.reset();boolean first=true;pen.setColor(getContext().getColor(R.color.color_text));
        for(ReportDetails.Share p:points){float x=pad+(float)p.at*w/100,y=pad+h-(float)p.value*h/100;
            if(first){path.moveTo(x,y);first=false;}else path.lineTo(x,y);
            pen.setStyle(Paint.Style.FILL);canvas.drawCircle(x,y,WorkbenchTheme.dp(getContext(),2),pen);}
        pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(WorkbenchTheme.dp(getContext(),2));canvas.drawPath(path,pen);pen.setStyle(Paint.Style.FILL);
    }
}
