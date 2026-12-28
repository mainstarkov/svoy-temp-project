package ru.svoytemp.coach;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

final class EntryMotion extends FrameLayout implements TextureView.SurfaceTextureListener {
    private final ImageView mark;
    private TextureView video;
    private MediaPlayer player;
    private Surface surface;
    private Runnable completion;
    private final Runnable timeout=this::finish;

    EntryMotion(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        mark=new ImageView(context);
        setBackgroundColor(0xff141414);
        mark.setImageResource(R.drawable.svoy_intro_mark);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int size=Math.round(104*getResources().getDisplayMetrics().density);
        addView(mark,new LayoutParams(size,size,Gravity.CENTER));
    }

    void play(Runnable done) {
        completion=done;
        mark.setVisibility(View.INVISIBLE);
        video=new TextureView(getContext());
        video.setSurfaceTextureListener(this);
        addView(video,new LayoutParams(-1,-1));
        postDelayed(timeout,8000);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture,int width,int height) {
        try {
            surface=new Surface(texture);
            player=new MediaPlayer();
            player.setDataSource(getContext(),Uri.parse(
                "android.resource://"+getContext().getPackageName()+"/"+R.raw.svoy_runner_intro));
            player.setSurface(surface);

            player.setOnPreparedListener(ready->{
                fitVideo();
                removeCallbacks(timeout);
                postDelayed(timeout,Math.max(2000,ready.getDuration()+1500L));
                ready.start();
            });
            player.setOnVideoSizeChangedListener((ready,w,h)->fitVideo());
            player.setOnCompletionListener(finished->finish());
            player.setOnErrorListener((failed,what,extra)->{
                finish();
                return true;
            });
            player.prepareAsync();
        } catch (Exception unavailable) {
            finish();
        }
    }

    private void fitVideo() {
        if (player==null || video==null || player.getVideoHeight()<=0 ||
            video.getWidth()<=0 || video.getHeight()<=0) return;
        float target=video.getWidth()/(float)video.getHeight();
        float source=player.getVideoWidth()/(float)player.getVideoHeight();
        Matrix transform=new Matrix();
        transform.setScale(Math.max(1,source/target),Math.max(1,target/source),
            video.getWidth()/2f,video.getHeight()/2f);
        video.setTransform(transform);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture,int width,int height) {
        fitVideo();
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        releasePlayer();
        return true;
    }

    void showFinalMark() {
        addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            sizeFinalMark();
            mark.setTranslationY(-getHeight()*.20f);
        });
    }

    private void sizeFinalMark() {
        // Match the orange silhouette in the final frame after center cropping.
        float frameWidth=Math.max(getWidth(),getHeight()*720f/1280f);
        int size=Math.round(frameWidth*(162f/270f)*(192f/141f));
        LayoutParams markSize=(LayoutParams)mark.getLayoutParams();
        if (markSize.width==size) return;
        markSize.width=markSize.height=size;
        mark.setLayoutParams(markSize);
    }

    private void finish() {
        removeCallbacks(timeout);
        Runnable done=completion;
        if (done==null) return;
        completion=null;
        sizeFinalMark();
        float frameHeight=Math.max(getHeight(),getWidth()*1280f/720f);
        mark.setTranslationY(-frameHeight*.045f);
        mark.setVisibility(View.VISIBLE);
        TextureView clip=video;
        if (clip==null || !clip.isAvailable()) {
            finishTransition(clip,done);
            return;
        }
        clip.animate().alpha(0).setDuration(260).withEndAction(()->finishTransition(clip,done));
    }

    private void finishTransition(TextureView clip,Runnable done) {
        releasePlayer();
        if (clip!=null) removeView(clip);
        video=null;
        if (isAttachedToWindow()) {
            mark.animate().translationY(-getHeight()*.20f).setDuration(520)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            done.run();
        }
    }

    private void releasePlayer() {
        if (player!=null) {
            player.release();
            player=null;
        }
        if (surface!=null) {
            surface.release();
            surface=null;
        }
    }

    @Override protected void onDetachedFromWindow() {
        completion=null;
        removeCallbacks(timeout);
        if (video!=null) video.animate().cancel();
        mark.animate().cancel();
        releasePlayer();
        super.onDetachedFromWindow();
    }
}
