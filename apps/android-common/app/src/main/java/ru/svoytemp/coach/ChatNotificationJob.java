package ru.svoytemp.coach;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

public final class ChatNotificationJob extends JobService {
    private static final int JOB_ID=721;
    private static final int IMMEDIATE_JOB_ID=722;
    private static final String DEFAULT_CHAT="svoy_chat_soft_chime";
    static String channelId(Context c){
        return c.getSharedPreferences("chat_alerts",0).getString("channel",DEFAULT_CHAT);
    }
    static boolean selectAlert(Context c,int audio,String label){
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        NotificationChannel current=ensureChatChannel(c);
        if(current.getImportance()<NotificationManager.IMPORTANCE_DEFAULT || current.getSound()==null)return false;
        String raw=c.getResources().getResourceEntryName(audio);
        String id=raw.equals("chat_soft_chime")?DEFAULT_CHAT:"svoy_tone_"+raw;
        Uri uri=Uri.parse("android.resource://"+c.getPackageName()+"/raw/"+raw);
        NotificationChannel target=manager.getNotificationChannel(id);
        if(target==null){
            target=new NotificationChannel(id,"Сообщения · "+label,current.getImportance());
            target.setSound(uri,current.getAudioAttributes());
            target.setShowBadge(current.canShowBadge());
            target.setVibrationPattern(current.getVibrationPattern());
            target.enableVibration(current.shouldVibrate());
            target.setLockscreenVisibility(current.getLockscreenVisibility());
            manager.createNotificationChannel(target);
            target=manager.getNotificationChannel(id);
        }
        if(target==null || target.getImportance()<NotificationManager.IMPORTANCE_DEFAULT || target.getSound()==null)return false;
        c.getSharedPreferences("chat_alerts",0).edit().putString("channel",id).apply();
        return uri.equals(target.getSound());
    }
    static final String OPEN_CHATS="ru.svoytemp.open_chats";
    private final java.util.Map<Integer,JobParameters> activeJobs=new java.util.HashMap<>();

