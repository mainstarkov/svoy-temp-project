package ru.svoytemp.coach;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;

final class GoogleEntryMotion extends Drawable {
    private final Drawable mark;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF iconBounds=new RectF();
    private float progress;

    GoogleEntryMotion(Drawable mark) {
        this.mark=mark;
    }

    void play(Runnable done) {
        ValueAnimator motion=ValueAnimator.ofFloat(0,1);
        motion.setDuration(460);
        motion.addUpdateListener(value->{
            progress=(float)value.getAnimatedValue();
            invalidateSelf();
        });
        motion.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                done.run();
            }
        });
        motion.start();
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds=getBounds();
        iconBounds.set(bounds);
        canvas.save();
        canvas.clipRect(bounds);
        android.graphics.Path reveal=new android.graphics.Path();
        reveal.moveTo(bounds.exactCenterX(),bounds.exactCenterY());
        float radius=bounds.width();
        reveal.arcTo(bounds.exactCenterX()-radius,bounds.exactCenterY()-radius,
            bounds.exactCenterX()+radius,bounds.exactCenterY()+radius,-90,360*progress,false);
        reveal.close();
        canvas.clipPath(reveal);
        mark.setBounds(bounds);
        mark.draw(canvas);
        canvas.restore();

        iconBounds.inset(bounds.width()*.045f,bounds.height()*.045f);
        paint.setShader(new SweepGradient(bounds.exactCenterX(),bounds.exactCenterY(),
            new int[]{0xff4285f4,0xff4285f4,0xffea4335,0xffea4335,0xff4285f4},null));
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(bounds.width()*.085f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setAlpha(Math.round(255*(1-progress)));
        canvas.drawArc(iconBounds,-90,360*progress,false,paint);
    }

    @Override public int getIntrinsicWidth() { return mark.getIntrinsicWidth(); }
    @Override public int getIntrinsicHeight() { return mark.getIntrinsicHeight(); }
    @Override public void setAlpha(int alpha) { mark.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { mark.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
