package ru.svoytemp.coach;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;

import static android.content.pm.PackageManager.*;

/** Alternate by local calendar day. Only launcher aliases change, never the OAuth target. */
public final class DailyIcon extends BroadcastReceiver {
    static boolean alternate(LocalDate day) {
        return (day.toEpochDay() & 1) != 0;
    }

    @Override public void onReceive(Context context, Intent intent) {
        sync(context);
    }

    static void sync(Context context) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        boolean second = alternate(today);
        ComponentName first = new ComponentName(context, DailyIcon.class.getPackage().getName()+".DayOne");
        ComponentName other = new ComponentName(context, DailyIcon.class.getPackage().getName()+".DayTwo");
        PackageManager pm = context.getPackageManager();
        if (enabled(pm,first,true)==second || enabled(pm,other,false)!=second) {
            ComponentName show = second ? other : first;
            ComponentName hide = second ? first : other;
            if (Build.VERSION.SDK_INT >= 33) {
                pm.setComponentEnabledSettings(Arrays.asList(
                    new ComponentEnabledSetting(show, COMPONENT_ENABLED_STATE_ENABLED,DONT_KILL_APP),
                    new ComponentEnabledSetting(hide, COMPONENT_ENABLED_STATE_DISABLED,DONT_KILL_APP)));
            } else {
                // Older launchers must always see at least one entry.
                pm.setComponentEnabledSetting(show,COMPONENT_ENABLED_STATE_ENABLED,DONT_KILL_APP);
                pm.setComponentEnabledSetting(hide,COMPONENT_ENABLED_STATE_DISABLED,DONT_KILL_APP);
            }
        }
        PendingIntent alarm = PendingIntent.getBroadcast(context,0,new Intent(context,DailyIcon.class),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        long midnight = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        context.getSystemService(AlarmManager.class).set(AlarmManager.RTC,midnight,alarm);
    }

    private static boolean enabled(PackageManager pm, ComponentName alias, boolean defaultValue) {
        int state=pm.getComponentEnabledSetting(alias);
        return state==COMPONENT_ENABLED_STATE_DEFAULT ? defaultValue : state==COMPONENT_ENABLED_STATE_ENABLED;
    }
}
