package ru.svoytemp.coach;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import java.util.function.IntConsumer;

/** A section changes only on a fresh pull that starts at the end of the current page. */
final class SectionScroll extends ScrollView {
    private final float dp;
    private final int slop;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private String[] labels;
    private IntConsumer navigate;
    private int index,direction;
    private float x,y,progress;
    private boolean previous,next,blocked,claimed;

    SectionScroll(Context context){
        super(context);
        dp=getResources().getDisplayMetrics().density;
        slop=ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(14*dp*Math.min(1.25f,getResources().getConfiguration().fontScale));
        paint.setTextAlign(Paint.Align.CENTER);
    }

    void sections(String[] names,int current,IntConsumer open){
        labels=names;
        index=current;
        navigate=open;
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int gutter=Math.max(0,(MeasureSpec.getSize(widthSpec)-Math.round(760*dp))/2);
        if(getPaddingLeft()!=gutter || getPaddingRight()!=gutter)
            setPadding(gutter,getPaddingTop(),gutter,getPaddingBottom());
        super.onMeasure(widthSpec,heightSpec);
    }

    private boolean keyboardVisible(){
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.view.WindowInsets insets=getRootWindowInsets();
            return insets!=null && insets.isVisible(android.view.WindowInsets.Type.ime());
        }
        android.graphics.Rect frame=new android.graphics.Rect();
        getWindowVisibleDisplayFrame(frame);
        return getRootView().getHeight()-frame.bottom>150*dp;
    }

    // Do not steal gestures from maps, lists, carousels or other nested scrollers,
    // even when they themselves happen to be at an edge.
    private boolean nestedGestureOwner(View view,float localX,float localY){
        if(view!=this && (view instanceof ScrollView || view instanceof HorizontalScrollView
            || view instanceof AbsListView || view instanceof WebView
            || view instanceof SummaryPager || view instanceof WidgetPreview
            || view.getClass().getName().contains("RecyclerView")
            || view.getClass().getName().contains("ViewPager"))) return true;
        if(!(view instanceof ViewGroup))return false;
        ViewGroup group=(ViewGroup)view;
        for(int i=group.getChildCount()-1;i>=0;i--){
            View child=group.getChildAt(i);
            if(child.getVisibility()!=View.VISIBLE)continue;
            float childX=localX+view.getScrollX()-child.getLeft()-child.getTranslationX();
            float childY=localY+view.getScrollY()-child.getTop()-child.getTranslationY();
            if(childX>=0 && childY>=0 && childX<child.getWidth() && childY<child.getHeight()
                && nestedGestureOwner(child,childX,childY))return true;
        }
        return false;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(navigate==null)return super.dispatchTouchEvent(event);
        int action=event.getActionMasked();
        float dy=y-event.getY(),dx=Math.abs(event.getX()-x);
        if(action==MotionEvent.ACTION_DOWN){
            direction=0;
            x=event.getX();
            y=event.getY();
            claimed=false;
            blocked=nestedGestureOwner(this,x,y);
            boolean typing=keyboardVisible();
            previous=!typing && !blocked && index>0 && !canScrollVertically(-1);
            next=!typing && !blocked && index+1<labels.length && !canScrollVertically(1);
        }else if(action==MotionEvent.ACTION_POINTER_DOWN){
            previous=next=false;
            blocked=true;
        }else if(action==MotionEvent.ACTION_MOVE && direction==0 && (previous||next)){
            if(Math.max(dx,Math.abs(dy))>slop){
                if(Math.abs(dy)<1.6f*dx || !(dy>0?next:previous)){
                    previous=next=false;
                }else if(Math.abs(dy)>=Math.max(4*slop,40*dp)){
                    direction=dy>0?1:-1;
                    claimed=true;
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                }
            }
        }
        if(!claimed)return super.dispatchTouchEvent(event);
        float threshold=Math.min(210*dp,Math.max(150*dp,getHeight()*.24f));
        progress=Math.max(0f,Math.min(1f,dy*direction/threshold));
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            boolean open=action==MotionEvent.ACTION_UP && !blocked && progress>=1
                && (next||previous) && Math.abs(dy)>1.6f*dx
                && !keyboardVisible() && !canScrollVertically(direction);
            int destination=index+direction;
            direction=0;
            claimed=false;
            if(open)navigate.accept(destination);
        }
        invalidate();
        return true;
    }

    @Override public void onDrawForeground(Canvas canvas){
        super.onDrawForeground(canvas);
        if(direction==0 || progress<=0 || !(next||previous))return;
        String label=progress>=1?"Отпустите: "+labels[index+direction]
            :(direction>0?"↑  ":"↓  ")+labels[index+direction];
        float cx=getWidth()*.5f,cy=getScrollY()+(direction>0?getHeight():0)-direction*(13+22*progress)*dp;
        float radius=20*dp,half=paint.measureText(label)*.5f+20*dp;
        int alpha=Math.round(255*Math.min(1,progress*2));
        paint.setColor(progress<1?0xff152b4e:BuildConfig.COACH_EDITION?0xff78f3cd:0xffff994b);
        paint.setAlpha(alpha);
        canvas.drawRoundRect(cx-half,cy-radius,cx+half,cy+radius,radius,radius,paint);
        paint.setColor(progress<1?0xffffffff:0xff102447);
        paint.setAlpha(alpha);
        canvas.drawText(label,cx,cy-(paint.ascent()+paint.descent())*.5f,paint);
    }
}
