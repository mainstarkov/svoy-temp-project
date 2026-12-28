package ru.svoytemp.coach;

import android.content.ContentResolver;
import android.graphics.*;
import android.net.Uri;
import android.util.Base64;
import java.io.*;

final class ChatPhoto {
    static final int LIMIT=5*1024*1024;
    final String encoded;
    final Bitmap thumbnail;

    private ChatPhoto(byte[] webp,Bitmap image){
        encoded=Base64.encodeToString(webp,Base64.NO_WRAP);
        thumbnail=scale(image,320);
    }

    private static Bitmap scale(Bitmap source,int side){
        float factor=Math.min(1f,(float)side/Math.max(source.getWidth(),source.getHeight()));
        return Bitmap.createScaledBitmap(source,Math.max(1,Math.round(source.getWidth()*factor)),
                Math.max(1,Math.round(source.getHeight()*factor)),true);
    }

    static ChatPhoto read(ContentResolver resolver,Uri uri) throws Exception {
        if(!"content".equals(uri.getScheme()))throw new IOException();
        try(InputStream in=resolver.openInputStream(uri)){
            if(in==null)throw new IOException();
            return convert(in);
        }
    }

    static ChatPhoto convert(InputStream in) throws Exception {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] chunk=new byte[16384];
        for(int count;(count=in.read(chunk))!=-1;){
            if(count+data.size()>LIMIT)throw new SvoyApi.Failure(413,"Выберите фото до 5 МБ.","size");
            data.write(chunk,0,count);
        }
        byte[] raw=data.toByteArray();
        Bitmap image=PhotoPixels.decode(raw,2200);
        Bitmap scaled=scale(image,1600);
        if(image!=scaled)image.recycle();
        Bitmap flat=PhotoPixels.flatten(scaled);
        scaled.recycle();
        for(int quality:new int[]{86,75,64,54}){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            if(!flat.compress(Bitmap.CompressFormat.WEBP,quality,out))throw new IOException();
            if(out.size()<=700*1024)return new ChatPhoto(PhotoPixels.frame(out.toByteArray()),flat);
            flat=scale(flat,Math.max(flat.getWidth(),flat.getHeight())*4/5);
        }
        throw new IOException();
    }
}
