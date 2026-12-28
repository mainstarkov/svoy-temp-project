package ru.svoytemp.coach;

import android.app.job.*;
import android.content.*;
import org.json.JSONObject;

public final class ReleaseJob extends JobService {
    static void schedule(Context context){
        JobScheduler scheduler=context.getSystemService(JobScheduler.class);
        JobInfo current=scheduler.getPendingJob(724);
        if(current==null || current.getIntervalMillis()!=15*60*1000L)
            scheduler.schedule(new JobInfo.Builder(724,new ComponentName(context,ReleaseJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15*60*1000L).setPersisted(true).build());
    }
    private volatile JobParameters active;
    @Override public boolean onStartJob(JobParameters params){
        active=params;
        new Thread(()->{
            try{
                if(!ReleaseAlert.enabled(this))return;
                ReleaseAlert.subscribe(this);
                ReleaseAlert.retryPending(this);
                JSONObject result=CoachActivity.readAppUpdate(ReleaseAlert.ORIGIN,ReleaseAlert.EDITION);
                if(active==params)ReleaseAlert.receive(this,result);
            }catch(Exception ignored){ /* Retry on next scheduled check. */ }
            finally{if(active==params)jobFinished(params,false);}
        }).start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){active=null;return true;}
}
