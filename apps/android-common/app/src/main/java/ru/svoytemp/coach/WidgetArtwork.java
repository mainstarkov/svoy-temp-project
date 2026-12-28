package ru.svoytemp.coach;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import java.io.IOException;
import java.io.InputStream;

/** Shared artwork for the home screen and the in-app preview. Coordinates are in dp. */
final class WidgetArtwork {
    private static final int[] ACCENTS = {0xffffab57, 0xff69ebc8, 0xff98dbff};
    private static final int[] ICONS = {R.drawable.ui_calendar_days,
            BuildConfig.COACH_EDITION ? R.drawable.ui_clipboard_list : R.drawable.ui_steps,
            R.drawable.ui_chats};
    private static final int[] POSES = {10, BuildConfig.COACH_EDITION ? 5 : 9, 11};
    private static Bitmap mountains, poses;
    private final Context context;
    private final int w, h, page, accent;
    private final Bitmap bitmap;
    private final Canvas canvas;
    private final TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final boolean strip;
    private final float fontScale;

    static boolean isStrip(int height) { return height < 100; }

    WidgetArtwork(Context c, int width, int height, int index) {
        context=c;
        w=Math.max(100,Math.min(width,1000));
        h=Math.max(38,Math.min(height,1000));
        strip=isStrip(h);
        page=index;
        accent=ACCENTS[page];
        DisplayMetrics metrics=c.getResources().getDisplayMetrics();
        fontScale=Math.max(1, Math.min(1.18f, c.getResources().getConfiguration().fontScale));
        // The launcher charges all three bitmaps against one RemoteViews budget.
        float budget=Math.min(420000,metrics.widthPixels*(float)metrics.heightPixels*.36f);
        float scale=Math.min(metrics.density, (float)Math.sqrt(budget/(w*h)));
        int bw=Math.max(1,Math.round(w*scale)), bh=Math.max(1,Math.round(h*scale));
        bitmap=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888);
        canvas=new Canvas(bitmap);
        canvas.scale((float)bw/w,(float)bh/h);
        if(mountains==null)mountains=asset("mountains.png",2);
        if(poses==null)poses=asset("riko.webp",1);
    }

    private Bitmap asset(String name,int sample){
        try(InputStream in=context.getAssets().open(name)){
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=sample;
            return BitmapFactory.decodeStream(in,null,opts);
        }catch(IOException ex){
            android.util.Log.w("TempoWidget","Missing artwork: "+name,ex);
            return null;
        }
    }

    private void background(){
        float radius=Math.min(25, Math.min(h*.34f,w*.18f));
        Path bounds=new Path();
        bounds.addRoundRect(0,0,w,h,radius,radius,Path.Direction.CW);
        canvas.clipPath(bounds);
        canvas.drawColor(0xff163c6e);
        if(mountains!=null){
            float scale=Math.max(w/(float)mountains.getWidth(),h/(float)mountains.getHeight());
            float mw=mountains.getWidth()*scale,mh=mountains.getHeight()*scale;
            float left=(w-mw)*.5f, top=(h-mh)*.51f;
            canvas.drawBitmap(mountains,null,new RectF(left,top,left+mw,top+mh),p);
        }
        int sky=page==0?0xff183e78:page==1?0xff115366:0xff284477;
        p.setShader(new LinearGradient(0,0,w,h*.13f,
                new int[]{0xff0b2247,sky,sky&0x99ffffff,0x22103d73},
                new float[]{0,.39f,.70f,1},Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,w,h,p);
        p.setShader(new LinearGradient(0,h*.46f,0,h,0x00112b51,strip?0x55112b51:0xde0b2040,Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,w,h,p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        p.setColor(0x50ffffff);
        canvas.drawRoundRect(.5f,.5f,w-.5f,h-.5f,radius,radius,p);
        p.setStyle(Paint.Style.FILL);
    }

    private void fox(float right,float bottom,float size){
        if(size<34 || poses==null)return;
        int cell=poses.getWidth()/4, col=POSES[page]%4, row=POSES[page]/4;
        Rect area=new Rect(col*cell,row*cell,(col+1)*cell,(row+1)*cell);
        p.setAlpha(255);
        canvas.drawBitmap(poses,area,new RectF(right-size,bottom-size,right,bottom),p);
    }

    private void line(String text,float x,float center,float width,float size,int color,boolean bold){
        if(width<10)return;
        p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        p.setColor(color);
        p.setTextSize(size*fontScale);
        float desired=p.measureText(text);
        if(desired>width){
            float floor=Math.min(size,Math.min(15,Math.max(10.5f,size*.50f)));
            p.setTextSize(Math.max(floor,p.getTextSize()*(width-1.5f)/desired));
            while(p.measureText(text)>width && p.getTextSize()>floor){
                p.setTextSize(Math.max(floor,p.getTextSize()-.5f));
            }
        }
        String visible=p.measureText(text)<=width?text:TextUtils.ellipsize(text,p,width,TextUtils.TruncateAt.END).toString();
        canvas.drawText(visible,x,center-(p.ascent()+p.descent())/2,p);
    }

    private void tag(String title,float x,float cy,float room,float size){
        float iconSize=size+3;
        if(room>=86){
            Drawable icon=context.getDrawable(ICONS[page]).mutate();
            icon.setTint(accent);
            icon.setBounds(Math.round(x),Math.round(cy-iconSize/2),Math.round(x+iconSize),Math.round(cy+iconSize/2));
            icon.draw(canvas);
            x+=iconSize+5;
            room-=iconSize+5;
        }
        line(title,x,cy,room,size,0xffe5f3ff,true);
    }

    private void dots(float x,float y,float r) {
        for(int i=0;i<3;i++){
            boolean active=i==page;
            float width=active?r*6:r*2;
            p.setColor(active?accent:0x91ffffff);
            canvas.drawRoundRect(x,y-r,x+width,y+r,r,r,p);
            x+=width+2*r;
        }
    }

    Bitmap draw(String title,String value,String detail){
        background();
        if(strip){
            float x=40, room=w-2*x;
            float art=w>=198?Math.min(h*.98f,w*.24f):0;
            fox(w-34,h,art);
            float space=room-art;
            if(w<150){
                // Only the forward arrow is shown at the launcher's narrowest size.
                String compact=page==1&&!BuildConfig.COACH_EDITION?"Шаги":page==2?"Чаты":title;
                line(compact,9,h*.26f,w-48,11,accent,true);
                line(value.equals("Включить")?"Выкл.":value,9,h*.68f,w-48,Math.min(20,h*.39f),Color.WHITE,true);
                return bitmap;
            }
            if(w>=274 && h>=56 && value.length()<=7 && !detail.isEmpty()){
                float valueWidth=value.length()<=3?Math.min(55,space*.32f):space*.43f;
                line(value,x,h*.44f,valueWidth,Math.min(32,h*.44f),Color.WHITE,true);
                line(title,x+valueWidth+7,h*.32f,space-valueWidth-7,Math.min(14,h*.23f),accent,true);
                line(detail,x+valueWidth+7,h*.66f,space-valueWidth-7,Math.min(13,h*.20f),Color.WHITE,false);
            }else{
                line(title,x,h*.26f,space,Math.min(13,h*.25f),accent,true);
                line(value,x,h*.65f,space,Math.min(25,h*.4f),Color.WHITE,true);
            }
            if(h>=52)dots(x,h-6,1.6f);
        }else if(h>=w*1.23f || (w<142 && h>=145)){
            // A tall 2x2 cell on a five-column launcher has room for the mascot below the text.
            float x=w*.085f, room=w-2*x, top=Math.min(135,(h-42)*.54f);
            tag(title,x,top*.20f,room,Math.min(15,top*.18f));
            line(value,x,top*.56f,room,Math.min(42,top*.38f),Color.WHITE,true);
            line(detail,x,top*.89f,room,Math.min(15,top*.17f),0xffe6f3ff,false);
            float size=Math.min(w*.92f,h-top-38);
            fox((w+size)*.5f,top+size,size);
            dots(w/2f-17.5f,h-21,2.5f);
        }else{
            boolean square=w<222;
            float x=Math.min(20,w*.077f), area=h-Math.min(40,h*.28f);
            float art=Math.min(h*(square?.52f:.84f),w*(square?.39f:.42f));
            if(w<136 || h<118 && square)art=0;
            float labelRoom=w-2*x;
            float valueRoom=labelRoom;
            if(art>0){
                float bottom=square?h-36:Math.min(h-16,h*.54f+art*.48f);
                if(square && value.length()>8)art=Math.min(art,h*.29f);
                fox(w-4,bottom,art);
                valueRoom=w-art-x-2;
                if(square && value.length()>8 && valueRoom<98)valueRoom=w-2*x;
                if(!square)labelRoom=valueRoom;
            }
            float titleY=Math.min(area*.21f,34);
            float valueY=Math.min(area*.55f,titleY+66);
            tag(title,x,titleY,labelRoom,Math.min(square?13:15,area*.15f));
            line(value,x,valueY,valueRoom,Math.min(square?35:44,area*.36f),Color.WHITE,true);
            if(!detail.isEmpty()){
                String caption=detail;
                if(valueRoom<115 && detail.contains(" · "))caption=detail.substring(0,detail.indexOf(" · "));
                line(caption,x,Math.min(area*.85f,valueY+44),Math.min(valueRoom,w-x-art-3),Math.min(square?12:15,area*.145f),0xffe6f3ff,false);
            }
            dots(w/2f-17.5f,h-21,2.5f);
        }
        return bitmap;
    }
}
