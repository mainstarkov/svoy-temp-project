package ru.svoytemp.coach;

import android.app.*;
import android.content.*;
import android.os.Bundle;

public final class ReleaseAlert extends BroadcastReceiver {
    private static final int ID=8123;
    static final String OPEN="svoytemp.OPEN_RELEASE";
    static final String EDITION=BuildConfig.COACH_EDITION?"coach":"athlete";
    static final String ORIGIN=BuildConfig.COACH_EDITION?"https://coach.svtp.duckdns.org":"https://svtp.duckdns.org";
    static final String CHANNEL="app_updates";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("release_alert",0);}
    static boolean hidden(Context c,int version){return prefs(c).getInt("closed",0)==version;}
    static void cancel(Context c){c.getSystemService(NotificationManager.class).cancel(ID);}
    static void close(Context c,int version){
        prefs(c).edit().putInt("closed",version).apply();
        cancel(c);
    }
    public void onReceive(Context c,Intent intent){
        int version=intent.getIntExtra("version",0);
        if(version>BuildConfig.VERSION_CODE)close(c,version);
    }
    static void channel(Context c){
        c.getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL,"Обновления",NotificationManager.IMPORTANCE_HIGH));
    }
    static boolean enabled(Context c){
        return PrivacyApp.token!=null || prefs(c).getBoolean("releaseEnabled",false) || prefs(c).getBoolean("subscribed",false);
    }
    static void enable(Context c){
        prefs(c).edit().putBoolean("releaseEnabled",true).apply();
        channel(c);
        ReleaseJob.schedule(c);
        subscribe(c);
        retryPending(c);
    }
    static void openPublicDownload(Context c){
        int pending=prefs(c).getInt("pending",0);
        if(pending<=BuildConfig.VERSION_CODE)return;
        try{
            c.startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(
                 ORIGIN+"/app-updates/"+EDITION+"-"+pending+".apk")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }catch(ActivityNotFoundException ignored){
            android.widget.Toast.makeText(c,"Для скачивания нужен браузер",android.widget.Toast.LENGTH_LONG).show();
        }
    }
    static synchronized void signal(Context c,String edition,int version){
        if(!enabled(c)||!EDITION.equals(edition)||version<=BuildConfig.VERSION_CODE
                ||version<prefs(c).getInt("pending",0)||hidden(c,version))return;
        prefs(c).edit().putInt("pending",version).apply();
        post(c,version,"");
    }
    static void retryPending(Context c){
        signal(c,EDITION,prefs(c).getInt("pending",0));
    }
    static void subscribe(Context c){
        if(!enabled(c) || prefs(c).getInt("subscriptionBuild",0)==BuildConfig.VERSION_CODE)return;
        Context app=c.getApplicationContext();
        com.google.firebase.messaging.FirebaseMessaging.getInstance()
            .subscribeToTopic("svtp_updates_"+EDITION)
            .addOnSuccessListener(unused->prefs(app).edit().putBoolean("subscribed",true).putInt("subscriptionBuild",BuildConfig.VERSION_CODE).apply())
            .addOnFailureListener(error->android.util.Log.w("ReleaseAlert","FCM subscription failed: "+error.getClass().getSimpleName()));
    }

    static synchronized void receive(Context c,org.json.JSONObject result){
        int version=result.optInt("versionCode");
        if(version<prefs(c).getInt("pending",0) || version<=0 || !EDITION.equals(result.optString("edition")))return;
        prefs(c).edit().putInt("pending",version).putString("latest",result.toString()).apply();
        if(version<=BuildConfig.VERSION_CODE){cancel(c);return;}
        if(!hidden(c,version))post(c,version,result.optString("versionName",String.valueOf(version)));
    }

    private static void post(Context c,int version,String name){
        if(prefs(c).getInt("notified",0)==version)return;
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        if(!manager.areNotificationsEnabled())return;
        channel(c);
        if(manager.getNotificationChannel(CHANNEL).getImportance()==NotificationManager.IMPORTANCE_NONE)return;
        int flags=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open=PendingIntent.getActivity(c,ID,new Intent(c,CoachActivity.class).setAction(OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),flags);
        PendingIntent close=PendingIntent.getBroadcast(c,version,new Intent(c,ReleaseAlert.class).putExtra("version",version),flags);
        Notification notice=new Notification.Builder(c,CHANNEL).setSmallIcon(R.drawable.ui_download)
            .setContentTitle(name.isEmpty()?"Доступно обновление":"Вышла новая версия "+name).setContentText("Нажмите, чтобы обновить приложение")
            .setCategory(Notification.CATEGORY_STATUS)
            .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(open)
            .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"× Закрыть",close).build()).build();
        try{manager.notify(ID,notice);prefs(c).edit().putInt("notified",version).apply();}catch(SecurityException ignored){}
    }
}
