package ru.svoytemp.coach;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

/** Draw the selection behind the controls without remeasuring text or changing hit areas. */
final class MotionStrip extends LinearLayout {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float radius;
    private int source, destination;
    private float progress = 1f;

    // The Activity rebuilds the dock for every page. Only keep geometry, never detached views.
    static final class DockPosition {
        final float[] icons = new float[5];
        int width, selected;
        float start, end;
    }
    private DockPosition previous, position;
    private int[] tints;
    private int[] drawnColors;
    private ValueAnimator animator;

    MotionStrip(Context context, int color, int cornerRadius) {
        super(context);
        setWillNotDraw(false);
        setClipChildren(false);
        setBaselineAligned(false);
        fill.setColor(color);
        radius = cornerRadius;
    }

    void follow(int from, int to, float fraction) {
        source = from;
        destination = to;
        progress = fraction;
        invalidate();
    }

    DockPosition dock(int selected, int[] colors, DockPosition origin) {
        destination = selected;
        previous = origin;
        tints = colors;
        drawnColors = colors.clone();
        drawnColors[selected] = 0xff101e41;
        position = new DockPosition();
        position.selected = selected;
        return position;
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed,l,t,r,b);
        if (position == null || getWidth() == 0) return;
        if (position.width == 0 && previous != null && previous.width == getWidth()
                && (previous.selected != destination || previous.start != getChildAt(destination).getLeft())
                && ValueAnimator.areAnimatorsEnabled()) {
            progress = 0;
            animator = ValueAnimator.ofFloat(0,1);
            animator.setDuration(270);
            animator.setInterpolator(UiMotion.EASE);
            animator.addUpdateListener(a -> {
                progress = (float)a.getAnimatedValue();
                placeDock();
            });
            animator.start();
        }
        position.width = getWidth();
        placeDock();
    }

    private float blend(float a, float b) { return a + (b-a)*progress; }

    private static int blendTint(int a,int b,float f){
        return android.graphics.Color.rgb(
            Math.round(((a>>16)&255)*(1-f)+((b>>16)&255)*f),
            Math.round(((a>>8)&255)*(1-f)+((b>>8)&255)*f),
            Math.round((a&255)*(1-f)+(b&255)*f));
    }

    private void placeDock() {
        View target = getChildAt(destination);
        position.start = progress == 1 ? target.getLeft() : blend(previous.start, target.getLeft());
        position.end = progress == 1 ? target.getRight() : blend(previous.end, target.getRight());
        for (int i=0; i<getChildCount(); i++) {
            LinearLayout item = (LinearLayout)getChildAt(i);
            ImageView image = (ImageView)item.getChildAt(0);
            float center = item.getLeft()+image.getLeft()+image.getWidth()*.5f;
            float x = progress == 1 ? center : blend(previous.icons[i],center);
            position.icons[i] = x;
            image.setTranslationX(x-center);
            // Fade across the pill edge instead of flipping tint at its midpoint.
            float edge=Math.min(x-position.start,position.end-x);
            float coverage=Math.max(0,Math.min(1,.5f+edge/Math.max(1,image.getWidth())));
            if(progress==1)coverage=i==destination?1:0;
            int color=blendTint(tints[i],0xff101e41,coverage);
            if(color!=drawnColors[i]){
                image.getDrawable().setTint(color);
                drawnColors[i]=color;
            }
            if (item.getChildCount() > 1) {
                View label = item.getChildAt(1);
                if (item.getOrientation()==VERTICAL && label instanceof android.widget.TextView) {
                    ((android.widget.TextView)label).setTextColor(blendTint(0xffffffff,0xff101e41,coverage));
                    continue;
                }
                // Bring in the caption only when there is room beside the moving icon.
                float shift=x-center;
                float reveal=Math.max(0,(progress-.6f)/.4f);
                if (item.getOrientation()==HORIZONTAL) {
                    float room=Math.max(0,1-Math.abs(shift)/Math.max(1,image.getWidth()*.55f));
                    reveal=Math.min(reveal,room);
                    label.setTranslationX(shift);
                } else label.setTranslationX(0);
                reveal=reveal*reveal*(3-2*reveal);
                label.setAlpha(reveal);
                label.setTranslationY((1-reveal)*image.getHeight()*.09f);
            }
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        View target = getChildAt(destination);
        if (target == null) return;
        float left, right;
        if (position != null) {
            left = position.start;
            right = position.end;
        } else {
            View origin = getChildAt(source);
            left = blend(origin.getLeft(),target.getLeft());
            right = blend(origin.getRight(),target.getRight());
        }
        canvas.drawRoundRect(left,target.getTop(),right,target.getBottom(),radius,radius,fill);
    }

    @Override protected void onDetachedFromWindow() {
        if (animator != null) animator.cancel();
        super.onDetachedFromWindow();
    }
}
