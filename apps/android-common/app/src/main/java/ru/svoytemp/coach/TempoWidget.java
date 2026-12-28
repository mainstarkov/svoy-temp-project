package ru.svoytemp.coach;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.widget.RemoteViews;
import java.time.LocalDate;

final class TempoWidget {
    static final String STEPS="ru.svoytemp.widget.STEPS";
    private static final int[] cells={R.id.tw_a,R.id.tw_b,R.id.tw_c};
    private static final int FLAGS=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;
    private static SharedPreferences prefs(Context c){
        return c.getSharedPreferences("coach_overview_widget",Context.MODE_PRIVATE);
    }
    private static final int[] previous={R.id.tw_prev0,R.id.tw_prev1,R.id.tw_prev2};
    private static final int[] controls={R.id.tw_controls0,R.id.tw_controls1,R.id.tw_controls2};
    private static final String AUTO="rotate";
    static SharedPreferences settings(Context c){
        return c.getSharedPreferences("tempo_widget_options",Context.MODE_PRIVATE);
    }
    static boolean rotates(Context c){return settings(c).getBoolean(AUTO,false);}
    static int interval(Context c){
        int seconds=settings(c).getInt("seconds",15);
        return seconds==30||seconds==60?seconds:15;
    }
    static void setRotation(Context c,boolean enabled,int seconds){
        settings(c).edit().putBoolean(AUTO,enabled).putInt("seconds",seconds).apply();
        CoachOverviewWidget.refresh(c);
    }
    static String pageKey(int id){return "card."+id;}
    static int layout(Context c,boolean auto){
        if(!auto)return R.layout.tempo_widget;
        switch(interval(c)){
            case 30:return R.layout.tempo_widget_auto_30;
            case 60:return R.layout.tempo_widget_auto_60;
            default:return R.layout.tempo_widget_auto;
        }
    }
    static void unread(Context c,int count){
        if(prefs(c).getInt("unread",-1)==count)return;
        prefs(c).edit().putInt("unread",count).apply();
        CoachOverviewWidget.refresh(c);
    }
    private static android.graphics.Bitmap mascot;
    static android.graphics.Bitmap foxSprite(Context c){
        if(mascot==null){
            try(java.io.InputStream stream=c.getAssets().open("tower.png")){
                android.graphics.BitmapRegionDecoder decoder=android.graphics.BitmapRegionDecoder.newInstance(stream,false);
                android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
                options.inSampleSize=2;
                mascot=decoder.decodeRegion(new android.graphics.Rect(934,22,1247,394),options);
                decoder.recycle();
            }catch(java.io.IOException e){android.util.Log.w("TempoWidget","Fox sprite unavailable",e);}
        }
        return mascot;
    }
    static final String SCHEDULE="ru.svoytemp.widget.SCHEDULE";
    static void schedule(Context c,java.util.TreeMap<Long,Long> times,int pending,String details){
        StringBuilder rows=new StringBuilder();
        for(java.util.Map.Entry<Long,Long> slot:times.entrySet()){
            rows.append(slot.getKey()).append(",").append(slot.getValue()).append(";");
        }
        SharedPreferences data=prefs(c);
        if(details.equals(data.getString("details",null)) && rows.toString().equals(data.getString("slots",null)) && pending==data.getInt("pending",-1))return;
        data.edit().putString("details",details).putString("slots",rows.toString()).putInt("pending",pending).apply();
        CoachOverviewWidget.refresh(c);
    }
    static String next(String slots,long now){
        if(slots==null)return "Расписание";
        java.time.ZoneId zone=java.time.ZoneId.of("Europe/Moscow");
        LocalDate today=java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        for(String row:slots.split(";")){
            int at=row.indexOf(',');
            if(at<1)continue;
            try{
                long start=Long.parseLong(row.substring(0,at)), end=Long.parseLong(row.substring(at+1));
                if(end<=now)continue;
                java.time.ZonedDateTime date=java.time.Instant.ofEpochMilli(start<=now?end:start).atZone(zone);
                String clock=date.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
                if(start<=now)return "До "+clock;
                LocalDate day=date.toLocalDate();
                return (day.equals(today)?"Сегодня":day.equals(today.plusDays(1))?"Завтра":
                    day.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM")))+" "+clock;
            }catch(NumberFormatException ignored){}
        }
        return "Нет записей";
    }
    static void render(Context c,AppWidgetManager manager,int id){
        android.os.Bundle options=manager.getAppWidgetOptions(id);
        android.appwidget.AppWidgetProviderInfo info=manager.getAppWidgetInfo(id);
        String provider=info==null?"":info.provider.getClassName();
        boolean square=provider.endsWith("$Square"),wide=provider.endsWith("$Wide");
        boolean portrait=c.getResources().getConfiguration().orientation==1;
        int width=options.getInt(portrait?AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH:AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH,square?160:300);
        int height=options.getInt(portrait?AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT:AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,square||wide?150:64);
        if(width<=0)width=square?160:300;
        if(height<=0)height=square||wide?150:64;
        boolean auto=rotates(c);
        RemoteViews view=views(c,width,height,System.currentTimeMillis(),auto);
        if(!auto)view.setDisplayedChild(R.id.tw_pages,settings(c).getInt(pageKey(id),0));
        int[][] edges={{R.id.tw_prev0,R.id.tw_next0},{R.id.tw_prev1,R.id.tw_next1},{R.id.tw_prev2,R.id.tw_next2}};
        for(int page=0;page<3;page++)for(int side=0;side<2;side++){
            int target=(page+(side==1?1:2))%3;
            Intent flip=new Intent(c,CoachOverviewWidget.class).setAction(FLIP)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .setData(android.net.Uri.parse("tempo://widget/"+id+"/page/"+target+"/"+side))
                .putExtra("direction",side==1?1:-1)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id).putExtra("page",target);
            view.setOnClickPendingIntent(edges[page][side],PendingIntent.getBroadcast(c,0,flip,FLAGS));
        }
        manager.updateAppWidget(id,view);
    }
    static final String PINNED="ru.svoytemp.widget.PINNED";
    static PendingIntent confirmation(Context c,int index,int page){
        // Android fills in EXTRA_APPWIDGET_ID only after the launcher has accepted the pin.
        Intent callback=new Intent(c,CoachOverviewWidget.class).setAction(PINNED)
                .setData(android.net.Uri.parse("tempo://widget/pinned/"+index+"/"+page))
                .putExtra("type",index).putExtra("page",page);
        int flags=PendingIntent.FLAG_ONE_SHOT|PendingIntent.FLAG_CANCEL_CURRENT;
        if(android.os.Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
        return PendingIntent.getBroadcast(c,0,callback,flags);
    }
    static final String FLIP="ru.svoytemp.widget.FLIP";
    static RemoteViews views(Context c,int width,int height,long now){
        return views(c,width,height,now,rotates(c));
    }
    static RemoteViews views(Context c,int width,int height,long now,boolean auto){
        return makeViews(c,width,height,now,auto,true);
    }
    static RemoteViews preview(Context c,int size,int page){
        RemoteViews sample=makeViews(c,size==0?160:320,size==1?64:160,System.currentTimeMillis(),false,false);
        sample.setDisplayedChild(R.id.tw_pages,page);
        return sample;
    }
    private static RemoteViews makeViews(Context c,int width,int height,long now,boolean auto,boolean interactive){
        RemoteViews v=new RemoteViews(c.getPackageName(),layout(c,auto));
        SharedPreferences data=prefs(c);
        boolean coach=BuildConfig.COACH_EDITION;
        int pending=data.getInt("pending",-1), unread=data.getInt("unread",-1);
        String slots=data.getString("slots",null), slot=next(slots,now);
        int space=slot.indexOf(' ');
        boolean hasTime=slot.contains(":");
        String detail="Расписание";
        if(hasTime){
            detail="Тренировка";
            try{
                org.json.JSONObject info=new org.json.JSONObject(data.getString("details","{}"));
                for(String pair:slots.split(";")){
                    String[] range=pair.split(",");
                    if(range.length!=2||Long.parseLong(range[1])<=now)continue;
                    org.json.JSONArray item=info.optJSONArray(range[0]);
                    if(item!=null){
                        String sport=item.optString(0).replaceAll("\\s+"," ").trim();
                        detail=(sport.isEmpty()?"Тренировка":sport)+" · "+item.optInt(1)+" мин";
                    }
                    break;
                }
            }catch(org.json.JSONException|NumberFormatException ignored){}
        }
        boolean steps=PhoneSteps.enabled(c)&&PhoneSteps.permitted(c);
        long stepsToday=Math.max(0,PhoneSteps.history(c).getLong(LocalDate.now().toString(),0));
        java.text.NumberFormat numbers=java.text.NumberFormat.getIntegerInstance(java.util.Locale.forLanguageTag("ru"));
        boolean replyFirst=!coach && !hasTime && pending>0;
        boolean compact=width<225 || WidgetArtwork.isStrip(height) && width<300;
        String messages=compact?plural(unread,"новое","новых","новых"):
                plural(unread,"новое сообщение","новых сообщения","новых сообщений");
        String[][] cards={
            {hasTime?(slot.startsWith("До ")?"Идёт до":slot.substring(0,space)):
                    replyFirst?"Заявки":"Тренировки",
             hasTime?slot.substring(space+1):replyFirst?numbers.format(pending):slots==null?"Открыть":slot,
             hasTime?detail:replyFirst?"Ждут ответа":"Расписание"},
            coach?new String[]{"Заявки",pending<0?"Открыть":numbers.format(pending),
                    pending<0?"Мои заявки":pending==0?"Все разобраны":"Ждут ответа"}:
                  new String[]{"Шаги за день",steps?numbers.format(stepsToday):"Включить",
                          steps?"≈ "+numbers.format(Math.round(stepsToday*.04))+" ккал":"Шагомер"},
            {unread>0?"Чаты":"Сообщения",unread<0?"Открыть":numbers.format(unread),
                    unread==0?"Всё прочитано":unread<0?"Чаты":messages}
        };
        int inset=WidgetArtwork.isStrip(height)?Math.round(Math.max(0,(height-44)*.5f)*c.getResources().getDisplayMetrics().density):0;
        for(int i=0;i<3;i++){
            Intent open=new Intent(c,CoachActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if(i==2)open.putExtra(ChatNotificationJob.OPEN_CHATS,true);
            else if(i==1&&!coach)open.putExtra(STEPS,true);
            else open.putExtra(SCHEDULE,i==1||replyFirst?"requests":"all");
            boolean narrow=WidgetArtwork.isStrip(height)&&width<150;
            v.setViewVisibility(previous[i],narrow?android.view.View.GONE:android.view.View.VISIBLE);
            v.setViewPadding(controls[i],0,0,0,inset);
            String[] card=cards[i];
            v.setImageViewBitmap(cells[i],new WidgetArtwork(c,width,height,i).draw(card[0],card[1],card[2]));
            String action=i==2?"Открыть чаты":i==1&&!coach?"Открыть активность":
                    i==1||replyFirst?"Открыть заявки":"Открыть расписание";
            v.setContentDescription(cells[i],android.text.TextUtils.join(", ",card)+". "+action);
            if(interactive)v.setOnClickPendingIntent(cells[i],PendingIntent.getActivity(c,840+i,open,FLAGS));
        }
        return v;
    }
    static String plural(int n,String one,String few,String many){
        if(n%100>=11 && n%100<=14)return many;
        if(n%10==1)return one;
        return n%10>=2 && n%10<=4?few:many;
    }
}
