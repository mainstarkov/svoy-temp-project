package ru.svoytemp.coach;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.widget.Toast;

public final class WidgetGate extends Activity {
    // Existing launchers may retain the configuration activity across upgrades.
    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);
        int id=getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,0);
        AppWidgetManager manager=AppWidgetManager.getInstance(this);
        android.appwidget.AppWidgetProviderInfo info=id>0?manager.getAppWidgetInfo(id):null;
        if(info!=null && getPackageName().equals(info.provider.getPackageName())){
            setResult(RESULT_OK,new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id));
        }else setResult(RESULT_CANCELED);
        finish();
    }

    public static final class State extends ContentProvider {
        public boolean onCreate(){return true;}
        public Bundle call(String method,String arg,Bundle extras){
            if(getContext().getPackageManager().checkSignatures(android.os.Process.myUid(),Binder.getCallingUid())!=android.content.pm.PackageManager.SIGNATURE_MATCH)
                throw new SecurityException();
            Bundle reply=new Bundle();
            reply.putBoolean("installed",CoachOverviewWidget.hasOther(getContext(),0));
            return reply;
        }
        public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
        public String getType(Uri u){return null;}
        public Uri insert(Uri u,ContentValues v){return null;}
        public int delete(Uri u,String s,String[] a){return 0;}
        public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
    }
}
