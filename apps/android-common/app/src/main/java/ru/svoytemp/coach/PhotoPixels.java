package ru.svoytemp.coach;

import android.graphics.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

// Export only the displayed pixels. The source file, its name, colour profile,
// EXIF thumbnail and camera tags never enter the encoded upload.
final class PhotoPixels {
    static Bitmap flatten(Bitmap image) {
        Bitmap flat=Bitmap.createBitmap(image.getWidth(),image.getHeight(),Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(flat);
        canvas.drawColor(Color.WHITE);
        canvas.drawBitmap(image,null,new Rect(0,0,flat.getWidth(),flat.getHeight()),null);
        flat.setHasAlpha(false);
        return flat;
    }

    static Bitmap decode(byte[] raw,int target)throws IOException {
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(raw,0,raw.length,opts);
        int edge=Math.max(opts.outWidth,opts.outHeight);
        if(opts.outWidth<=0||opts.outHeight<=0||edge>32768)throw new IOException();
        opts.inJustDecodeBounds=false;
        opts.inSampleSize=1;
        while(edge/opts.inSampleSize>target)opts.inSampleSize*=2;
        if(android.os.Build.VERSION.SDK_INT>=28){
            return android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ByteBuffer.wrap(raw)),(decoder,info,source)->{
                decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetSampleSize(opts.inSampleSize);
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            });
        }
        Bitmap image=BitmapFactory.decodeByteArray(raw,0,raw.length,opts);
        if(image==null)throw new IOException();
        int orientation=1;
        try{
            android.media.ExifInterface exif=new android.media.ExifInterface(new ByteArrayInputStream(raw));
            orientation=exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1);
        }catch(IOException ignored){}
        Matrix matrix=new Matrix();
        switch(orientation){
            case 2: matrix.setScale(-1,1);break;
            case 3: matrix.setRotate(180);break;
            case 4: matrix.setScale(1,-1);break;
            case 5: matrix.setRotate(90);matrix.postScale(-1,1);break;
            case 6: matrix.setRotate(90);break;
            case 7: matrix.setRotate(-90);matrix.postScale(-1,1);break;
            case 8: matrix.setRotate(-90);break;
            default:return image;
        }
        Bitmap rotated=Bitmap.createBitmap(image,0,0,image.getWidth(),image.getHeight(),matrix,true);
        if(rotated!=image)image.recycle();
        return rotated;
    }

    static byte[] jpeg(Bitmap image,int maxBytes,int quality){
        Bitmap flat=flatten(image);
        try(ByteArrayOutputStream data=new ByteArrayOutputStream()){
            for(;quality>=30;quality-=12){
                data.reset();
                if(!flat.compress(Bitmap.CompressFormat.JPEG,quality,data))break;
                if(data.size()<=maxBytes)return jpegFrame(data.toByteArray());
            }
            return null;
        }catch(IOException e){return null;}
        finally{flat.recycle();}
    }

    // Only for the fresh, single-scan JPEG from Bitmap.compress. Android may
    // attach JFIF and ICC headers even to a new sRGB canvas.
    private static byte[] jpegFrame(byte[] encoded)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream(encoded.length);
        out.write(encoded,0,2);
        for(int p=2;p<=encoded.length-4;){
            if((encoded[p]&255)!=255)break;
            int marker=encoded[p+1]&255;
            int length=((encoded[p+2]&255)<<8)|(encoded[p+3]&255);
            if(length<2||length>encoded.length-p-2)break;
            if(marker==0xda){
                out.write(encoded,p,encoded.length-p);
                return out.toByteArray();
            }
            if(marker!=0xfe&&(marker<0xe0||marker>0xef))out.write(encoded,p,length+2);
            p+=length+2;
        }
        throw new IOException("Missing JPEG scan");
    }

    // Some Android encoders add a VP8X envelope. Rebuild RIFF with just VP8.
    static byte[] frame(byte[] webp)throws IOException{
        ByteBuffer b=ByteBuffer.wrap(webp).order(ByteOrder.LITTLE_ENDIAN);
        for(int p=12;p<=webp.length-8;){
            int length=b.getInt(p+4);
            if(length<0||length>webp.length-p-8)break;
            if(b.getInt(p)==0x20385056 && length>=10){
                int size=8+length+(length&1);
                ByteBuffer out=ByteBuffer.allocate(12+size).order(ByteOrder.LITTLE_ENDIAN);
                out.putInt(0x46464952).putInt(size+4).putInt(0x50424557);
                out.put(webp,p,8+length);
                return out.array();
            }
            p+=8+length+(length&1);
        }
        throw new IOException("Missing image frame");
    }
}
