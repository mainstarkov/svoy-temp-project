package ru.svoytemp.coach;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Visual guide only: the camera decoder still examines the actual preview. */
final class VisitScanOverlay extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private ValueAnimator motion;
    private float progress=.5f;

    VisitScanOverlay(Context context){
        super(context);
        dp=getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(!ValueAnimator.areAnimatorsEnabled())return;
        motion=ValueAnimator.ofFloat(0f,1f);
        motion.setDuration(1800);
        motion.setRepeatCount(ValueAnimator.INFINITE);
        motion.setRepeatMode(ValueAnimator.REVERSE);
        motion.addUpdateListener(anim->{progress=(float)anim.getAnimatedValue();invalidate();});
        motion.start();
    }

    @Override protected void onDetachedFromWindow(){
        if(motion!=null){motion.cancel();motion=null;}
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        float size=Math.min(Math.min(getWidth()*.72f,getHeight()*.72f),280*dp);
        float left=(getWidth()-size)/2,top=(getHeight()-size)/2;
        RectF frame=new RectF(left,top,left+size,top+size);
        paint.setColor(0x8807162d);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawRect(0,0,getWidth(),top,paint);
        canvas.drawRect(0,top+size,getWidth(),getHeight(),paint);
        canvas.drawRect(0,top,left,top+size,paint);
        canvas.drawRect(left+size,top,getWidth(),top+size,paint);
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3*dp);
        canvas.drawRoundRect(frame,20*dp,20*dp,paint);
        paint.setColor(0xffff994b);
        paint.setStrokeWidth(2*dp);
        float lineY=top+16*dp+progress*Math.max(0,size-32*dp);
        canvas.drawLine(left+16*dp,lineY,left+size-16*dp,lineY,paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
