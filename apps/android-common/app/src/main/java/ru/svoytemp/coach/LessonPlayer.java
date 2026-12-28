package ru.svoytemp.coach;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

/** A single silent, bundled demonstration. There are no live form controls inside the recording. */
final class LessonPlayer extends TextureView implements TextureView.SurfaceTextureListener {
    interface Listener {
        void state(String control, boolean finished, boolean failed);
        void progress(int elapsed, int duration);
    }
    private final int clip;
    private final Listener listener;
    private MediaPlayer player;
    private boolean ready, ended, closed, paused;
    private final Runnable timeout = this::fail;
    private final Runnable tick = new Runnable() {
        public void run() {
            if (closed || !ready || ended || paused || player == null) return;
            int position, duration;
            try {
                position = player.getCurrentPosition();
                duration = Math.max(1, player.getDuration());
            } catch (IllegalStateException error) {
                fail();
                return;
            }
            listener.progress(position, duration);
            if (ready && !paused && !closed) postDelayed(this, 60);
        }
    };

    LessonPlayer(Context context, int clip, Listener listener) {
        super(context);
        this.clip = clip;
        this.listener = listener;
        setSurfaceTextureListener(this);
        setOnClickListener(v -> toggle());
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onMeasure(int width, int height) {
        int w = MeasureSpec.getSize(width), h = MeasureSpec.getSize(height);
        // ScrollView first measures its column without a bound. Leave room for
        // the caption and controls, then fit inside the remaining weighted height.
        if (MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED) h = 0;
        float scale = Math.min(w / 384f, h / 654f);
        setMeasuredDimension(Math.round(384 * scale), Math.round(654 * scale));
    }

    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (closed) return;
        releasePlayer();
        ended = false;
        try (AssetFileDescriptor fd = getResources().openRawResourceFd(clip)) {
            if (fd == null || fd.getLength() <= 0) {
                fail();
                return;
            }
            MediaPlayer p = player = new MediaPlayer();
            Surface surface = new Surface(texture);
            try {
                p.setSurface(surface);
            } finally {
                surface.release();
            }
            p.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            p.setVolume(0, 0);
            p.setOnPreparedListener(mp -> {
                if (mp != player) return;
                removeCallbacks(timeout);
                ready = true;
                if (!paused) play();
                else listener.state("Смотреть", false, false);
            });
            p.setOnCompletionListener(mp -> {
                if (mp != player) return;
                ended = true;
                removeCallbacks(tick);
                int duration;
                try {
                    duration = Math.max(1, mp.getDuration());
                } catch (IllegalStateException error) {
                    fail();
                    return;
                }
                listener.progress(duration, duration);
                listener.state("Повторить", true, false);
            });
            p.setOnErrorListener((mp, what, extra) -> {
                if (mp == player) fail();
                return true;
            });
            postDelayed(timeout, 10000);
            p.prepareAsync();
        } catch (java.io.IOException | RuntimeException error) {
            fail();
        }
    }

    private void play() {
        if (closed || !ready || player == null) return;
        try {
            if (ended) player.seekTo(0);
            player.start();
        } catch (IllegalStateException error) {
            fail();
            return;
        }
        ended = paused = false;
        listener.state("Пауза", false, false);
        removeCallbacks(tick);
        post(tick);
    }
    void toggle() {
        if (!ready) return;
        if (ended || paused) play();
        else pauseClip();
    }
    void pauseClip() {
        if (closed || ended || paused) return;
        paused = true;
        if (!ready) return;
        removeCallbacks(tick);
        try {
            player.pause();
        } catch (IllegalStateException error) {
            fail();
            return;
        }
        listener.state("Смотреть", false, false);
    }
    private void fail() {
        if (closed) return;
        close();
        listener.state("Повторить", false, true);
    }
    private void releasePlayer() {
        ready = false;
        removeCallbacks(tick);
        removeCallbacks(timeout);
        if (player != null) {
            MediaPlayer old = player;
            player = null;
            old.setOnPreparedListener(null);
            old.setOnCompletionListener(null);
            old.setOnErrorListener(null);
            old.release();
        }
    }
    void close() {
        closed = true;
        releasePlayer();
    }
    @Override protected void onDetachedFromWindow() {
        close();
        super.onDetachedFromWindow();
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) { releasePlayer(); return true; }
    public void onSurfaceTextureUpdated(SurfaceTexture texture) {}
    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {}
}
