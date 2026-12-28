package ru.svoytemp.coach;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.VelocityTracker;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.ViewFlipper;

/** Keep the same preview card when changing the size. Never launch real actions from the mock phone. */
final class WidgetPreview extends FrameLayout {
    private final TextView caption;
    private final String[] labels={"Тренировки",BuildConfig.COACH_EDITION?"Заявки":"Шаги","Чаты"};
    private final int slop,flingSpeed;
    private float downX,downY,start,position;
    private int target;
    private boolean dragging,ignoreGesture;
    private VelocityTracker speed;
    private ValueAnimator motion;
    private ViewFlipper pages;

    WidgetPreview(Context context, TextView caption){
        super(context);
        this.caption=caption;
        slop=ViewConfiguration.get(context).getScaledTouchSlop();
        flingSpeed=Math.round(450*getResources().getDisplayMetrics().density);
        setTag("horizontal-strip");
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    void bind(View sample){
        stopMotion();
        pages=sample.findViewById(R.id.tw_pages);
        // The preview owns the drag. Launcher animations would fight its translations.
        pages.setInAnimation(null);
        pages.setOutAnimation(null);
        pages.setDisplayedChild(selectedPage());
        drawPosition(target);
        for(int id:new int[]{R.id.tw_prev0,R.id.tw_prev1,R.id.tw_prev2})
            sample.findViewById(id).setOnClickListener(v->move(-1));
        for(int id:new int[]{R.id.tw_a,R.id.tw_b,R.id.tw_c,R.id.tw_next0,R.id.tw_next1,R.id.tw_next2})
            sample.findViewById(id).setOnClickListener(v->move(1));
        updateCaption();
    }

    int selectedPage(){return Math.floorMod(target,labels.length);}

    // The system pin sheet can have a different aspect ratio from the launcher grid.
    android.os.Bundle pinExtras(){
        android.os.Bundle extras=new android.os.Bundle();
        View card=pages.getCurrentView();
        if(card.getWidth()==0 || card.getHeight()==0)return extras;
        float scale=Math.min(1f,Math.min(900f/card.getWidth(),450f/card.getHeight()));
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(
                Math.round(card.getWidth()*scale),Math.round(card.getHeight()*scale),android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas=new android.graphics.Canvas(bitmap);
        canvas.scale(scale,scale);
        card.draw(canvas);
        android.widget.RemoteViews image=new android.widget.RemoteViews(getContext().getPackageName(),R.layout.widget_pin_preview);
        image.setImageViewBitmap(R.id.widget_pin_preview,bitmap);
        extras.putParcelable(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_PREVIEW,image);
        return extras;
    }

    private void stopMotion(){
        if(motion!=null)motion.cancel();
        motion=null;
    }

    // Continuous page coordinates keep the last-to-first transition one card wide.
    private void drawPosition(float value){
        position=value;
        int count=pages.getChildCount();
        for(int i=0;i<count;i++){
            float x=i-value;
            x-=count*Math.round(x/count);
            View child=pages.getChildAt(i);
            child.setTranslationX(x*pages.getWidth());
            child.setVisibility(Math.abs(x)<1f?VISIBLE:INVISIBLE);
        }
    }

    void move(int delta){
        if(pages==null)return;
        stopMotion();
        target+=delta;
        pages.setDisplayedChild(selectedPage());
        updateCaption();
        float distance=Math.abs(target-position);
        if(!isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled() || distance<.001f){
            drawPosition(target);
            return;
        }
        drawPosition(position);
        motion=ValueAnimator.ofFloat(position,target);
        motion.setInterpolator(UiMotion.EASE);
        motion.setDuration(125+Math.round(155*Math.min(1f,distance)));
        motion.addUpdateListener(a->drawPosition((float)a.getAnimatedValue()));
        motion.start();
    }

    private void updateCaption(){
        int page=selectedPage();
        caption.setText(labels[page]+" · "+(page+1)+"/"+labels.length);
    }

    private float cardWidth(){
        return Math.max(1f,pages.getWidth()*((View)pages.getParent()).getScaleX());
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e){
        return dragging || ignoreGesture;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(pages==null)return super.dispatchTouchEvent(e);
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            downX=e.getX();
            downY=e.getY();
            ignoreGesture=dragging=false;
            if(speed==null)speed=VelocityTracker.obtain();
            speed.clear();
        }
        if(speed!=null)speed.addMovement(e);
        if(action==MotionEvent.ACTION_POINTER_DOWN)ignoreGesture=true;
        float dx=e.getX()-downX,dy=e.getY()-downY;
        if(action==MotionEvent.ACTION_MOVE && !ignoreGesture){
            if(!dragging && Math.max(Math.abs(dx),Math.abs(dy))>slop){
                if(Math.abs(dx)>1.2f*Math.abs(dy)){
                    dragging=true;
                    if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
                    stopMotion();
                    start=position;
                }else ignoreGesture=true;
            }
            if(dragging && ValueAnimator.areAnimatorsEnabled())
                drawPosition(start-Math.max(-1f,Math.min(1f,dx/cardWidth())));
        }
        boolean handled=super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL){
            if(dragging){
                float velocity=0;
                if(speed!=null){
                    speed.computeCurrentVelocity(1000);
                    velocity=speed.getXVelocity();
                }
                boolean flick=Math.abs(velocity)>=flingSpeed && Math.abs(dx)>2*slop;
                boolean commit=action==MotionEvent.ACTION_UP && !ignoreGesture &&
                        (flick ? dx*velocity>0 : Math.abs(dx)>=cardWidth()*.22f);
                if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
                move(commit?(dx<0?1:-1):0);
            }
            dragging=ignoreGesture=false;
            releaseTracker();
        }
        return handled || dragging;
    }

    private void releaseTracker(){
        if(speed!=null)speed.recycle();
        speed=null;
    }

    @Override protected void onDetachedFromWindow(){
        stopMotion();
        releaseTracker();
        if(pages!=null)drawPosition(target);
        super.onDetachedFromWindow();
    }
}
