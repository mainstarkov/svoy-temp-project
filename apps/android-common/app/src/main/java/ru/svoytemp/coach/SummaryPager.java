package ru.svoytemp.coach;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Both dashboards use the same fixed-height pager. INVISIBLE pages still participate in measurement. */
final class SummaryPager extends FrameLayout {
    private final int slop, threshold, active, muted;
    private final MotionStrip tabs;
    private final int pageGap;
    private final FrameLayout actions;
    private int current, neighbor = -1, pending = -1;
    private boolean touching, dragging, tapAllowed;
    private float startX, startY, offset;
    private ValueAnimator settle;
    private final Runnable advance = this::advancePage;
    private void advancePage() {
        if (isShown() && hasWindowFocus() && !touching && !isPressed() && !hasFocus()
                && !isAccessibilityFocused() && (actions == null || !actions.getChildAt(current).isPressed()))
            jump((current+1)%getChildCount());
        else schedule();
    }

    SummaryPager(Context context, MotionStrip tabs, FrameLayout actions, int active, int muted) {
        super(context);
        this.tabs = tabs;
        this.actions = actions;
        this.active = active;
        this.muted = muted;
        pageGap = actions == null ? Math.round(20*getResources().getDisplayMetrics().density) : 0;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        threshold = Math.round(44*getResources().getDisplayMetrics().density);
        setTag("horizontal-strip");
    }

    void bind() {
        for (int i=0; i<getChildCount(); i++) {
            int index=i;
            tabs.getChildAt(i).setOnClickListener(v -> jump(index));
        }
        if (actions != null) setOnClickListener(v -> actions.getChildAt(current).performClick());
        select(0);
    }

    private void schedule() {
        removeCallbacks(advance);
        // Only rotate promotional pages. The statistics tab stays where the user left it.
        if (actions==null || !isAttachedToWindow() || touching || settle != null || !ValueAnimator.areAnimatorsEnabled() || getChildCount()<2) return;
        android.view.accessibility.AccessibilityManager access =
            getContext().getSystemService(android.view.accessibility.AccessibilityManager.class);
        if (access == null || !access.isTouchExplorationEnabled()) postDelayed(advance,6500);
    }

    private void select(int index) {
        current=index;
        neighbor=-1;
        offset=0;
        for (int i=0; i<getChildCount(); i++) {
            int visibility=i==index ? VISIBLE : INVISIBLE;
            View page=getChildAt(i);
            page.setTranslationX(0);
            page.setAlpha(1);
            page.setScaleX(1);page.setScaleY(1);
            page.setVisibility(visibility);
            if (actions != null) {
                actions.getChildAt(i).setVisibility(visibility);
                actions.getChildAt(i).setAlpha(1);
            }
            TextView tab=(TextView)tabs.getChildAt(i);
            tab.setSelected(i==index);
            tab.setTextColor(i==index ? active : muted);
        }
        tabs.follow(index,index,1f);
        schedule();
    }

    private int stride() { return getWidth()+pageGap; }

    private void move(float x, int next, int direction) {
        offset=x;
        if (neighbor>=0 && neighbor!=next) getChildAt(neighbor).setVisibility(INVISIBLE);
        neighbor=next;
        float progress=Math.min(1f,Math.abs(x)/Math.max(1,stride()));
        View incoming=getChildAt(next);
        incoming.setTranslationX(x+direction*stride());
        incoming.setVisibility(VISIBLE);
        incoming.setAlpha(.76f+.24f*progress);
        getChildAt(current).setTranslationX(x);
        getChildAt(current).setAlpha(1f-.24f*progress);
        tabs.follow(current,next,progress);
        if (actions!=null) {
            // Keep one live action at a time, even if a swipe is interrupted.
            for (int i=0; i<actions.getChildCount(); i++) {
                View action=actions.getChildAt(i);
                action.setVisibility(i==(progress<.5f?current:next)?VISIBLE:INVISIBLE);
                action.setAlpha(.65f+.7f*Math.abs(progress-.5f));
            }
        }
    }

    private void finish(int next, int direction, boolean commit) {
        int target=commit ? next : current;
        if (next==current || getWidth()==0 || !ValueAnimator.areAnimatorsEnabled()) {
            select(target);
            return;
        }
        removeCallbacks(advance);
        float end=commit ? -direction*stride() : 0;
        settle=ValueAnimator.ofFloat(offset,end);
        settle.setDuration(105+Math.round(175*Math.abs(end-offset)/stride()));
        settle.setInterpolator(UiMotion.EASE);
        settle.addUpdateListener(a -> move((float)a.getAnimatedValue(),next,direction));
        settle.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                settle=null;
                select(target);
                int request=pending;
                pending=-1;
                if (request>=0 && request!=current) jump(request);
            }
        });
        settle.start();
    }

    private void jump(int index) {
        if (settle!=null || dragging) { pending=index; return; }
        int delta=Math.floorMod(index-current,getChildCount());
        int direction=getChildCount()==2 ? Integer.signum(index-current) : delta>getChildCount()/2 ? -1 : 1;
        finish(index,direction,true);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if (action==MotionEvent.ACTION_DOWN) {
            touching=true;
            removeCallbacks(advance);
            startX=event.getX();
            startY=event.getY();
            dragging=false;
            tapAllowed=settle==null;
        }
        boolean handled=super.dispatchTouchEvent(event);
        if (action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            touching=false;
            schedule();
        }
        return handled;
    }

    private boolean horizontal(MotionEvent event) {
        float dx=Math.abs(event.getX()-startX);
        return dx>slop && dx>1.3f*Math.abs(event.getY()-startY);
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return settle!=null || (event.getActionMasked()==MotionEvent.ACTION_MOVE && horizontal(event));
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (settle!=null) return true;
        int action=event.getActionMasked();
        float dx=Math.max(-getWidth(),Math.min(getWidth(),event.getX()-startX));
        if (action==MotionEvent.ACTION_MOVE && (dragging || horizontal(event))) {
            dragging=true;
            getParent().requestDisallowInterceptTouchEvent(true);
            int direction=dx<0?1:-1;
            move(dx,Math.floorMod(current+direction,getChildCount()),direction);
        }
        if (action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            getParent().requestDisallowInterceptTouchEvent(false);
            if (dragging) {
                dragging=false;
                boolean commit=action==MotionEvent.ACTION_UP && Math.abs(offset)>=Math.min(threshold,getWidth()*.16f);
                finish(neighbor,offset<0?1:-1,commit);
            } else if (tapAllowed && action==MotionEvent.ACTION_UP && Math.abs(dx)<slop && Math.abs(event.getY()-startY)<slop) {
                performClick();
            }
        }
        return true;
    }
    @Override public boolean performClick() {
        return settle==null && super.performClick();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        schedule();
    }
    @Override protected void onDetachedFromWindow() {
        pending=-1;
        if (settle!=null) settle.end();
        dragging=touching=false;
        select(current);
        removeCallbacks(advance);
        super.onDetachedFromWindow();
    }
}
