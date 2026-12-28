package ru.svoytemp.coach;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.ExifInterface;
import java.io.ByteArrayInputStream;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.media.FaceDetector;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Base64;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

@SuppressWarnings("deprecation")
final class FaceCameraDialog extends Dialog implements TextureView.SurfaceTextureListener {
    private enum Face {
        MISSING(0xfff87171,"Лицо не найдено. Выберите портрет анфас при хорошем свете."),
        MULTIPLE(0xfff87171,"В кадре несколько лиц. Выберите фото, где вы одни."),
        SMALL(0xfffacc15,"Лицо слишком далеко. Выберите более крупный портрет."),
        CLOSE(0xfffacc15,"Лицо слишком близко. Оставьте немного места вокруг головы."),
        PARTIAL(0xfffacc15,"Лицо у края круга. Выберите снимок, где оно ближе к центру."),
        READY(0xff4ade80,"Фото подходит");
        final int color;
        final String label;
        Face(int color,String label) { this.color=color; this.label=label; }
    }
    private final Activity activity;
    private final Executor worker;
    private final Consumer<String> save;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final TextureView preview;
    private final ImageView still;
    private final View ring;
    private final TextView status;
    private final Button shutter,retry,confirm;
    private Camera camera;
    private float previewRatio=1;
    private boolean frontCamera;
    private boolean takingPhoto;
    private Bitmap captured;
    private int generation;
    private boolean checking;
    private Face photoResult=Face.MISSING;
    private final Runnable changePhoto;
    private final Runnable sample=new Runnable() {
        @Override public void run() {
            if (!isShowing()||camera==null||captured!=null) return;
            if (!checking&&!takingPhoto) inspect(preview.getBitmap(256,256),false);
            ui.postDelayed(this,450);
        }
    };

    FaceCameraDialog(Activity activity,Executor worker,Consumer<String> save) {
        this(activity,worker,save,null);
    }

    FaceCameraDialog(Activity activity,Executor worker,Consumer<String> save,Runnable changePhoto) {
        super(activity,android.R.style.Theme_Material_NoActionBar);
        getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        this.activity=activity;
        this.worker=worker;
        this.save=save;
        this.changePhoto=changePhoto;
        boolean gallery=changePhoto!=null;
        LinearLayout layout=new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        layout.setBackgroundColor(0xff141210);
        layout.setPadding(dp(20),dp(12),dp(20),dp(16));

        Button close=button("‹  Назад");
        close.setOnClickListener(view->dismiss());
        LinearLayout.LayoutParams closeSize=new LinearLayout.LayoutParams(-2,dp(48));
        closeSize.gravity=Gravity.START;
        layout.addView(close,closeSize);

        TextView heading=new TextView(activity);
        heading.setText(gallery?"Проверьте фото":"Фото профиля");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(27);
        heading.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        heading.setPadding(0,dp(12),0,0);
        layout.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        TextView subtitle=new TextView(activity);
        subtitle.setText(gallery?"В круге видно, как будет выглядеть аватарка."
            :"Поместите лицо в центр круга и посмотрите в камеру.");
        subtitle.setTextColor(0xffc7c0ba);
        subtitle.setTextSize(15);
        subtitle.setPadding(0,dp(6),0,0);
        layout.addView(subtitle,new LinearLayout.LayoutParams(-1,-2));

        FrameLayout stage=new FrameLayout(activity);
        layout.addView(stage,new LinearLayout.LayoutParams(-1,0,1));
        FrameLayout lens=new FrameLayout(activity);
        lens.setBackground(circle(0xff211d19,0,Color.TRANSPARENT));
        lens.setClipToOutline(true);
        preview=new TextureView(activity);
        if (gallery) preview.setVisibility(View.GONE);
        else preview.setSurfaceTextureListener(this);
        still=new ImageView(activity);
        still.setScaleType(ImageView.ScaleType.CENTER_CROP);
        still.setVisibility(View.GONE);
        ring=new View(activity);
        lens.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        lens.addView(still,new FrameLayout.LayoutParams(-1,-1));
        lens.addView(ring,new FrameLayout.LayoutParams(-1,-1));
        stage.addView(lens,new FrameLayout.LayoutParams(1,1,Gravity.CENTER));
        stage.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{
            int side=Math.min(r-l,b-t)-dp(8);
            if (side>0&&lens.getLayoutParams().width!=side) {
                lens.setLayoutParams(new FrameLayout.LayoutParams(side,side,Gravity.CENTER));
            }
        });