    static void schedule(Context context, String origin) {
        if (!canNotify(context)) return;
        JobScheduler scheduler=context.getSystemService(JobScheduler.class);
        android.os.PersistableBundle options=new android.os.PersistableBundle();
        options.putBoolean("coach", "https://coach.svtp.duckdns.org".equals(origin));
        ComponentName service=new ComponentName(context,ChatNotificationJob.class);
        if (scheduler.getPendingJob(JOB_ID)==null) {
            scheduler.schedule(new JobInfo.Builder(JOB_ID,service).setExtras(options)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15*60*1000L).setPersisted(true).build());
        }
        if (scheduler.getPendingJob(IMMEDIATE_JOB_ID)==null) {
            scheduler.schedule(new JobInfo.Builder(IMMEDIATE_JOB_ID,service).setExtras(options)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build());
        }
    }

    static void cancel(Context context) {
        JobScheduler scheduler=context.getSystemService(JobScheduler.class);
        scheduler.cancel(JOB_ID);
        scheduler.cancel(IMMEDIATE_JOB_ID);
    }

    static String seenStore(boolean coach) {
        return coach?"coach_chat_background":"chat_background";
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (!canNotify(this)) return false;
        int jobId=params.getJobId();
        boolean coach=params.getExtras().getBoolean("coach");
        String origin=coach?"https://coach.svtp.duckdns.org":"https://svtp.duckdns.org";
        activeJobs.put(jobId,params);
        new Thread(()->{
            JSONArray dialogs=null;
            boolean expired=false;
            try { dialogs=(JSONArray)new SvoyApi(origin).json("/api/chats",null); }
            catch (SvoyApi.Failure error) { expired=error.status==401; }
            catch (Exception ignored) { /* The next scheduled run can retry. */ }
            JSONArray result=dialogs;
            boolean signedOut=expired;
            new Handler(Looper.getMainLooper()).post(()->{
                if (activeJobs.get(jobId)!=params) return;
                activeJobs.remove(jobId);
                if (result!=null) checkUnread(result,coach);
                jobFinished(params,false);
                if (signedOut) cancel(this);
            });
        },"svoy-background-chats").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        activeJobs.remove(params.getJobId(),params);
        return true;
    }

    private void checkUnread(JSONArray dialogs,boolean coach) {
        android.content.SharedPreferences seen=getSharedPreferences(seenStore(coach),MODE_PRIVATE);
        android.content.SharedPreferences.Editor next=seen.edit().clear();
        boolean newMessage=false;
        int unread=0;
        for (int i=0;i<dialogs.length();i++) {
            JSONObject dialog=dialogs.optJSONObject(i);
            if (dialog==null || dialog.optInt("unread")<=0) continue;
            unread+=dialog.optInt("unread");
            JSONObject peer=dialog.optJSONObject("peer");
            JSONObject last=dialog.optJSONObject("last");
            if (peer==null || last==null) continue;
            String id=peer.optString("id"), message=last.optString("id");
            if (id.isEmpty() || message.isEmpty()) continue;
            next.putString(id,message);
            if (!message.equals(seen.getString(id,""))) newMessage=true;
        }
        next.apply();
        if (newMessage) notifyMessage(this,coach,unread);
        else updateBadge(this,coach,unread);
    }

    static boolean canNotify(Context context) {
        return (Build.VERSION.SDK_INT<33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)
            && context.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    static boolean chatAlertsEnabled(Context context) {
        if (!canNotify(context)) return false;
        NotificationChannel channel=ensureChatChannel(context);
        return channel==null || channel.getImportance()>=NotificationManager.IMPORTANCE_DEFAULT
            && channel.getSound()!=null;
    }

    static void notifyMessage(Context context,boolean coach,int unread) {
        TempoWidget.unread(context,unread);
        postNotification(context,coach,unread,true);
    }

    static int unreadCount(JSONArray dialogs) {
        int count = 0;
        for (int i = 0; i < dialogs.length(); i++) {
            JSONObject dialog = dialogs.optJSONObject(i);
            if (dialog != null) count += Math.max(0, dialog.optInt("unread"));
        }
        return count;
    }

    static void updateBadge(Context context, boolean coach, int unread) {
        TempoWidget.unread(context,unread);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (unread == 0) {
            manager.cancel(21);
            return;
        }
        for (android.service.notification.StatusBarNotification active : manager.getActiveNotifications()) {
            if (active.getId() != 21) continue;
            if (active.getNotification().number == unread) return;
            break;
        }
        postNotification(context, coach, unread, false);
    }

    static NotificationChannel ensureChatChannel(Context context) {
        NotificationManager manager=context.getSystemService(NotificationManager.class);
        NotificationChannel channel=manager.getNotificationChannel(channelId(context));
        if (channel!=null) return channel;

        // A distinct channel applies the selected sound on existing installs, too.
        NotificationChannel previous=manager.getNotificationChannel("svoy_chat_tactile");
        if(previous==null)previous=manager.getNotificationChannel("svoy_chat_two_drops");
        if(previous==null)previous=manager.getNotificationChannel("svoy_chat_messages");
        int importance=previous==null?NotificationManager.IMPORTANCE_HIGH:previous.getImportance();
        channel=new NotificationChannel(DEFAULT_CHAT,"Сообщения",importance);
        channel.setShowBadge(previous==null || previous.canShowBadge());
        Uri sound=Uri.parse("android.resource://"+context.getPackageName()+"/raw/chat_soft_chime");
        channel.setSound(previous!=null && previous.getSound()==null?null:sound,
            new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        channel.setVibrationPattern(new long[]{0, 35});
        channel.enableVibration(previous!=null && previous.shouldVibrate());
        manager.createNotificationChannel(channel);
        return channel;
    }

    private static void postNotification(Context context,boolean coach,int unread,boolean alert) {
        if (!canNotify(context)) return;
        NotificationManager manager=context.getSystemService(NotificationManager.class);
        String channel=ensureChatChannel(context).getId();
        Intent launch=new Intent(context,CoachActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(OPEN_CHATS,true);
        PendingIntent target=PendingIntent.getActivity(context,0,launch,
            PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder card = new Notification.Builder(context,channel)
            .setSmallIcon(R.drawable.ui_chats).setContentTitle(coach?"Тренерская":"Свой темп")
            .setContentText(unread==1?"Новое сообщение":"Непрочитанные сообщения ("+unread+")")
            .setNumber(unread)
            .setOnlyAlertOnce(!alert).setContentIntent(target).setAutoCancel(false);
        if (!alert) card.setGroup("svoy-unread").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY);
        manager.notify(21, card.build());
    }
}
