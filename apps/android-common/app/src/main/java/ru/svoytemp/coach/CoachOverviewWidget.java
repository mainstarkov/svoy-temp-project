package ru.svoytemp.coach;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

public class CoachOverviewWidget extends AppWidgetProvider {
    public static final class Square extends CoachOverviewWidget {}
    public static final class Wide extends CoachOverviewWidget {}
    static final Class<?>[] TYPES={Square.class,CoachOverviewWidget.class,Wide.class};
    static boolean installed(Context c){return hasOther(c,0);}
    static boolean hasOther(Context c,int except){
        AppWidgetManager manager=AppWidgetManager.getInstance(c);
        if(manager==null)return false;
        for(Class<?> type:TYPES){
            ComponentName provider=new ComponentName(c,type);
            for(int id:manager.getAppWidgetIds(provider)){
                if(id<=0 || id==except)continue;
                android.appwidget.AppWidgetProviderInfo info=manager.getAppWidgetInfo(id);
                if(info==null || !provider.equals(info.provider))continue;
                android.os.Bundle options=manager.getAppWidgetOptions(id);
                if(options==null)continue;
                int host=options.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,0);
                if(host!=0 && (host & android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)==0)continue;
                // Launchers may allocate IDs for previews before actually sizing a widget.
                if(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)>0 &&
                   options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)>0)return true;
            }
        }
        return false;
    }
    private static SharedPreferences cache(Context context){
        return context.getSharedPreferences("coach_overview_widget",Context.MODE_PRIVATE);
    }

    static void clear(Context context){
        cache(context).edit().clear().apply();
        refresh(context);
    }

    static void refresh(Context context){
        AppWidgetManager manager=AppWidgetManager.getInstance(context);
        if(manager==null)return;
        for(Class<?> type:TYPES){
            int[] ids=manager.getAppWidgetIds(new ComponentName(context,type));
            if(ids.length>0)render(context,manager,ids);
        }
    }

    @Override public void onReceive(Context c,Intent intent){
        boolean pinned=TempoWidget.PINNED.equals(intent.getAction());
        if(pinned||TempoWidget.FLIP.equals(intent.getAction())){
            int id=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,-1);
            AppWidgetManager manager=AppWidgetManager.getInstance(c);
            if(id<=0 || manager==null)return;
            android.appwidget.AppWidgetProviderInfo info=manager.getAppWidgetInfo(id);
            if(info==null || !c.getPackageName().equals(info.provider.getPackageName()))return;
            int page=intent.getIntExtra("page",-1);
            if(page<0||page>2)return;
            if(pinned){
                int type=intent.getIntExtra("type",-1);
                if(type<0 || type>=TYPES.length || !new ComponentName(c,TYPES[type]).equals(info.provider))return;
            }
            boolean auto=TempoWidget.rotates(c);
            if(!auto){
                // A second quick tap may arrive before the launcher has drawn the first one.
                String key=TempoWidget.pageKey(id);
                int direction=intent.getIntExtra("direction",0);
                SharedPreferences settings=TempoWidget.settings(c);
                if(!pinned && (direction==1||direction==-1) && settings.contains(key))
                    page=Math.floorMod(settings.getInt(key,0)+direction,3);
                settings.edit().putInt(key,page).apply();
            }
            RemoteViews change=new RemoteViews(c.getPackageName(),TempoWidget.layout(c,auto));
            change.setDisplayedChild(R.id.tw_pages,page);
            if(pinned){
                TempoWidget.render(c,manager,id);
                android.widget.Toast.makeText(c,"Виджет добавлен. Проверьте страницы главного экрана.",android.widget.Toast.LENGTH_LONG).show();
            }
            if(!pinned||auto)manager.partiallyUpdateAppWidget(id,change);
            return;
        }
        if(Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())){refresh(c);return;}
        super.onReceive(c,intent);
    }
    @Override public void onDeleted(Context c,int[] ids){
        SharedPreferences.Editor edit=TempoWidget.settings(c).edit();
        for(int id:ids)edit.remove(TempoWidget.pageKey(id));
        edit.apply();
        super.onDeleted(c,ids);
    }
    @Override public void onUpdate(Context context,AppWidgetManager manager,int[] ids){
        render(context,manager,ids);
    }

    @Override public void onAppWidgetOptionsChanged(Context c,AppWidgetManager manager,int id,android.os.Bundle options){
        render(c,manager,new int[]{id});
    }
    private static void render(Context context,AppWidgetManager manager,int[] ids){
        for(int id:ids)TempoWidget.render(context,manager,id);
    }
}
