package ru.svoytemp.coach;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/** Fit a page initially. Keep the point between the fingers fixed when zooming. */
final class ZoomPicture extends ImageView {
    private final Matrix transform=new Matrix();
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private float zoom=1, x, y;
    ZoomPicture(Context context){
        super(context);
        setScaleType(ScaleType.MATRIX);
        pinch=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector d){
                scaleAt(d.getScaleFactor(),d.getFocusX(),d.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent e){return true;}
            @Override public boolean onDoubleTap(MotionEvent e){
                if(zoom>1.01f)reset();else scaleAt(2.5f,e.getX(),e.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent down,MotionEvent now,float dx,float dy){
                if(!pinch.isInProgress()){x-=dx;y-=dy;position();}
                return true;
            }
        });
    }
    void display(Bitmap image){setImageBitmap(image);reset();}
    private void reset(){zoom=1;x=y=0;position();}
    private void scaleAt(float factor,float focusX,float focusY){
        float next=Math.min(6,Math.max(1,zoom*factor));
        x=focusX-(focusX-x)*next/zoom;y=focusY-(focusY-y)*next/zoom;
        zoom=next;position();
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);reset();
    }
    private float bound(float offset,float size,int viewport){
        return size<=viewport?(viewport-size)/2:Math.min(0,Math.max(viewport-size,offset));
    }
    private void position(){
        if(getDrawable()==null||getWidth()==0||getHeight()==0)return;
        float w=getDrawable().getIntrinsicWidth(),h=getDrawable().getIntrinsicHeight();
        float s=zoom*Math.min(getWidth()/w,getHeight()/h);
        x=bound(x,w*s,getWidth());y=bound(y,h*s,getHeight());
        transform.setScale(s,s);transform.postTranslate(x,y);setImageMatrix(transform);
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        pinch.onTouchEvent(event);gestures.onTouchEvent(event);return true;
    }
}