        status=new TextView(activity);
        status.setTextColor(Color.WHITE);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        status.setMinHeight(dp(64));
        status.setPadding(dp(8),dp(6),dp(8),dp(6));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(status,new LinearLayout.LayoutParams(-1,-2));

        FrameLayout controls=new FrameLayout(activity);
        layout.addView(controls,new LinearLayout.LayoutParams(-1,dp(126)));

        shutter=button("");
        shutter.setContentDescription("Сфотографировать");
        shutter.setBackground(circle(Color.WHITE,4,0xffc2c2c2));
        shutter.setEnabled(false);
        shutter.setOnClickListener(view->capture());
        controls.addView(shutter,new FrameLayout.LayoutParams(dp(68),dp(68),Gravity.CENTER));

        LinearLayout actions=new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        retry=button(gallery?"Выбрать другое фото":"Переснять");
        confirm=button("Использовать фото");
        retry.setVisibility(View.GONE);
        confirm.setVisibility(View.GONE);
        retry.setOnClickListener(view->{
            if (changePhoto==null) reset();
            else {
                dismiss();
                changePhoto.run();
            }
        });
        confirm.setOnClickListener(view->usePhoto());
        confirm.setBackgroundTintList(new ColorStateList(
            new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
            new int[]{0xff372e28,BuildConfig.COACH_EDITION?0xff287946:0xffb63d08}));
        confirm.setTextColor(new ColorStateList(
            new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
            new int[]{0xffc2c2c2,Color.WHITE}));
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(confirm,new LinearLayout.LayoutParams(-1,dp(56)));
        LinearLayout.LayoutParams secondary=new LinearLayout.LayoutParams(-1,dp(52));
        secondary.topMargin=dp(8);
        actions.addView(retry,secondary);
        controls.addView(actions,new FrameLayout.LayoutParams(-1,-1));
        setContentView(layout);
        status.setText(gallery?"Подготавливаем фото…":"Камера запускается…");
        ring.setBackground(circle(Color.TRANSPARENT,2,0xff635951));
    }

    private int dp(int value) { return Math.round(value*activity.getResources().getDisplayMetrics().density); }

    private Button button(String title) {
        Button button=new Button(activity);
        button.setAllCaps(false);
        button.setText(title);
        button.setTextSize(14);
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setPadding(dp(8),dp(4),dp(8),dp(4));
        button.setTextColor(Color.WHITE);
        button.setBackgroundTintList(ColorStateList.valueOf(0xff3b2b21));
        UiMotion.press(button,.965f);
        return button;
    }

    private GradientDrawable circle(int color,int width,int border) {
        GradientDrawable shape=new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        if (width>0) shape.setStroke(dp(width),border);
        return shape;
    }

    private void setFace(Face face) {
        ring.setBackground(circle(Color.TRANSPARENT,3,face.color));
        if (!face.label.contentEquals(status.getText())) status.setText(face.label);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface,int width,int height) {
        try {
            int id=0;
            Camera.CameraInfo info=new Camera.CameraInfo();
            for (int i=0;i<Camera.getNumberOfCameras();i++) {
                Camera.getCameraInfo(i,info);
                if (info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT) { id=i; break; }
            }
            Camera.getCameraInfo(id,info);
            int rotation=activity.getWindowManager().getDefaultDisplay().getRotation();
            int degrees=rotation==Surface.ROTATION_90?90:rotation==Surface.ROTATION_180?180:rotation==Surface.ROTATION_270?270:0;
            frontCamera=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT;
            int orientation=frontCamera?(360-(info.orientation+degrees)%360)%360:(info.orientation-degrees+360)%360;
            camera=Camera.open(id);
            camera.setDisplayOrientation(orientation);
            Camera.Parameters parameters=camera.getParameters();
            parameters.setRotation((info.orientation+(frontCamera?-degrees:degrees)+360)%360);
            camera.setParameters(parameters);
            Camera.Size size=parameters.getPreviewSize();
            previewRatio=orientation%180==0?size.width/(float)size.height:size.height/(float)size.width;
            updateCrop(width,height);
            camera.setPreviewTexture(surface);
            camera.startPreview();
            shutter.setBackgroundTintList(null);
            shutter.setEnabled(true);
            ui.post(sample);
        } catch (Exception error) {
            release();
            status.setText("Не удалось открыть камеру");
        }
    }

    private void capture() {
        if (camera==null||captured!=null||takingPhoto) return;
        int ticket=++generation;
        boolean mirror=frontCamera;
        takingPhoto=true;
        shutter.setEnabled(false);
        status.setText("Снимаем…");
        try {
            camera.takePicture(null,null,(jpeg,device)->worker.execute(()->{
                Bitmap photo=null;
                try {
                    photo=squarePhoto(jpeg,mirror);
                } catch (Exception ignored) {}
                Bitmap result=photo;
                ui.post(()->{
                    if (!isShowing()||ticket!=generation) {
                        if (result!=null) result.recycle();
                        return;
                    }
                    takingPhoto=false;
                    if (result==null) {
                        reset();
                        status.setText("Не удалось сделать снимок. Попробуйте ещё раз.");
                        return;
                    }
                    showPhoto(result,true);
                });
            }));
        } catch (RuntimeException error) {
            takingPhoto=false;
            reset();
            status.setText("Не удалось сделать снимок. Попробуйте ещё раз.");
        }
    }

    void showPhoto(Bitmap photo,boolean canRetake) {
        photoResult=Face.MISSING;
        captured=photo;
        still.setImageBitmap(photo);
        still.setVisibility(View.VISIBLE);
        shutter.setVisibility(View.GONE);
        retry.setVisibility(canRetake || changePhoto!=null?View.VISIBLE:View.GONE);
        confirm.setVisibility(View.VISIBLE);
        confirm.setEnabled(false);
        status.setText("Проверяем фото…");
        inspect(photo,true);
    }

    static Bitmap squarePhoto(byte[] jpeg,boolean mirror) throws java.io.IOException {
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,options);
        options.inSampleSize=1;
        while (Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1600) {
            options.inSampleSize*=2;
        }
        options.inJustDecodeBounds=false;
        Bitmap source=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,options);
        if (source==null) return null;
        int orientation=new ExifInterface(new ByteArrayInputStream(jpeg))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
        int side=Math.min(source.getWidth(),source.getHeight());
        Matrix transform=new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1,1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1,-1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: transform.setRotate(90); transform.postScale(-1,1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: transform.setRotate(-90); transform.postScale(-1,1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(-90); break;
            default: break;
        }
        float scale=Math.min(1,512f/side);
        transform.postScale(mirror?-scale:scale,scale);
        Bitmap square=Bitmap.createBitmap(source,(source.getWidth()-side)/2,(source.getHeight()-side)/2,
            side,side,transform,true);
        if (source!=square) source.recycle();
        return square;
    }

    private void reset() {
        generation++;
        still.setImageDrawable(null);
        still.setVisibility(View.GONE);
        captured=null;
        checking=false;
        retry.setVisibility(View.GONE);
        confirm.setVisibility(View.GONE);
        shutter.setVisibility(View.VISIBLE);
        shutter.setEnabled(false);
        setFace(Face.MISSING);
        if (camera!=null) {
            try {
                camera.startPreview();
                shutter.setEnabled(true);
            } catch (RuntimeException error) {
                release();
                status.setText("Не удалось возобновить камеру");
            }
        }
        ui.removeCallbacks(sample);
        ui.post(sample);
    }

    private void inspect(Bitmap bitmap,boolean photo) {
        if (bitmap==null) return;
        int ticket=generation;
        checking=true;
        worker.execute(()->{
            Face face=detect(bitmap,photo);
            if (!photo) bitmap.recycle();
            ui.post(()->{
                if (!isShowing()||ticket!=generation) return;
                checking=false;
                setFace(face);
                if (photo) {
                    photoResult=face;
                    confirm.setEnabled(face==Face.READY);
                }
            });
        });
    }

    private static Face detect(Bitmap source,boolean stillPhoto) {
        Face regular=detectPass(source,256,1,0,false);
        if (!stillPhoto) return regular;
        if (regular==Face.MULTIPLE) return regular;
        Face detailed=detectPass(source,384,1,0,true);
        if (detailed==Face.MULTIPLE || detailed==Face.READY) return detailed;
        if (regular==Face.READY) return regular;
        Face best=detailed!=Face.MISSING?detailed:regular;
        for (int angle:new int[]{-12,12}) {
            Face rotated=detectPass(source,320,1,angle,true);
            if (rotated==Face.MULTIPLE || rotated==Face.READY) return rotated;
            if (best==Face.MISSING) best=rotated;
        }
        return best;
    }

    private static Face detectPass(Bitmap source,int size,float zoom,int rotation,boolean contrast) {
        Bitmap rgb=Bitmap.createBitmap(size,size,Bitmap.Config.RGB_565);
        try {
            Canvas canvas=new Canvas(rgb);
            float center=size/2f;
            Matrix transform=new Matrix();
            transform.setRotate(rotation,center,center);
            transform.postScale(zoom,zoom,center,center);
            canvas.concat(transform);
            Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
            if (contrast) {
                paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
                    1.25f,0,0,0,-16, 0,1.25f,0,0,-16, 0,0,1.25f,0,-16, 0,0,0,1,0
                }));
            }
            canvas.drawBitmap(source,null,new android.graphics.Rect(0,0,size,size),paint);
            FaceDetector.Face[] faces=new FaceDetector.Face[4];
            int count=new FaceDetector(size,size,faces.length).findFaces(rgb,faces);
            FaceDetector.Face primary=null;
            for (int i=0;i<count;i++) {
                FaceDetector.Face face=faces[i];
                if (face.confidence()<.48f) continue;
                if (primary!=null) return Face.MULTIPLE;
                primary=face;
            }
            if (primary==null) return Face.MISSING;
            android.graphics.PointF eyes=new android.graphics.PointF();
            primary.getMidPoint(eyes);
            Matrix inverse=new Matrix();
            transform.invert(inverse);
            float[] midpoint={eyes.x,eyes.y};
            inverse.mapPoints(midpoint);
            float spacing=primary.eyesDistance()/zoom;
            if (spacing<size*.09f) return Face.SMALL;
            if (spacing>size*.29f) return Face.CLOSE;
            if (Math.hypot(midpoint[0]-center,midpoint[1]+spacing*.45f-center)+spacing*1.35f>size*.49f) {
                return Face.PARTIAL;
            }
            return Face.READY;
        } catch (RuntimeException error) {
            android.util.Log.w("SvoyTemp","Face check failed",error);
            return Face.MISSING;
        } finally {
            rgb.recycle();
        }
    }

    private void usePhoto() {
        if (captured==null||photoResult!=Face.READY||!confirm.isEnabled()) return;
        confirm.setEnabled(false);
        Bitmap photo=captured;
        worker.execute(()->{
            byte[] cleaned=PhotoPixels.jpeg(photo,120*1024,86);
            if(cleaned!=null) {
                String encoded=Base64.getEncoder().encodeToString(cleaned);
                ui.post(()->{
                    if (!isShowing()) return;
                    dismiss();
                    save.accept(encoded);
                });
                return;
            }
            ui.post(()->{
                if (!isShowing()) return;
                status.setText("Не удалось подготовить фото. Выберите другой снимок.");
                confirm.setEnabled(true);
            });
        });
    }

    private void release() {
        generation++;
        ui.removeCallbacks(sample);
        if (camera!=null) {
            camera.release();
            camera=null;
        }
    }

    @Override protected void onStop() {
        release();
        super.onStop();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { release(); return true; }
    private void updateCrop(int width,int height) {
        if (width<=0||height<=0) return;
        float ratio=previewRatio/(width/(float)height);
        Matrix crop=new Matrix();
        crop.setScale(Math.max(1,ratio),Math.max(1,1/ratio),width/2f,height/2f);
        preview.setTransform(crop);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface,int w,int h) { updateCrop(w,h); }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
}
