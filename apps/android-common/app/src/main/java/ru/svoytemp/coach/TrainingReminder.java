package ru.svoytemp.coach;

import android.app.*;
import android.content.*;
import java.time.*;

public final class TrainingReminder extends BroadcastReceiver {
    private static final String CHANNEL = "training_ideas";
    private static final String REMINDER_CHANNEL = "training_ideas_tactile";
    private static final String[] COPY = {
        "Свободный вечер? Подберите тренировку рядом с домом.",
        "Начните с одного занятия. Найдите тренера по любимому виду спорта.",
        "Хочется попробовать новый спорт? Посмотрите анкеты тренеров.",
        "Планируете активную неделю? Выберите удобное время для занятия.",
        "Плавание, бокс или фитнес? Посмотрите, кто тренирует поблизости.",
        "Тренировка после работы? Начните поиск с вашей станции метро.",
        "Давно хотели вернуться к тренировкам? Найдите тренера для своего уровня.",
        "Выберите район на карте и посмотрите, где можно позаниматься.",
        "Хотите заниматься с друзьями? Посмотрите групповые тренировки.",
        "Есть время на себя? Подберите тренера и договоритесь о занятии."
    };

    static boolean enabled(Context context) {
        return context.getSharedPreferences(CHANNEL, 0).getBoolean("enabled", true);
    }

    static void enable(Context context, boolean enabled) {
        context.getSharedPreferences(CHANNEL, 0).edit().putBoolean("enabled", enabled).apply();
        schedule(context);
    }

    static void schedule(Context context) {
        if (BuildConfig.COACH_EDITION) return;
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        for (android.service.notification.StatusBarNotification active : notifications.getActiveNotifications()) {
            if (active.getId() == 562 && CHANNEL.equals(active.getNotification().getChannelId()))
                notifications.cancel(562);
        }
        if (!enabled(context)) notifications.cancel(562);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Europe/Moscow"));
        ZonedDateTime next = now.toLocalDate().atTime(17, 0).atZone(now.getZone());
        if (!next.isAfter(now)) next = next.plusHours(2);
        if (!next.isAfter(now)) next = next.plusDays(1).minusHours(2);
        long due = next.toInstant().toEpochMilli();
        PendingIntent alarm = PendingIntent.getBroadcast(context, 560,
            new Intent(context, TrainingReminder.class).putExtra("due", due),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        alarms.cancel(alarm);
        if (enabled(context)) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, alarm);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if(Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction()))
            PhoneSteps.restore(context);
        if (BuildConfig.COACH_EDITION || !enabled(context)) return;
        schedule(context);
        long due = intent.getLongExtra("due", 0);
        long delay = System.currentTimeMillis() - due;
        if (due == 0 || delay < 0 || delay >= Duration.ofHours(1).toMillis()) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        NotificationChannel previous = manager.getNotificationChannel("training_ideas_no_badge");
        if(previous==null)previous=manager.getNotificationChannel(CHANNEL);
        int importance = previous == null ? NotificationManager.IMPORTANCE_DEFAULT : previous.getImportance();
        NotificationChannel channel = new NotificationChannel(REMINDER_CHANNEL, "Идеи для тренировок", importance);
        channel.setShowBadge(false);
        if(previous!=null)channel.setSound(previous.getSound(),previous.getAudioAttributes());
        channel.setVibrationPattern(new long[]{0, 35});
        channel.enableVibration(true);
        manager.createNotificationChannel(channel);
        android.content.SharedPreferences prefs = context.getSharedPreferences(CHANNEL, 0);
        int index = Math.floorMod(prefs.getInt("index", 0), COPY.length);
        PendingIntent open = PendingIntent.getActivity(context, 561, new Intent(context, CoachActivity.class)
            .putExtra("open-training-search", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(562, new Notification.Builder(context, REMINDER_CHANNEL)
            .setSmallIcon(R.drawable.ui_dumbbell).setColor(0xffbf480e)
            .setContentTitle("Свой темп · Идея для тренировки").setContentText(COPY[index])
            .setStyle(new Notification.BigTextStyle().bigText(COPY[index]))
            .addAction(new Notification.Action.Builder(R.drawable.ui_clock, "Выбрать тренировку", open).build())
            .setContentIntent(open).setAutoCancel(true).build());
        prefs.edit().putInt("index", index + 1).apply();
    }
}
