package ru.svoytemp.coach;

import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneId;

public final class PhoneSteps extends Service implements SensorEventListener {
    static final String ACCESS="android.permission.ACTIVITY_RECOGNITION";
    static boolean running;
    private final android.os.Handler widgetHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean refreshPending;
    private final Runnable updateWidget=()->{
        refreshPending=false;
        CoachOverviewWidget.refresh(this);
    };
    private SensorManager sensors;
    private SharedPreferences data;
    private int boot;

    static boolean enabled(Context c){
        return history(c).getBoolean("enabled",false);
    }
    static void disable(Context c){
        history(c).edit().putBoolean("enabled",false).remove("raw").apply();
        c.stopService(new Intent(c,PhoneSteps.class));
    }
    static void restore(Context c){
        if(running||!enabled(c)||!permitted(c))return;
        try{c.startForegroundService(new Intent(c,PhoneSteps.class));}
        catch(RuntimeException e){android.util.Log.w("PhoneSteps","Resume when foregrounded",e);}
    }
    static boolean permitted(Context c){
        return Build.VERSION.SDK_INT<29 || c.checkSelfPermission(ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
    static Sensor sensor(Context c){
        SensorManager m=c.getSystemService(SensorManager.class);
        Sensor s=m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER,true);
        if(s==null)s=m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        if(s==null)s=m.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR,true);
        return s!=null?s:m.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR);
    }
    static SharedPreferences history(Context c){
        return c.getSharedPreferences("phone_steps",MODE_PRIVATE);
    }
    static Long[] week(Context c,LocalDate today,boolean energy){
        SharedPreferences prefs=history(c);
        Long[] values=new Long[7];
        for(int i=0;i<7;i++){
            long count=prefs.getLong(today.minusDays(6-i).toString(),i==6?0:-1);
            if(count>=0)values[i]=energy?Math.round(count*0.04):count;
        }
        return values;
    }
    static Long[] hourly(Context context,LocalDate day){
        SharedPreferences prefs=history(context);
        Long[] values=new Long[24];
        for(int hour=0;hour<24;hour++){
            long count=prefs.getLong(hourKey(day,hour),-1);
            if(count>=0)values[hour]=count;
        }
        return values;
    }

    private static String hourKey(LocalDate day,int hour){
        return day+":hour:"+hour;
    }

    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        data=history(this);
        if(!permitted(this)|| (intent!=null && "stop".equals(intent.getAction()))){
            data.edit().remove("raw").putBoolean("enabled",false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if(running)return START_STICKY;
        if(!enabled(this)&&!(intent!=null&&"start".equals(intent.getAction()))){
            stopSelf();
            return START_NOT_STICKY;
        }
        try{
            NotificationChannel channel=new NotificationChannel("walking","Шагомер",NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null,null);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
            PendingIntent stop=PendingIntent.getService(this,0,new Intent(this,PhoneSteps.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
            startForeground(7109,new Notification.Builder(this,"walking").setSmallIcon(R.drawable.ui_steps)
                .setContentTitle("Шагомер включён").setContentText("Телефон считает шаги в фоне")
                .setOngoing(true).addAction(new Notification.Action.Builder(null,"Остановить",stop).build()).build());
            sensors=getSystemService(SensorManager.class);
            boot=android.provider.Settings.Global.getInt(getContentResolver(),"boot_count",-1);

            Sensor source=sensor(this);
            running=source!=null&&sensors.registerListener(this,source,SensorManager.SENSOR_DELAY_NORMAL);
            if(running)data.edit().putBoolean("enabled",true).apply();
        }catch(RuntimeException e){android.util.Log.w("PhoneSteps","Sensor unavailable",e);}
        if(!running){
            android.widget.Toast.makeText(this,"Не удалось включить шагомер",android.widget.Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }
        updateWidget.run();
        return START_STICKY;
    }
    @Override public void onSensorChanged(SensorEvent e){
        long lagMillis=Math.max(0,SystemClock.elapsedRealtimeNanos()-e.timestamp)/1_000_000;
        LocalDateTime time=Instant.ofEpochMilli(System.currentTimeMillis()-lagMillis)
            .atZone(ZoneId.systemDefault()).toLocalDateTime();
        record((long)e.values[0],e.sensor.getType()==Sensor.TYPE_STEP_DETECTOR,time);
    }
    private void record(long raw,boolean detector,LocalDateTime time){
        if(!running||!enabled(this))return;
        LocalDate day=time.toLocalDate();
        String key=day.toString();
        long previous=data.getLong("raw",-1);
        long delta=detector?1:
            previous<0||boot!=data.getInt("boot",-2)?0:Math.max(0,raw-previous);
        SharedPreferences.Editor edit=data.edit().putLong("raw",raw).putInt("boot",boot)
            .putLong(key,data.getLong(key,0)+delta);
        String hour=hourKey(day,time.getHour());
        edit.putLong(hour,data.getLong(hour,0)+delta);
        if(!data.contains(key)){
            for(String k:data.getAll().keySet())
                if(k.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}(:hour:[0-9]{1,2})?")
                    && k.substring(0,10).compareTo(day.minusDays(6).toString())<0)edit.remove(k);
        }
        edit.apply();
        if(!BuildConfig.COACH_EDITION&&!refreshPending){
            refreshPending=true;
            widgetHandler.postDelayed(updateWidget,5000);
        }
    }
    @Override public void onAccuracyChanged(Sensor s,int accuracy){}
    @Override public void onDestroy(){
        running=false;
        widgetHandler.removeCallbacks(updateWidget);
        updateWidget.run();
        if(sensors!=null)sensors.unregisterListener(this);
        super.onDestroy();
    }
}
