package ru.svoytemp.coach;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

final class ChatDocument {
    private static final int LIMIT=5*1024*1024;

    private static SvoyApi.Failure bad(String message){
        return new SvoyApi.Failure(400,message,"document");
    }

    static JSONObject read(Context context,Uri uri) throws Exception {
        ContentResolver resolver=context.getContentResolver();
        String name=null;
        try(Cursor cursor=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst())name=cursor.getString(0);
        }
        if(name==null||name.length()>512)throw bad("Не удалось определить имя файла");
        int dot=name.lastIndexOf('.');
        String ext=dot<0?"":name.substring(dot).toLowerCase(Locale.ROOT);
        if(!ext.equals(".pdf")&&!ext.equals(".txt"))throw bad("Выберите PDF или TXT");
        String base=name.substring(0,dot).replaceAll("[^\\p{L}\\p{N} ()_-]","_").trim();
        if(base.isEmpty())base="Документ";
        if(base.codePointCount(0,base.length())>40)base=base.substring(0,base.offsetByCodePoints(0,40));
        File tmp=File.createTempFile("outgoing-",".tmp",context.getCacheDir());
        try {
            try(InputStream in=resolver.openInputStream(uri);OutputStream out=new FileOutputStream(tmp)){
                if(in==null)throw bad("Файл недоступен");
                int total=0;byte[] chunk=new byte[16384];
                for(int n;(n=in.read(chunk))!=-1;){
                    if((total+=n)>LIMIT)throw bad("Выберите документ до 5 МБ");
                    out.write(chunk,0,n);
                }
                if(total==0)throw bad("Файл пуст");
            }
            JSONObject doc=new JSONObject().put("name",base+ext);
            if(ext.equals(".txt")){
                byte[] data=java.nio.file.Files.readAllBytes(tmp.toPath());
                try{
                    java.nio.CharBuffer content=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data));
                    while(content.hasRemaining()){
                        char c=content.get();
                        if(Character.isISOControl(c)&&c!='\n'&&c!='\r'&&c!='\t')throw bad("В TXT должен быть только текст");
                    }
                }catch(java.nio.charset.CharacterCodingException e){throw bad("Сохраните текст в кодировке UTF-8");}
                return doc.put("text",Base64.encodeToString(data,Base64.NO_WRAP));
            }
            try{
                return doc.put("pages",DocumentRenderer.convert(context.getApplicationContext(),tmp));
            }catch(SvoyApi.Failure e){throw e;}
            catch(Exception e){throw bad("Не удалось открыть PDF. Проверьте файл и снимите пароль.");}
        }finally{tmp.delete();}
    }

    private static final int SPAN=4096;
    final byte[][] pages;
    private final String text;
    final byte[] source;
    private ChatDocument(byte[] source,byte[][] pages,String text){
        this.source=source;
        this.pages=pages;
        this.text=text;
    }

    static boolean pdf(JSONObject file){return file.optString("name").toLowerCase(Locale.ROOT).endsWith(".pdf");}

    private static byte[] download(SvoyApi client,JSONObject file)throws Exception{
        String id=file.optString("id");
        int size=file.optInt("size");
        if(!id.matches("[a-f0-9-]{36}")||size<1||size>LIMIT)throw bad("Файл недоступен");
        byte[] data=client.image("/api/chat/attachment?id="+Uri.encode(id));
        if(data.length!=size)throw bad("Файл загружен не полностью");
        if(pdf(file)){
            if(size<5||!new String(data,0,5,StandardCharsets.US_ASCII).equals("%PDF-"))throw bad("Не удалось прочитать PDF");
        }else if(!file.optString("name").toLowerCase(Locale.ROOT).endsWith(".txt"))throw bad("Неизвестный тип файла");
        return data;
    }

    static ChatDocument preview(Context context,SvoyApi client,JSONObject file)throws Exception{
        byte[] data=download(client,file);
        if(!pdf(file))return new ChatDocument(data,null,StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
        File tmp=File.createTempFile("reading-",".tmp",context.getCacheDir());
        try{
            try(FileOutputStream output=new FileOutputStream(tmp)){output.write(data);}
            return new ChatDocument(data,DocumentRenderer.render(context,tmp,true),null);
        }finally{tmp.delete();}
    }

    int count(){return pages!=null?pages.length:(text.length()+SPAN-1)/SPAN;}
    String textPage(int page){
        int start=page*SPAN,end=Math.min(start+SPAN,text.length());
        if(start>0&&Character.isLowSurrogate(text.charAt(start)))start--;
        if(end<text.length()&&Character.isLowSurrogate(text.charAt(end)))end--;
        return text.substring(start,end);
    }
    android.graphics.Bitmap bitmap(int page)throws IOException{
        byte[] data=pages[page];
        android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        android.graphics.BitmapFactory.decodeByteArray(data,0,data.length,opts);
        if(opts.outWidth<1||opts.outHeight<1||Math.max(opts.outWidth,opts.outHeight)>1440)throw new IOException();
        android.graphics.Bitmap bitmap=android.graphics.BitmapFactory.decodeByteArray(data,0,data.length);
        if(bitmap==null)throw new IOException();
        return bitmap;
    }

    static String size(long bytes){
        return bytes>=1048576?String.format(Locale.getDefault(),"%.1f МБ",bytes/1048576.0):Math.max(1,(bytes+1023)/1024)+" КБ";
    }
}
