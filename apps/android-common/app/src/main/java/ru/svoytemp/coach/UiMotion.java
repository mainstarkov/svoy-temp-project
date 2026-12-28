package ru.svoytemp.coach;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.StateListAnimator;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.PathInterpolator;
import android.view.animation.ScaleAnimation;
import android.view.animation.TranslateAnimation;

final class UiMotion {
    private UiMotion() {}
    static final PathInterpolator EASE = new PathInterpolator(.22f,0f,.19f,1f);
    private static final PathInterpolator PRESS = new PathInterpolator(.2f,0,.12f,1);

    static void press(View view,float factor) {
        StateListAnimator states = new StateListAnimator();
        for(boolean pressed:new boolean[]{true,false}){
            float scale=pressed ? factor : 1f;
            ObjectAnimator feedback=ObjectAnimator.ofPropertyValuesHolder(view,
                PropertyValuesHolder.ofFloat("scaleX",scale),
                PropertyValuesHolder.ofFloat("scaleY",scale));
            feedback.setDuration(pressed?95:255);
            feedback.setInterpolator(pressed?PRESS:EASE);
            states.addState(pressed?new int[]{android.R.attr.state_enabled,android.R.attr.state_pressed}:new int[]{},feedback);
        }
        view.setStateListAnimator(states);
    }

    // These affect drawing only. Layout, focus and touch targets stay at their final bounds.
    static void enter(View view,float dx,float dy,int duration){
        if(!ValueAnimator.areAnimatorsEnabled())return;
        AnimationSet set=new AnimationSet(true);
        set.addAnimation(new AlphaAnimation(.68f,1f));
        set.addAnimation(new TranslateAnimation(dx,0,dy,0));
        set.setInterpolator(EASE);
        set.setDuration(duration);
        view.startAnimation(set);
    }

    static void accent(View view,int delay){
        if(!ValueAnimator.areAnimatorsEnabled())return;
        ScaleAnimation scale=new ScaleAnimation(.87f,1,.87f,1,Animation.RELATIVE_TO_SELF,.5f,Animation.RELATIVE_TO_SELF,.5f);
        scale.setDuration(230);
        scale.setStartOffset(delay);
        scale.setInterpolator(EASE);
        view.startAnimation(scale);
    }

    static void tint(GradientDrawable surface,int color){
        int from=surface.getColor()==null ? color : surface.getColor().getDefaultColor();
        if(from==color || !ValueAnimator.areAnimatorsEnabled()){surface.setColor(color);return;}
        ValueAnimator change=ValueAnimator.ofArgb(from,color);
        change.setDuration(190);
        change.setInterpolator(EASE);
        change.addUpdateListener(a->surface.setColor((int)a.getAnimatedValue()));
        change.start();
    }

    static final class Disclosure implements Runnable {
        private final ViewGroup parent;
        private final View content,arrow;
        private boolean open;
        private ValueAnimator motion;

        Disclosure(ViewGroup parent,View content,View arrow){
            this.parent=parent;
            this.content=content;
            this.arrow=arrow;
        }

        @Override public void run(){
            open=!open;
            arrow.setContentDescription(open?"Свернуть":"Развернуть");
            arrow.animate().cancel();
            if(motion!=null)motion.cancel();
            if(!ValueAnimator.areAnimatorsEnabled() || !parent.isLaidOut()){
                arrow.setRotation(open?90:-90);
                finish();
                return;
            }
            int width=parent.getWidth()-parent.getPaddingLeft()-parent.getPaddingRight();
            int start=content.getVisibility()==View.VISIBLE?content.getHeight():0;
            content.setVisibility(View.VISIBLE);
            content.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
            int height=Math.max(1,content.getMeasuredHeight());
            int duration=open?290:230;
            arrow.animate().rotation(open?90:-90).setDuration(duration).setInterpolator(EASE).start();
            motion=ValueAnimator.ofInt(start,open?height:0);
            motion.setDuration(duration);
            motion.setInterpolator(EASE);
            motion.addUpdateListener(a->{
                int h=(int)a.getAnimatedValue();
                content.getLayoutParams().height=h;
                content.setAlpha(Math.min(1f,1.3f*h/height));
                content.requestLayout();
            });
            motion.addListener(new AnimatorListenerAdapter(){
                @Override public void onAnimationCancel(Animator animation){motion=null;}
                @Override public void onAnimationEnd(Animator animation){if(motion==animation)finish();}
            });
            motion.start();
        }

        private void finish(){
            motion=null;
            content.getLayoutParams().height=ViewGroup.LayoutParams.WRAP_CONTENT;
            content.setAlpha(1);
            content.setVisibility(open?View.VISIBLE:View.GONE);
            content.requestLayout();
            if(open)content.post(()->{
                if(open && motion==null && content.isAttachedToWindow())
                    content.requestRectangleOnScreen(new Rect(0,0,content.getWidth(),content.getHeight()),false);
            });
        }
    }
}
