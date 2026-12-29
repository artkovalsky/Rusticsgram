package io.rustics.gram;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;

/** Optional one-shot illustration. Never holds up the transition to the actual screen. */
final class CourierView extends View {
    static final String SETTING="appearance.courier";
    static final long DURATION=960;
    // The paths below use the original illustration's coordinate space.
    private static final int SIDE=1254;
    private static final int INK=0xff1a1115;
    private Drawable art;
    private final Path path=new Path();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader iris=new LinearGradient(487,376,499,404,
            new int[]{0xff111624,0xff06424d,0xff0a9b9e,0xff70ecda},
            new float[]{0,.42f,.78f,1},Shader.TileMode.CLAMP);
    private final Runnable motion=()->{if(MotionSettings.blocked()){finish();invalidate();}};
    private final int size;
    private long started;
    private boolean played,playing;

    CourierView(Context context){
        super(context);
        size=Math.round(184*getResources().getDisplayMetrics().density);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int height=size;
        if(MeasureSpec.getMode(heightSpec)==MeasureSpec.AT_MOST)
            height=Math.min(height,MeasureSpec.getSize(heightSpec)*2/5);
        setMeasuredDimension(resolveSize(size,widthSpec),resolveSize(height,heightSpec));
    }

    void replay(){
        if(!isShown() || getWindowVisibility()!=VISIBLE)return;
        played=playing=true;
        started=SystemClock.uptimeMillis();
        MotionSettings.watch(getContext(),motion);
        if(MotionSettings.blocked())finish();
        invalidate();
    }

    private void finish(){
        if(!playing)return;
        playing=false;
        MotionSettings.unwatch(motion);
    }

    @Override protected void onDetachedFromWindow(){
        finish();
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        if(visibility!=VISIBLE)finish();
    }

    @Override protected void onVisibilityChanged(View changed,int visibility){
        super.onVisibilityChanged(changed,visibility);
        if(visibility!=VISIBLE)finish();
    }

    @Override protected void onDraw(Canvas canvas){
        if(!played)replay();
        long elapsed=SystemClock.uptimeMillis()-started;
        if(elapsed>=DURATION || !isShown())finish();
        drawFrame(canvas,playing?elapsed:DURATION);
        if(playing)postInvalidateOnAnimation();
    }

    void drawFrame(Canvas canvas,long ms){
        // A ready chat can replace the splash before it ever needs a frame.
        if(art==null){
            art=getContext().getDrawable(R.drawable.courier);
            art.setBounds(0,0,SIDE,SIDE);
        }
        float side=Math.min(getWidth(),getHeight());
        canvas.save();
        canvas.translate((getWidth()-side)/2,(getHeight()-side)/2);
        canvas.scale(side/SIDE,side/SIDE);
        art.draw(canvas);
        if(ms<DURATION){
            float open=1-ease((ms-100)/180f);
            if(open>0)eye(canvas,open);
            float lift=ease((ms-80)/300f)*(1-ease((ms-580)/340f));
            if(lift>0)letter(canvas,lift);
        }
        canvas.restore();
    }

    private static float ease(float t){
        t=Math.min(1,Math.max(0,t));
        return t*t*(3-2*t);
    }

    private void fill(Canvas c,int color){
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        c.drawPath(path,paint);
    }

    private void stroke(Canvas c,int color,float width){
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        c.drawPath(path,paint);
    }

    private void eye(Canvas c,float open){
        // The iris stays round as the upper eyelid descends over it.
        path.rewind();
        path.moveTo(456,386);
        path.quadTo(486,377,510,379);
        path.lineTo(524,394);
        path.quadTo(496,393,467,416);
        path.lineTo(456,404);
        path.close();
        fill(c,0xfffac9a9);
        path.rewind();
        path.moveTo(462,400-5*open);
        path.cubicTo(475,388-15*open,500,381-14*open,520,391);
        path.cubicTo(500,387+16*open,481,393+20*open,462,400-5*open);
        fill(c,0xfffff8ee);
        c.save();
        c.clipPath(path);
        c.translate(-2,0);
        paint.setColor(0xff101825);
        c.drawCircle(494,392,17,paint);
        paint.setShader(iris);
        c.drawCircle(494,392,15,paint);
        paint.setShader(null);
        c.rotate(-21,494,392);
        paint.setColor(0xff0d1220);
        c.drawOval(490,385,498,398,paint);
        paint.setColor(0xffffffff);
        c.drawCircle(481,389,5,paint);
        paint.setColor(0xff86f7e4);
        c.drawOval(493,399,501,403,paint);
        c.restore();
        path.rewind();
        path.moveTo(519,391);
        path.cubicTo(504,380-14*open,481,381-15*open,464,395-11*open);
        path.lineTo(456,391-13*open);
        path.lineTo(461,398-10*open);
        path.lineTo(453,397-10*open);
        path.lineTo(466,405-6*open);
        path.cubicTo(480,390-16*open,504,387-15*open,519,391);
        fill(c,INK);
    }

    private void letter(Canvas c,float lift){
        // Flip the flap around its sloped hinge, revealing the inside of the envelope.
        path.rewind();
        path.moveTo(186,391);
        path.lineTo(395,354);
        path.lineTo(394,364);
        path.lineTo(312,449);
        path.lineTo(295,449);
        path.lineTo(188,397);
        path.close();
        fill(c,0xffffeddc);
        path.rewind();
        path.moveTo(189,393);
        path.lineTo(304,442);
        path.lineTo(394,357);
        stroke(c,0xffccb9b5,3);
        float tilt=(float)Math.cos(Math.PI*lift);
        path.rewind();
        path.moveTo(186,391);
        path.lineTo(395,354);
        path.lineTo(291+13*tilt,373+69*tilt);
        path.close();
        fill(c,tilt<0?0xffa4cafa:0xff5285cf);
        stroke(c,0xff1b283f,5);
        if(tilt<0){
            float rise=-tilt;
            c.save();
            c.translate(239-12*rise,361-116*rise);
            c.scale(rise,rise);
            path.rewind();
            path.moveTo(0,42);
            path.cubicTo(-78,-2,-25,-51,0,-18);
            path.cubicTo(20,-60,81,-19,0,42);
            fill(c,0xffff6944);
            stroke(c,0xfffff4d5,6);
            c.restore();
        }
    }
}
