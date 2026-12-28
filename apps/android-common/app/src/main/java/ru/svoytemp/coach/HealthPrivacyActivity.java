package ru.svoytemp.coach;

public final class HealthPrivacyActivity extends android.app.Activity {
    @Override public void onCreate(android.os.Bundle state){
        super.onCreate(state);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);
        android.widget.TextView copy=new android.widget.TextView(this);
        int padding=Math.round(24*getResources().getDisplayMetrics().density);
        copy.setPadding(padding,padding*2,padding,padding*2);
        copy.setTextSize(18);
        copy.setLineSpacing(0,1.25f);
        copy.setText("Свой темп · Данные активности\n\nШагомер использует датчик телефона и хранит дневные суммы локально. При подсчёте удаляются записи старше семи дней. Остановить шагомер можно на главной или в уведомлении. Калории рассчитаны приблизительно по числу шагов.\n\nС вашего разрешения приложение читает из Health Connect количество шагов и активные калории за последние семь дней. Вы можете разрешить доступ к каждому показателю отдельно.\n\nПоказатели отображаются только на этом устройстве. Мы не сохраняем их в аккаунте, не отправляем на сервер и не передаём тренеру.\n\nРазрешения можно отозвать в настройках Health Connect. Это не повлияет на запись и переписку.");
        scroll.addView(copy);
        setContentView(scroll);
    }
}
