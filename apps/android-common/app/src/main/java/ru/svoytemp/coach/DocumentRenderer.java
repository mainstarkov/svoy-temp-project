package ru.svoytemp.coach;

import android.app.Service;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.os.*;
import android.util.Base64;
import org.json.JSONArray;
import java.io.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

// Runs without the application's UID or permissions. Only the two temporary
// descriptors cross the process boundary, never the filename or session.
public final class DocumentRenderer extends Service {
    private static final int LIMIT=5*1024*1024;
    // Rendering an already compressed PDF again can produce larger page images.
    private static final int PREVIEW_LIMIT=12*1024*1024;
    private HandlerThread worker;

    @Override public IBinder onBind(Intent intent){
        worker=new HandlerThread("Document pages");
        worker.start();
        return new Messenger(new Handler(worker.getLooper(),request->{
            int result=1,limit=request.arg1==1?PREVIEW_LIMIT:LIMIT;
            try(ParcelFileDescriptor file=request.getData().getParcelable("in");
                ParcelFileDescriptor output=request.getData().getParcelable("out");
                DataOutputStream pages=new DataOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(output));
                PdfRenderer pdf=new PdfRenderer(file)){
                int count=pdf.getPageCount();
                if(count<1||count>12)result=2;
                else{
                    pages.writeInt(count);
                    int total=0;
                    for(int i=0;i<count;i++){
                        try(PdfRenderer.Page page=pdf.openPage(i)){
                            int width=page.getWidth(),height=page.getHeight();
                            if(width<=0||height<=0)throw new IOException();
                            double scale=1440.0/Math.max(width,height);
                            Bitmap image=Bitmap.createBitmap(Math.max(1,(int)(width*scale)),Math.max(1,(int)(height*scale)),Bitmap.Config.ARGB_8888);
                            try{
                                image.eraseColor(Color.WHITE);
                                page.render(image,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                ByteArrayOutputStream data=new ByteArrayOutputStream();
                                if(!image.compress(Bitmap.CompressFormat.JPEG,87,data))throw new IOException();
                                if((total+=data.size())>limit){result=3;break;}
                                pages.writeInt(data.size());
                                data.writeTo(pages);
                            }finally{image.recycle();}
                        }
                    }
                    if(result!=3)result=0;
                }
            }catch(Exception|OutOfMemoryError error){result=1;}
            try{request.replyTo.send(Message.obtain(null,result));}catch(RemoteException ignored){}
            return true;
        })).getBinder();
    }

    @Override public void onDestroy(){
        if(worker!=null)worker.quitSafely();
        super.onDestroy();
    }

    // Invoked on the photo worker. A failed or hung renderer cannot block the UI.
    static JSONArray convert(Context context,File input)throws Exception{
        JSONArray pages=new JSONArray();
        for(byte[] jpeg:render(context,input,false))pages.put(Base64.encodeToString(jpeg,Base64.NO_WRAP));
        return pages;
    }

    static byte[][] render(Context context,File input,boolean preview)throws Exception{
        int limit=preview?PREVIEW_LIMIT:LIMIT;
        File output=File.createTempFile("pages-",".tmp",context.getCacheDir());
        CountDownLatch done=new CountDownLatch(1);
        int[] status={1};
        ServiceConnection connection=new ServiceConnection(){
            @Override public void onServiceDisconnected(ComponentName name){done.countDown();}
            @Override public void onBindingDied(ComponentName name){done.countDown();}
            @Override public void onServiceConnected(ComponentName name,IBinder service){
                if(done.getCount()==0)return;
                try(ParcelFileDescriptor source=ParcelFileDescriptor.open(input,ParcelFileDescriptor.MODE_READ_ONLY);
                    ParcelFileDescriptor target=ParcelFileDescriptor.open(output,ParcelFileDescriptor.MODE_WRITE_ONLY)){
                    Message request=Message.obtain(null,1);
                    request.arg1=preview?1:0;
                    request.getData().putParcelable("in",source);
                    request.getData().putParcelable("out",target);
                    request.replyTo=new Messenger(new Handler(Looper.getMainLooper(),reply->{
                        status[0]=reply.what;done.countDown();return true;
                    }));
                    new Messenger(service).send(request);
                }catch(Exception error){done.countDown();}
            }
        };
        boolean bound=false;
        try{
            bound=context.bindService(new Intent(context,DocumentRenderer.class),connection,Context.BIND_AUTO_CREATE);
            if(!bound||!done.await(25,TimeUnit.SECONDS))throw new IOException();
            if(status[0]==2)throw new SvoyApi.Failure(400,"Выберите PDF от 1 до 12 страниц","document");
            if(status[0]==3)throw new SvoyApi.Failure(413,"Копия PDF больше 5 МБ. Разделите документ.","document");
            if(status[0]!=0||output.length()>limit+52)throw new IOException();
            try(DataInputStream pages=new DataInputStream(new FileInputStream(output))){
                int count=pages.readInt(),remaining=limit;
                if(count<1||count>12)throw new IOException();
                byte[][] images=new byte[count][];
                for(int i=0;i<count;i++){
                    int size=pages.readInt();
                    if(size<=0||size>remaining)throw new IOException();
                    remaining-=size;
                    byte[] data=new byte[size];
                    pages.readFully(data);
                    images[i]=data;
                }
                if(pages.read()!=-1)throw new IOException();
                return images;
            }
        }finally{
            if(bound)context.unbindService(connection);
            output.delete();
        }
    }
}
