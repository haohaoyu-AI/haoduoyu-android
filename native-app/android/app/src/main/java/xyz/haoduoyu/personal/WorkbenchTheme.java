package xyz.haoduoyu.personal;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;

/** Native theme originally reconstructed from b242/3.0.1 CSS; historical 3.0.2 page appearance remains unverified. */
public final class WorkbenchTheme {
    public static final int BACKGROUND=0xffeee7e2, INK=0xff24323f, MUTED=0xff62646b;
    public static final int ACCENT=0xffa44e38, ACCENT_MUTED=0xfff7e2d7, SURFACE=0xe8fffcfa;
    private WorkbenchTheme(){}
    public static int dp(Context context,int value){return Math.round(value*context.getResources().getDisplayMetrics().density);}
    public static GradientDrawable surface(Context context,int color,int radius,boolean border){
        GradientDrawable value=new GradientDrawable();value.setColor(color);value.setCornerRadius(dp(context,radius));
        if(border)value.setStroke(dp(context,1),0xd9ffffff);return value;
    }
    public static GradientDrawable input(Context context,int color){GradientDrawable value=surface(context,color,12,false);value.setStroke(dp(context,1),0x3d786256);return value;}
    public static void button(Button view){
        Context context=view.getContext();view.setAllCaps(false);view.setTextColor(INK);view.setStateListAnimator(null);
        view.setMinWidth(0);view.setMinimumWidth(0);view.setMinHeight(dp(context,44));view.setMinimumHeight(dp(context,44));
        view.setPadding(dp(context,10),dp(context,6),dp(context,10),dp(context,6));
        StateListDrawable states=new StateListDrawable();states.addState(new int[]{android.R.attr.state_selected},surface(context,ACCENT_MUTED,14,false));states.addState(new int[]{},surface(context,0x00ffffff,14,false));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25a44e38),states,null));
    }
    public static Drawable backdrop(){return new Drawable(){
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private Shader ellipse(float x,float y,float rx,float ry,int color){RadialGradient gradient=new RadialGradient(0,0,1,new int[]{color,color&0x00ffffff},null,Shader.TileMode.CLAMP);Matrix matrix=new Matrix();matrix.setScale(rx,ry);matrix.postTranslate(x,y);gradient.setLocalMatrix(matrix);return gradient;}
        @Override public void draw(Canvas canvas){Rect b=getBounds();float w=b.width(),h=b.height();if(w<=0||h<=0)return;canvas.save();canvas.translate(b.left,b.top);
            float half=(w*.76604444f+h*.64278761f)/2;
            paint.setShader(new LinearGradient(w/2-half*.76604444f,h/2-half*.64278761f,w/2+half*.76604444f,h/2+half*.64278761f,new int[]{0xffefc5af,0xffe5e3e2,0xffd8dfe0},new float[]{0,.68f,1},Shader.TileMode.CLAMP));canvas.drawRect(0,0,w,h,paint);
            // CSS backgrounds are painted back to front, then the mobile shell overlays them.
            paint.setShader(ellipse(w*.08f,h,w*.79f,h*.79f,0x6be4988b));canvas.drawRect(0,0,w,h,paint);
            paint.setShader(ellipse(w,0,w*.806f,h*.806f,0x8ca6b8bb));canvas.drawRect(0,0,w,h,paint);
            paint.setShader(ellipse(0,0,w*.792f,h*.792f,0xd6f29e73));canvas.drawRect(0,0,w,h,paint);paint.setShader(null);
            paint.setColor(0x54f9f7f5);canvas.drawRect(0,0,w,h,paint);paint.setColor(0xffffffff);canvas.restore();
        }
        @Override public void setAlpha(int alpha){}@Override public void setColorFilter(ColorFilter filter){}@Override public int getOpacity(){return PixelFormat.OPAQUE;}
    };}
    public static Drawable todoDivider(Context context){return new Drawable(){final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);@Override public void draw(Canvas c){Rect b=getBounds();paint.setColor(0x216b5649);paint.setStrokeWidth(dp(context,1));c.drawLine(b.left+dp(context,32),b.bottom-.5f,b.right-dp(context,32),b.bottom-.5f,paint);}@Override public void setAlpha(int alpha){}@Override public void setColorFilter(ColorFilter filter){}@Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}};}
    public static Drawable checkbox(Context context,boolean complete){return new Drawable(){final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);@Override public void draw(Canvas c){Rect b=getBounds();float x=b.exactCenterX(),y=b.exactCenterY(),r=dp(context,11);paint.setStyle(Paint.Style.FILL);paint.setColor(complete?ACCENT:0xdbffffff);c.drawCircle(x,y,r,paint);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(context.getResources().getDisplayMetrics().density*1.5f);paint.setColor(complete?ACCENT:0xffaa9486);c.drawCircle(x,y,r-.75f,paint);if(complete){paint.setColor(0xffffffff);paint.setStrokeWidth(dp(context,2));paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);Path path=new Path();path.moveTo(x-dp(context,5),y);path.lineTo(x-dp(context,1),y+dp(context,4));path.lineTo(x+dp(context,6),y-dp(context,4));c.drawPath(path,paint);}}@Override public void setAlpha(int alpha){}@Override public void setColorFilter(ColorFilter filter){}@Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}};}
    public static Drawable icon(Context context,String name,int color){return new Icon(name,color,dp(context,"chevron".equals(name)?12:22));}
    private static final class Icon extends Drawable{
        final String name;final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final int size;
        Icon(String name,int color,int size){this.name=name;this.size=size;paint.setColor(color);paint.setStrokeWidth(1.7f);paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);setBounds(0,0,size,size);}
        @Override public int getIntrinsicWidth(){return size;}@Override public int getIntrinsicHeight(){return size;}
        @Override public void draw(Canvas c){Rect b=getBounds();c.save();c.translate(b.left,b.top);c.scale(b.width()/24f,b.height()/24f);
            if("todo".equals(name)){c.drawRoundRect(4,3,20,21,3,3,paint);c.drawLine(7,11,10,14,paint);c.drawLine(10,14,17,7,paint);}
            else if("notes".equals(name)){Path p=new Path();p.moveTo(4,20);p.lineTo(5,14);p.lineTo(16,3);p.cubicTo(19,0,24,5,21,8);p.lineTo(10,19);p.close();c.drawPath(p,paint);c.drawLine(15,4,20,9,paint);}
            else if("ideas".equals(name)){Path bulb=new Path();bulb.moveTo(9,17);bulb.cubicTo(9,14,5,13,5,9);bulb.cubicTo(5,0,19,0,19,9);bulb.cubicTo(19,13,15,14,15,17);bulb.close();c.drawPath(bulb,paint);c.drawLine(10,20,14,20,paint);}
            else if("memo".equals(name)||"media".equals(name)||"reports".equals(name)){c.drawRoundRect(5,2,19,22,2,2,paint);c.drawLine(9,7,15,7,paint);c.drawLine(9,11,15,11,paint);c.drawLine(9,15,15,15,paint);c.drawLine(9,18,12,18,paint);}
            else if("reminders".equals(name)){c.drawRoundRect(3,5,21,21,2,2,paint);c.drawLine(7,2,7,8,paint);c.drawLine(17,2,17,8,paint);c.drawLine(3,11,21,11,paint);c.drawLine(7,15,10,15,paint);c.drawLine(14,15,17,15,paint);}
            else if("settings".equals(name)){Path p=new Path();for(int i=0;i<24;i++){double angle=(i*15-90)*Math.PI/180;float radius=i%3==1?9f:10.5f;float x=12+(float)Math.cos(angle)*radius,y=12+(float)Math.sin(angle)*radius;if(i==0)p.moveTo(x,y);else p.lineTo(x,y);}p.close();c.drawPath(p,paint);c.drawCircle(12,12,4,paint);}
            else if("chevron".equals(name)){c.drawLine(5,9,12,16,paint);c.drawLine(12,16,19,9,paint);}
            else if("review".equals(name)){c.drawLine(4,3,4,21,paint);c.drawLine(4,21,21,21,paint);c.drawLine(9,17,9,11,paint);c.drawLine(14,17,14,7,paint);c.drawLine(19,17,19,4,paint);}
            c.restore();
        }
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}@Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}@Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
