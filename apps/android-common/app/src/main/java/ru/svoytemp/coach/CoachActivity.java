package ru.svoytemp.coach;

import android.app.Activity;
import android.view.WindowManager;
import android.widget.RadioButton;
import android.animation.ValueAnimator;
import android.view.animation.PathInterpolator;
import android.app.AlertDialog;
import android.content.Context;

import android.content.Intent;
import android.provider.CalendarContract;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CoachActivity extends Activity {
    private int PAPER = 0xfff6f6f6;
    private int INK = 0xff1b1b1b;
    private int MUTED = 0xff575757;
    private static final int ACCENT = 0xffb63d08;
    private static final int ACCENT_LIGHT = 0xffff9449;
    private static final int ACCENT_RIPPLE = 0x33ed6016;
    private int PALE = 0xffffe9dc;
    private int WHITE = Color.WHITE;
    private int BORDER=0xffdedede;
    private boolean dark;
    private final android.util.LruCache<String,Bitmap> avatars=new android.util.LruCache<>(24);
    private static final int ERROR = 0xffa7222d;
    private static final int PHOTO_REQUEST = 7;
    private static final int CERTIFICATE_REQUEST = 8;

    private enum Role {
        ATHLETE("Спортсмен", "svtp.duckdns.org", "athlete"),
        COACH("Тренер", "coach.svtp.duckdns.org", "coach"),
        ADMIN("Администратор", "admin.svtp.duckdns.org", "");

        final String label, origin, apiRole;
        Role(String label, String host, String apiRole) {
            this.label = label;
            this.origin = "https://" + host;
            this.apiRole = apiRole;
        }
    }

    private interface Load<T> { T run() throws Exception; }
    private interface Result<T> { void accept(T value); }
    private interface JsonAction { JSONObject make(); }

    private final ExecutorService photoWorkers = Executors.newFixedThreadPool(2);
    private final ExecutorService io = Executors.newFixedThreadPool(3);

    private final ExecutorService draftUploads = Executors.newSingleThreadExecutor();
    private final ExecutorService stream = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Role role;
    private SvoyApi api;
    private JSONObject state = new JSONObject(), account;
    private LinearLayout root, body, footer;
    private ScrollView scroll;
    private TextView homeCompactSearch;
    private TextView homeTitle;
    private TextView status;
    private Runnable back;
    // Keep navigation data, never the old screen's view hierarchy.
    private final java.util.ArrayDeque<Runnable> tabHistory=new java.util.ArrayDeque<>();
    private java.util.function.Supplier<Runnable> currentRoute;
    private Runnable requestsOrigin, catalogOrigin, sportOrigin;
    private LocalDate calendarSelection;
    private int inboxMode;
    private String inboxQuery="";
    private int inboxOffset;

    private void resetNavigation(){
        tabHistory.clear();
        dockPosition=null;
        lastDockSelection=-1;
        currentRoute=null;
        requestsOrigin=catalogOrigin=sportOrigin=null;
        calendarSelection=null;
        inboxMode=inboxOffset=0;
        inboxQuery="";
    }

    private Runnable rememberPosition(Runnable render){
        int offset=scroll==null?0:scroll.getScrollY();
        return ()->{
            int before=screen;
            render.run();
            if(offset>0 && before!=screen){
                ScrollView target=scroll;
                target.post(()->{if(target==scroll)target.scrollTo(0,offset);});
            }
        };
    }

    private Runnable currentDestination(Runnable fallback){
        return rememberPosition(currentRoute==null?fallback:currentRoute.get());
    }
    private boolean returning;
    private String visibleTitle="";
    private Runnable refreshVisible;
    private int screen;
    private boolean foreground;
    private volatile HttpURLConnection events;
    private final java.util.concurrent.atomic.AtomicInteger eventGeneration = new java.util.concurrent.atomic.AtomicInteger(0);
    private boolean streamLive;
    private Result<String> photoResult;
    private Runnable pendingCamera;
    private FaceCameraDialog faceCamera;
    private android.media.MediaPlayer messageSound;
    private final java.util.Map<String,java.util.List<Result<Bitmap>>> avatarLoads=new java.util.HashMap<>();
    private final java.util.Map<String,JSONObject> catalogReviewCache=new java.util.HashMap<>();
    private final java.util.Map<String,java.util.List<LinearLayout>> catalogReviewWaiters=new java.util.HashMap<>();
    private Result<JSONArray> certificateResult;
    private boolean certificateDemo;

    private JSONObject athleteCatalog=new JSONObject();
    private JSONArray searchStops=new JSONArray();
    private String chosenSport="", chosenStation="";
    private int searchRadius=5;
    private boolean showAllTrainers, editingPreferredSport;
    private String practicePlace="У тренера";
    private final java.util.Map<String,String> lastUnreadByPeer=new java.util.HashMap<>();
    private boolean openTrainingSearch, widgetSteps;
    private String widgetSchedule;
    private void saveWidgetSchedule(){
        if(role==Role.ADMIN || account==null || !state.has("bookings"))return;
        String own=value(state.optJSONObject("user"),"id");
        if(own.isEmpty())return;
        JSONArray items=list(state,"bookings");
        java.util.TreeMap<Long,Long> times=new java.util.TreeMap<>();
        JSONObject details=new JSONObject();
        int pending=0;
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null || !own.equals(value(item,role==Role.COACH?"coachId":"athleteId")))continue;
            if(needsBookingReply(item)&&scheduleStart(item).isAfter(Instant.now()))pending++;
            if(!"confirmed".equals(value(item,"status")))continue;
            JSONObject lesson=item.optJSONObject("lesson");
            if(lesson!=null && lesson.optBoolean("finished"))continue;
            try{
                long start=Instant.parse(value(item,"time")).toEpochMilli();
                long end=start+60000L*Math.max(1,item.optInt("durationMinutes",60));
                if(end>System.currentTimeMillis()){
                    times.merge(start,end,Math::max);
                    details.put(Long.toString(start),new JSONArray().put(sessionSport(item)).put(Math.max(1,item.optInt("durationMinutes",60))));
                }
            }catch(org.json.JSONException|java.time.DateTimeException|ArithmeticException ignored){}
        }
        TempoWidget.schedule(this,times,pending,details.toString());
    }
    private boolean unreadPrimed, unreadLoading, notificationInboxRequested;
    private TextView chatTab;
    private String openPeer="";

    private static final int DEVICE_UNLOCK_REQUEST = 81;
    private boolean entryVerified;
    private boolean offlineEntry;
    private boolean connectionScreen;
    private boolean slowConnection;
    private int slowResponses;
    private TextView connectionBanner;
    private LinearLayout connectionOverlay;
    private String dismissedConnectionNotice="";
    private boolean changingPin;
    private Runnable afterEntryUnlock;
    private android.app.Dialog appLock;
    private android.os.CancellationSignal biometricPrompt;
    private Runnable credentialSuccess;

    private Runnable calendarDateCheck;

    private boolean internetAvailable() {
        android.net.ConnectivityManager manager=getSystemService(android.net.ConnectivityManager.class);
        android.net.NetworkCapabilities network=manager.getNetworkCapabilities(manager.getActiveNetwork());
        return network!=null&&network.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            &&network.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private boolean canUnlockOffline() {
        if(role==Role.ADMIN||!preference("appCodeConfigured",false))return false;
        String cookies=android.webkit.CookieManager.getInstance().getCookie(role.origin);
        if(cookies==null)return false;
        String session=role==Role.COACH?"aspart_coach=":"aspart=";
        for(String cookie:cookies.split(";")){
            String item=cookie.trim();
            if(item.startsWith(session)&&item.length()>session.length())return true;
        }
        return false;
    }

    private void updateConnectionBanner() {
        if(connectionBanner==null)return;
        boolean online=internetAvailable();
        String label=!online?"Нет сети. Проверьте подключение."
            :slowConnection?(vpnActive()?"Соединение медленное даже с VPN."
                :"Медленное соединение"):"";
        if(label.isEmpty())dismissedConnectionNotice="";
        boolean visible=refreshLesson==null&&entryVerified&&!connectionScreen&&account!=null&&!label.isEmpty()
            &&!label.equals(dismissedConnectionNotice);
        if(visible){
            if(!label.contentEquals(connectionBanner.getText()))connectionBanner.setText(label);
            if(connectionOverlay.getVisibility()!=View.VISIBLE){
                connectionOverlay.setVisibility(View.VISIBLE);
                if(ValueAnimator.areAnimatorsEnabled()){
                    connectionOverlay.setAlpha(0f);
                    connectionOverlay.setTranslationY(-dp(6));
                    connectionOverlay.animate().alpha(1f).translationY(0).setDuration(180).start();
                }
            }
        }else if(connectionOverlay.getVisibility()==View.VISIBLE){
            connectionOverlay.animate().cancel();
            connectionOverlay.setAlpha(1f);
            connectionOverlay.setTranslationY(0f);
            connectionOverlay.setVisibility(View.GONE);
        }
    }

    private void recordResponseTime(long elapsed) {
        if(elapsed>=2500){
            if(++slowResponses>=2)slowConnection=true;
        }else if(elapsed<1200){
            slowResponses=0;
            slowConnection=false;
        }
        updateConnectionBanner();
    }

    private boolean vpnActive() {
        android.net.ConnectivityManager manager=getSystemService(android.net.ConnectivityManager.class);
        android.net.NetworkCapabilities network=manager.getNetworkCapabilities(manager.getActiveNetwork());
        return network!=null&&network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
    }

    private View connectionSignal() {
        android.widget.FrameLayout art=new android.widget.FrameLayout(this);
        final int accent=accentText();
        View rings=new View(this) {
            private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

            private final long started = android.os.SystemClock.uptimeMillis();

            @Override protected void onDraw(android.graphics.Canvas canvas) {
                float x=getWidth()/2f, y=getHeight()/2f;
                boolean animate=ValueAnimator.areAnimatorsEnabled();
                paint.setColor(accent);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                float edge=Math.min(x,y)-dp(3);
                float source=dp(38);
                if(edge<=source)return;
                if(!animate){
                    paint.setStrokeWidth(dp(1.5f));
                    for(int i=1;i<=3;i++){
                        paint.setAlpha(100-i*22);
                        canvas.drawCircle(x,y,source+(edge-source)*i/4f,paint);
                    }
                    return;
                }
                long beat=(android.os.SystemClock.uptimeMillis()-started)%3400L;
                for(int i=0;i<3;i++){
                    float age=(beat-i*430L)/1900f;
                    if(age<0||age>=1)continue;
                    float travel=age*(1.3f-.3f*age);
                    float fade=(1-age)*(1-age);
                    paint.setAlpha(Math.round(164*fade*Math.min(1f,age*12f)));
                    paint.setStrokeWidth(dp(2f-.9f*age));
                    canvas.drawCircle(x,y,source+(edge-source)*travel,paint);
                }
                if(isShown()&&getWindowVisibility()==View.VISIBLE)postInvalidateOnAnimation();
            }
        };
        rings.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        art.addView(rings,new android.widget.FrameLayout.LayoutParams(-1,-1));
        ImageView logo=new ImageView(this);
        brandIcon(logo);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        art.addView(logo,new android.widget.FrameLayout.LayoutParams(dp(82),dp(82),Gravity.CENTER));
        return art;
    }

    private void showConnectionScreen() {
        showConnectionScreen(internetAvailable());
    }

    private void showConnectionScreen(boolean online) {
        page("Подключение",null);
        connectionScreen=true;
        updateConnectionBanner();
        root.getChildAt(0).setVisibility(View.GONE);
        body.setGravity(Gravity.CENTER);
        body.setPadding(dp(20),dp(20),dp(20),dp(26));
        LinearLayout panel=column();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        int width=Math.min(dp(420),Math.max(dp(160),getResources().getDisplayMetrics().widthPixels-dp(40)));
        body.addView(panel,new LinearLayout.LayoutParams(width,-2));
        panel.addView(connectionSignal(),new LinearLayout.LayoutParams(-1,dp(180)));

        TextView stateLabel=text(online?"Сервис недоступен":"Устройство офлайн",13,accentText(),true);
        stateLabel.setBackground(shape(PALE,24));
        stateLabel.setGravity(Gravity.CENTER);
        stateLabel.setPadding(dp(12),dp(6),dp(12),dp(6));
        panel.addView(stateLabel,new LinearLayout.LayoutParams(-2,-2));
        TextView title=text(online?"Не удалось подключиться":"Нет интернета",27,INK,true);
        title.setGravity(Gravity.CENTER);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        add(panel,title,12);
        TextView explanation=text(online
            ?"Возможно, на сервере временный сбой. Попробуйте подключиться ещё раз."
            :"Проверьте Wi-Fi или мобильный интернет. Когда связь вернётся, повторите подключение.",16,MUTED,false);
        explanation.setGravity(Gravity.CENTER);
        add(panel,explanation,10);

        LinearLayout feedback=row();
        feedback.setGravity(Gravity.CENTER);
        android.widget.ProgressBar spinner=new android.widget.ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(accentText()));
        feedback.addView(spinner,new LinearLayout.LayoutParams(dp(22),dp(22)));
        TextView connecting=text("  Подключаемся…",14,MUTED,false);
        connecting.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.addView(connecting);
        feedback.setVisibility(View.GONE);
        Button retry=button("Повторить подключение",true,()->{});
        retry.setOnClickListener(v->{
            if(!entryVerified&&canUnlockOffline()){
                afterEntryUnlock=()->activate(true);
                showAppLock();
            }else if(!internetAvailable()){
                if(online)showConnectionScreen(false);
                else {
                    feedback.setVisibility(View.VISIBLE);
                    spinner.setVisibility(View.GONE);
                    connecting.setText("Подключение пока не восстановилось");
                }
            }else{
                retry.setEnabled(false);
                feedback.setVisibility(View.VISIBLE);
                spinner.setVisibility(View.VISIBLE);
                connecting.setText("  Подключаемся…");
                activate(entryVerified);
            }
        });
        add(panel,retry,22);
        add(panel,feedback,12);
    }

    private void handleActivationFailure() {
        entryVerified=false;
        if(appLock!=null){appLock.dismiss();appLock=null;}
        showConnectionScreen();
    }

    private long nextSessionCheck;
    private boolean sessionCheckRunning;
    private void checkCurrentSession(){
        if(!foreground || !entryVerified || account==null || api==null || !internetAvailable()
            || sessionCheckRunning || android.os.SystemClock.elapsedRealtime()<nextSessionCheck)return;
        SvoyApi current=api;
        Role active=role;
        String accountId=value(account,"id");
        sessionCheckRunning=true;
        nextSessionCheck=android.os.SystemClock.elapsedRealtime()+30000;
        io.execute(()->{
            boolean invalid=false;
            try{
                JSONObject auth=(JSONObject)current.json("/api/auth/session",null);
                JSONObject identity=auth.optJSONObject("account");
                if(identity==null || !accountId.equals(value(identity,"id")))invalid=true;
                else {
                    JSONObject snapshot=(JSONObject)current.json("/api/state",null);
                    invalid=!hasRoleProfile(snapshot,active,identity);
                }
            }catch(SvoyApi.Failure error){invalid=error.status==401||error.status==403;}
            catch(Exception ignored){}
            boolean expired=invalid;
            ui.post(()->{
                sessionCheckRunning=false;
                if(expired && api==current && account!=null && accountId.equals(value(account,"id")))
                    clearExpiredSession();
            });
        });
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            refreshBrand();
            updateConnectionBanner();
            checkCurrentSession();
            refreshCoachReview();
            if(entryVerified && refreshActivity!=null && android.os.SystemClock.elapsedRealtime()>=activityRefreshAt)refreshActivity.run();
            if (refreshVisible != null && internetAvailable()) refreshVisible.run();
            if (calendarDateCheck != null) calendarDateCheck.run();
            refreshUnread();
            if (foreground) ui.postDelayed(this, streamLive ? 30000 : role == Role.ADMIN ? 6000 : 4000);
        }
    };

    private static final String TEXT_SCALE_PREFS = "accessibility";
    private static final String TEXT_SCALE_KEY = "textSizePercent";
    private android.content.res.Resources textResources;
    private boolean settingsVisible;

    @Override public android.content.res.Resources getResources() {
        return textResources!=null ? textResources : super.getResources();
    }

    private void applyTextScale(int percentage) {
        textResources=null;
        if (percentage==115 || percentage==130 || percentage==150) {
            android.content.res.Configuration config=new android.content.res.Configuration();
            config.fontScale=percentage/100f;
            textResources=getBaseContext().createConfigurationContext(config).getResources();
        }
    }

    @Override public void onCreate(Bundle saved) {
        applyTextScale(getSharedPreferences(TEXT_SCALE_PREFS,MODE_PRIVATE).getInt(TEXT_SCALE_KEY,0));
        super.onCreate(saved);
        ((PrivacyApp)getApplication()).restoreConsent();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        setupTheme();
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                this::handleSystemBack
            );
        }
        try (InputStream source=getAssets().open("athlete-catalog.json");
             ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[4096];
            int count;
            while ((count=source.read(buffer))!=-1) bytes.write(buffer,0,count);
            athleteCatalog=new JSONObject(new String(bytes.toByteArray(),StandardCharsets.UTF_8));
        } catch (Exception error) {
            android.util.Log.e("SvoyTemp","Could not load catalog",error);
        }

        widgetSchedule=getIntent().getStringExtra(TempoWidget.SCHEDULE);
        widgetSteps=getIntent().getBooleanExtra(TempoWidget.STEPS,false);
        openTrainingSearch=getIntent().getBooleanExtra("open-training-search",false);
        notificationInboxRequested=getIntent().getBooleanExtra(ChatNotificationJob.OPEN_CHATS,false);
        if(PrivacyApp.token==null)privacyIntro();else enterAfterConsent();
        // Launchers can discard their views after a force stop or app update.
        if(saved==null)getWindow().getDecorView().post(()->CoachOverviewWidget.refresh(this));
    }

    private void enterAfterConsent(){
        if (!googleReturn(getIntent())) select(BuildConfig.COACH_EDITION ? Role.COACH : Role.ATHLETE);
    }

    private void privacyIntro(){
        role=BuildConfig.COACH_EDITION?Role.COACH:Role.ATHLETE;
        page("Конфиденциальность",this::finish,true);
        LinearLayout panel=card(body);
        panel.addView(mascotView(3),new LinearLayout.LayoutParams(-1,dp(92)));
        add(panel,text("Перед началом",22,INK,true),4);
        add(panel,text("Для работы профиля, заявок и чатов «Свой темп» хранит данные аккаунта и загруженные фото. Для защиты от нарушений сохраняем последние IP-адреса и привязываем к аккаунту код Android-устройства. Администратор видит эти данные и может ограничить вход с устройства.",15,INK,false),8);
        add(panel,text("Метро можно выбрать без геолокации. Поиск рядом работает на телефоне. Только по отдельному подтверждению сохраним до пяти примерных точек для истории поиска. Их увидят администраторы.",15,MUTED,false),8);
        add(panel,button("Политика конфиденциальности",false,()->showUsageTerms(this::privacyIntro)),12);
        CheckBox accept=new CheckBox(this);
        accept.setText("Даю согласие на обработку данных профиля, фото, IP и кода устройства");
        accept.setTextColor(INK);accept.setTextSize(15);accept.setMinHeight(dp(52));
        add(panel,accept,10);
        Button next=button("Продолжить",true,()->{
            if(!accept.isChecked())return;
            ((PrivacyApp)getApplication()).accept();
            enterAfterConsent();
            startServicesAfterConsent();
            resumeAfterConsent();
        });
        next.setEnabled(false);
        accept.setOnCheckedChangeListener((v,checked)->next.setEnabled(checked));
        add(panel,next,12);
        add(panel,button("Отказаться и выйти",false,this::finish),6);
    }

    private void saveSearchPoint(double latitude,double longitude,TextView status){
        SvoyApi current=api;
        themedDialog().setTitle("Сохранить эту точку?")
          .setMessage("Согласие на сохранение примерного места поиска. Округлим координаты до трёх знаков. До пяти последних точек за 30 дней будут доступны вам и администраторам. Очистить их можно в настройках приватности.")
          .setNegativeButton("Не сохранять",null)
          .setPositiveButton("Согласен, сохранить",(d,w)->request(()->current.json("/api/privacy/place",
            obj("lat",Math.round(latitude*1000)/1000d,"lon",Math.round(longitude*1000)/1000d,"consent",true)),
            result->status.setText("Примерное место сохранено в истории поиска."),status::setText)).show();
    }

    private void searchHistory(){
        page("История поиска метро",this::privacySettings);
        LinearLayout panel=card(body);
        add(panel,text("Сохранённые точки",20,INK,true),0);
        add(panel,text("Здесь видны только места, которые вы сами сохранили за последние 30 дней.",14,MUTED,false),6);
        SvoyApi current=api;
        request(()->(JSONObject)current.json("/api/privacy/places",null), data->{
            JSONArray places=list(data,"places");
            if(places.length()==0)add(panel,text("История пуста",16,INK,true),12);
            for(int i=0;i<places.length();i++){
                JSONObject point=places.optJSONObject(i);
                String date=android.text.format.DateFormat.format("dd.MM.yyyy HH:mm",point.optLong("at")).toString();
                add(panel,text(date+" · "+point.optDouble("lat")+", "+point.optDouble("lon"),15,INK,false),12);
            }
            if(places.length()>0)add(panel,button("Очистить историю",false,()->themedDialog().setTitle("Удалить все сохранённые точки?")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить",(d,w)->request(()->current.json("/api/privacy/place",obj("clear",true)),r->searchHistory())).show()),16);
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if(PrivacyApp.token!=null)startServicesAfterConsent();
    }
    private void startServicesAfterConsent(){
        DailyIcon.sync(this);
        refreshBrand();
        TrainingReminder.schedule(this);
        ReleaseAlert.enable(this);
        ReleaseAlert.prefs(this).registerOnSharedPreferenceChangeListener(releaseListener);
        foreground = true;

        if (calendarDateCheck != null) calendarDateCheck.run();
        if ((account!=null||offlineEntry) && !entryVerified) showAppLock();
        ChatNotificationJob.cancel(this);
        watchChat();
        ui.postDelayed(ticker, 4000);
    }

    @Override protected void onResume() {
        super.onResume();
        if(PrivacyApp.token!=null)resumeAfterConsent();
        else if(ReleaseAlert.enabled(this)&&ReleaseAlert.OPEN.equals(getIntent().getAction())){
            getIntent().setAction(null);
            ReleaseAlert.openPublicDownload(this);
        }
    }
    private void resumeAfterConsent(){
        if(android.os.Build.VERSION.SDK_INT>=33 && !preference("notificationPermissionAsked",false)
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationPermissionAsked",true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},132);
        }
        PhoneSteps.restore(this);
        if(entryVerified && foreground && refreshVisible!=null && internetAvailable())refreshVisible.run();
        if(refreshAlerts!=null)refreshAlerts.run();
        if(refreshHaptics!=null)refreshHaptics.run();
        if(entryVerified && refreshActivity!=null)refreshActivity.run();
        availableRelease=null;
        renderRelease();
        nextUpdateCheck=0;
        updatePoll.run();
        if ((account!=null||offlineEntry) && !entryVerified) showAppLock();
    }

    @Override protected void onPause() {
        if(lessonPlayer!=null)lessonPlayer.pauseClip();
        ui.removeCallbacks(updatePoll);
        if(visitScanner!=null)visitScanner.dismiss();
        if (appLock==null) entryVerified=false;
        removeNotice(messageNotice);messageNotice=null;
        super.onPause();
    }

    @Override protected void onStop() {
        if(chatFix!=null)chatFix.stop();
        foreground = false;
        ReleaseAlert.prefs(this).unregisterOnSharedPreferenceChangeListener(releaseListener);
        entryVerified=false;
        if (changingPin) endPinChange();
        if ((role==Role.ATHLETE || role==Role.COACH) && account!=null && !ChatPushService.settings(this).contains("registeredToken")) ChatNotificationJob.schedule(this,role.origin);
        ui.removeCallbacks(ticker);
        stopEvents();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if(documentReader!=null)documentReader.dismiss();
        if(openMetro!=null){openMetro.stop();openMetro.dialog.dismiss();}
        if(pageMotion!=null)pageMotion.end();
        swipeSpeed.recycle();
        screen++;
        credentialSuccess = null;
        if (biometricPrompt != null) biometricPrompt.cancel();
        if (appLock != null) appLock.dismiss();
        stopEvents();
        stopMessageSound();
        photoWorkers.shutdownNow();
        io.shutdownNow();
        draftUploads.shutdown();
        stream.shutdownNow();

        super.onDestroy();
    }

    @Override public void onBackPressed() {
        handleSystemBack();
    }

    private void handleSystemBack() {
        if (back != null) {
            goBack(back);
            return;
        }
        if(account!=null && !tabHistory.isEmpty()){
            goBack(tabHistory.removeLast());
            return;
        }
        showExitMenu();
    }

    private void showExitMenu() {
        android.app.Dialog menu=new android.app.Dialog(this);
        menu.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel=column();
        panel.setBackground(surface(WHITE,22));
        panel.setPadding(dp(18),dp(18),dp(18),dp(16));
        TextView title=text("Выйти из приложения?",21,INK,true);
        title.setGravity(Gravity.CENTER);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        add(panel,title,0);

        Button stay=button("Остаться",true,menu::dismiss);
        Button exit=button("Выйти",false,()->{
            menu.dismiss();
            finish();
        });
        actionPair(panel,stay,exit,16);
        menu.setContentView(panel);
        android.view.Window window=menu.getWindow();
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.55f);
        menu.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        menu.show();
        window.setLayout(Math.min(dp(360),getResources().getDisplayMetrics().widthPixels-dp(32)),-2);
    }

    private void goBack(Runnable destination) {
        returning=true;
        try {
            destination.run();
        } finally {
            returning=false;
        }
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private boolean winterTheme;
    private Snowfall snowLayer;
    private float snowPhase;
    private static final String SNOW_ENABLED="snowfallEnabled";

    private android.graphics.Bitmap snowSprite;
    private android.graphics.Bitmap flakeSprite(){
        int size=dp(16);
        if(snowSprite!=null && snowSprite.getWidth()==size)return snowSprite;
        snowSprite=android.graphics.Bitmap.createBitmap(size,size,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c=new android.graphics.Canvas(snowSprite);
        android.graphics.Paint ink=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        ink.setColor(0xa58cbfe8);
        ink.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        ink.setStrokeWidth(dp(1));
        c.translate(size*.5f,size*.5f);
        float r=dp(7);
        for(int arm=0;arm<6;arm++){
            c.drawLine(0,0,0,r,ink);
            c.drawLine(0,r*.34f,r*.17f,r*.47f,ink);
            c.drawLine(0,r*.34f,-r*.17f,r*.47f,ink);
            c.drawLine(0,r*.54f,r*.26f,r*.8f,ink);
            c.drawLine(0,r*.54f,-r*.26f,r*.8f,ink);
            c.rotate(60);
        }
        return snowSprite;
    }

    // Static lights on top of the opaque login scene and clipped banners. No extra animator.
    private final class HolidayTrim extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint ink=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final int[] colors={0xffffc452,0xff75f1d1,0xffff8868,0xffffedb1};
        @Override public void draw(android.graphics.Canvas c){
            int w=getBounds().width();
            if(w<=0)return;
            int arcs=Math.max(2,Math.round(w/(float)dp(124)));
            float px=0,py=0;
            ink.setStrokeWidth(Math.max(1f,dp(1)*.7f));
            for(int i=1;i<=arcs*12;i++){
                float x=w*i/(float)(arcs*12);
                float y=dp(12)*(float)Math.abs(Math.sin(i*Math.PI/12));
                ink.setColor(0xa6c2ddff);
                c.drawLine(px,py,x,y,ink);
                px=x;py=y;
                if(i%3!=1)continue;
                ink.setColor(colors[(i/3)%colors.length]);
                ink.setAlpha(48);c.drawCircle(x,y+dp(1),dp(6),ink);
                ink.setAlpha(255);c.drawCircle(x,y+dp(1),dp(3),ink);
                ink.setColor(0xddffffff);c.drawCircle(x-dp(1),y,dp(1),ink);
            }
        }
        @Override public void setAlpha(int alpha){}
        @Override public void setColorFilter(android.graphics.ColorFilter filter){}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }

    private final class Snowfall extends View {
        private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.animation.ValueAnimator clock=android.animation.ValueAnimator.ofFloat(0f,1f);
        private final int[] dockLocation=new int[2],snowLocation=new int[2];
        private View dock;
        private float phase;
        private int count;
        private final android.graphics.Paint light=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final int[] bulbs={0xffffaa44,0xff85e4cd,0xffff7565,0xffffda82};

        Snowfall(){
            super(CoachActivity.this);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setFilterBitmap(true);
            paint.setColor(0x529ec6e8);
            clock.setDuration(54000);
            clock.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            clock.setInterpolator(new android.view.animation.LinearInterpolator());
            clock.addUpdateListener(a->{
                float next=(float)a.getAnimatedValue();
                if(Math.abs(next-phase)*clock.getDuration()<30f)return;
                snowPhase=phase=next;invalidate();
            });
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
            count=Math.min(100,Math.max(24,w*h/dp(72)/dp(72)));
        }
        @Override public void onVisibilityAggregated(boolean visible){
            super.onVisibilityAggregated(visible);
            if(!visible)clock.cancel();
            else if(android.animation.ValueAnimator.areAnimatorsEnabled()&&!clock.isStarted()){
                long resumeAt=(long)(snowPhase*clock.getDuration());
                clock.start();
                clock.setCurrentPlayTime(resumeAt);
            }
        }
        @Override protected void onDetachedFromWindow(){
            clock.cancel();
            super.onDetachedFromWindow();
        }
        @Override protected void onDraw(android.graphics.Canvas canvas){
            int margin=dp(12);
            canvas.save();
            android.view.WindowInsets insets=getRootWindowInsets();
            if(insets!=null)canvas.translate(0,insets.getSystemWindowInsetTop());
            // A shallow strand of lights above the winter scene.
            int lights=Math.max(6,getWidth()/dp(30));
            light.setColor(0x80507ea3);
            light.setStrokeWidth(dp(1));
            float lastY=0;
            for(int j=0;j<=lights;j++){
                float x=getWidth()*j/(float)lights;
                float y=dp(3)+dp(6)*(float)Math.abs(Math.sin(j*Math.PI/6));
                if(j>0)canvas.drawLine(x-getWidth()/(float)lights,lastY,x,y,light);
                lastY=y;
            }
            for(int j=0;j<lights;j++){
                float x=getWidth()*j/(float)lights;
                float y=dp(4)+dp(6)*(float)Math.abs(Math.sin(j*Math.PI/6));
                light.setColor(bulbs[j%4]);
                light.setAlpha(40+(int)(22*Math.cos(phase*24*Math.PI+j)));
                canvas.drawCircle(x,y,dp(6),light);
                light.setAlpha(245);
                canvas.drawCircle(x,y,dp(3),light);
            }
            canvas.restore();
            android.graphics.Bitmap sprite=flakeSprite();
            float half=sprite.getWidth()*.5f;
            boolean dockVisible=dock!=null && dock.getVisibility()==VISIBLE;
            if(dockVisible){dock.getLocationOnScreen(dockLocation);getLocationOnScreen(snowLocation);}
            for(int i=0;i<count;i++){
                double wave=phase*2*Math.PI;
                float x=(i*0.618034f%1)*getWidth()+margin*(float)(Math.sin(wave*2+i)+.45*Math.sin(wave*3+i*.7));
                float y=((i*.414214f+phase*(2+i%3))%1)*(getHeight()+2*margin)-margin;
                if(dockVisible&&y>=dockLocation[1]-snowLocation[1]-margin)continue;
                float glow=(float)(.8+.2*Math.cos(wave*3+i));
                if(i%3!=0){
                    paint.setAlpha((int)((i%2==0?62:100)*glow));
                    canvas.drawCircle(x,y,margin*(i%2==0?.09f:.15f),paint);
                    continue;
                }
                float scale=.6f+(i%4)*.16f;
                canvas.save();
                canvas.translate(x,y);
                canvas.rotate(i*37+phase*(i%2==0?360:-360));
                canvas.scale(scale,scale);
                paint.setAlpha((int)(210*glow));
                canvas.drawBitmap(sprite,-half,-half,paint);
                canvas.restore();
            }
        }
    }

    private void setupTheme() {
        String mode = getPreferences(MODE_PRIVATE).getString("themeMode", BuildConfig.COACH_EDITION?"winter":"system");
        winterTheme="winter".equals(mode);
        boolean isDark;
        if (winterTheme) {
            isDark = false;
        } else if ("dark".equals(mode)) {
            isDark = true;
        } else if ("light".equals(mode)) {
            isDark = false;
        } else {
            int nightMode = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            isDark = (nightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES);
        }
        applyPalette(isDark);
    }

    private ScrollView pageScroll(){
        return new SectionScroll(this);
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if(refreshLesson!=null){refreshLesson.run();return;}
        String mode = getPreferences(MODE_PRIVATE).getString("themeMode", BuildConfig.COACH_EDITION?"winter":"system");
        if ("system".equals(mode)) {
            setupTheme();
            if (refreshVisible != null) refreshVisible.run();
        }
    }

    private boolean isCoachAuth() {
        return role==Role.COACH && account==null;
    }

    private void applyPalette(boolean enabled) {
        dark=enabled;
        PAPER=dark?0xff111416:0xfff6f4f1;
        WHITE=dark?0xff1e2326:Color.WHITE;
        INK=dark?0xfff5f5f5:0xff231b16;
        MUTED=dark?0xffbac1c6:0xff624f44;
        PALE=dark?0xff392a21:0xfffff0e6;
        BORDER=dark?0xff373e42:0xffded5cd;
        if (role==Role.COACH) {
            PAPER=dark?0xff101210:0xfff1f5f2;
            WHITE=dark?0xff20231f:Color.WHITE;
            INK=dark?0xfff3f8f2:0xff15261b;
            MUTED=dark?0xffbacbbd:0xff4a6050;
            PALE=dark?0xff323e24:0xffe5efe5;
            BORDER=dark?0xff393f36:0xffcedbd0;
        }
        if(dark && role!=Role.ADMIN){
            PAPER=0xff0e1c32;
            WHITE=0xff192c45;
            INK=0xfff2f7ff;
            MUTED=0xffbdd1e8;
            PALE=0xff263c59;
            BORDER=0xff38516e;
        }
        if(winterTheme){
            PAPER=0xffe6f1fc;
            WHITE=0xfffbfdff;
            INK=0xff162a40;
            MUTED=0xff465d73;
            PALE=0xffd5e7f8;
            BORDER=0xffbed3e9;
        }
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(WHITE);
        getWindow().getDecorView().setSystemUiVisibility(dark?0:
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private int accentText() {
        if(guidedAccess)return dark?0xffffba85:0xffaf4006;
        return role==Role.COACH ? (dark?0xffc3ff45:0xff28643e) : dark ? ACCENT_LIGHT : ACCENT;
    }

    private int pressColor() {
        return role==Role.COACH ? 0x333ba752 : ACCENT_RIPPLE;
    }

    private ColorStateList choiceColors() {
        return new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{accentText(),MUTED});
    }

    private Bitmap winterValley;
    private final Bitmap[] mascots=new Bitmap[6];
    private Bitmap artRegion(String file,int columns,int rows,int index){
        try(java.io.InputStream stream=getAssets().open(file)){
            android.graphics.BitmapRegionDecoder decoder=android.graphics.BitmapRegionDecoder.newInstance(stream,false);
            try{
                int w=decoder.getWidth()/columns,h=decoder.getHeight()/rows;
                int x=index%columns*w,y=index/columns*h;
                BitmapFactory.Options opts=new BitmapFactory.Options();
                opts.inSampleSize=rows==1?2:1;
                return decoder.decodeRegion(new android.graphics.Rect(x,y,x+w,y+h),opts);
            }finally{decoder.recycle();}
        }catch(java.io.IOException ignored){return null;}
    }
    private Bitmap updateMountains;
    private void decorateScene(View target){ decorateScene(target,false); }
    private void decorateScene(View target,boolean update){
        target.setBackgroundColor(PAPER);
        if(!update && (role==Role.ADMIN || !preference("mountainScene",true)))return;
        Bitmap image=update?updateMountains:winterValley;
        if(image==null){
            try(java.io.InputStream stream=getAssets().open(update?"mountains.png":"winter-valley.webp")){
                image=BitmapFactory.decodeStream(stream);
                if(update)updateMountains=image;else winterValley=image;
            }catch(java.io.IOException ignored){return;}
        }
        if(image==null)return;
        final int veil=dark?0xdb071327:winterTheme?0x28eaf5ff:0x70ffffff;
        target.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(),image){
            final android.graphics.Paint sky=new android.graphics.Paint();
            @Override protected void onBoundsChange(android.graphics.Rect bounds){
                super.onBoundsChange(bounds);
                if(update && bounds.height()>0)sky.setShader(new android.graphics.LinearGradient(
                    0,0,0,bounds.height(),dark?0xcf101b35:0x4df6fbff,dark?0xeb101b35:0x8ceef6ff,
                    android.graphics.Shader.TileMode.CLAMP));
            }
            final android.graphics.RectF dest=new android.graphics.RectF();
            @Override public void draw(android.graphics.Canvas canvas){
                android.graphics.Rect bounds=getBounds();
                Bitmap scene=getBitmap();
                // Keep the landscape anchored to the window when the keyboard resizes a page.
                int fullHeight=update?bounds.height():Math.max(bounds.height(),getResources().getDisplayMetrics().heightPixels);
                float scale=Math.max(bounds.width()/(float)scene.getWidth(),fullHeight/(float)scene.getHeight());
                float x=(bounds.width()-scene.getWidth()*scale)/2;
                float y=(fullHeight-scene.getHeight()*scale)/2;
                dest.set(x,y,bounds.width()-x,fullHeight-y);
                canvas.drawBitmap(scene,null,dest,getPaint());
                if(update)canvas.drawRect(bounds,sky);else canvas.drawColor(veil);

            }
            @Override public int getIntrinsicHeight(){return -1;}
            @Override public int getIntrinsicWidth(){return -1;}
        });
    }

    private ImageView mascotView(int pose){
        if(mascots[pose]==null)mascots[pose]=pose>=2?artRegion("fox-team.webp",4,1,pose-2):artRegion("companions.png",2,1,pose);
        ImageView image=new ImageView(this){
            final Drawable runner=getDrawableMark();
            final android.graphics.Paint patch=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private Drawable getDrawableMark(){
                Drawable mark=CoachActivity.this.getDrawable(R.drawable.svoy_intro_mark).mutate();
                mark.setTint(0xffff842e);
                return mark;
            }
            private void badge(android.graphics.Canvas canvas,int x,int y,int size,float tilt,boolean band){
                canvas.save();
                canvas.translate(x,y);
                canvas.rotate(tilt);
                if(band){
                    patch.setColor(0xff192847);
                    canvas.drawRoundRect(-size*.59f,-size*.42f,size*.59f,size*.42f,24,24,patch);
                }
                int r=size/2;
                runner.setBounds(-r,-r,r,r);
                runner.draw(canvas);
                canvas.restore();
            }
            @Override protected void onDraw(android.graphics.Canvas canvas){
                super.onDraw(canvas);
                if(pose>=2||getDrawable()==null)return;
                canvas.save();
                canvas.concat(getImageMatrix());
                canvas.scale(getDrawable().getBounds().width()/887f,getDrawable().getBounds().height()/887f);
                if(pose==0){
                    badge(canvas,376,158,104,10,true);
                    badge(canvas,375,531,106,-8,false);
                }else{
                    badge(canvas,270,367,110,-12,true);
                    badge(canvas,570,446,104,14,false);
                }
                canvas.restore();
            }
        };
        image.setImageBitmap(mascots[pose]);
        image.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            android.animation.ObjectAnimator hello;
            public void onViewAttachedToWindow(View v){
                if(!android.animation.ValueAnimator.areAnimatorsEnabled())return;
                hello=android.animation.ObjectAnimator.ofPropertyValuesHolder(v,
                    android.animation.PropertyValuesHolder.ofFloat("translationY",dp(6),-dp(3),0),
                    android.animation.PropertyValuesHolder.ofFloat("rotation",-4f,3f,0f));
                hello.setDuration(650);hello.start();
            }
            public void onViewDetachedFromWindow(View v){if(hello!=null)hello.cancel();}
        });
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private final java.util.WeakHashMap<ImageView,Boolean> brandViews=new java.util.WeakHashMap<>();
    private boolean alternateIcon=DailyIcon.alternate(java.time.LocalDate.now());

    private void refreshBrand(){
        boolean next=DailyIcon.alternate(java.time.LocalDate.now());
        if(next==alternateIcon)return;
        alternateIcon=next;
        DailyIcon.sync(this);
        for(ImageView image:brandViews.keySet())if(image!=null)drawBrand(image);
    }

    private void brandIcon(ImageView image) {
        brandViews.put(image,Boolean.TRUE);
        drawBrand(image);
    }

    private void drawBrand(ImageView image){
        image.clearColorFilter();
        image.setImageResource(alternateIcon?R.drawable.second_runner:R.drawable.svoy_winter);
        image.setBackgroundResource(alternateIcon?R.drawable.second_sky:R.drawable.winter_sky);
        image.setOutlineProvider(new android.view.ViewOutlineProvider(){
            @Override public void getOutline(View view,android.graphics.Outline outline){
                outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),view.getWidth()*.25f);
            }
        });
        image.setClipToOutline(true);
    }

    private Drawable fieldSurface() {
        android.graphics.drawable.StateListDrawable states=new android.graphics.drawable.StateListDrawable();
        GradientDrawable focused=shape(WHITE,14);
        focused.setStroke(dp(2),accentText());
        states.addState(new int[]{android.R.attr.state_focused},focused);
        states.addState(new int[]{},surface(PAPER,14));
        return states;
    }

    private AlertDialog.Builder themedDialog() {
        int style=role==Role.COACH?(dark?R.style.TrainerDialogDark:R.style.TrainerDialogLight)
            :(dark?R.style.SvoyDialogDark:R.style.SvoyDialogLight);
        return new AlertDialog.Builder(this,style);
    }

    private Drawable icon(int resource,int color) {
        Drawable drawable=getDrawable(resource).mutate();
        drawable.setTint(color);
        drawable.setBounds(0,0,dp(22),dp(22));
        return drawable;
    }

    private GradientDrawable surface(int color,int radius) {
        GradientDrawable drawable=shape(color,radius);
        drawable.setStroke(dp(1),BORDER);
        return drawable;
    }

    private void pressMotion(View view,float factor){
        UiMotion.press(view,factor);
    }

    private final class ActionLayout extends LinearLayout {
        ActionLayout(){super(CoachActivity.this);}
        @Override public void setOnClickListener(View.OnClickListener listener){
            super.setOnClickListener(listener);
            if(listener!=null && getStateListAnimator()==null)pressMotion(this,.982f);
        }
    }

    private void revealElement(View view,float offset,int duration){
        UiMotion.enter(view,0,dp(offset),duration);
    }

    private void slideSection(View view,int direction){
        UiMotion.enter(view,direction*dp(22),0,265);
    }

    private void selectOption(View row,boolean selected,int radius){
        if(row.isSelected()==selected)return;
        row.setSelected(selected);
        // Detach a previous in-flight tint instead of letting it overwrite the new choice.
        GradientDrawable surface=surface(selected?WHITE:PALE,radius);
        row.setBackground(surface);
        UiMotion.tint(surface,selected?PALE:WHITE);
    }

    private LinearLayout column() {
        LinearLayout layout = new ActionLayout();
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new ActionLayout();
        layout.setGravity(Gravity.CENTER_VERTICAL);
        layout.setBaselineAligned(false);
        return layout;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this){
            @Override public void setOnClickListener(View.OnClickListener listener){
                super.setOnClickListener(listener);
                if(listener!=null && getStateListAnimator()==null)pressMotion(this,.957f);
            }
        };
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        //noinspection WrongConstant
        view.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(view, params);
        if (parent==footer) footer.setVisibility(View.VISIBLE);
    }

    private android.os.Vibrator motor(){
        if(android.os.Build.VERSION.SDK_INT>=31){
            android.os.VibratorManager manager=getSystemService(android.os.VibratorManager.class);
            return manager==null?null:manager.getDefaultVibrator();
        }
        return getSystemService(android.os.Vibrator.class);
    }

    private boolean pulse(boolean test){
        try {
            android.os.Vibrator device=motor();
            if(device==null || !device.hasVibrator())return false;
            boolean strong=preference("strongFeedback",false);
            android.os.VibrationEffect effect=test
                ?android.os.VibrationEffect.createWaveform(new long[]{0,100,140,100},-1)
                :android.os.VibrationEffect.createOneShot(strong?45:24,
                    device.hasAmplitudeControl()?(strong?230:155):android.os.VibrationEffect.DEFAULT_AMPLITUDE);
            if(android.os.Build.VERSION.SDK_INT>=33){
                device.vibrate(effect,android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH));
            }else{
                device.vibrate(effect,new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build());
            }
            return true;
        }catch(SecurityException | IllegalArgumentException error){
            android.util.Log.w("SvoyTemp","Vibration unavailable",error);
            return false;
        }
    }

    private static final String HAPTIC_CHOICE="touchFeedbackChoice";
    private Runnable refreshHaptics;
    private boolean feedbackPromptOpen;

    private boolean systemTouchEnabled(){
        return touchState()==1;
    }

    private int touchState(){
        try{
            int enabled=android.provider.Settings.System.getInt(getContentResolver(),
                android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED,-1);
            int intensity=android.provider.Settings.System.getInt(getContentResolver(),"haptic_feedback_intensity",-1);
            if(enabled==0 || intensity==0)return 0;
            return enabled==1?1:-1;
        }catch(SecurityException unavailable){return -1;}
    }

    private boolean hasMotor(){
        android.os.Vibrator device=motor();
        return device!=null && device.hasVibrator() &&
            checkSelfPermission(android.Manifest.permission.VIBRATE)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void gentleFeedback(View view){
        if(preference(HAPTIC_CHOICE,false)&&touchState()!=0&&(!systemTouchEnabled()||!pulse(false)))
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private void openVibrationSettings(){
        for(String action:new String[]{"android.settings.VIBRATION_SETTINGS",
                android.provider.Settings.ACTION_SOUND_SETTINGS,android.provider.Settings.ACTION_SETTINGS}){
            try{startActivity(new Intent(action));return;}
            catch(android.content.ActivityNotFoundException|SecurityException ignored){}
        }
        android.widget.Toast.makeText(this,"Откройте настройки звука телефона",android.widget.Toast.LENGTH_LONG).show();
    }

    private void setTouchChoice(boolean enabled){
        getPreferences(MODE_PRIVATE).edit().putBoolean(HAPTIC_CHOICE,enabled).apply();
        if(refreshHaptics!=null)refreshHaptics.run();
    }

    private void requestTouchFeedback(){
        if(feedbackPromptOpen||!foreground||!entryVerified||isFinishing()||isDestroyed())return;
        if(!hasMotor()){
            android.widget.Toast.makeText(this,"Вибромотор недоступен",android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        feedbackPromptOpen=true;
        boolean system=touchState()!=0;
        AlertDialog prompt=themedDialog()
            .setTitle("Разрешить вибрацию при касании?")
            .setMessage("При выборе времени, нажатии кнопок и отправке сообщений телефон будет слегка вибрировать."+
                (system?" Вы сможете отключить отклик в настройках приложения.":
                "\n\nВ Android отклик выключен. Включите вибрацию при касании в настройках телефона и вернитесь сюда, чтобы разрешить отклик в приложении."))
            .setPositiveButton(system?"Разрешить":"Открыть настройки",(d,w)->{
                if(touchState()==0){openVibrationSettings();return;}
                setTouchChoice(true);
                if(systemTouchEnabled())pulse(false);
            })
            .setNegativeButton("Не разрешать",(d,w)->setTouchChoice(false)).create();
        prompt.setOnDismissListener(d->feedbackPromptOpen=false);
        prompt.show();
    }

    private void testVibration(TextView feedback){
        if(!preference(HAPTIC_CHOICE,false)){requestTouchFeedback();return;}
        if(touchState()==0){
            themedDialog().setTitle("Отклик выключен в Android")
                .setMessage("Включите вибрацию при касании в настройках телефона и повторите тест.")
                .setPositiveButton("Открыть настройки",(d,w)->openVibrationSettings())
                .setNegativeButton("Закрыть",null).show();
            return;
        }
        feedback.setText(pulse(true)?"Запрошены два импульса. Если вы их не почувствовали, проверьте силу вибрации в Android.":
            "Вибромотор недоступен. Проверьте настройки устройства.");
    }

    private void actionPair(LinearLayout parent,Button first,Button second,int top){
        LinearLayout group=new LinearLayout(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int available=MeasureSpec.getSize(widthSpec);
                int longest=0;
                for(Button item:new Button[]{first,second}){
                    int required=(int)Math.ceil(item.getPaint().measureText(item.getText().toString()))
                        +item.getCompoundPaddingLeft()+item.getCompoundPaddingRight();
                    longest=Math.max(longest,required);
                }
                boolean stack=first.getVisibility()!=GONE && second.getVisibility()!=GONE
                    && available<2*longest+dp(12);
                setOrientation(stack?VERTICAL:HORIZONTAL);
                for(int i=0;i<2;i++){
                    LayoutParams size=(LayoutParams)getChildAt(i).getLayoutParams();
                    size.width=stack?LayoutParams.MATCH_PARENT:0;
                    size.weight=stack?0:1;
                    boolean gap=i==1&&first.getVisibility()!=GONE;
                    size.leftMargin=gap&&!stack?dp(8):0;
                    size.topMargin=gap&&stack?dp(8):0;
                }
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        group.setBaselineAligned(false);
        group.addView(first,new LinearLayout.LayoutParams(0,-2,1));
        group.addView(second,new LinearLayout.LayoutParams(0,-2,1));
        add(parent,group,top);
    }

    private Button button(String title, boolean primary, Runnable click) {
        Button view = new Button(this);
        view.setText(title);
        view.setTextSize(15);
        //noinspection WrongConstant
        view.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        view.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        int[][] states={{-android.R.attr.state_enabled},{}};
        boolean snowAction=(winterTheme||!dark)&&role==Role.ATHLETE;
        int primaryText=snowAction?0xff122449:dark?PAPER:Color.WHITE;
        view.setTextColor(new ColorStateList(states,new int[]{MUTED,primary?primaryText:accentText()}));
        view.setAllCaps(false);
        view.setMinHeight(dp(54));
        view.setMinimumWidth(0);
        view.setMinWidth(0);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        view.setPadding(dp(12), dp(10), dp(12), dp(10));
        android.graphics.drawable.StateListDrawable fills=new android.graphics.drawable.StateListDrawable();
        fills.addState(states[0],shape(PAPER,16));
        fills.addState(states[1],primary?shape(snowAction?0xffff8938:accentText(),16):surface(WHITE,16));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(primary?0x24000000:pressColor()),fills,shape(Color.WHITE,16)));
        view.setLetterSpacing(0);
        view.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        pressMotion(view,.972f);
        view.setOnClickListener(v -> {
            gentleFeedback(v);
            click.run();
        });
        return view;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout panel = column();
        GradientDrawable surfaceCard=shape(WHITE,22);
        if(role!=Role.ADMIN){
            surfaceCard.setStroke(dp(1),dark?0x24ffffff:0xcaffffff);
            surfaceCard.setAlpha(251);
        }
        panel.setBackground(surfaceCard);
        if(role!=Role.ADMIN){
            panel.setElevation(dp(2));
            if(android.os.Build.VERSION.SDK_INT>=28)panel.setOutlineSpotShadowColor(0x44325890);
        }
        int side=role==Role.ADMIN?16:getResources().getConfiguration().screenWidthDp<360?12:16;
        panel.setPadding(dp(side),dp(15),dp(side),dp(15));
        add(parent, panel, 14);
        if(role!=Role.ADMIN && parent==body && pageMotion==null && scroll.getAlpha()==1f && ValueAnimator.areAnimatorsEnabled() && parent.getChildCount()<=6){
            // No scaling of text and no delayed taps while a screen is being rebuilt.
            UiMotion.enter(panel,0,dp(5),215);
        }
        return panel;
    }

    private void message(String value) {
        if(!value.isEmpty() && status.getVisibility()!=View.VISIBLE)revealElement(status,6,220);
        status.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(value);
        if ((guidedAccess||root.findViewWithTag("bottom-navigation")!=null)&&footer.getChildCount()==1) {
            footer.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);
        }
    }

    private void page(String title, Runnable previous) {
        page(title,previous,false);
    }

    private void page(String title,Runnable previous,boolean entry) {
        page(title,previous,entry,false);
    }

    private void page(String title,Runnable previous,boolean entry,boolean embeddedHeader) {
        guidedAccess=false;
        if(lessonPlayer!=null){lessonPlayer.close();lessonPlayer=null;}
        refreshLesson=null;
        if(chatFix!=null)chatFix.stop();
        if(documentReader!=null)documentReader.dismiss();
        pendingChatPermission=null;savingDocument=null;pickedChatImage=null;
        if(account==null||entry)resetNavigation();
        currentRoute=null;
        refreshActivity=null;
        activityRequest++;
        if(pageMotion!=null)pageMotion.end();
        View outgoing=root;
        ScrollView outgoingScroll=scroll;
        boolean transitionAllowed=account!=null && entryVerified && !entry && !connectionScreen;
        settingsVisible=false;
        refreshHaptics=null;
        refreshAlerts=null;
        notificationContinuation=null;
        connectionScreen=false;
        setupTheme();
        swipeTab=-1;
        chatTab=null;
        openPeer="";
        screen++;
        avatarLoads.clear();
        catalogReviewCache.clear();
        catalogReviewWaiters.clear();
        boolean animate=!visibleTitle.isEmpty()&&!visibleTitle.equals(title)&&ValueAnimator.areAnimatorsEnabled();
        boolean reverse=returning;
        visibleTitle=title;
        refreshVisible = null;
        calendarDateCheck = null;
        back = previous;
        root = column();
        homeCompactSearch=null;
        homeTitle=null;
        root.setFocusableInTouchMode(true);

        LinearLayout header = row();
        boolean dashboard=account!=null && role!=Role.ADMIN && previous==null && title.equals("Главная");
        boolean hideHeader=entry||embeddedHeader;
        header.setVisibility(hideHeader?View.GONE:View.VISIBLE);
        header.setBackgroundColor(role==Role.ADMIN?PAPER:Color.TRANSPARENT);
        header.setPadding(dp(14), dp(8), dp(14), dp(8));
        if (previous != null) {
            android.widget.ImageButton up = new android.widget.ImageButton(this);
            up.setImageDrawable(icon(R.drawable.ui_back,INK));
            up.setScaleType(ImageView.ScaleType.CENTER);
            up.setPadding(0,0,0,0);
            up.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(WHITE,24),null));
            up.setContentDescription("Назад");
            pressMotion(up,.91f);
            up.setOnClickListener(view->{gentleFeedback(view);goBack(previous);});
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), dp(48));
            params.gravity=Gravity.TOP;
            params.setMarginEnd(dp(12));
            header.addView(up, params);
        } else {
            ImageView brand=new ImageView(this);
            brandIcon(brand);
            brand.setClipToOutline(true);
            brand.setContentDescription(getString(R.string.app_name));
            LinearLayout.LayoutParams mark=new LinearLayout.LayoutParams(dp(42),dp(42));
            mark.rightMargin=dp(12);
            header.addView(brand,mark);
        }
        TextView heading = text(dashboard?getString(R.string.app_name):title, previous==null?23:19, INK, true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        if(animate || tabDirection!=0)revealElement(heading,7,285);
        if (previous!=null && title.equals(getString(R.string.app_name))) {
            ImageView logo=new ImageView(this);
            brandIcon(logo);
            LinearLayout.LayoutParams mark=new LinearLayout.LayoutParams(dp(36),dp(36));
            mark.setMarginEnd(dp(10));
            header.addView(logo,mark);
        }
        heading.setMaxLines(2);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if(dashboard && role==Role.ATHLETE){
            android.widget.FrameLayout titleSlot=new android.widget.FrameLayout(this);
            titleSlot.setMinimumHeight(dp(48));
            titleSlot.addView(heading,new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.CENTER_VERTICAL));
            homeTitle=heading;
            homeCompactSearch=text("Найти тренера",15,0xff17345a,true);
            homeCompactSearch.setSingleLine(true);
            homeCompactSearch.setEllipsize(android.text.TextUtils.TruncateAt.END);
            homeCompactSearch.setGravity(Gravity.CENTER_VERTICAL);
            homeCompactSearch.setPadding(dp(12),0,dp(10),0);
            homeCompactSearch.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22204477),shape(Color.WHITE,22),null));
            homeCompactSearch.setCompoundDrawablesRelative(icon(R.drawable.ui_search,0xff235287),null,null,null);
            homeCompactSearch.setCompoundDrawablePadding(dp(7));
            homeCompactSearch.setVisibility(View.INVISIBLE);
            homeCompactSearch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            titleSlot.addView(homeCompactSearch,new android.widget.FrameLayout.LayoutParams(-1,dp(44),Gravity.CENTER_VERTICAL));
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,-2,1);
            slot.setMarginEnd(dp(8));
            header.addView(titleSlot,slot);
        }else header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (dashboard) {
            JSONObject user=state.optJSONObject("user");
            JSONObject coach=state.optJSONObject("ownCoach");
            String photo=coach!=null?coachPhoto(coach):user!=null && user.optBoolean("hasAthletePhoto")?"/api/athlete/photo":"";
            View person=avatar(value(user,"name"),photo,false,44);
            person.setContentDescription("Открыть профиль");
            pressMotion(person,.94f);
            person.setOnClickListener(v->switchTab(1,this::profile));
            header.addView(person,new LinearLayout.LayoutParams(dp(44),portraitHeight(44)));
        }
        if(!dashboard && !entry && previous==null && role!=Role.ADMIN &&
            getResources().getConfiguration().screenWidthDp>=320 && getResources().getConfiguration().fontScale<1.45f &&
            ("Активность".equals(title)||"Чаты".equals(title)||"Профиль".equals(title)||"Настройки".equals(title))){
            header.addView(mascotView("Чаты".equals(title)?3:"Активность".equals(title)?2:4),new LinearLayout.LayoutParams(dp(54),dp(44)));
        }
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        android.widget.FrameLayout pageLayer=new android.widget.FrameLayout(this);
        decorateScene(pageLayer);
        pageLayer.addView(root,new android.widget.FrameLayout.LayoutParams(-1,-1));
        connectionOverlay=row();
        connectionOverlay.setGravity(Gravity.CENTER_VERTICAL);
        connectionOverlay.setPadding(dp(12),0,dp(2),0);
        connectionOverlay.setBackground(surface(PALE,16));
        connectionOverlay.setElevation(dp(8));
        connectionOverlay.setVisibility(View.GONE);
        connectionOverlay.setClickable(true);
        connectionOverlay.setTag("connection-overlay");
        connectionBanner=text("",14,INK,false);
        connectionBanner.setPadding(0,dp(10),0,dp(10));
        connectionBanner.setGravity(Gravity.CENTER_VERTICAL);
        connectionBanner.setCompoundDrawablesRelative(icon(R.drawable.ui_clock,accentText()),null,null,null);
        connectionBanner.setCompoundDrawablePadding(dp(10));
        connectionBanner.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        connectionOverlay.addView(connectionBanner,new LinearLayout.LayoutParams(0,-2,1));
        Button dismissBanner=button("×",false,()->{
            dismissedConnectionNotice=connectionBanner.getText().toString();
            updateConnectionBanner();
        });
        dismissBanner.setTextSize(24);
        dismissBanner.setPadding(0,0,0,0);
        dismissBanner.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),
            null,shape(Color.WHITE,12)));
        dismissBanner.setContentDescription("Закрыть уведомление о подключении");
        connectionOverlay.addView(dismissBanner,new LinearLayout.LayoutParams(dp(48),dp(48)));
        // Reserve actual space. A floating notice covered the back and profile controls.
        LinearLayout.LayoutParams bannerSize=new LinearLayout.LayoutParams(-1,-2);
        bannerSize.setMargins(dp(12),0,dp(12),dp(6));
        root.addView(connectionOverlay,bannerSize);
        updateConnectionBanner();

        scroll = embeddedHeader?new ScrollView(this):pageScroll();
        scroll.setFillViewport(true);
        scroll.setClipToPadding(true);
        body = column();
        int side=role==Role.ADMIN?16:getResources().getConfiguration().screenWidthDp<360?10:12;
        body.setPadding(dp(side),dp(2),dp(side),dp(24));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        footer = column();
        footer.setBackgroundColor(WHITE);
        footer.setPadding(dp(12), dp(8), dp(12), dp(8));
        status = text("",14,dark?0xffff9c93:ERROR,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(footer, status, 0);
        status.setVisibility(View.GONE);
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sb = insets.getInsets(
                    android.view.WindowInsets.Type.statusBars()
                    | android.view.WindowInsets.Type.displayCutout()
                );
                android.graphics.Insets navInsets = insets.getInsets(
                    android.view.WindowInsets.Type.navigationBars()
                    | android.view.WindowInsets.Type.ime()
                );
                top = sb.top;
                bottom = navInsets.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = Math.max(insets.getSystemWindowInsetBottom(), insets.getStableInsetBottom());
            }
            int left=insets.getSystemWindowInsetLeft(),right=insets.getSystemWindowInsetRight();
            if(android.os.Build.VERSION.SDK_INT>=30){
                android.graphics.Insets edges=insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    |android.view.WindowInsets.Type.displayCutout());
                left=edges.left;right=edges.right;
            }
            v.setPadding(left,hideHeader?top:0,right,embeddedHeader?bottom:0);
            int gutter=Math.max(0,(getResources().getDisplayMetrics().widthPixels-left-right-dp(760))/2);
            bannerSize.leftMargin=bannerSize.rightMargin=gutter+dp(12);
            int trim=getResources().getConfiguration().screenHeightDp<440?dp(3):dp(8);
            header.setPadding(gutter+dp(14),top+trim,gutter+dp(14),trim);
            View dock=v.findViewWithTag("bottom-navigation");
            boolean keyboard=android.os.Build.VERSION.SDK_INT>=30
                && insets.isVisible(android.view.WindowInsets.Type.ime());
            if (dock!=null) {
                dock.setPadding(gutter+dp(9),dp(4),gutter+dp(9),keyboard?0:bottom+dp(6));
                dock.setVisibility(keyboard?View.GONE:View.VISIBLE);
            }
            footer.setPadding(gutter+dp(12),trim,gutter+dp(12),embeddedHeader||(dock!=null&&!keyboard)?trim:Math.max(bottom,trim));
            return insets;
        });

        if (entry) {
            int background=0xff101f36;
            root.setBackgroundColor(0xc9101f36);
            footer.setBackgroundColor(background);
            getWindow().setStatusBarColor(background);
            getWindow().setNavigationBarColor(background);
            getWindow().getDecorView().setSystemUiVisibility(0);
            status.setTextColor(0xffffad9a);
        }
        snowLayer=new Snowfall();
        snowLayer.setVisibility(preference(SNOW_ENABLED,true)?View.VISIBLE:View.GONE);
        pageLayer.addView(snowLayer,0,new android.widget.FrameLayout.LayoutParams(-1,-1));
        setContentView(pageLayer);
        if(messageNotice!=null && messageNotice.getParent()==null && entryVerified && account!=null && !entry){
            android.widget.FrameLayout host=findViewById(android.R.id.content);
            host.addView(messageNotice);
        }
        renderRelease();
        if(animate || tabDirection!=0){
            boolean tabs=tabDirection!=0;
            int direction=tabs?tabDirection:(reverse?-1:1);
            if(!ValueAnimator.areAnimatorsEnabled())return;
            if(verticalTab && tabs){
                UiMotion.enter(scroll,0,direction*dp(34),250);
            }else if(transitionAllowed && outgoing!=null && outgoingScroll!=null && outgoingScroll.getWidth()>0
                    && outgoingScroll.getParent()==outgoing
                    && outgoing.findViewWithTag("interactive-coach-map")==null){
                slidePages(root,outgoingScroll,scroll,direction,tabs);
            }else{
                scroll.setTranslationX(direction*dp(15));
                scroll.setAlpha(.82f);
                scroll.animate().alpha(1f).translationX(0).setDuration(235).setInterpolator(MOTION).start();
            }
        }
    }

    private ValueAnimator pageMotion;

    // Short, directional entrance on taps. Continue the full slide only for finger drags.
    private void slidePages(LinearLayout host,ScrollView from,ScrollView to,int direction,boolean tabs){
        from.animate().cancel();
        if(Math.abs(from.getTranslationX())<1f){
            // The outgoing page is detached. Avoid drawing two full scroll surfaces on taps.
            to.setTranslationX(direction*dp(tabs?22:14));
            to.setAlpha(.78f);
            to.animate().translationX(0).alpha(1).setDuration(tabs?260:220)
                .setInterpolator(UiMotion.EASE).start();
            return;
        }
        float span=direction*from.getWidth();
        float start=span+from.getTranslationX();
        ((android.view.ViewGroup)from.getParent()).removeView(from);
        from.setOnApplyWindowInsetsListener(null);
        host.getOverlay().add(from);
        to.setTranslationX(start);
        to.setAlpha(1f-.16f*Math.min(1f,Math.abs(start/span)));
        ValueAnimator motion=ValueAnimator.ofFloat(start,0f);
        pageMotion=motion;
        // Continue a swipe from its current distance, including a partially returned swipe.
        float distance=Math.min(1f,Math.abs(start)/Math.max(1f,Math.abs(span)));
        motion.setDuration(120+Math.round((tabs?190:165)*distance));
        motion.setInterpolator(UiMotion.EASE);
        motion.addUpdateListener(a->{
            float offset=(float)a.getAnimatedValue();
            float remaining=Math.min(1f,Math.abs(offset)/Math.max(1f,Math.abs(span)));
            from.setAlpha(.7f+.3f*remaining);
            to.setAlpha(1f-.16f*remaining);
            from.setTranslationX(offset-span);
            to.setTranslationX(offset);
        });
        motion.addListener(new android.animation.AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(android.animation.Animator a){
                host.getOverlay().remove(from);
                to.setAlpha(1f);
                to.setTranslationX(0);
                if(pageMotion==a)pageMotion=null;
            }
        });
        // Start on the first laid-out frame, after the destination has been built.
        // A full-screen activity (e.g. curling) may replace the scroll view before layout.
        host.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
            @Override public void onLayoutChange(View view,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                view.removeOnLayoutChangeListener(this);
                if(pageMotion==motion){if(to.getParent()==host && to.getVisibility()==View.VISIBLE)motion.start();else motion.end();}
            }
        });
    }

    private static final PathInterpolator MOTION=new PathInterpolator(.2f,0f,.12f,1f);

    private int unreadColor() {
        return dark?0xffff858e:0xffb52134;
    }

    private int unreadMessages;
    private void updateChatTab() {
        if (chatTab==null) return;
        String suffix=unreadMessages>99?"99+":String.valueOf(unreadMessages);
        String label=unreadMessages>0?"Чаты "+suffix:"Чаты";
        chatTab.setText(label);
        ((View)chatTab.getParent()).setContentDescription(unreadMessages>0?"Чаты, непрочитанных сообщений "+unreadMessages:"Чаты");
    }

    private int swipeTab=-1;
    private int swipeScreen;
    private float swipeX, swipeY;
    private boolean trackingTabSwipe, draggingTab;
    private int tabDirection;
    private boolean verticalTab;
    private float dragStart,dragOffset;
    private final android.view.VelocityTracker swipeSpeed=android.view.VelocityTracker.obtain();

    private void switchTab(int direction,Runnable action){
        if(!returning && account!=null && currentRoute!=null){
            if(tabHistory.size()>=40)tabHistory.removeFirst();
            tabHistory.addLast(currentDestination(action));
        }
        editingPreferredSport=false;
        tabDirection=direction;
        try{action.run();}finally{tabDirection=0;}
    }
    private final Runnable[] mainTabs={this::home,this::activityPage,this::inbox,this::profile,this::settings};

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        int action=event.getActionMasked();
        if (action==android.view.MotionEvent.ACTION_DOWN) {
            swipeSpeed.clear();
            draggingTab=false;
            trackingTabSwipe=swipeTab>=0 && event.getX()>dp(24)
                && event.getX()<getWindow().getDecorView().getWidth()-dp(24)
                && !touchInsideInteractiveView(event,"interactive-coach-map")
                && !touchInsideInteractiveView(event,"coach-report-chart")
                && !touchInsideInteractiveView(event,"horizontal-strip")
                && !touchInsideInteractiveView(event,"bottom-navigation")
                && !touchInsideInteractiveView(event,"connection-overlay");
            swipeScreen=screen;
            swipeX=event.getX();
            swipeY=event.getY();
        }
        if (!trackingTabSwipe || swipeScreen!=screen) return super.dispatchTouchEvent(event);

        swipeSpeed.addMovement(event);
        float dx=event.getX()-swipeX, dy=event.getY()-swipeY;
        boolean motion=ValueAnimator.areAnimatorsEnabled();
        if (action==android.view.MotionEvent.ACTION_MOVE && !draggingTab) {
            int slop=android.view.ViewConfiguration.get(this).getScaledTouchSlop();
            if (Math.abs(dy)>slop && Math.abs(dy)>=Math.abs(dx)) trackingTabSwipe=false;
            else if (Math.abs(dx)>slop && Math.abs(dx)>1.6f*Math.abs(dy)) {
                draggingTab=true;
                android.view.MotionEvent cancel=android.view.MotionEvent.obtain(event);
                cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                if(pageMotion!=null)pageMotion.end();
                scroll.animate().cancel();
                scroll.setAlpha(1f);
                dragStart=Math.copySign(slop,dx);
                dragOffset=scroll.getTranslationX();
            }
        }
        if (draggingTab && action==android.view.MotionEvent.ACTION_MOVE) {
            if(motion){
                boolean edge=(swipeTab==0 && dx>0)||(swipeTab==mainTabs.length-1 && dx<0);
                float limit=edge?dp(24):scroll.getWidth()*.33f;
                float distance=(dx-dragStart)*(edge?.24f:.94f);
                if(limit<1f)return true;
                scroll.setTranslationX(dragOffset+limit*(float)Math.tanh(distance/limit));
            }
            return true;
        }
        if (action==android.view.MotionEvent.ACTION_UP ||
            action==android.view.MotionEvent.ACTION_CANCEL ||
            action==android.view.MotionEvent.ACTION_POINTER_DOWN) {
            trackingTabSwipe=false;
            if (draggingTab) {
                draggingTab=false;
                int direction=dx<0?1:-1;
                int next=swipeTab+direction;
                swipeSpeed.computeCurrentVelocity(1000);
                float velocity=-direction*swipeSpeed.getXVelocity();
                boolean flick=velocity>dp(540) && Math.abs(dx)>dp(24);
                boolean far=Math.abs(dx)>=Math.min(dp(88),scroll.getWidth()*.22f);
                if(action==android.view.MotionEvent.ACTION_UP && next>=0 && next<mainTabs.length
                        && Math.abs(dx)>1.4f*Math.abs(dy) && velocity>-dp(420) && (far||flick)){
                    switchTab(direction,mainTabs[next]);
                }else if(motion){
                    scroll.animate().translationX(0).setDuration(240).setInterpolator(MOTION).start();
                }else scroll.setTranslationX(0);
                return true;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean touchInsideInteractiveView(android.view.MotionEvent event,String tag) {
        View map="connection-overlay".equals(tag)?connectionOverlay:root.findViewWithTag(tag);
        if (map==null) return false;
        android.graphics.Rect visible=new android.graphics.Rect();
        return map.getGlobalVisibleRect(visible)
            && visible.contains((int)event.getX(),(int)event.getY());
    }

    private MotionStrip.DockPosition dockPosition;
    private int lastDockSelection=-1;
    private void nav(int selected) {
        boolean switched=lastDockSelection!=selected;
        lastDockSelection=selected;
        if (role!=Role.ADMIN && account!=null && back==null){
            swipeTab=selected;
            currentRoute=()->mainTabs[selected];
        }
        if (role==Role.ADMIN) {
            LinearLayout bar=row();
            String[] labels={"Пользователи","Чаты","Обращения"};
            Runnable[] actions={()->users("",1),this::inbox,this::tickets};
            for (int i=0;i<labels.length;i++) {
                Button item=button(labels[i],i==selected,actions[i]);
                item.setTextSize(11);
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-2,1);
                if (i>0) size.leftMargin=dp(5);
                bar.addView(item,size);
            }
            add(footer,bar,0);
            return;
        }

        LinearLayout dock=new LinearLayout(this){
            private float downX,downY;
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent event){
                if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN){
                    downX=event.getX();
                    downY=event.getY();
                }
                if(event.getActionMasked()==android.view.MotionEvent.ACTION_MOVE&&
                    Math.abs(event.getX()-downX)>dp(14)&&Math.abs(event.getX()-downX)>Math.abs(event.getY()-downY)*1.4f)
                    return true;
                return false;
            }
            @Override public boolean onTouchEvent(android.view.MotionEvent event){
                if(event.getActionMasked()==android.view.MotionEvent.ACTION_UP){
                    float dx=event.getX()-downX;
                    if(Math.abs(dx)>=dp(32)&&Math.abs(dx)>Math.abs(event.getY()-downY)*1.4f){
                        int next=Math.max(0,Math.min(mainTabs.length-1,selected+(dx<0?1:-1)));
                        if(next!=selected)switchTab(next>selected?1:-1,mainTabs[next]);
                    }
                }
                return true;
            }
        };
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(dp(9),dp(5),dp(9),dp(6));
        dock.setTag("bottom-navigation");
        snowLayer.dock=dock;
        MotionStrip bar=new MotionStrip(this,0xffff8938,dp(32));
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(shape(0xff101e41,36));
        bar.setBaselineAligned(false);
        int[] colors=new int[]{0xffff725c,0xffff9740,0xff75cbff,0xff7be6bc,0xffd5aafa};
        android.content.res.Configuration metrics=getResources().getConfiguration();
        boolean narrow=metrics.screenWidthDp<=360 || metrics.fontScale>1.15f;
        boolean shortLandscape=getResources().getConfiguration().screenHeightDp<=430
            &&getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        bar.setPadding(dp(narrow?4:8),dp(5),dp(narrow?4:8),dp(5));
        String[] labels={"Главная","Активность","Чаты","Профиль","Настройки"};
        if(back==null && account!=null && scroll instanceof SectionScroll){
            ((SectionScroll)scroll).sections(labels,selected,destination->{
                gentleFeedback(dock);
                verticalTab=true;
                try{switchTab(Integer.signum(destination-selected),mainTabs[destination]);}
                finally{verticalTab=false;}
            });
        }
        Runnable[] actions=mainTabs;
        int[] icons={R.drawable.ui_home,R.drawable.ui_activity,R.drawable.ui_chats,R.drawable.ui_profile,R.drawable.ui_settings};
        for (int i=0;i<labels.length;i++) {
            boolean active=i==selected;
            int tint=active?0xff101e41:colors[i];
            LinearLayout item=column();
            item.setGravity(Gravity.CENTER);
            item.setClipToPadding(false);
            item.setClipChildren(false);
            item.setBaselineAligned(false);
            item.setMinimumHeight(dp(shortLandscape?48:54));
            item.setContentDescription(labels[i]);
            item.setSelected(active);
            item.setFocusable(true);
            item.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            ImageView image=new ImageView(this);
            image.setImageDrawable(icon(icons[i],tint));
            int iconSize=shortLandscape?19:22;
            item.addView(image,new LinearLayout.LayoutParams(dp(iconSize),dp(iconSize)));
            TextView caption=text(labels[i],12,active?tint:Color.WHITE,true);
            caption.setMaxLines(1);
            caption.setHorizontallyScrolling(false);
            caption.setIncludeFontPadding(false);
            caption.setAutoSizeTextTypeUniformWithConfiguration(8,13,1,android.util.TypedValue.COMPLEX_UNIT_DIP);
            caption.setGravity(Gravity.CENTER);
            caption.setSelected(active);
            item.addView(caption,new LinearLayout.LayoutParams(-1,dp(19)));
            if(i==2){chatTab=caption;updateChatTab();}
            if (active&&android.os.Build.VERSION.SDK_INT>=30) item.setStateDescription("Выбрано");
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?0x33ffffff:pressColor()),
                null,shape(Color.WHITE,24)));
            pressMotion(item,.96f);
            item.setElevation(0);
            Runnable action=actions[i];
            int targetTab=i;
            item.setOnClickListener(view->{
                if(active&&back==null){scroll.smoothScrollTo(0,0);return;}
                gentleFeedback(view);
                switchTab(targetTab>=selected?1:-1,action);
            });
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-1,i==1||i==4?1.18f:i==2?.85f:1f);
            if (i>0) size.leftMargin=dp(narrow?1:4);
            bar.addView(item,size);
        }
        dockPosition=bar.dock(selected,colors,switched?dockPosition:null);
        dock.addView(bar,new LinearLayout.LayoutParams(-1,-2));
        root.addView(dock,new LinearLayout.LayoutParams(-1,-2));
        if (footer.getChildCount()==1&&status.getVisibility()==View.GONE) footer.setVisibility(View.GONE);
        root.requestApplyInsets();
    }

    private EditText field(LinearLayout parent, String label, String initial, int type) {
        return field(parent,label,initial,type,12);
    }

    private EditText field(LinearLayout parent, String label, String initial, int type, int labelGap) {
        EditText input = new EditText(this);
        input.setSingleLine((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        input.setInputType(type);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setTextSize(16);
        input.setText(initial);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setMinHeight(dp(52));
        input.setBackground(fieldSurface());
        android.animation.StateListAnimator lift=new android.animation.StateListAnimator();
        lift.addState(new int[]{android.R.attr.state_focused},android.animation.ObjectAnimator.ofFloat(input,"translationZ",dp(3)).setDuration(180));
        lift.addState(new int[]{},android.animation.ObjectAnimator.ofFloat(input,"translationZ",0f).setDuration(220));
        input.setStateListAnimator(lift);
        input.setHighlightColor(pressColor());
        if (!label.isEmpty()) {
            input.setId(View.generateViewId());
            TextView title = text(label, 14, INK, true);
            title.setLabelFor(input.getId());
            add(parent, title, labelGap);
        }
        input.setImeOptions((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
            ? android.view.inputmethod.EditorInfo.IME_ACTION_NONE
            : android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        add(parent, input, 5);
        return input;
    }

    private void attachNameSuggestions(EditText first,EditText last,EditText middle) {
        nameSuggestions(first,"first");
        nameSuggestions(last,"last");
        nameSuggestions(middle,"middle");
    }

    private JSONArray localNames(String file) throws Exception {
        try(InputStream stream=getAssets().open("names/"+file);
            ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];
            int n;
            while((n=stream.read(buf))!=-1)out.write(buf,0,n);
            return new JSONArray(out.toString("UTF-8"));
        }
    }

    private void nameSuggestions(EditText field,String kind) {
        if(field==null || !(field.getParent() instanceof LinearLayout))return;
        JSONArray names=new JSONArray();
        LinearLayout parent=(LinearLayout)field.getParent();
        android.widget.HorizontalScrollView strip=new android.widget.HorizontalScrollView(this);
        strip.setTag("horizontal-strip");
        strip.setHorizontalScrollBarEnabled(false);
        strip.setVisibility(View.GONE);
        LinearLayout options=row();
        strip.addView(options);
        parent.addView(strip,parent.indexOfChild(field),new LinearLayout.LayoutParams(-1,-2));
        java.util.Map<String,JSONArray> cache=new java.util.HashMap<>();
        java.util.Set<String> pending=new java.util.HashSet<>();
        Runnable[] update={null};
        update[0]=()->{
            options.removeAllViews();
            String prefix=normalizeName(input(field));
            if (field.hasFocus() && !prefix.isEmpty()) {
                String keyFile=String.format(Locale.ROOT,"%s-%04x.json",kind,(int)prefix.charAt(0));
                JSONArray suggestions=cache.getOrDefault(keyFile,names);
                if (!cache.containsKey(keyFile) && pending.add(keyFile)) {
                    requestOn(photoWorkers,()->localNames(keyFile),loaded->{
                        cache.put(keyFile,loaded);
                        pending.remove(keyFile);
                        update[0].run();
                    },error->{
                        pending.remove(keyFile);
                        cache.put(keyFile,names);
                    });
                }
                for (int i=0;i<suggestions.length() && options.getChildCount()<5;i++) {
                    String candidate=suggestions.optString(i);
                    String key=normalizeName(candidate);
                    if (!key.startsWith(prefix) || key.equals(prefix)) continue;
                    Button chip=button(candidate,false,()->{
                        field.setText(candidate);
                        field.setSelection(candidate.length());
                        strip.setVisibility(View.GONE);
                    });
                    chip.setMinHeight(dp(48));
                    pressMotion(chip,.96f);
                    LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-2,-2);
                    size.setMarginEnd(dp(6));
                    options.addView(chip,size);
                }
            }
            strip.setVisibility(options.getChildCount()==0?View.GONE:View.VISIBLE);
            strip.scrollTo(0,0);
        };
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence text,int start,int before,int count) { update[0].run(); }
            @Override public void afterTextChanged(android.text.Editable text) {}
        });
        View.OnFocusChangeListener previous=field.getOnFocusChangeListener();
        field.setOnFocusChangeListener((view,focused)->{
            if (previous!=null) previous.onFocusChange(view,focused);
            update[0].run();
        });
        update[0].run();
    }

    private static String normalizeName(String value) {
        return value.toLowerCase(RUSSIAN).replace('ё','е').replace('a','а');
    }

    private static JSONObject obj(Object... pairs) {
        JSONObject value = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) {
            try { value.put((String) pairs[i], pairs[i + 1]); }
            catch (org.json.JSONException e) { throw new IllegalArgumentException(e); }
        }
        return value;
    }

    private static String value(JSONObject data, String key) {
        return data == null || data.isNull(key) ? "" : data.optString(key);
    }

    private static JSONArray list(JSONObject data, String key) {
        JSONArray array = data == null ? null : data.optJSONArray(key);
        return array == null ? new JSONArray() : array;
    }

    private static String input(EditText field) {
        return field.getText().toString().trim();
    }

    private <T> void request(Load<T> load, Result<T> complete) {
        request(load, complete, this::message);
    }

    private <T> void request(Load<T> load, Result<T> complete, Result<String> failed) {
        requestOn(io,load,complete,failed);
    }

    private <T> void requestOn(ExecutorService pool,Load<T> load,Result<T> complete,Result<String> failed) {
        int visible = screen;
        pool.execute(() -> {
            try {
                T value = load.run();
                ui.post(() -> { if (visible == screen) complete.accept(value); });
            } catch (Exception error) {
                String description = error instanceof SvoyApi.Failure ? error.getMessage()
                    : "Не удалось связаться с сервером. Проверьте подключение и повторите.";
                ui.post(() -> { if (visible == screen) failed.accept(description); });
            }
        });
    }

    private Button submit(LinearLayout parent, String label, boolean primary, String path,
                        JsonAction payload, Result<JSONObject> success) {
        Button[] reference = new Button[1];
        reference[0] = button(label, primary, () -> {
            if(!reference[0].isEnabled())return;
            JSONObject data = payload.make();
            if (data == null) return;
            reference[0].setEnabled(false);
            message("");
            SvoyApi current = api;
            request(() -> (JSONObject) current.json(path, data), result -> {
                reference[0].setEnabled(true);
                success.accept(result);
            }, error -> {
                reference[0].setEnabled(true);
                message(error);
            });
        });
        add(parent, reference[0], 12);
        return reference[0];
    }

    private void welcome() {
        CoachOverviewWidget.clear(this);
        stopEvents();
        role = null;
        state = new JSONObject();
        account = null;
        afterEntryUnlock=null;
        entryVerified=false;
        page("Свой темп", null);
        LinearLayout intro = column();
        intro.setPadding(dp(18), dp(14), dp(18), dp(14));
        intro.setBackground(shape(0xff141414, 22));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.svoy_brand_orange);
        intro.addView(mark, new LinearLayout.LayoutParams(dp(38), dp(38)));
        add(intro, text("Тренируйтесь\nв своём темпе", 26, Color.WHITE, true), 8);
        add(intro, text("Выберите раздел, чтобы продолжить.", 16, 0xffffe1ca, false), 8);
        add(body, intro, 0);
        for (Role option : Role.values()) {
            String description = option == Role.ATHLETE ? "Поиск тренера, записи и сообщения"
                : option == Role.COACH ? "Анкета, тренировки и переписки" : "Пользователи, чаты и обращения";
            LinearLayout tile = card(body);
            tile.setPadding(dp(12), dp(8), dp(12), dp(8));
            add(tile, button(option.label, option == Role.ATHLETE, () -> select(option)), 0);
            add(tile, text(description, 13, MUTED, false), 4);
        }
    }

    private void select(Role option) {
        stopEvents();
        chatDrafts.clear();
        role = option;
        api = new SvoyApi(option.origin);
        lastUnreadByPeer.clear();
        unreadPrimed=false;
        unreadMessages=0;
        unreadLoading=false;
        if(option!=Role.ADMIN && !preference("alertSetupSeen",false) && pendingAlert()!=null){
            registrationNotifications(()->select(option));
            return;
        }
        if(option!=Role.ADMIN && android.webkit.CookieManager.getInstance()
                .getCookie(option.origin+"/api/auth/session")==null){
            if(option==Role.COACH)coachEntry();else athleteEntry();
            return;
        }
        if (option==Role.COACH) {
            coachEntry();
            activate();
            return;
        }
        page("Вход",null,option==Role.ATHLETE);
        if (option==Role.ATHLETE) {
            body.setGravity(Gravity.CENTER);
            TextView checking=text("Проверяем вход…",15,0xffd5c6bb,false);
            checking.setGravity(Gravity.CENTER);
            add(body,checking,0);
            Button open=button("Открыть экран входа",false,this::athleteEntry);
            open.setTextColor(Color.WHITE);
            open.setBackground(shape(0xff25211f,16));
            add(footer,open,0);
        } else {
            add(body,text("Проверяем сессию…",16,MUTED,false),10);
        }

        activate();
    }

    private void activate() {
        activate(false);
    }

    private void activate(boolean locallyVerified) {
        activate(locallyVerified,false);
    }

    private boolean hasRoleProfile(JSONObject snapshot,Role active,JSONObject identity){
        JSONObject serverAccount=snapshot.optJSONObject("account");
        if(serverAccount==null || !value(identity,"id").equals(value(serverAccount,"id")))return false;
        if(active==Role.ADMIN)return snapshot.optBoolean("isAdmin");
        JSONArray roles=serverAccount.optJSONArray("roles");
        if(roles!=null)for(int i=0;i<roles.length();i++)
            if(active.apiRole.equals(roles.optString(i)))return true;
        return false;
    }

    private void clearExpiredSession(){
        stopEvents();
        chatDrafts.clear();
        account=null;
        state=new JSONObject();
        offlineEntry=false;
        entryVerified=false;
        afterEntryUnlock=null;
        if(appLock!=null){appLock.dismiss();appLock=null;}
        CoachOverviewWidget.clear(this);
        getPreferences(MODE_PRIVATE).edit().remove("appCodeConfigured").remove("appCodeHash")
            .remove("appCodeSalt").remove("devicePinV2").remove("appCodeFailures")
            .remove("appCodeRetryAt").remove("appCodeBiometric").apply();
        avatars.evictAll();
        ChatNotificationJob.cancel(this);
        getSystemService(android.app.NotificationManager.class).cancel(21);
        android.webkit.CookieManager cookies=android.webkit.CookieManager.getInstance();
        for(String cookie:new String[]{"line_session","aspart","aspart_coach"})
            cookies.setCookie(role.origin,cookie+"=; Max-Age=0; Path=/; Secure");
        cookies.flush();
        if(role==Role.ATHLETE)athleteEntry();
        else if(role==Role.COACH)coachEntry();
        else auth(false);
    }

    private void activate(boolean locallyVerified,boolean explicitLogin) {
        if(!internetAvailable()){
            handleActivationFailure();
            return;
        }
        SvoyApi current = api;
        Role active = role;
        request(() -> {
            JSONObject session = (JSONObject) current.json("/api/auth/session", null);
            JSONObject identity = session.optJSONObject("account");
            if (identity == null) return new JSONObject[]{null, null};
            JSONObject snapshot = (JSONObject) current.json("/api/state", null);
            if (explicitLogin && active != Role.ADMIN && !hasRoleProfile(snapshot,active,identity)) {
                current.json("/auth/profiles", obj("role", active.apiRole));
                snapshot = (JSONObject) current.json("/api/state", null);
            }
            if(!hasRoleProfile(snapshot,active,identity))return new JSONObject[]{null,null};
            if(active!=Role.ADMIN)current.json("/api/privacy",obj("version",PrivacyApp.VERSION,"accept",true));
            return new JSONObject[]{identity, snapshot};
        }, result -> {
            offlineEntry=false;
            if(result[0]==null){
                clearExpiredSession();
                return;
            }
            account = result[0];
            state = result[1];
            saveWidgetSchedule();
            if (role == Role.ADMIN && !state.optBoolean("isAdmin")) {
                auth(false);
                message("У этого аккаунта нет доступа к админке.");
                return;
            }
            afterEntryUnlock=()->{
                watchChat();
                JSONObject user=state.optJSONObject("user");
                if (role==Role.ATHLETE && user!=null && user.optBoolean("needsAthleteProfile")) basicProfile(true);

                else if (role==Role.COACH && state.optJSONObject("ownCoach")==null) basicProfile(true);
                else home();
            };
            if(locallyVerified&&entryVerified&&foreground){
                Runnable destination=afterEntryUnlock;
                afterEntryUnlock=null;
                destination.run();
                openNotificationInbox();
                refreshUnread();
            }else{
                entryVerified=false;
                if(foreground)showAppLock();
            }
        }, error -> {
            if(error.startsWith("Доступ с этого устройства")){
                entryVerified=false;
                page("Доступ ограничен",this::finish,true);
                LinearLayout panel=card(body);
                add(panel,text(error,17,INK,true),6);
                add(panel,button("Выйти",false,this::finish),10);
            }else handleActivationFailure();
        });
    }

    private static String sportKey(String s){
        return s.toLowerCase(RUSSIAN).replace('ё','е').replace("-","").replace(" ","");
    }

    private static boolean validSport(String input){
        return !input.equalsIgnoreCase("Другое") && input.length()<=40 &&
            input.matches("[\\p{L}\\p{N} .,+()&/’'×№–—-]+") && input.codePoints().anyMatch(Character::isLetter);
    }

    private void chooseSport(EditText sport){
        android.app.Dialog dialog=new android.app.Dialog(this,dark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout content=column();
        decorateScene(content);
        content.setPadding(dp(12),dp(10),dp(12),dp(8));
        content.setFocusableInTouchMode(true);
        LinearLayout header=row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button("Назад",false,dialog::dismiss),new LinearLayout.LayoutParams(-2,dp(48)));
        TextView title=text("Вид спорта",20,INK,true);
        title.setPadding(dp(12),0,0,0);
        header.addView(title);
        add(content,header,0);
        sportPicker(content,input(sport),choice->{sport.setText(choice);dialog.dismiss();});
        dialog.setContentView(content);content.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        dialog.show();dialog.getWindow().setLayout(-1,-1);
    }

    private void sportPicker(LinearLayout panel,String initial,java.util.function.Consumer<String> select){
        JSONObject groups=athleteCatalog.optJSONObject("sportGroups");
        JSONObject aliases=athleteCatalog.optJSONObject("sportAliases");
        java.util.LinkedHashSet<String> sports=new java.util.LinkedHashSet<>(java.util.Arrays.asList(
            "Фитнес","Бокс","Плавание","Теннис","Футбол","Бег","Йога","Падел","Хоккей","ММА"));
        JSONArray catalog=list(athleteCatalog,"sports");
        for(int i=0;i<catalog.length();i++)sports.add(catalog.optString(i));
        boolean custom=!initial.isEmpty()&&!sports.contains(initial);
        if(custom)sports.add(initial);
        JSONArray coaches=list(state,"coaches");
        for(int i=0;i<coaches.length();i++)sports.add(value(coaches.optJSONObject(i),"sport"));
        sports.remove("");sports.remove("Другое");
        java.util.Map<String,String> index=new java.util.LinkedHashMap<>();
        for(String s:sports)index.put(s,sportKey(s+" "+(aliases==null?"":aliases.optString(s))));
        EditText query=field(panel,"","",InputType.TYPE_CLASS_TEXT,6);
        query.setHint("Поиск по виду спорта");
        query.setSingleLine(true);
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        android.widget.HorizontalScrollView strip=new android.widget.HorizontalScrollView(this);
        strip.setTag("horizontal-strip");strip.setHorizontalScrollBarEnabled(false);
        LinearLayout tags=row();strip.addView(tags);add(panel,strip,6);
        android.widget.ListView results=new android.widget.ListView(this);
        results.setDivider(null);
        panel.addView(results,new LinearLayout.LayoutParams(-1,0,1));
        java.util.List<String> shown=new java.util.ArrayList<>();
        android.widget.BaseAdapter adapter=new android.widget.BaseAdapter(){
            public int getCount(){return shown.size();}
            public Object getItem(int i){return shown.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,android.view.ViewGroup container){
                String name=shown.get(i);
                TextView label=recycled==null?text("",16,INK,true):(TextView)recycled;
                label.setText(name);
                label.setGravity(Gravity.CENTER_VERTICAL);
                label.setMinHeight(dp(54));
                label.setPadding(dp(14),dp(9),dp(14),dp(9));
                label.setCompoundDrawablePadding(dp(10));
                label.setCompoundDrawablesRelative(sportSymbol(name,accentText()),null,null,null);
                label.setBackground(surface(name.equals(initial)?PALE:WHITE,14));
                return label;
            }
        };
        results.setAdapter(adapter);
        results.setOnItemClickListener((parent,v,pos,id)->select.accept(shown.get(pos)));
        Button other=button("Другое · указать свой вариант",false,()->{
            LinearLayout box=column();box.setPadding(dp(18),0,dp(18),0);
            EditText own=field(box,"Название спорта",input(query).isEmpty()&&custom?initial:input(query),InputType.TYPE_CLASS_TEXT,6);
            own.setSingleLine(true);
            AlertDialog dialog=themedDialog().setTitle("Другое").setView(box).setNegativeButton("Отмена",null).setPositiveButton("Выбрать",null).create();
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String name=input(own);
                if(!validSport(name)){
                    own.setError("Нужна хотя бы одна буква, до 40 символов");return;
                }
                dialog.dismiss();select.accept(name);
            });
        });
        add(panel,other,6);
        String[] category={"Все"};
        Runnable render=()->{
            String term=sportKey(input(query));
            shown.clear();
            JSONArray subset=groups==null?null:groups.optJSONArray(category[0]);
            if(subset!=null){
                for(int i=0;i<subset.length();i++){
                    String name=subset.optString(i);
                    if(index.getOrDefault(name,"").contains(term))shown.add(name);
                }
            }else for(String name:sports)if(index.get(name).contains(term))shown.add(name);
            if(term.isEmpty()&&shown.remove(initial))shown.add(0,initial);
            adapter.notifyDataSetChanged();
            results.setSelection(0);
            other.setText(shown.isEmpty()?"Ничего не найдено · указать свой спорт":"Другое · указать свой вариант");
        };
        java.util.List<String> sections=new java.util.ArrayList<>();
        sections.add("Все");
        if(groups!=null)groups.keys().forEachRemaining(sections::add);
        for(String name:sections){
            Button tag=button(name,false,()->{
                category[0]=name;
                for(int j=0;j<tags.getChildCount();j++){
                    Button item=(Button)tags.getChildAt(j);
                    item.setBackground(surface(name.contentEquals(item.getText())?PALE:WHITE,16));
                }
                render.run();
            });
            tag.setTextSize(14);
            tag.setBackground(surface(name.equals("Все")?PALE:WHITE,16));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(46));
            lp.rightMargin=dp(6);
            tags.addView(tag,lp);
        }
        query.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){render.run();}
            public void afterTextChanged(android.text.Editable s){}
        });
        render.run();
    }

    private void sportPage(String initial,java.util.function.Consumer<String> chosen){
        int pos=root.indexOfChild(scroll);
        root.removeView(scroll);
        LinearLayout panel=column();
        panel.setPadding(dp(12),0,dp(12),dp(6));
        root.addView(panel,pos,new LinearLayout.LayoutParams(-1,0,1));
        sportPicker(panel,initial,chosen);
    }

    private boolean knownName(String kind,String value) throws Exception {
        String key=normalizeName(value);
        JSONArray directory=localNames(String.format(Locale.ROOT,"%s-%04x.json",kind,(int)key.charAt(0)));
        for(int i=0;i<directory.length();i++){
            if(normalizeName(directory.optString(i)).equals(key))return true;
        }
        return false;
    }

    private boolean validProfileName(EditText field,boolean optional){
        String name=input(field).replaceAll(" +"," ");
        if(optional&&(name.isEmpty()||name.equals("-")))return true;
        if(name.length()>60||!name.matches("[А-Яа-яЁё]+(?:[ -][А-Яа-яЁё]+)*")){
            field.setError(name.isEmpty()?"Заполните поле":"До 60 букв кириллицей. Можно использовать пробел и дефис.");
            field.requestFocus();
            return false;
        }
        if(!name.equals(field.getText().toString()))field.setText(name);
        return true;
    }

    private void profileRibbon(LinearLayout track,TextView label,TextView percent){
        GradientDrawable ribbon=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xff142a54,0xff214968,0xff12645f});
        ribbon.setCornerRadius(dp(22));
        ribbon.setStroke(dp(1),0x66ffffff);
        track.setBackground(ribbon);
        label.setTextColor(Color.WHITE);
        percent.setTextColor(0xff142544);
        percent.setBackground(shape(0xffffb066,14));
        percent.setPadding(dp(10),dp(4),dp(10),dp(4));
    }

    private static final class ProfileCounter implements Runnable {
        final TextView percent;
        int shown, start, goal;
        ProfileCounter(TextView percent,int initial){
            this.percent=percent;
            shown=goal=initial;
            percent.setText(initial+"%");
        }
        long began;
        void move(int target){
            if(goal==target)return;
            percent.removeCallbacks(this);
            start=shown;
            goal=target;
            began=android.os.SystemClock.uptimeMillis();
            if(!ValueAnimator.areAnimatorsEnabled())shown=goal;
            percent.setText(shown+"%");
            if(shown!=goal)percent.postOnAnimation(this);
        }
        public void run(){
            long elapsed=android.os.SystemClock.uptimeMillis()-began;
            float t=Math.min(1f,elapsed/620f);
            // Linear through the first half, then ease out to zero velocity.
            float progress=t<.5f?4*t/3:1-4*(1-t)*(1-t)/3;
            int distance=Math.abs(goal-start);
            int covered=t>=1?distance:Math.min(distance-1,Math.round(distance*progress));
            int value=start+Integer.signum(goal-start)*covered;
            if(shown!=value){
                shown=value;
                percent.setText(shown+"%");
            }
            if(shown!=goal)percent.postOnAnimation(this);
        }
    }

    private TextView registrationTip(LinearLayout parent){
        LinearLayout row=row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(shape(PALE,16));
        row.setPadding(dp(8),dp(6),dp(12),dp(6));
        ImageView fox=new ImageView(this);
        if(bannerArt[6]==null)bannerArt[6]=artRegion("riko.webp",4,4,6);
        fox.setImageBitmap(bannerArt[6]);
        fox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(fox,new LinearLayout.LayoutParams(dp(54),dp(54)));
        TextView tip=text("",14,INK,true);
        tip.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        row.addView(tip,new LinearLayout.LayoutParams(0,-2,1));
        add(parent,row,10);
        return tip;
    }

    private void basicProfile(boolean firstVisit){
        boolean trainer=role==Role.COACH;
        JSONObject user=state.optJSONObject("user"),coach=state.optJSONObject("ownCoach");
        JSONObject data=trainer&&coach!=null?coach:user;
        String[] confirmed={""};
        int[] step={0};
        boolean[] saving={false};
        Runnable[] draw={null};
        Runnable previous=()->{
            if(step[0]==5){back.run();return;}
            if(saving[0])return;
            if(step[0]>0){step[0]--;draw[0].run();}
            else if(firstVisit)showExitMenu();else profile();
        };
        page("Базовый профиль",previous);
        LinearLayout track=card(body);
        LinearLayout heading=row();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView progress=text("",15,INK,true);
        heading.addView(progress,new LinearLayout.LayoutParams(0,-2,1));
        TextView percent=text("",16,INK,true);
        percent.setFontFeatureSettings("tnum");
        heading.addView(percent);
        add(track,heading,0);
        profileRibbon(track,progress,percent);
        ProfileCounter counter=new ProfileCounter(percent,step[0]*20);
        LinearLayout path=row();
        path.setGravity(Gravity.CENTER_VERTICAL);
        add(track,path,10);
        TextView[] circles=new TextView[5];
        View[] links=new View[4];
        Button metroStep=button("Перейти к шагу «Метро»",false,()->{
            if(!saving[0]){step[0]=3;draw[0].run();}
        });
        if(!firstVisit)add(track,metroStep,10);
        String[] names={"ФИО","Год рождения",trainer?"Специализация":"Ваш спорт","Метро","Проверка"};
        for(int i=0;i<5;i++){
            if(i>0){
                links[i-1]=new View(this);
                path.addView(links[i-1],new LinearLayout.LayoutParams(0,dp(4),1));
            }
            TextView dot=circles[i]=text("",15,INK,true);
            dot.setGravity(Gravity.CENTER);
            path.addView(dot,new LinearLayout.LayoutParams(dp(36),dp(36)));
            int target=i;
            dot.setOnClickListener(v->{if(!saving[0]&&(target<step[0]||(!firstVisit&&target==3&&step[0]<3))){step[0]=target;draw[0].run();}});
        }
        TextView tip=firstVisit?registrationTip(track):null;
        String[] guidance={"Проверьте имя и фамилию. Затем нажмите «Далее · Год рождения».",
            "Введите год четырьмя цифрами и нажмите «Далее · Спорт».",
            trainer?"Нажмите «Выбрать вид спорта» и укажите, чему вы учите.":"Нажмите «Выбрать вид спорта». Если пока не решили, нажмите «Пропустить».",
            "Откройте список или схему. Первой отметьте основную станцию и нажмите «Готово».",
            trainer?"Нажмите «Сохранить профиль». Для публикации откройте полный профиль.":"Всё верно? Нажмите «Сохранить профиль», чтобы перейти в кабинет."};
        LinearLayout form=profileSection("Как вас зовут?","Введите фамилию и имя кириллицей.");
        EditText last=field(form,"Фамилия",value(data,"lastName"),InputType.TYPE_CLASS_TEXT);
        EditText first=field(form,"Имя",value(data,"firstName"),InputType.TYPE_CLASS_TEXT);
        EditText middle=field(form,"Отчество, если есть",value(data,"patronymic"),InputType.TYPE_CLASS_TEXT);
        attachNameSuggestions(first,last,middle);
        LinearLayout age=profileSection("В каком году вы родились?","День и месяц указывать не нужно.");
        String birthday=value(user,"birthDate");
        EditText year=field(age,"Год рождения",birthday.length()>=4?birthday.substring(0,4):value(user,"birthYear"),InputType.TYPE_CLASS_NUMBER);
        year.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
        year.setHint("ГГГГ");
        LinearLayout discipline=profileSection(trainer?"Что вы преподаёте?":"Чем хотите заниматься?",
            trainer?"Выберите вид спорта или введите свой.":"Запомним выбор для поиска на этом устройстве. Шаг можно пропустить.");
        EditText sport=field(discipline,trainer?"Специализация тренера":"Вид спорта",trainer?value(coach,"sport"):preferredSport(),InputType.TYPE_CLASS_TEXT);
        sport.setHint("Например, бокс");
        add(discipline,button("Выбрать вид спорта",false,()->chooseSport(sport)),8);
        if(!trainer)add(discipline,button("Пропустить",false,()->{sport.setText(preferredSport());step[0]=3;draw[0].run();}),6);
        LinearLayout place=profileSection("Удобное метро","Можно выбрать несколько станций. Первая будет основной.");
        JSONArray[] stops={savedMetro(data,trainer?"place":"preferredMetro")};
        LinearLayout stations=new LinearLayout(this);
        stations.setOrientation(LinearLayout.VERTICAL);
        Button pick=button("Выбрать станции",false,()->{});
        Runnable refreshStops=new Runnable(){
            @Override public void run(){
                stations.removeAllViews();
                pick.setText(stops[0].length()==0?"Список и схема метро":"Изменить станции на схеме или в списке");
                profileStations(stations,stops[0],index->{
                    JSONArray remaining=new JSONArray();
                    for(int j=0;j<stops[0].length();j++)
                        if(j!=index)remaining.put(stops[0].opt(j));
                    stops[0]=remaining;
                    run();
                });
            }
        };
        java.util.function.Consumer<JSONArray> selected=items->{stops[0]=items;refreshStops.run();message("");};
        pick.setOnClickListener(v->chooseStops(stops[0],false,false,selected));
        Runnable nearby=()->chooseStops(stops[0],false,false,true,selected);
        add(place,button("Найти рядом · 2 км",false,nearby),8);
        add(place,pick,8);
        add(place,stations,0);
        LinearLayout review=card(body);
        LinearLayout[] pages={form,age,discipline,place,review};
        Runnable[] nextAction={null};
        Button next=button("Далее",true,()->nextAction[0].run());
        add(footer,next,0);
        Runnable paint=()->{
            int n=step[0];
            progress.setText(n==5?"Профиль сохранён":(n+1)+" / 5   "+names[n]);
            counter.move(n*20);
            metroStep.setVisibility(n==0?View.VISIBLE:View.GONE);
            for(int i=0;i<5;i++){
                TextView dot=circles[i];
                dot.setText(i<n?"":String.valueOf(i+1));
                dot.setTextColor(i==n?0xff152746:Color.WHITE);
                if(i<n)dot.setBackgroundResource(R.drawable.profile_done);
                else {
                    GradientDrawable circle=shape(i==n?0xffffb066:0x24ffffff,13);
                    circle.setStroke(dp(1),i==n?0xffffcc96:0x66ffffff);
                    dot.setBackground(circle);
                }
                dot.setContentDescription(names[i]+(i<n?", готово":i==n?", текущий шаг":""));
                dot.setEnabled((i<n||(!firstVisit&&i==3&&n<3))&&!saving[0]);
                if(i>0)links[i-1].setBackgroundColor(i<=n?0xff5fe0c7:0x55ffffff);
            }
        };
        draw[0]=()->{
            int n=step[0];
            message("");
            View focus=getCurrentFocus();
            if(focus!=null){
                getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(),0);
                focus.clearFocus();
            }
            if(tip!=null)tip.setText(guidance[n]);
            for(int i=0;i<5;i++)pages[i].setVisibility(i==n?View.VISIBLE:View.GONE);
            if(n==3)refreshStops.run();
            if(n==4){
                review.removeAllViews();
                sectionHeading(review,"Проверьте данные",R.drawable.ui_profile);
                String[] values={(input(last)+" "+input(first)+" "+input(middle)).trim(),input(year),
                    input(sport).isEmpty()?"Не выбран":input(sport),"Изменить"};
                for(int i=0;i<4;i++){
                    int target=i;
                    Button change=button(names[i]+" · "+values[i],false,()->{if(!saving[0]){step[0]=target;draw[0].run();}});
                    change.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                    add(review,change,6);
                }
                profileStations(review,stops[0],null);
                add(review,text("Нажмите на строку, чтобы исправить данные.",14,MUTED,false),8);
                if(trainer&&("approved".equals(value(state.optJSONObject("review"),"status"))||"pending".equals(value(state.optJSONObject("review"),"status"))))
                    add(review,text("Если данные изменились, анкета снова пройдёт проверку. До одобрения она не будет видна в каталоге.",15,accentText(),true),10);
                else if(trainer&&value(coach,"price").isEmpty())add(review,text("Пока нет тарифа, спортсмены смогут предлагать цену.",14,MUTED,false),8);
            }
            paint.run();
            next.setText(new String[]{"Далее · Год рождения","Далее · Спорт","Далее · Метро","Проверить данные","Сохранить профиль"}[n]);
            scroll.scrollTo(0,0);
            slideSection(pages[n],1);
        };
        nextAction[0]=()->{
            if(saving[0])return;
            int n=step[0];
            if(!(validProfileName(last,false)&&validProfileName(first,false)&&validProfileName(middle,true))){
                if(n!=0){step[0]=0;draw[0].run();message("Проверьте ФИО.");}return;
            }
            String family=input(last),given=input(first),key=family+"|"+given;
            if(n==0&&!key.equals(confirmed[0])){
                next.setEnabled(false);
                Runnable advance=()->{
                    if(step[0]!=0||!family.equals(input(last))||!given.equals(input(first)))return;
                    confirmed[0]=key;step[0]=1;draw[0].run();
                };
                requestOn(photoWorkers,()->(knownName("last",family)?"":"Фамилия: "+family+"\n")+
                    (knownName("first",given)?"":"Имя: "+given),warning->{
                    next.setEnabled(true);
                    if(!family.equals(input(last))||!given.equals(input(first)))return;
                    if(warning.isEmpty()){advance.run();return;}
                    themedDialog().setTitle("Проверьте написание")
                        .setMessage(warning.trim()+"\n\nТакого написания нет в справочнике. Если всё верно, продолжайте.")
                        .setNegativeButton("Исправить",null).setPositiveButton("Всё верно",(d,i)->advance.run()).show();
                },error->{next.setEnabled(true);advance.run();});
                return;
            }
            if(n>=1&&(!input(year).matches("[0-9]{4}")||Integer.parseInt(input(year))<1900||Integer.parseInt(input(year))>LocalDate.now(MOSCOW).getYear())){
                if(n!=1){step[0]=1;draw[0].run();}
                year.setError("Проверьте год рождения");year.requestFocus();return;
            }
            if(n>=2&&(trainer||!input(sport).isEmpty())&&!validSport(input(sport))){
                if(n!=2){step[0]=2;draw[0].run();}
                sport.setError("Укажите спорт буквами, до 40 символов");sport.requestFocus();return;
            }
            if(n>=3&&stops[0].length()==0){message("Выберите метро.");return;}
            if(n<4){step[0]++;draw[0].run();return;}
            JSONObject payload=obj("basicProfile",true,"firstName",input(first),"lastName",input(last),
                "patronymic",input(middle).isEmpty()?"-":input(middle),"birthYear",Integer.parseInt(input(year)),
                "sport",trainer?input(sport):"",trainer?"place":"preferredMetro",primaryStop(stops[0],"name"),
                "stationLine",primaryStop(stops[0],"line"),"metroStops",metroPayload(stops[0]));
            saving[0]=true;
            next.setEnabled(false);next.setText("Сохраняем…");
            SvoyApi current=api;
            request(()->(JSONObject)current.json(trainer?"/api/coach":"/api/athlete",payload),result->{
                if(!trainer){chosenSport=input(sport);savePreferredSport();}
                step[0]=5;paint.run();
                review.removeAllViews();
                sectionHeading(review,"Всё готово",R.drawable.ui_profile);
                add(review,text(trainer?"Данные сохранены. Статус публикации можно посмотреть в профиле.":"Дополнительные сведения можно добавить в полном профиле.",15,MUTED,false),8);
                next.setEnabled(true);
                next.setText(trainer&&coach==null?"Подтвердить телефон":"Продолжить");
                Runnable done=()->updateState(trainer&&coach==null?this::finishCoachProfilePhone:firstVisit?this::home:this::profile);
                nextAction[0]=done;
                back=done;
                scroll.scrollTo(0,0);
            },error->{saving[0]=false;next.setEnabled(true);next.setText("Сохранить профиль");message(error);});
        };
        draw[0].run();
    }

    private static final DateTimeFormatter BIRTHDAY_FORMAT = DateTimeFormatter
        .ofPattern("dd.MM.uuuu",Locale.ROOT).withResolverStyle(java.time.format.ResolverStyle.STRICT);

    private EditText[] birthDateField(LinearLayout form,JSONObject user) {
        add(form,text("Дата рождения",14,INK,true),14);
        LinearLayout parts=row();
        add(form,parts,6);
        String[] labels={"День","Месяц","Год"};
        String[] hints={"ДД","ММ","ГГГГ"};
        String[] saved=displayBirthDate(user).split("\\.");
        EditText[] fields=new EditText[3];
        for (int i=0;i<fields.length;i++) {
            LinearLayout cell=column();
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-2,i==2?1.35f:1f);
            if (i>0) size.setMarginStart(dp(8));
            parts.addView(cell,size);
            EditText part=field(cell,labels[i],saved.length==3?saved[i]:"",InputType.TYPE_CLASS_NUMBER,0);
            part.setHint(hints[i]);
            part.setGravity(Gravity.CENTER);
            part.setFilters(new InputFilter[]{new InputFilter.LengthFilter(i==2?4:2)});
            fields[i]=part;
        }
        for (int i=0;i<fields.length;i++) {
            EditText current=fields[i];
            EditText next=i+1<fields.length?fields[i+1]:null;
            EditText previous=i>0?fields[i-1]:null;
            if (next!=null) current.setNextFocusForwardId(next.getId());
            current.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
                private boolean inserted;
                @Override public void onTextChanged(CharSequence text,int start,int before,int count) {
                    inserted=count>before;
                }
                @Override public void afterTextChanged(android.text.Editable text) {
                    if (!current.hasFocus()) return;
                    if (text.length()==0 && previous!=null) {
                        previous.requestFocus();
                        previous.setSelection(previous.length());
                    } else if (next!=null && text.length()==2 && inserted) {
                        next.requestFocus();
                        next.setSelection(next.length());
                    }
                }
            });
        }
        return fields;
    }

    private String displayBirthDate(JSONObject user) {
        String iso = value(user,"birthDate");
        if (iso.isEmpty()) return "";
        try {
            return LocalDate.parse(iso).format(BIRTHDAY_FORMAT);
        } catch (java.time.format.DateTimeParseException ignored) {
            return "";
        }
    }

    private String readBirthDate(EditText[] fields) {
        for (int i=0;i<fields.length;i++) {
            if (!input(fields[i]).matches(i==2?"[0-9]{4}":"[0-9]{1,2}")) {
                fields[i].setError(i==2?"Введите год из четырёх цифр":"Заполните поле");
                fields[i].requestFocus();
                return null;
            }
        }
        try {
            LocalDate birthday=LocalDate.of(Integer.parseInt(input(fields[2])),
                Integer.parseInt(input(fields[1])),Integer.parseInt(input(fields[0])));
            if (birthday.getYear()>=1900 && !birthday.isAfter(LocalDate.now(MOSCOW))) return birthday.toString();
        } catch (java.time.DateTimeException ignored) {
            // The entered numbers do not form a calendar date.
        }
        fields[0].setError("Проверьте день, месяц и год рождения");
        fields[0].requestFocus();
        return null;
    }

    private void onboardPhoto() {
        showAthletePhotoOptions(null,this::home);
    }

    private void saveAthletePhoto(String photo,Runnable after) {
        uploadAthletePhoto(photo,after,button("Повторить загрузку",true,()->{}));
    }

    private void uploadAthletePhoto(String photo,Runnable after,Button retry) {
        retry.setOnClickListener(view->uploadAthletePhoto(photo,after,retry));
        retry.setEnabled(false);
        message("Сохраняем фото…");
        SvoyApi current=api;
        request(()->{
            current.saveAthletePhoto(obj("photo",photo));
            return true;
        },result->{
            if (retry.getParent()==footer) footer.removeView(retry);
            avatars.remove("/api/athlete/photo");
            message("");
            JSONObject user=state.optJSONObject("user");
            if (user!=null) {
                try {
                    user.put("hasAthletePhoto",true);
                    user.remove("needsAthletePhoto");
                } catch (org.json.JSONException impossible) {
                    throw new IllegalStateException(impossible);
                }
            }
            after.run();
        },error->{
            message("Не удалось подтвердить сохранение фото. "+error);
            if (retry.getParent()==null) add(footer,retry,8);
            retry.setEnabled(true);
        });
    }

    private void pickProfilePhoto(Result<String> result) {
        photoResult=result;
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE),PHOTO_REQUEST);
        } catch (android.content.ActivityNotFoundException unavailable) {
            photoResult=null;
            message("Галерея недоступна. Можно сделать фото камерой.");
        }
    }

    private void openAthleteCamera(Runnable after) {
        openProfileCamera(photo->saveAthletePhoto(photo,after));
    }

    private void openProfileCamera(Result<String> result) {
        if (checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingCamera=()->openProfileCamera(result);
            requestPermissions(new String[]{android.Manifest.permission.CAMERA},31);
            return;
        }
        faceCamera=new FaceCameraDialog(this,io,result::accept);
        faceCamera.show();
    }

    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] granted) {
        super.onRequestPermissionsResult(requestCode,permissions,granted);
        if(requestCode==CHAT_LOCATION){
            Runnable resume=pendingChatPermission;
            pendingChatPermission=null;
            if(resume!=null)resume.run();
            return;
        }
        if(requestCode==REQUEST_METRO_LOCATION){if(openMetro!=null)openMetro.locate();return;}
        if(requestCode==94){
            if(PhoneSteps.permitted(this))startWalking();
            else android.widget.Toast.makeText(this,"Для шагомера разрешите физическую активность в настройках приложения",android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if(requestCode==93){if(refreshActivity!=null)refreshActivity.run();return;}
        if(requestCode==87){
            boolean ok=granted.length>0&&granted[0]==android.content.pm.PackageManager.PERMISSION_GRANTED;
            String booking=pendingScan;
            pendingScan=null;
            if(ok && booking!=null) getWindow().getDecorView().post(()->scanVisit(booking));
            else message("Разрешите камеру в настройках приложения");
            return;
        }
        if(requestCode==132 || requestCode==32){
            if(granted.length>0 && granted[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)
                ReleaseAlert.retryPending(this);
            if(requestCode==132)return;
        }
        if (requestCode==32) {
            finishNotificationPermission();
            return;
        }
        if (requestCode!=31) return;
        Runnable after=pendingCamera;
        pendingCamera=null;
        if (after==null) return;
        if (granted.length>0&&granted[0]==android.content.pm.PackageManager.PERMISSION_GRANTED) after.run();
        else message("Разрешите доступ к камере или выберите фото из галереи.");
    }

    private void athletePhotoActions() {
        showAthletePhotoOptions(this::profile,this::profile);
    }

    private void showAthletePhotoOptions(Runnable back,Runnable after) {
        page("Фото профиля",back);
        LinearLayout panel=card(body);
        panel.setPadding(dp(18),dp(24),dp(18),dp(18));
        JSONObject user=state.optJSONObject("user");
        String photo=user!=null && user.optBoolean("hasAthletePhoto")?"/api/athlete/photo":"";
        LinearLayout.LayoutParams portrait=new LinearLayout.LayoutParams(dp(96),portraitHeight(96));
        portrait.gravity=Gravity.CENTER_HORIZONTAL;
        panel.addView(avatar(value(user,"name"),photo,false,96),portrait);
        TextView heading=text(photo.isEmpty()?"Добавьте фото":"Обновите фото",24,INK,true);
        heading.setGravity(Gravity.CENTER);
        add(panel,heading,14);
        TextView hint=text("Выберите снимок, где вы одни и лицо хорошо видно.",15,MUTED,false);
        hint.setGravity(Gravity.CENTER);
        hint.setLineSpacing(dp(2),1f);
        add(panel,hint,6);
        Button camera=button("Сделать фото",true,()->openAthleteCamera(after));
        camera.setMinHeight(dp(54));
        pressMotion(camera,.96f);
        add(panel,camera,20);
        Button gallery=button("Выбрать из галереи",false,()->pickProfilePhoto(data->saveAthletePhoto(data,after)));
        gallery.setMinHeight(dp(54));
        pressMotion(gallery,.96f);
        add(panel,gallery,8);
    }

    private void finishSportChoice() {
        if (editingPreferredSport) {
            savePreferredSport();
            editingPreferredSport=false;
            profile();
        } else {
            pickStation();
        }
    }

    private Runnable notificationContinuation;
    private Runnable refreshAlerts;

    private boolean playedEntryMotion;

    private void athleteEntry() { accessEntry(false); }

    private Button entryTools(Runnable entry){
        return button("Карта и условия",false,()->themedDialog().setTitle("Карта и условия")
            .setItems(new String[]{"Карта Москвы · 2ГИС","Условия использования"},(dialog,index)->{
                if(index==0)cityMap(entry);else showUsageTerms(entry);
            }).setNegativeButton("Закрыть",null).show());
    }

    private static final int ACCESS_NAVY=0xff143568, ACCESS_ORANGE=0xffff913f;
    private boolean guidedAccess;

    private View accessControl(int glyph,String label,Runnable action){
        android.widget.ImageButton control=new android.widget.ImageButton(this);
        control.setImageDrawable(icon(glyph,Color.WHITE));
        control.setContentDescription(label);
        control.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),null,shape(Color.WHITE,24)));
        control.setOnClickListener(v->{gentleFeedback(v);goBack(action);});
        return control;
    }

    private Button accessPrimary(Button button){
        int[][] states={{-android.R.attr.state_enabled},{}};
        android.graphics.drawable.StateListDrawable fill=new android.graphics.drawable.StateListDrawable();
        fill.addState(states[0],shape(dark?0xff344969:0xffe1eaf5,16));
        fill.addState(states[1],shape(ACCESS_ORANGE,16));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x220f2548),fill,shape(Color.WHITE,16)));
        button.setTextColor(new ColorStateList(states,new int[]{MUTED,0xff0f2341}));
        button.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        button.setTextSize(16);
        return button;
    }

    private void accessLink(Button button){
        button.setTextColor(dark?0xffb9dbff:0xff204d83);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x183270b5),null,shape(Color.WHITE,14)));
        button.setMinHeight(dp(48));
    }

    // Keep navigation fixed while the full-width scene and form share the remaining viewport.
    private boolean googleAccess;

    private View accessSteps(int step){
        boolean google=googleAccess;
        String[] names=google?new String[]{"Google","Защита аккаунта"}:
            new String[]{"Почта","Код с картинки","Письмо","Защита аккаунта"};
        return progressDots(names,google&&step==4?2:step);
    }

    private View progressDots(String[] names,int current){
        return progressDots(names,current,0);
    }
    private View progressDots(String[] names,int current,int lessonWidth){
        LinearLayout track=row();
        track.setGravity(Gravity.CENTER);
        int size=dp(lessonWidth>0?(lessonWidth<350?28:34):getResources().getConfiguration().screenWidthDp<350?26:30);
        int gap=dp(lessonWidth>0?Math.max(3,Math.min(24,(lessonWidth-255)/5)):getResources().getConfiguration().screenWidthDp<350?12:22);
        for(int i=1;i<=names.length;i++){
            boolean done=i<current, active=i==current;
            if(i>1){
                View link=new View(this);
                link.setBackgroundColor(i<=current?0xff61dfbd:0xff557599);
                track.addView(link,new LinearLayout.LayoutParams(gap,dp(2)));
            }
            TextView dot=text(done?"✓":String.valueOf(i),14,done||active?ACCESS_NAVY:Color.WHITE,true);
            dot.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,Math.min(dot.getTextSize(),size*.57f));
            dot.setGravity(Gravity.CENTER);
            dot.setIncludeFontPadding(false);
            dot.setPadding(0,0,0,0);
            GradientDrawable circle=shape(done?0xff61dfbd:active?ACCESS_ORANGE:0xff294c78,20);
            if(!done&&!active)circle.setStroke(dp(1),0xff7898bc);
            dot.setBackground(circle);
            dot.setContentDescription("Шаг "+i+" из "+names.length+". "+names[i-1]+(done?", выполнен":active?", текущий":", впереди"));
            track.addView(dot,new LinearLayout.LayoutParams(size,size));
        }
        return track;
    }

    private LinearLayout guidedAccessCard(int step,String title,String hint,int pose,Runnable previous){
        page(title,previous,step==0,true);
        guidedAccess=true;
        INK=dark?0xfff3f8ff:0xff102747;
        MUTED=dark?0xffc7d9f2:0xff465d73;
        WHITE=dark?0xff223955:Color.WHITE;
        PAPER=dark?0xff12233d:0xffeaf2fe;
        PALE=dark?0xff294767:0xffdeecff;
        BORDER=dark?0xff47648b:0xffbed3e9;
        int formColor=dark?0xff1a2e49:0xfff9fbff;
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{ACCESS_NAVY,ACCESS_NAVY,formColor,formColor}));
        getWindow().getDecorView().setSystemUiVisibility(dark?0:View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().setStatusBarColor(ACCESS_NAVY);
        getWindow().setNavigationBarColor(formColor);
        footer.setVisibility(View.GONE);
        footer.setBackgroundColor(formColor);
        status.setTextColor(dark?0xffffbaae:ERROR);
        android.content.res.Configuration config=getResources().getConfiguration();
        boolean narrow=config.screenWidthDp<350;
        int gutter=dp(Math.max(narrow?14:22,(config.screenWidthDp-492)/2));
        body.setPadding(0,0,0,0);
        body.setBackgroundColor(formColor);
        LinearLayout navigation=column();
        root.addView(navigation,root.indexOfChild(scroll),new LinearLayout.LayoutParams(-1,-2));
        LinearLayout bar=row();
        bar.setBackgroundColor(ACCESS_NAVY);
        bar.setMinimumHeight(dp(56));
        bar.setPadding(dp(6),dp(4),dp(6),dp(4));
        if(step==0){
            ImageView mark=new ImageView(this);
            brandIcon(mark);
            mark.setClipToOutline(true);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(dp(34),dp(34));
            size.setMarginStart(dp(10));
            bar.addView(mark,size);
        }else bar.addView(accessControl(R.drawable.ui_back,"Назад",previous),new LinearLayout.LayoutParams(dp(48),dp(48)));
        if(step==0){
            TextView caption=text(role==Role.COACH?"Тренерская":"Свой темп",17,Color.WHITE,true);
            caption.setGravity(Gravity.CENTER);
            bar.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
        }else bar.addView(accessSteps(step),new LinearLayout.LayoutParams(0,-2,1));
        if(step>1)bar.addView(accessControl(R.drawable.ui_dismiss_photo,"К выбору способа входа",role==Role.COACH?this::coachEntry:this::athleteEntry),
            new LinearLayout.LayoutParams(dp(48),dp(48)));
        else bar.addView(new View(this),new LinearLayout.LayoutParams(dp(step==0?44:48),1));
        add(navigation,bar,0);
        LinearLayout scene=row();
        if(winterValley==null){
            try(java.io.InputStream stream=getAssets().open("winter-valley.webp")){
                winterValley=BitmapFactory.decodeStream(stream);
            }catch(java.io.IOException ignored){}
        }
        scene.setBackgroundColor(ACCESS_NAVY);
        if(winterValley!=null)scene.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(),winterValley){
            final android.graphics.RectF target=new android.graphics.RectF();
            @Override public int getIntrinsicHeight(){return -1;}
            @Override public int getIntrinsicWidth(){return -1;}
            @Override public void draw(android.graphics.Canvas canvas){
                android.graphics.Rect bounds=getBounds();
                Bitmap image=getBitmap();
                float scale=Math.max(bounds.width()/(float)image.getWidth(),bounds.height()/(float)image.getHeight());
                float x=(bounds.width()-image.getWidth()*scale)/2;
                float y=(bounds.height()-image.getHeight()*scale)*.49f;
                target.set(x,y,bounds.width()-x,y+image.getHeight()*scale);
                canvas.drawBitmap(image,null,target,getPaint());
            }
        });
        scene.setBackground(new android.graphics.drawable.LayerDrawable(new Drawable[]{scene.getBackground(),
            new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xbf143568,0x44387bc7,0x08387bc7})}));
        scene.setGravity(Gravity.CENTER_VERTICAL);
        scene.setMinimumHeight(dp(Math.max(164,Math.min(246,config.screenHeightDp/3))));
        if(preference(SNOW_ENABLED,true))scene.setForeground(new HolidayTrim());
        scene.setPadding(gutter,dp(26),gutter/2,dp(40));
        LinearLayout speech=column();
        speech.setPadding(dp(14),dp(12),dp(14),dp(13));
        speech.setBackground(shape(Color.WHITE,18));
        speech.setElevation(dp(2));
        add(speech,text("Рико",15,0xffb34100,true),0);
        TextView words=text(hint,narrow?15:16,0xff112746,true);
        words.setLineSpacing(dp(2),1);
        add(speech,words,3);
        scene.addView(speech,new LinearLayout.LayoutParams(0,-2,1));
        View tail=new View(this){
            final android.graphics.Paint brush=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            final android.graphics.Path tip=new android.graphics.Path();
            @Override protected void onDraw(android.graphics.Canvas canvas){
                brush.setColor(Color.WHITE);
                tip.reset();tip.moveTo(0,0);tip.lineTo(getWidth(),getHeight()*.6f);
                tip.lineTo(0,getHeight());tip.close();canvas.drawPath(tip,brush);
            }
        };
        scene.addView(tail,new LinearLayout.LayoutParams(dp(10),dp(17)));
        ImageView fox=new ImageView(this);
        if(bannerArt[pose]==null)bannerArt[pose]=artRegion("riko.webp",4,4,pose);
        fox.setImageBitmap(bannerArt[pose]);
        if(ValueAnimator.areAnimatorsEnabled()){
            fox.setTranslationY(dp(12));
            fox.animate().translationY(0).setDuration(380).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
        fox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int size=dp(config.fontScale>1.3f||narrow?82:Math.min(152,config.screenWidthDp/3));
        LinearLayout.LayoutParams foxSize=new LinearLayout.LayoutParams(size,size);
        foxSize.gravity=Gravity.BOTTOM;
        scene.addView(fox,foxSize);
        body.addView(scene,new LinearLayout.LayoutParams(-1,-2,1));
        LinearLayout panel=column();
        GradientDrawable surface=shape(formColor,0);
        float r=dp(28);
        surface.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        panel.setBackground(surface);
        panel.setPadding(gutter,dp(24),gutter,dp(24));
        LinearLayout.LayoutParams formSize=new LinearLayout.LayoutParams(-1,-2,1);
        formSize.topMargin=-dp(26);
        body.addView(panel,formSize);
        // Make space for the keyboard without hiding the step navigation or moving focus.
        scroll.setOnApplyWindowInsetsListener((view,insets)->{
            boolean typing=android.os.Build.VERSION.SDK_INT>=30
                ?insets.isVisible(android.view.WindowInsets.Type.ime())
                :insets.getSystemWindowInsetBottom()>insets.getStableInsetBottom()+dp(80);
            int visibility=typing?View.GONE:View.VISIBLE;
            if(scene.getVisibility()!=visibility){
                scene.setVisibility(visibility);
                formSize.topMargin=typing?0:-dp(26);
                panel.setLayoutParams(formSize);
            }
            return insets;
        });
        scroll.requestApplyInsets();
        TextView heading=text(title,narrow?22:25,dark?Color.WHITE:0xff102747,true);
        heading.setPadding(0,0,0,dp(12));
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        add(panel,heading,0);
        revealElement(fox,8,340);
        return panel;
    }

    private void accessIcon(Button button,int glyph){
        button.setCompoundDrawablesRelative(icon(glyph,button.getCurrentTextColor()),null,null,null);
        button.setCompoundDrawablePadding(dp(6));
        button.setPadding(dp(16),dp(10),dp(44),dp(10));
    }

    private void authInputError(EditText input,String reason){
        if(!guidedAccess){
            input.setError(reason);
            return;
        }
        LinearLayout form=(LinearLayout)input.getParent();
        String tag="invalid-"+input.getId();
        if(form.findViewWithTag(tag)!=null)return;
        TextView error=text(reason,14,dark?0xffffbaae:ERROR,false);
        error.setTag(tag);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setPadding(0,dp(6),0,0);
        form.addView(error,form.indexOfChild(input)+1,new LinearLayout.LayoutParams(-1,-2));
        input.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){
                input.removeTextChangedListener(this);
                form.removeView(error);
            }
        });
    }

    private void coachEntry() { accessEntry(true); }

    private void accessEntry(boolean coach) {
        googleAccess=false;
        LinearLayout form=guidedAccessCard(0,coach?"Вход для тренеров":"Вход для спортсменов",
            "Привет! Я Рико. Войдите или создайте аккаунт.",0,null);
        Button email=accessPrimary(button("Войти по почте",true,()->auth(false)));
        accessIcon(email,R.drawable.ui_access_mail);
        add(form,email,16);
        add(form,googleSignInButton(),10);
        add(form,text(coach?"После почты подтвердите номер телефона.":"Затем подтвердите вход по телефону или через Google Authenticator.",14,MUTED,false),12);
        LinearLayout divider=row();
        for(int i=0;i<2;i++){
            View line=new View(this);
            line.setBackgroundColor(BORDER);
            divider.addView(line,new LinearLayout.LayoutParams(0,dp(1),1));
            if(i==0){
                TextView prompt=text("Нет аккаунта?",14,MUTED,false);
                prompt.setPadding(dp(12),0,dp(12),0);
                divider.addView(prompt);
            }
        }
        add(form,divider,16);
        Button register=button(coach?"Создать аккаунт тренера":"Создать аккаунт",false,()->auth(true));
        register.setTextColor(dark?0xffb9dbff:ACCESS_NAVY);
        register.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        register.setBackground(new RippleDrawable(ColorStateList.valueOf(0x183270b5),
            shape(dark?0xff294767:0xffdeecff,16),null));
        add(form,register,10);
        Button tools=entryTools(coach?this::coachEntry:this::athleteEntry);
        accessLink(tools);
        accessIcon(tools,R.drawable.ui_shield_check);
        add(form,tools,4);
    }

    private void auth(boolean register) {
        auth(register,"","","","",false);
    }

    private void auth(boolean register,String firstName,String lastName,String username,String address,boolean accepted) {
        if(role==Role.ADMIN)page(getString(R.string.app_name), role==Role.ATHLETE ? this::athleteEntry
            : register ? () -> auth(false) : null);
        googleAccess=false;
        boolean athlete = role==Role.ATHLETE;
        boolean compact = register && role!=Role.ADMIN;
        LinearLayout form=role!=Role.ADMIN?guidedAccessCard(1,register?(athlete?"Регистрация спортсмена":"Регистрация тренера"):"Вход по почте",
            register?"Введите имя, фамилию и почту. Прочитайте условия и нажмите «Продолжить».":"Введите почту аккаунта и нажмите «Продолжить».",
            register?6:7,athlete?this::athleteEntry:this::coachEntry):authCard();
        if(!guidedAccess){
            String title=register?(athlete?"Регистрация спортсмена":"Регистрация тренера")
                :athlete?"Вход для спортсменов":"Вход в админку";
            authHeading(form,title,register?"Укажите имя, фамилию и почту.":"Отправим одноразовый код на почту.");
        }
        int labelGap=14;
        EditText first = register ? field(form, "Имя", firstName, InputType.TYPE_CLASS_TEXT, labelGap) : null;
        EditText last = register ? field(form, "Фамилия", lastName, InputType.TYPE_CLASS_TEXT, labelGap) : null;
        EditText user = register && !compact ? field(form, "Юзернейм латиницей", username, InputType.TYPE_CLASS_TEXT) : null;
        EditText email = field(form, "Электронная почта", address, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, labelGap);
        if (role!=Role.ADMIN) {
            email.setHint("name@example.com");
            email.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
            email.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            for (EditText input:new EditText[]{first,last,email}) {
                if (input==null) continue;
                input.setMinHeight(dp(54));
                input.setPadding(dp(16),dp(12),dp(16),dp(12));

            }
            if (first!=null) first.setAutofillHints("personGivenName");
            if (last!=null) last.setAutofillHints("personFamilyName");
        }
        if (register) attachNameSuggestions(first,last,null);
        CheckBox terms = new CheckBox(this);
        if (register) {
            terms.setContentDescription("Принимаю условия использования");
            terms.setButtonTintList(choiceColors());
            terms.setChecked(accepted);
            LinearLayout agreement=row();
            agreement.addView(terms,new LinearLayout.LayoutParams(dp(48),dp(48)));
            TextView policy=text("Принимаю условия использования",14,accentText(),true);
            policy.setContentDescription("Открыть условия использования");
            policy.setPaintFlags(policy.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            policy.setMinHeight(dp(48));
            policy.setGravity(Gravity.CENTER_VERTICAL);
            policy.setFocusable(true);
            policy.setOnClickListener(view->showUsageTerms(()->
                auth(true,input(first),input(last),user==null?"":input(user),input(email),terms.isChecked())));
            agreement.addView(policy,new LinearLayout.LayoutParams(0,-2,1));
            add(form,agreement,8);
        }
        Runnable[] edit={null};
        String[] recipient={address};
        Button continueButton=submit(form, register||guidedAccess?"Продолжить":"Получить код", true, "/api/auth/captcha/create", () -> {
            if (register && !terms.isChecked()) {
                message("Подтвердите согласие с условиями использования.");
                return null;
            }
            String enteredEmail=input(email);
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(enteredEmail).matches()) {
                authInputError(email,"Введите корректный адрес почты");
                email.requestFocus();
                return null;
            }
            if (register) {
                for (EditText required : new EditText[]{first,last,user}) {
                    if (required!=null && input(required).isEmpty()) {
                        authInputError(required,"Заполните это поле");
                        required.requestFocus();
                        return null;
                    }
                }
            }
            JSONObject data = obj("email", enteredEmail, "intent", register ? "register" : "login");
            if (register) data = obj("email", input(email), "intent", "register", "profile",
                obj("firstName", input(first), "lastName", input(last), "username", compact ? "s"+java.util.UUID.randomUUID().toString().replace("-","").substring(0,31) : input(user)));
            recipient[0]=enteredEmail;
            String given=register?input(first):"", family=register?input(last):"", handle=user==null?"":input(user);
            boolean agreed=terms.isChecked();
            edit[0]=()->auth(register,given,family,handle,enteredEmail,agreed);
            return data;
        }, challenge -> captcha(recipient[0], challenge, edit[0]));
        if (role!=Role.ADMIN) {
            continueButton.setMinHeight(dp(54));
            pressMotion(continueButton,.96f);
            email.setOnEditorActionListener((view,action,event)->{
                if (action!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
                continueButton.performClick();
                return true;
            });
            if(guidedAccess){
                accessPrimary(continueButton);
                Button alternate=button(register?"Уже есть аккаунт? Войти":"Создать аккаунт",false,()->auth(!register,"","","",input(email),false));
                accessLink(alternate);
                add(form,alternate,6);
                return;
            }
            TextView separator=text("или",13,MUTED,false);
            separator.setGravity(Gravity.CENTER);
            LinearLayout alternatives=row();
            separator.setPadding(dp(14),0,dp(14),0);
            for (int i=0;i<2;i++) {
                View rule=new View(this);
                rule.setBackgroundColor(BORDER);
                alternatives.addView(rule,new LinearLayout.LayoutParams(0,dp(1),1));
                if (i==0) alternatives.addView(separator);
            }
            add(form,alternatives,16);
            add(form,googleSignInButton(),12);
            Button switchForm=button(register?"Уже есть аккаунт? Войти":"Создать аккаунт",false,()->auth(!register,"","","",input(email),false));
            switchForm.setTextColor(accentText());
            pressMotion(switchForm,.96f);
            switchForm.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),
                shape(Color.TRANSPARENT,12),shape(Color.WHITE,12)));
            add(form,switchForm,8);
        }
    }

    private LinearLayout authCard() {
        body.setPadding(dp(14),dp(8),dp(14),dp(24));
        LinearLayout panel=column();
        panel.setBackground(shape(WHITE,24));
        panel.setPadding(dp(18),dp(20),dp(18),dp(20));
        int width=getResources().getConfiguration().screenWidthDp;
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(width>520?dp(480):-1,-2);
        size.gravity=Gravity.CENTER_HORIZONTAL;
        body.addView(panel,size);
        return panel;
    }

    private void authHeading(LinearLayout panel,String title,String description) {
        TextView heading=text(title,24,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        revealElement(heading,7,285);
        add(panel,heading,0);
        add(panel,text(description,15,MUTED,false),6);
    }

    private View googleSignInButton() {
        android.widget.FrameLayout frame=new android.widget.FrameLayout(this);
        Button google=button("Продолжить через Google",false,this::startGoogle);
        GradientDrawable googleSurface=shape(Color.WHITE,guidedAccess?16:27);
        googleSurface.setStroke(dp(1),0xff747775);
        google.setTextColor(0xff1f1f1f);
        google.setBackground(new RippleDrawable(ColorStateList.valueOf(0x18000000),googleSurface,null));
        google.setMinHeight(dp(54));
        pressMotion(google,.96f);
        google.setPadding(dp(16),dp(8),dp(36),dp(8));
        Drawable mark=getDrawable(R.drawable.ui_google_g);
        google.setCompoundDrawablesRelativeWithIntrinsicBounds(mark,null,null,null);
        google.setCompoundDrawablePadding(dp(10));
        if(guidedAccess)google.setPadding(dp(16),dp(10),dp(44),dp(10));
        frame.addView(google,new android.widget.FrameLayout.LayoutParams(-1,-2));

        google.setOnClickListener(view->{
            if (!ValueAnimator.areAnimatorsEnabled()) {
                startGoogle();
                return;
            }
            google.setEnabled(false);
            GoogleEntryMotion motion=new GoogleEntryMotion(mark);
            google.setCompoundDrawablesRelativeWithIntrinsicBounds(motion,null,null,null);
            motion.play(()->{
                google.setCompoundDrawablesRelativeWithIntrinsicBounds(mark,null,null,null);
                google.setEnabled(true);
                if (google.isAttachedToWindow() && google.isShown()) startGoogle();
            });
        });
        return frame;
    }

    // Empty string means app-wide permission. Null means both channels are ready.
    private String pendingAlert(){
        if(!ChatNotificationJob.canNotify(this))return "";
        ChatNotificationJob.ensureChatChannel(this);
        ReleaseAlert.channel(this);
        android.app.NotificationManager manager=getSystemService(android.app.NotificationManager.class);
        for(String id:new String[]{ChatNotificationJob.channelId(this),ReleaseAlert.CHANNEL}){
            android.app.NotificationChannel channel=manager.getNotificationChannel(id);
            if(channel==null || channel.getImportance()<android.app.NotificationManager.IMPORTANCE_HIGH)return id;
        }
        return null;
    }

    private String alertHint(String id){
        if(id==null)return "Сообщения и обновления разрешены. Можно проверить, как выглядит уведомление.";
        if(id.isEmpty())return "Разрешите уведомления, чтобы видеть новые сообщения, заявки и обновления приложения.";
        String title=id.equals(ReleaseAlert.CHANNEL)?"Обновления":"Сообщения";
        return "В разделе «"+title+"» включите уведомления и показ всплывающих окон. Затем вернитесь в приложение.";
    }

    private void alertPanel(boolean intro){
        LinearLayout panel=card(body);
        if(intro){
            ImageView fox=mascotView(3);
            panel.addView(fox,new LinearLayout.LayoutParams(-1,dp(100)));
        }
        TextView title=text("",21,INK,true);
        TextView hint=text("",15,MUTED,false);
        add(panel,title,4);
        add(panel,hint,8);
        Button action=button("",true,()->{
            String id=pendingAlert();
            if(id!=null)requestAlert(id);
            else if(intro)completeAlertIntro();
            else showTestNotification();
        });
        add(panel,action,16);
        if(intro)add(panel,button("Пропустить",false,this::completeAlertIntro),8);
        else settingsRow(panel,R.drawable.ui_bell_ring,"Настройки Android","Все категории уведомлений",()->openAlertPage(""));
        refreshAlerts=()->{
            String id=pendingAlert();
            boolean ready=id==null;
            title.setText(ready?"Уведомления разрешены":id.isEmpty()?"Будьте на связи":
                id.equals(ReleaseAlert.CHANNEL)?"Обновления приложения":"Сообщения в чатах");
            hint.setText(alertHint(id));
            action.setText(ready?(intro?"Продолжить":"Проверить уведомление"):
                id.isEmpty()?"Разрешить уведомления":"Открыть настройки");
        };
        refreshAlerts.run();
    }

    private void registrationNotifications(Runnable proceed){
        page("Уведомления",null);
        notificationContinuation=proceed;
        body.setGravity(Gravity.CENTER_VERTICAL);
        alertPanel(true);
    }

    private void completeAlertIntro(){
        Runnable next=notificationContinuation;
        notificationContinuation=null;
        if(next==null)return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("alertSetupSeen",true).apply();
        next.run();
    }

    private void finishNotificationPermission(){
        if(refreshAlerts!=null)refreshAlerts.run();
        if(notificationContinuation!=null && pendingAlert()==null)completeAlertIntro();
    }

    private void showUsageTerms(Runnable returnToRegistration) {
        page("Условия и приватность",returnToRegistration);
        LinearLayout intro=card(body);
        intro.setPadding(dp(16),dp(18),dp(16),dp(18));
        add(intro,text("Условия сервиса «Свой темп»",25,INK,true),0);
        add(intro,text("Правила для спортсменов и тренеров, а также сведения о данных, которые использует приложение.",
            15,MUTED,false),8);

        addTermsSection("1. Что делает сервис",
            "«Свой темп» помогает найти тренера или спортсмена, посмотреть анкету и договориться о тренировке. Можно отправить заявку, обсудить детали в чате и посмотреть запланированные занятия.",
            "Перед тренировкой согласуйте с другой стороной время, место, стоимость, формат, условия оплаты и отмены. Отправка заявки сама по себе не означает, что тренировка подтверждена. Проверяйте её статус в приложении.");
        addTermsSection("2. Аккаунт и безопасность",
            "Для регистрации и входа используются электронная почта и данные профиля. При входе через Google сервис получает идентификатор Google и сведения, доступные в ходе входа, например имя и адрес электронной почты.",
            "Указывайте свои актуальные данные и не передавайте другим людям коды из писем, PIN приложения и доступ к аккаунту. Если заметили чужой вход или потеряли доступ к почте, обратитесь в поддержку.",
            "При настройке входа по отпечатку или лицу проверку выполняет Android. Приложение получает результат проверки. Снимок для аватарки добавляется отдельно.");
        addTermsSection("3. Профиль и видимость",
            "В профиле спортсмена могут храниться имя, фамилия, отчество, дата рождения, фото, цель тренировок и удобная станция метро. Вид спорта, выбранная станция и радиус используются для поиска.",
            "В опубликованной анкете тренера могут отображаться имя, фото, специализация, опыт, стоимость, место занятий и прикреплённые документы. Учитывайте это перед публикацией и не загружайте документы с лишними личными данными.",
            "Используйте фотографии и материалы, которыми вправе делиться. Указывайте актуальные сведения об опыте, квалификации, месте и стоимости занятий.");
        addTermsSection("4. Заявки, чаты и поддержка",
            "Сервис хранит заявки, сведения о тренировках и историю переписки. Сообщения доступны участникам соответствующего чата. При отправке обращения в поддержку команда получает его текст и сведения, необходимые для ответа.",
            "Не отправляйте в чат пароли, коды подтверждения, данные банковских карт и чужие персональные данные. Чтобы сообщить о проблеме, укажите, в каком разделе она произошла и что было перед ошибкой.");
        addTermsSection("5. Камера, фото и уведомления",
            "Камера используется, когда вы выбираете «Сделать фото». Из галереи приложение получает выбранный вами файл. Разрешения можно изменить в настройках Android.",
            "Уведомления сообщают о новых сообщениях, ответах и изменениях по тренировкам. Их можно выключить в Android. При этом заявки и чаты по-прежнему доступны внутри приложения.");
        addTermsSection("6. Правила общения и занятий",
            "Запрещены угрозы, оскорбления, спам, мошенничество, выдача себя за другого человека и публикация чужих личных сведений без разрешения. При жалобах сервис может скрыть материалы или ограничить доступ к аккаунту.",
            "Выбирайте подходящую нагрузку, уточняйте правила площадки и заранее сообщайте тренеру о значимых ограничениях по здоровью. Если занятие вызывает боль или ухудшает самочувствие, остановитесь. Для занятий несовершеннолетнего заранее согласуйте условия с родителем или законным представителем, когда это необходимо.");
        addTermsSection("7. Зачем используются данные",
            "Данные используются для создания аккаунта и профиля, поиска, показа анкет, обработки заявок, переписки и ответов поддержки. IP-адрес и сведения о сессии помогают выполнять запросы, поддерживать вход и защищать сервис от злоупотреблений.",
            "Для входа, отправки писем, отображения карт и доставки уведомлений могут использоваться соответствующие внешние сервисы. Например, при выборе входа через Google часть процесса проходит на стороне Google.");
        addTermsSection("8. Как изменить данные или запросить удаление",
            "Доступные поля можно изменить в разделе «Профиль». Если нужно получить сведения о своих данных, исправить то, что недоступно для редактирования, или запросить удаление аккаунта, обратитесь в раздел «Чаты» → «Поддержка».",
            "В обращении укажите почту аккаунта и опишите, что именно нужно сделать. Для защиты аккаунта у вас могут попросить подтвердить, что он принадлежит вам. Не прикладывайте к первому сообщению пароли, коды или сканы документов.");
        addTermsSection("9. Android и история поиска",
            "Для защиты от злоупотреблений при входе привязываем к аккаунту код, полученный из системного идентификатора Android для нашего приложения. Храним до десяти устройств, версию согласия и дату. При нарушении администратор может запретить вход с устройства. Оспорить блокировку можно через поддержку.",
            "В журнале доступно до десяти последних IP-адресов за 30 дней. Поиск метро не требует сохранения координат. Только если вы подтвердите сохранение, в истории появится примерное место поиска. Вам и администраторам доступны до пяти точек за последние 30 дней. Удалите их в разделе «Приватность и вход». Приложение не отслеживает перемещения в фоне.",
            "Данные профиля, фотографии и привязки устройств хранятся до удаления аккаунта. Запросить удаление или отозвать согласие можно через поддержку. Код заблокированного устройства остаётся в списке до отмены ограничения.");
        addTermsSection("10. Версия "+PrivacyApp.VERSION,
            "Текущая редакция условий доступна на этом экране. Если правила изменятся, здесь появится обновлённый текст. Вопросы по условиям можно отправить в поддержку.");
        add(body,button("Вернуться",false,returnToRegistration),14);
    }

    private void addTermsSection(String heading,String... paragraphs) {
        LinearLayout section=card(body);
        section.setPadding(dp(16),dp(14),dp(16),dp(16));
        add(section,text(heading,18,INK,true),0);
        for (String paragraph:paragraphs) {
            TextView copy=text(paragraph,15,INK,false);
            copy.setLineSpacing(dp(3),1f);
            add(section,copy,9);
        }
    }

    private void captcha(String email, JSONObject challenge, Runnable edit) {
        if(role==Role.ADMIN)page(getString(R.string.app_name),edit);
        LinearLayout form=role!=Role.ADMIN?guidedAccessCard(2,"Цифры с картинки",
            "Введите цифры с картинки и нажмите «Получить код на почту». Письмо придёт на "+email,4,edit):authCard();
        if(!guidedAccess)authHeading(form,"1 из 3 · Цифры с картинки","После проверки отправим код на "+email);
        ImageView image = new ImageView(this);
        image.setContentDescription("Проверочный код");
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        form.addView(image, new LinearLayout.LayoutParams(-1, dp(guidedAccess?108:88)));
        SvoyApi current = api;
        EditText[] digits=captchaDigits(form);
        Button verify=button("Получить код на почту",true,()->{});
        if(guidedAccess)add(form,accessPrimary(verify),16);else add(footer,verify,0);
        Button retry=button("Загрузить картинку ещё раз",false,()->{});
        add(form,retry,8);
        Runnable loadImage=()->{
            retry.setVisibility(View.GONE);
            verify.setEnabled(false);
            message("Загружаем картинку…");
            request(()->{
                byte[] data=current.image(value(challenge,"imageUrl"));
                Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length);
                if(bitmap==null)throw new java.io.IOException();
                return bitmap;
            },bitmap->{
                image.setImageBitmap(bitmap);
                message("");
                verify.setEnabled(true);
            },error->{
                message("Картинка не загрузилась. Проверьте интернет и повторите.");
                retry.setVisibility(View.VISIBLE);
            });
        };
        retry.setOnClickListener(v->loadImage.run());
        loadImage.run();
        doneSubmits(digits[digits.length-1],verify);
        add(form,button("Вернуться к данным",false,edit),10);
        verify.setOnClickListener(view->{
            StringBuilder code=new StringBuilder(digits.length);
            for (EditText digit:digits) {
                String value=input(digit);
                if (value.isEmpty()) {
                    message("Введите все шесть цифр с картинки.");
                    digit.requestFocus();
                    return;
                }
                code.append(value);
            }
            message("");
            verify.setEnabled(false);
            for (EditText digit:digits) digit.setEnabled(false);
            JSONObject payload=obj("challengeId",value(challenge,"challengeId"),"email",email,"code",code.toString());
            request(()->{
                try {
                    return (JSONObject)current.json("/api/auth/captcha/verify",payload);
                } catch (SvoyApi.Failure failure) {
                    if ("WRONG_CODE".equals(failure.code) || "ATTEMPTS_EXHAUSTED".equals(failure.code)) {
                        return obj("wrongCode",true,"expired","ATTEMPTS_EXHAUSTED".equals(failure.code),"error",failure.getMessage());
                    }
                    throw failure;
                }
            },result->{
                if (result.optBoolean("wrongCode")) {
                    if(result.optBoolean("expired")){
                        edit.run();
                        message("Попытки закончились. Запросите новую картинку.");
                        return;
                    }
                    resetCaptchaInput(verify,digits);
                    for(EditText digit:digits)digit.setText("");
                    digits[0].requestFocus();
                    paintCaptchaDigits(digits,false);
                    message(value(result,"error"));
                    return;
                }
                JSONObject mail=result.optJSONObject("mailChallenge");
                if (mail==null) {
                    resetCaptchaInput(verify,digits);
                    message("Сервер не вернул данные для подтверждения.");
                    return;
                }
                paintCaptchaDigits(digits,true);
                int verifiedScreen=screen;
                ui.postDelayed(()->{
                    if (screen==verifiedScreen && !isFinishing()) mailCode(mail,edit);
                },ValueAnimator.areAnimatorsEnabled()?460:0);
            },error->{
                resetCaptchaInput(verify,digits);
                message(error);
            });
        });
    }

    private void resetCaptchaInput(Button verify,EditText[] digits) {
        verify.setEnabled(true);
        for (EditText digit:digits) digit.setEnabled(true);
    }

    private int captchaInk(){
        return dark?0xff84efb0:0xff087344;
    }

    private void paintCaptchaDigits(EditText[] digits,boolean correct) {
        int border=correct?(dark?0xff79dc9a:0xff208446):ERROR;
        int fill=correct?(dark?0xff19382a:0xffe5f7ea):(dark?0xff412320:0xffffeae7);
        boolean animate=ValueAnimator.areAnimatorsEnabled();
        android.animation.ArgbEvaluator colors=new android.animation.ArgbEvaluator();
        for (int i=0;i<digits.length;i++) {
            EditText digit=digits[i];
            GradientDrawable background=shape(animate?PAPER:fill,8);
            background.setStroke(dp(2),animate?PAPER:border);
            digit.setBackground(background);
            digit.setTextColor(correct?captchaInk():ERROR);
            if (!animate) continue;
            ValueAnimator tint=ValueAnimator.ofFloat(0,1);
            tint.setDuration(180);
            tint.addUpdateListener(value->{
                float fraction=value.getAnimatedFraction();
                background.setColor((int)colors.evaluate(fraction,PAPER,fill));
                background.setStroke(dp(2),(int)colors.evaluate(fraction,PAPER,border));
            });
            tint.start();
            android.animation.ObjectAnimator movement=correct
                ?android.animation.ObjectAnimator.ofFloat(digit,View.TRANSLATION_Y,0,-dp(5),0)
                :android.animation.ObjectAnimator.ofFloat(digit,View.TRANSLATION_X,0,-dp(4),dp(4),-dp(2),0);
            movement.setDuration(correct?225:260);
            if (correct) movement.setStartDelay(i*30L);
            movement.start();
        }
    }

    private Drawable captchaDigitBackground() {
        android.graphics.drawable.StateListDrawable background=new android.graphics.drawable.StateListDrawable();
        GradientDrawable focused=shape(PALE,8);
        focused.setStroke(dp(2),captchaInk());
        background.addState(new int[]{android.R.attr.state_focused},focused);
        background.addState(new int[]{},surface(PAPER,8));
        return background;
    }

    private EditText[] captchaDigits(LinearLayout form) {
        LinearLayout slots=row();
        slots.setGravity(Gravity.CENTER);
        add(form,slots,12);
        EditText[] digits=new EditText[6];
        for (int i=0;i<digits.length;i++) {
            EditText digit=new EditText(this);
            digit.setId(View.generateViewId());
            digit.setSingleLine(true);
            digit.setInputType(InputType.TYPE_CLASS_NUMBER);
            digit.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789"));
            digit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1)});
            digit.setGravity(Gravity.CENTER);
            digit.setPadding(0,0,0,0);
            digit.setTextSize(22);
            digit.setTextColor(captchaInk());
            digit.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            digit.setSelectAllOnFocus(true);
            digit.setImeOptions(i==digits.length-1?android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                :android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
            digit.setContentDescription("Цифра "+(i+1)+" из "+digits.length);
            digit.setBackground(captchaDigitBackground());
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(48),1);
            if (i>0) size.setMarginStart(dp(5));
            slots.addView(digit,size);
            digits[i]=digit;
        }
        slots.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            for (EditText digit:digits) {
                int width=digit.getWidth();
                int height=guidedAccess?Math.max(dp(48),width):width;
                if (width>0 && digit.getLayoutParams().height!=height) {
                    digit.getLayoutParams().height=height;
                    digit.requestLayout();
                }
            }
        });
        for (int i=0;i<digits.length;i++) {
            EditText digit=digits[i];
            EditText next=i+1<digits.length?digits[i+1]:null;
            EditText previous=i>0?digits[i-1]:null;
            if (next!=null) digit.setNextFocusForwardId(next.getId());
            digit.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
                @Override public void onTextChanged(CharSequence text,int start,int before,int count) {}
                @Override public void afterTextChanged(android.text.Editable text) {
                    if (!digit.hasFocus()) return;
                    for (EditText slot:digits){slot.setTextColor(captchaInk());slot.setBackground(captchaDigitBackground());}

                    if (text.length()==1 && next!=null) next.requestFocus();
                    else if (text.length()==0 && previous!=null) {
                        previous.requestFocus();
                        previous.setSelection(previous.length());
                    }
                }
            });
        }
        return digits;
    }

    private void doneSubmits(EditText field,Button action){
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        field.setOnEditorActionListener((v,id,event)->{
            if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
            if(action.isEnabled())action.performClick();
            return true;
        });
    }

    private boolean completeCode(EditText field,int digits){
        if(input(field).matches("[0-9]{"+digits+"}"))return true;
        authInputError(field,digits==4?"Введите 4 цифры":"Введите 6 цифр");
        field.requestFocus();
        return false;
    }

    private void mailCode(JSONObject challenge, Runnable edit) {
        if (challenge == null) { message("Сервер не вернул данные для подтверждения."); return; }
        if(role==Role.ADMIN)page(getString(R.string.app_name),edit);
        LinearLayout form=role!=Role.ADMIN?guidedAccessCard(3,"Код из письма",
            "Проверьте почту "+value(challenge,"email")+". Введите код и нажмите «Подтвердить».",11,edit):authCard();
        if(!guidedAccess)authHeading(form,"2 из 3 · Код из письма","Письмо отправлено на " + value(challenge, "email"));
        EditText code = field(form, "Шесть цифр", "", InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        code.setAutofillHints("emailOTPCode");
        Button confirm=submit(guidedAccess?form:footer, "Подтвердить", true, "/api/auth/email/verify",
            () -> completeCode(code,6)?obj("challengeId", value(challenge, "challengeId"), "code", input(code)):null,
            this::completePrimary);
        if(guidedAccess)accessPrimary(confirm);
        doneSubmits(code,confirm);
        add(form,button("Изменить почту",false,edit),8);
        Button resend=submit(form, "Отправить код ещё раз", false, "/api/auth/email/resend",
            () -> obj("challengeId", value(challenge, "challengeId")),
            result -> mailCode(result.optJSONObject("mailChallenge"),edit));
        int currentScreen=screen;
        long deadline=android.os.SystemClock.elapsedRealtime()+Math.min(60000,Math.max(0,
            challenge.optLong("resendAt")-System.currentTimeMillis()));
        new Runnable(){
            public void run(){
                if(screen!=currentScreen||isDestroyed()||isFinishing())return;
                long left=deadline-android.os.SystemClock.elapsedRealtime();
                resend.setEnabled(left<=0);
                resend.setText(left<=0?"Отправить код ещё раз":"Повторить через "+((left+999)/1000)+" с");
                if(left>0)ui.postDelayed(this,Math.min(left,1000));
            }
        }.run();
    }

    private SharedPreferences googleFlow() {
        return getSharedPreferences("google_return", MODE_PRIVATE);
    }

    private void startGoogle() {
        try {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            String verifier = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            String challenge = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            googleFlow().edit().putString("verifier", verifier).putString("role", role.name())
                .putLong("expires", System.currentTimeMillis() + 600000).apply();
            Uri.Builder uri = Uri.parse(role.origin + "/api/auth/android/start").buildUpon()
                .appendQueryParameter("challenge", challenge);
            if (!BuildConfig.COACH_EDITION) uri.appendQueryParameter("app", "unified");
            startActivity(new Intent(Intent.ACTION_VIEW, uri.build()));
        } catch (Exception e) {
            message("Не удалось открыть вход через Google.");
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if(ReleaseAlert.OPEN.equals(intent.getAction())){
            setIntent(intent);
            if(foreground)renderRelease();
            return;
        }
        if(PrivacyApp.token==null)return;
        widgetSchedule=intent.getStringExtra(TempoWidget.SCHEDULE);
        if(widgetSchedule!=null){
            widgetSteps=notificationInboxRequested=false;
            openNotificationInbox();
        }
        if(intent.getBooleanExtra(TempoWidget.STEPS,false)){
            widgetSteps=true;
            notificationInboxRequested=false;
            openNotificationInbox();
        }
        if(intent.getBooleanExtra("open-training-search",false)){
            openTrainingSearch=true;
            openNotificationInbox();
        }
        if (intent.getBooleanExtra(ChatNotificationJob.OPEN_CHATS,false)) {
            widgetSteps=false;
            notificationInboxRequested=true;
            openNotificationInbox();
        }
        googleReturn(intent);
    }

    private boolean googleReturn(Intent intent) {
        Uri uri = intent == null ? null : intent.getData();
        if (uri == null || !BuildConfig.AUTH_SCHEME.equals(uri.getScheme()) || !"oauth-return".equals(uri.getHost())) return false;
        String code = uri.getQueryParameter("code");
        SharedPreferences flow = googleFlow();
        String verifier = flow.getString("verifier", "");
        String stored = flow.getString("role", "");
        if (code == null || !code.matches("[a-f0-9]{64}") || !verifier.matches("[A-Za-z0-9_-]{43}")
            || flow.getLong("expires", 0) < System.currentTimeMillis()
            || !(stored.equals("COACH") || (!BuildConfig.COACH_EDITION && stored.equals("ATHLETE")))) return false;
        stopEvents();
        role = Role.valueOf(stored);
        api = new SvoyApi(role.origin);
        googleAccess=true;
        guidedAccessCard(1,"Вход через Google","Проверяю ответ Google. Это займёт несколько секунд.",4,role==Role.COACH?this::coachEntry:this::athleteEntry);
        SvoyApi current = api;
        request(() -> current.completeGoogle(code, verifier), result -> {
            flow.edit().clear().apply();
            completePrimary(result);
        }, error -> {
            if(role==Role.ATHLETE)athleteEntry();else coachEntry();
            message(error);
        });
        return true;
    }

    private void updateState(Runnable after) {
        SvoyApi current = api;
        request(() -> (JSONObject) current.json("/api/state", null), snapshot -> {
            if(account!=null&&!hasRoleProfile(snapshot,role,account)){clearExpiredSession();return;}
            state = snapshot;
            saveWidgetSchedule();
            after.run();
        });
    }

    private JSONObject catalogCoach(String id) {
        JSONArray coaches=list(state,"coaches");
        for(int i=0;i<coaches.length();i++){
            JSONObject coach=coaches.optJSONObject(i);
            if(coach!=null&&id.equals(value(coach,"id")))return coach;
        }
        return null;
    }

    private Button attendanceButton(JSONObject booking,String coachId){
        SvoyApi client=api;
        Button qr=button("Показать QR-код",true,()->{});
        Instant start=scheduleStart(booking);
        long availableAt=start.equals(Instant.EPOCH)?0:start.toEpochMilli()-5*60*1000L;
        Runnable update=new Runnable(){
            @Override public void run(){
                if(!qr.isAttachedToWindow())return;
                long remaining=availableAt-System.currentTimeMillis();
                qr.setEnabled(remaining<=0);
                qr.setText(remaining>0?"QR-код появится за 5 минут до тренировки":"Показать QR-код");
                if(remaining>0)qr.postDelayed(this,Math.min(remaining,60000L));
            }
        };
        qr.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View view){update.run();}
            @Override public void onViewDetachedFromWindow(View view){qr.removeCallbacks(update);}
        });
        pressMotion(qr,.96f);
        qr.setOnClickListener(v->{
            gentleFeedback(v);
            qr.setEnabled(false);
            request(()->(JSONObject)client.json("/api/chat?peer="+Uri.encode(coachId),null),dialog->{
                qr.setEnabled(true);
                JSONArray visits=list(dialog,"visits");
                for(int i=0;i<visits.length();i++){
                    JSONObject visit=visits.optJSONObject(i);
                    if(value(booking,"id").equals(value(visit,"id"))&&!value(visit,"qr").isEmpty()){
                        showTrainingQr(decodeTrainingQr(value(visit,"qr")));
                        return;
                    }
                }
                message("QR-код недоступен. Проверьте статус тренировки в расписании.");
            },error->{qr.setEnabled(true);message(error);});
        });
        return qr;
    }

    private Button visitScanButton(JSONObject booking){
        Button scan=button("Сканировать QR-код",true,()->scanVisit(value(booking,"id")));
        long availableAt=visitQrAvailableAt(booking);
        Runnable update=new Runnable(){
            @Override public void run(){
                if(!scan.isAttachedToWindow())return;
                long remaining=availableAt-System.currentTimeMillis();
                scan.setEnabled(remaining<=0);
                scan.setText(remaining>0?"Сканирование доступно за 5 минут до тренировки":"Сканировать QR-код");
                if(remaining>0)scan.postDelayed(this,Math.min(remaining,60000L));
            }
        };
        scan.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View view){update.run();}
            @Override public void onViewDetachedFromWindow(View view){scan.removeCallbacks(update);}
        });
        return scan;
    }

    private boolean favoritesOnly;
    private SharedPreferences favoriteCoaches(){
        return getSharedPreferences("favorite_coaches",MODE_PRIVATE);
    }

    private String favoriteKey(String id){
        return value(state.optJSONObject("user"),"id")+":"+id;
    }

    private boolean favoriteCoach(String id){
        return favoriteCoaches().getBoolean(favoriteKey(id),false);
    }

    private LinearLayout featuredPanel() {
        LinearLayout panel=card(body);
        GradientDrawable tint=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{WHITE,PALE});
        tint.setCornerRadius(dp(22));
        panel.setBackground(tint);
        panel.setPadding(dp(16),dp(16),dp(16),dp(16));
        return panel;
    }

    private static final String STEP_ACCESS="android.permission.health.READ_STEPS";
    private static final String ENERGY_ACCESS="android.permission.health.READ_ACTIVE_CALORIES_BURNED";
    private Runnable refreshActivity;
    private long activityRefreshAt;
    private int activityRequest;

    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)renderRelease();
    }

    private void offerStepsWidget(){
        if(role!=Role.ATHLETE||!foreground||!entryVerified||isFinishing()||isDestroyed()
            ||getPreferences(MODE_PRIVATE).getBoolean("stepsWidgetOffered",false))return;
        android.appwidget.AppWidgetManager widgets=getSystemService(android.appwidget.AppWidgetManager.class);
        if(widgets==null||!widgets.isRequestPinAppWidgetSupported()||
            CoachOverviewWidget.installed(this))return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("stepsWidgetOffered",true).apply();
        pinTempoWidget();
    }

    private void pinTempoWidget(){
        Runnable origin=swipeTab==4?this::settings:swipeTab==1?this::activityStepsPage:this::home;
        Runnable previous=currentDestination(origin);
        page("Виджет с Рико",previous);
        LinearLayout panel=card(body);
        add(panel,text("Размер на экране",18,INK,true),0);
        TextView caption=text("",15,INK,true);
        caption.setGravity(Gravity.CENTER);
        caption.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        WidgetPreview preview=new WidgetPreview(this,caption);
        LinearLayout sizes=row();
        int[] selected={Math.max(0,Math.min(2,getPreferences(MODE_PRIVATE).getInt("ricoSize",getPreferences(MODE_PRIVATE).getInt("gobiSize",2))))};
        Button install=button("Добавить виджет",true,()->requestTempoPin(selected[0],preview));
        String[] names={"2×2","4×1","4×2"};
        preview.setBackground(shape(0xff10213a,28));
        preview.setClipToOutline(true);
        Button[] buttons=new Button[3];
        int width=Math.min(232,Math.max(142,getResources().getConfiguration().screenWidthDp-106));
        Runnable redraw=()->{
            int i=selected[0];
            install.setText("Добавить виджет "+names[i]);
            int w=i==0?width/2:width;
            int h=i==1?width/5:width/2;
            preview.removeAllViews();
            int virtualWidth=i==0?160:320;
            int virtualHeight=i==1?64:160;
            View sample=TempoWidget.preview(this,i,preview.selectedPage()).apply(this,preview);
            sample.setScaleX((float)w/virtualWidth);
            sample.setScaleY((float)h/virtualHeight);
            LinearLayout phone=column();
            decorateScene(phone);
            phone.setGravity(Gravity.CENTER_HORIZONTAL);
            phone.setClipToOutline(true);
            phone.setOutlineProvider(new android.view.ViewOutlineProvider(){
                public void getOutline(View view,android.graphics.Outline outline){outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),dp(24));}
            });
            preview.addView(phone,new android.widget.FrameLayout.LayoutParams(dp(width+16),dp(336),Gravity.CENTER));
            TextView time=text("09:41",21,INK,true);
            time.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,21);
            time.setGravity(Gravity.CENTER);
            phone.addView(time,new LinearLayout.LayoutParams(-1,dp(48)));
            LinearLayout grid=column();
            phone.addView(grid,new LinearLayout.LayoutParams(dp(width),dp(268)));
            int[] symbols={R.drawable.ui_chats,R.drawable.ui_calendar_days,R.drawable.ui_place_pin,R.drawable.ui_settings,
                R.drawable.ui_clock,R.drawable.ui_heart_filled,R.drawable.ui_search,R.drawable.ui_profile,
                R.drawable.ui_flame,R.drawable.ui_headset,R.drawable.ui_send,R.drawable.ui_users,
                R.drawable.ui_home,R.drawable.ui_steps,R.drawable.ui_bell_ring,R.drawable.ui_sun_moon};
            int[] colors={0xff2585ed,0xfffc7546,0xff119074,0xff586b91,0xff213356,0xffeb4675,0xff5d63cd,0xff1296a7,
                0xfff57a28,0xff334560,0xff128acf,0xff0a9379,0xff9358cd,0xff2072b7,0xffdd5632,0xff242f58};
            int iconIndex=0;
            int dock=i==1?4:3;
            for(int line=0;line<=dock;line++){
                LinearLayout strip=row();
                strip.setGravity(Gravity.CENTER_VERTICAL);
                int count=4;
                if(line==0){
                    android.widget.FrameLayout widgetSlot=new android.widget.FrameLayout(this);
                    widgetSlot.addView(sample,new android.widget.FrameLayout.LayoutParams(dp(virtualWidth),dp(virtualHeight),Gravity.CENTER));
                    strip.addView(widgetSlot,new LinearLayout.LayoutParams(dp(w),dp(h)));
                    count=i==0?2:0;
                }
                for(int col=0;col<count;col++){
                    LinearLayout stack=column();
                    stack.setGravity(Gravity.CENTER);
                    strip.addView(stack,new LinearLayout.LayoutParams(0,-1,1));
                    for(int j=0;j<(line==0?2:1);j++){
                        ImageView app=new ImageView(this);
                        app.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                        if(line==dock&&col==0)app.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
                        else{
                            int idx=iconIndex++%symbols.length;
                            app.setBackground(shape(colors[idx],10));
                            app.setImageDrawable(icon(symbols[idx],0xffffffff));
                            app.setPadding(dp(6),dp(6),dp(6),dp(6));
                        }
                        int side=Math.min(32,width/5);
                        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(side),dp(side));
                        lp.topMargin=lp.bottomMargin=dp(3);
                        stack.addView(app,lp);
                    }
                }
                if(line==dock)strip.setBackground(shape(0x88ffffff,18));
                grid.addView(strip,new LinearLayout.LayoutParams(-1,line==0?dp(h):dp(46),line==0||line==dock?0:1));
            }
            View bar=new View(this);bar.setBackground(shape(0xff233957,2));
            LinearLayout.LayoutParams handle=new LinearLayout.LayoutParams(dp(64),dp(3));handle.topMargin=dp(8);
            phone.addView(bar,handle);
            preview.bind(sample);
            for(int n=0;n<3;n++){
                buttons[n].setSelected(n==i);
                buttons[n].setTextColor(n==i?Color.WHITE:INK);
                buttons[n].setBackground(shape(n==i?(BuildConfig.COACH_EDITION?0xff146550:0xff153767):PALE,15));
            }
        };
        for(int i=0;i<3;i++){
            int index=i;
            buttons[i]=button(names[i],false,()->{
                if(selected[0]==index)return;
                selected[0]=index;
                getPreferences(MODE_PRIVATE).edit().putInt("ricoSize",index).remove("gobiSize").apply();
                redraw.run();
                UiMotion.enter(preview,0,dp(5),190);
            });
            buttons[i].setPadding(0,0,0,0);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,dp(48),1);
            if(i>0)slot.setMarginStart(dp(6));
            sizes.addView(buttons[i],slot);
        }
        add(panel,sizes,8);
        LinearLayout.LayoutParams phoneSize=new LinearLayout.LayoutParams(dp(width+26),dp(346));
        phoneSize.gravity=Gravity.CENTER_HORIZONTAL;
        phoneSize.topMargin=dp(14);
        panel.addView(preview,phoneSize);
        redraw.run();
        LinearLayout pager=row();
        pager.setGravity(Gravity.CENTER_VERTICAL);
        pager.addView(widgetArrow(preview,-1),new LinearLayout.LayoutParams(dp(48),dp(48)));
        pager.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
        pager.addView(widgetArrow(preview,1),new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(panel,pager,10);
        add(panel,install,10);
        Switch rotation=new Switch(this);
        rotation.setText("Менять карточки автоматически");
        rotation.setTextColor(INK);
        rotation.setTextSize(15);
        rotation.setSwitchPadding(dp(12));
        rotation.setChecked(TempoWidget.rotates(this));
        styleSwitch(rotation);
        LinearLayout speeds=row();
        int[] intervals={15,30,60};
        Button[] options=new Button[intervals.length];
        Runnable updateSpeed=()->{
            speeds.setVisibility(rotation.isChecked()?View.VISIBLE:View.GONE);
            for(int n=0;n<options.length;n++){
                boolean active=TempoWidget.interval(this)==intervals[n];
                options[n].setSelected(active);
                options[n].setTextColor(active?Color.WHITE:INK);
                options[n].setBackground(shape(active?(BuildConfig.COACH_EDITION?0xff146550:0xff153767):PALE,15));
            }
        };
        for(int n=0;n<intervals.length;n++){
            int seconds=intervals[n];
            Button option=button(seconds+" с",false,()->{
                if(TempoWidget.interval(this)==seconds)return;
                TempoWidget.setRotation(this,true,seconds);
                updateSpeed.run();
            });
            option.setPadding(0,0,0,0);
            option.setContentDescription("Каждые "+seconds+" секунд");
            options[n]=option;
            LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,-2,1);
            if(n>0)cell.setMarginStart(dp(6));
            speeds.addView(option,cell);
        }
        updateSpeed.run();
        rotation.setOnCheckedChangeListener((button,checked)->{
            gentleFeedback(button);
            TempoWidget.setRotation(this,checked,TempoWidget.interval(this));
            updateSpeed.run();
        });
        add(panel,rotation,8);
        add(panel,speeds,6);
        add(panel,text("Здесь листайте пальцем. На рабочем столе нажимайте стрелки или коснитесь центра, чтобы открыть раздел.",14,MUTED,false),8);
        add(panel,button("Как добавить вручную",false,()->widgetHelp(selected[0])),8);
    }

    private View widgetArrow(WidgetPreview preview,int delta){
        android.widget.ImageButton arrow=new android.widget.ImageButton(this);
        arrow.setImageDrawable(icon(R.drawable.ui_back,INK));
        if(delta>0)arrow.setRotation(180);
        arrow.setContentDescription(delta>0?"Следующая карточка":"Предыдущая карточка");
        arrow.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(PALE,24),null));
        arrow.setOnClickListener(v->{gentleFeedback(v);preview.move(delta);});
        return arrow;
    }

    private long nextPin;
    private void requestTempoPin(int index,WidgetPreview preview){
        long now=android.os.SystemClock.elapsedRealtime();
        if(now<nextPin)return;
        nextPin=now+2000;
        android.appwidget.AppWidgetManager widgets=getSystemService(android.appwidget.AppWidgetManager.class);
        android.content.ComponentName provider=new android.content.ComponentName(this,CoachOverviewWidget.TYPES[index]);
        try{
            if(widgets!=null&&widgets.isRequestPinAppWidgetSupported()){
                if(widgets.requestPinAppWidget(provider,preview.pinExtras(),
                        TempoWidget.confirmation(this,index,preview.selectedPage())))return;
            }
        }catch(IllegalStateException|SecurityException ignored){}
        widgetHelp(index);
    }

    private void widgetHelp(int index){
        themedDialog().setTitle("Как добавить виджет")
            .setMessage("Удерживайте свободное место на главном экране телефона. Откройте «Виджеты» → «"+getString(R.string.app_name)+"» и выберите размер "+new String[]{"2×2","4×1","4×2"}[index]+". Перетащите виджет на нужную страницу.")
            .setPositiveButton("Понятно",null).show();
    }

    private void activityPage(){
        page("Активность",null);
        nav(1);
        if(role==Role.ATHLETE){
            actionBanner(body,BannerTone.DAY,12,"Звёзды и рейтинг","Путь недели","К заданиям",this::activityRewardsPage);
            activityTodayCard();
        }else actionBanner(body,BannerTone.COACH,15,"Тренировки","Статистика","Мои результаты",this::activityStatisticsPage);
        LinearLayout menu=settingsGroup("Тренировки и прогресс");
        settingsRow(menu,R.drawable.ui_calendar_days,"Тренировки","Расписание и история",this::activityTrainingPage);
        if(role==Role.COACH)activityTodayCard();
        if(role==Role.ATHLETE)settingsRow(menu,R.drawable.ui_snowflake,"Игры и испытания","Кёрлинг и ещё 3 игры",this::arcade);
    }

    private void movementHeader(LinearLayout parent,TextView date){
        LinearLayout row=row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout caption=column();
        TextView tag=text("МОЯ АКТИВНОСТЬ",11,dark?0xff87eed9:0xff10665f,true);
        tag.setLetterSpacing(.08f);
        add(caption,tag,0);
        add(caption,date,3);
        row.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
        row.addView(mascotView(1),new LinearLayout.LayoutParams(dp(62),dp(62)));
        add(parent,row,0);
    }

    private void activityTodayCard(){
        LinearLayout panel=card(body);
        boolean activeSensor=PhoneSteps.running || (android.os.Build.VERSION.SDK_INT>=34 &&
            (checkSelfPermission(STEP_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED ||
             checkSelfPermission(ENERGY_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED));
        if(!activeSensor && java.util.Arrays.stream(PhoneSteps.hourly(this,LocalDate.now())).allMatch(java.util.Objects::isNull)){
            sectionHeading(panel,"Шаги за неделю",R.drawable.ui_steps);
            add(panel,text("Включите шагомер, чтобы видеть, сколько вы прошли за день и за неделю.",15,MUTED,false),6);
            add(panel,button("Настроить подсчёт шагов",true,this::activityStepsPage),12);
            return;
        }
        String[] titles={"Сегодня","За 7 дней","Самый активный день","Шаги по часам"};
        MotionStrip indicators=new MotionStrip(this,dark?0xff214e56:0xffbdeee9,dp(18));
        SummaryPager slides=new SummaryPager(this,indicators,null,accentText(),MUTED);
        Long[][] buckets={new Long[24]};
        Long[][] weekValues={new Long[7]};
        int[] bestDay={-1};
        View[] trends=new View[3];
        Button peakLink=button("Шаги по часам  ›",false,()->indicators.getChildAt(3).performClick());
        TextView[] headings=new TextView[titles.length];
        TextView[] steps=new TextView[titles.length];
        TextView[] secondary=new TextView[titles.length];
        for(int i=0;i<3;i++){
            LinearLayout slide=column();
            headings[i]=text(titles[i],18,INK,true);
            movementHeader(slide,headings[i]);
            LinearLayout metrics=row();
            steps[i]=metric(metrics,"Шаги",R.drawable.ui_steps,false);
            secondary[i]=metric(metrics,i==0?"Ккал":i==1?"Дней с шагами":"Дата",
                i==0?R.drawable.ui_flame:R.drawable.ui_calendar_days,true);
            add(slide,metrics,8);
            final int mode=i;
            trends[i]=new View(this){
                final android.graphics.Paint brush=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                final String[] days={"Пн","Вт","Ср","Чт","Пт","Сб","Вс"};
                @Override protected void onDraw(android.graphics.Canvas canvas){
                    Long[] values=weekValues[0];
                    long max=0;
                    for(Long v:values)if(v!=null)max=Math.max(max,v);
                    float cell=getWidth()/7f, bottom=getHeight()-dp(23),half=Math.min(dp(11),cell*.3f);
                    brush.setTextAlign(android.graphics.Paint.Align.CENTER);
                    brush.setTextSize(dp(12));
                    int start=LocalDate.now().minusDays(6).getDayOfWeek().getValue()-1;
                    for(int i=0;i<7;i++){
                        float x=(i+.5f)*cell;
                        boolean highlight=mode==1 || i==(mode==0?6:bestDay[0]);
                        Long count=values[i];
                        brush.setColor(PALE);
                        canvas.drawRoundRect(x-half,dp(4),x+half,bottom,dp(6),dp(6),brush);
                        if(count!=null&&count>0){
                            float h=Math.max(dp(4),(bottom-dp(4))*count/max);
                            brush.setColor(highlight?0xffff904a:dark?0xff76e3d2:0xff168476);
                            canvas.drawRoundRect(x-half,bottom-h,x+half,bottom,dp(6),dp(6),brush);
                        }
                        brush.setColor(highlight?accentText():MUTED);
                        canvas.drawText(days[(i+start)%7],x,getHeight()-dp(5),brush);
                    }
                }
            };
            LinearLayout.LayoutParams trendSize=new LinearLayout.LayoutParams(-1,dp(94));
            trendSize.topMargin=dp(10);
            slide.addView(i==0?peakLink:trends[i],trendSize);
            slides.addView(slide,-1,-2);
        }
        LinearLayout hourly=column();
        add(hourly,text("Шаги по часам",18,INK,true),0);
        TextView gapNote=text("Пунктир — нет замеров",12,MUTED,false);
        gapNote.setVisibility(View.INVISIBLE);
        add(hourly,gapNote,2);

        int[] selected={java.time.LocalTime.now().getHour()};
        int[] firstHour={0},lastHour={selected[0]};
        boolean[] hasData={false},picked={false};
        TextView interval=text("",15,INK,true);
        interval.setGravity(Gravity.CENTER);
        interval.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        View chart=new View(this){
            private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(android.graphics.Canvas canvas){
                float left=dp(6),width=Math.max(1,getWidth()-2*left);
                paint.reset();
                paint.setAntiAlias(true);
                if(!hasData[0]){
                    paint.setColor(MUTED);
                    paint.setTextSize(dp(14));
                    paint.setTextAlign(android.graphics.Paint.Align.CENTER);
                    canvas.drawText("Пока нет данных по часам",getWidth()/2f,getHeight()/2f,paint);
                    return;
                }
                float base=getHeight()-dp(32),height=base-dp(12);
                long max=1;
                for(Long count:buckets[0])if(count!=null)max=Math.max(max,count);
                float unit=width/(lastHour[0]+1-firstHour[0]);
                paint.setColor(BORDER);
                canvas.drawLine(left,base,left+width,base,paint);
                float previousX=0,previousY=0;
                int previousHour=-1;
                android.graphics.DashPathEffect gap=new android.graphics.DashPathEffect(new float[]{dp(4),dp(4)},0);
                android.graphics.LinearGradient fill=new android.graphics.LinearGradient(0,base-height,0,base,
                    (accentText()&0xffffff)|0x40000000,accentText()&0xffffff,android.graphics.Shader.TileMode.CLAMP);
                android.graphics.Path curve=new android.graphics.Path();
                for(int hour=firstHour[0];hour<=lastHour[0];hour++){
                    Long count=buckets[0][hour];
                    if(count==null)continue;
                    float x=left+unit*(hour-firstHour[0]+.5f);
                    float y=base-(float)(height*((double)count/max));
                    if(previousHour>=0){
                        boolean missing=hour>previousHour+1;
                        float middle=(previousX+x)/2;
                        curve.rewind();
                        curve.moveTo(previousX,previousY);
                        curve.cubicTo(middle,previousY,middle,y,x,y);
                        paint.setColor(accentText());
                        paint.setStrokeWidth(dp(2));
                        paint.setStyle(android.graphics.Paint.Style.STROKE);
                        if(missing){
                            // Bridge missing samples visually without inventing hourly totals.
                            paint.setAlpha(145);
                            paint.setPathEffect(gap);
                        }
                        canvas.drawPath(curve,paint);
                        paint.setPathEffect(null);
                        paint.setAlpha(255);
                        paint.setStyle(android.graphics.Paint.Style.FILL);
                        if(!missing){
                            curve.lineTo(x,base);
                            curve.lineTo(previousX,base);
                            curve.close();
                            paint.setShader(fill);
                            canvas.drawPath(curve,paint);
                            paint.setShader(null);
                        }
                    }
                    paint.setColor(accentText());
                    canvas.drawCircle(x,y,dp(2),paint);
                    previousX=x;
                    previousY=y;
                    previousHour=hour;
                }
                float marker=left+unit*(selected[0]-firstHour[0]+.5f);
                paint.setColor(accentText());
                paint.setStrokeWidth(dp(1));
                paint.setPathEffect(new android.graphics.DashPathEffect(new float[]{dp(3),dp(3)},0));
                Long chosen=buckets[0][selected[0]];
                float markerTop=chosen==null?dp(8):base-height*chosen/max;
                canvas.drawLine(marker,markerTop,marker,base,paint);
                paint.setPathEffect(null);
                if(chosen!=null){
                    paint.setColor(WHITE);
                    canvas.drawCircle(marker,markerTop,dp(6),paint);
                    paint.setColor(accentText());
                    canvas.drawCircle(marker,markerTop,dp(4),paint);
                }
                paint.setTextSize(Math.min(dp(11),unit*.76f));
                for(int hour=firstHour[0];hour<=lastHour[0];hour++){
                    String label=hour<10?"0"+hour:Integer.toString(hour);
                    float x=left+unit*(hour-firstHour[0]+.5f);
                    if(hour==selected[0]){
                        paint.setColor(accentText());
                        canvas.drawRoundRect(x-Math.min(unit/2,dp(18)),base+dp(5),x+Math.min(unit/2,dp(18)),base+dp(23),dp(3),dp(3),paint);
                        paint.setColor(dark?0xff122449:Color.WHITE);
                    }else paint.setColor(MUTED);
                    canvas.drawText(label,x-paint.measureText(label)/2,base+dp(18),paint);
                }
            }

            @Override public boolean onTouchEvent(android.view.MotionEvent event){
                if(!hasData[0])return false;
                int action=event.getActionMasked();
                if(action==android.view.MotionEvent.ACTION_DOWN){
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if(action==android.view.MotionEvent.ACTION_DOWN||action==android.view.MotionEvent.ACTION_MOVE||action==android.view.MotionEvent.ACTION_UP){
                    float ratio=(event.getX()-dp(6))/Math.max(1,getWidth()-dp(12));
                    int hour=Math.max(firstHour[0],Math.min(lastHour[0],firstHour[0]+(int)((lastHour[0]+1-firstHour[0])*ratio)));
                    if(hour!=selected[0]||action==android.view.MotionEvent.ACTION_DOWN){
                        picked[0]=true;selected[0]=hour;
                        performClick();
                    }
                }
                if(action==android.view.MotionEvent.ACTION_UP||action==android.view.MotionEvent.ACTION_CANCEL)
                    getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            }
        };
        chart.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        Runnable showHour=()->{
            int hour=selected[0];
            Long count=buckets[0][hour];
            interval.setText(!hasData[0]?"—":String.format(java.util.Locale.ROOT,"%02d:00–%02d:00",hour,(hour+1)%24)
                +" · "+(count==null?"Нет данных":activityNumber(count)+" шагов"));
            chart.invalidate();
        };
        chart.setOnClickListener(v->showHour.run());
        LinearLayout.LayoutParams chartSize=new LinearLayout.LayoutParams(-1,dp(140));
        chartSize.setMargins(-dp(6),0,-dp(6),0);
        hourly.addView(chart,chartSize);
        LinearLayout hourControls=row();
        Button earlier=button("‹",false,()->{picked[0]=true;selected[0]=Math.max(firstHour[0],selected[0]-1);showHour.run();});
        earlier.setContentDescription("Предыдущий час");
        Button later=button("›",false,()->{picked[0]=true;selected[0]=Math.min(lastHour[0],selected[0]+1);showHour.run();});
        later.setContentDescription("Следующий час");
        hourControls.addView(earlier,new LinearLayout.LayoutParams(dp(48),dp(48)));
        interval.setMaxLines(2);
        interval.setAutoSizeTextTypeUniformWithConfiguration(11,15,1,android.util.TypedValue.COMPLEX_UNIT_DIP);
        hourControls.addView(interval,new LinearLayout.LayoutParams(0,dp(52),1));
        later.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48)));
        hourControls.addView(later);
        add(hourly,hourControls,4);
        slides.addView(hourly,-1,-2);
        showHour.run();
        indicators.setGravity(Gravity.CENTER);
        for(int i=0;i<titles.length;i++){
            TextView dot=text(new String[]{"День","Неделя","Рекорд","Часы"}[i],12,MUTED,true);
            dot.setGravity(Gravity.CENTER);
            dot.setContentDescription(titles[i]);
            dot.setFocusable(true);
            dot.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),null,shape(WHITE,12)));
            indicators.addView(dot,new LinearLayout.LayoutParams(0,dp(42),1));
        }
        add(panel,indicators,0);
        add(panel,slides,9);
        slides.bind();
        Button details=button("Шаги и калории",false,this::activityStepsPage);
        add(panel,details,8);
        refreshActivity=()->{
            int token=++activityRequest;
            LocalDate today=LocalDate.now();
            DateTimeFormatter dayFormat=DateTimeFormatter.ofPattern("d MMMM",RUSSIAN);
            headings[0].setText("Сегодня, "+today.format(dayFormat));
            activityRefreshAt=PhoneSteps.running?0:android.os.SystemClock.elapsedRealtime()+60000;
            readActivityWeek(today,false,values->{
                if(token!=activityRequest)return;
                steps[0].setText(activityNumber(values==null?null:values[6]));
                long total=0;
                int activeDays=0,best=-1;
                if(values!=null)for(int i=0;i<values.length;i++){
                    if(values[i]==null)continue;
                    total+=values[i];
                    if(values[i]>0)activeDays++;
                    if(best<0||values[i]>=values[best])best=i;
                }
                weekValues[0]=values==null?new Long[7]:java.util.Arrays.copyOf(values,7);
                bestDay[0]=activeDays>0?best:-1;
                for(View trend:trends)trend.invalidate();
                steps[1].setText(activityNumber(best<0?null:total));
                secondary[1].setText(activityNumber(best<0?null:(long)activeDays));
                steps[2].setText(activityNumber(best<0||activeDays==0?null:values[best]));
                secondary[2].setText(best<0||activeDays==0?"—":today.minusDays(6-best)
                    .format(DateTimeFormatter.ofPattern("d MMM",RUSSIAN)));
            });
            java.util.function.Consumer<Long[]> showHours=values->{
                if(token!=activityRequest)return;
                lastHour[0]=java.time.LocalTime.now().getHour();
                buckets[0]=values==null?new Long[24]:java.util.Arrays.copyOf(values,24);

                firstHour[0]=0;
                hasData[0]=false;
                int latest=-1;
                for(int h=0;h<24;h++){
                    if(h>lastHour[0])buckets[0][h]=null;
                    Long count=buckets[0][h];
                    if(count==null)continue;
                    if(!hasData[0])firstHour[0]=h;
                    hasData[0]=true;
                    if(count>0){
                        if(latest<0)firstHour[0]=h;
                        latest=h;
                    }
                }
                int peak=-1;
                for(int h=firstHour[0];h<=lastHour[0];h++){
                    Long count=buckets[0][h];
                    if(count!=null&&count>0&&(peak<0||count>buckets[0][peak]))peak=h;
                }
                peakLink.setText(peak<0?"Шаги по часам  ›":String.format(RUSSIAN,
                    "Самый активный час  ›\n%02d:00–%02d:00 · %s шагов",peak,(peak+1)%24,activityNumber(buckets[0][peak])));
                int end=lastHour[0];
                while(end>=firstHour[0]&&buckets[0][end]==null)end--;
                boolean gapFound=false;
                for(int h=firstHour[0];h<end;h++)if(buckets[0][h]==null){gapFound=true;break;}
                gapNote.setVisibility(gapFound?View.VISIBLE:View.INVISIBLE);
                if(!picked[0])selected[0]=latest>=0?latest:lastHour[0];
                selected[0]=Math.max(firstHour[0],Math.min(lastHour[0],selected[0]));
                hourControls.setVisibility(hasData[0]?View.VISIBLE:View.INVISIBLE);
                showHour.run();
            };
            Long[] phoneHours=PhoneSteps.hourly(this,today);
            if(PhoneSteps.running || (checkSelfPermission(STEP_ACCESS)!=android.content.pm.PackageManager.PERMISSION_GRANTED &&
                java.util.Arrays.stream(phoneHours).anyMatch(java.util.Objects::nonNull)))showHours.accept(phoneHours);
            else if(android.os.Build.VERSION.SDK_INT>=34&&checkSelfPermission(STEP_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
                HealthTotals.hourly(this,today,showHours);
            else showHours.accept(null);
            readActivityWeek(today,true,values->{
                if(token==activityRequest)secondary[0].setText(activityNumber(values==null?null:values[6]));
            });
        };
        details.setText(PhoneSteps.running || checkSelfPermission(STEP_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(ENERGY_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED?"Шаги и калории":"Настроить подсчёт шагов");
        refreshActivity.run();
    }

    private void readActivityWeek(LocalDate today,boolean energy,java.util.function.Consumer<Long[]> display){
        if(PhoneSteps.running)display.accept(PhoneSteps.week(this,today,energy));
        else if(android.os.Build.VERSION.SDK_INT>=34&&checkSelfPermission(energy?ENERGY_ACCESS:STEP_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
            HealthTotals.read(this,today,energy,display);
        else display.accept(null);
    }

    private void activityLink(String title,String description,int icon,Runnable open){
        settingsRow(card(body),icon,title,description,open);
    }

    private void activityRewardsPage(){
        page("Звёзды и задания",this::activityPage);
        nav(1);
        athleteRewardsCard();
    }

    private void activityStatisticsPage(){
        page("Статистика",this::activityPage);
        nav(1);
        coachReport();
    }

    private void activityStepsPage(){
        page("Шаги и калории",this::activityPage);
        nav(1);
        activityPanel();
    }

    private void activityTrainingPage(){
        page("Тренировки",this::activityPage);
        nav(1);
        renderTrainingSchedule(ScheduleView.ACTIVITY,this::activityTrainingPage);
    }

    private void athleteRewardsCard(){
        LinearLayout panel=card(body);
        LinearLayout rewardsHeader=row();
        rewardsHeader.addView(text("Прогресс недели",19,INK,true),new LinearLayout.LayoutParams(0,-2,1));
        rewardsHeader.addView(mascotView(5),new LinearLayout.LayoutParams(dp(64),dp(64)));
        add(panel,rewardsHeader,0);
        TextView status=text("Загружаем звёзды…",14,MUTED,false);
        add(panel,status,8);
        SvoyApi client=api;
        request(()->(JSONObject)client.json("/api/athlete/rewards",null), rewards->{
            status.setText(rewards.has("curlingBest")?"Звёзды за тренировки и события идут в общий рейтинг.":"За завершённую тренировку начисляется 10 звёзд.");
            statisticRow(panel,"Звёзды",rewards.optInt("stars"));
            int done=rewards.optInt("weeklyTrainings");
            int goal=rewards.optInt("weeklyGoal",3);
            LinearLayout journey=column();
            journey.setBackground(shape(PALE,12));
            journey.setPadding(dp(12),0,dp(12),0);
            settingsRow(journey,R.drawable.ui_calendar_days,"Путь недели",
                done>=goal?"Тренировки выполнены · события":done+" из "+goal+" тренировок · события",
                ()->showWeeklyPath(rewards));
            add(panel,journey,10);
            LinearLayout ranking=column();
            ranking.setBackground(shape(PALE,12));
            ranking.setPadding(dp(12),0,dp(12),0);
            settingsRow(ranking,R.drawable.ui_clipboard_list,"Таблица лидеров",
                rankingPosition(rewards),()->showAthleteRanking(rewards));
            add(panel,ranking,10);
        }, error->status.setText("Звёзды временно недоступны. Откройте раздел ещё раз."));
    }

    private void arcade(){
        android.webkit.WebView games=new android.webkit.WebView(this);
        page("Игры и испытания",()->games.evaluateJavascript("window.arcadeBack && arcadeBack()",handled->{
            if(games.isAttachedToWindow()&&!"true".equals(handled))goBack(this::activityPage);
        }));
        currentRoute=()->this::arcade;
        scroll.setVisibility(View.GONE);
        footer.setVisibility(View.GONE);
        games.getSettings().setJavaScriptEnabled(true);
        games.getSettings().setDomStorageEnabled(true);
        games.getSettings().setAllowFileAccess(false);
        games.getSettings().setAllowContentAccess(false);
        games.getSettings().setBlockNetworkLoads(true);
        games.setWebViewClient(new android.webkit.WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView v,android.webkit.WebResourceRequest req){
                if(req.isForMainFrame() && "file:///android_asset/curling".equals(req.getUrl().toString()))
                    alpineScreen(new JSONObject(),true,CoachActivity.this::arcade);
                return true;
            }
        });
        games.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){games.onPause();ui.post(games::destroy);}
        });
        root.addView(games,root.indexOfChild(footer),new LinearLayout.LayoutParams(-1,0,1));
        games.loadUrl("file:///android_asset/arcade.html?owner="+Uri.encode(value(state.optJSONObject("user"),"id")));
    }

    private void showWeeklyPath(JSONObject rewards){
        alpineScreen(rewards,false);
    }

    private void alpineScreen(JSONObject rewards,boolean game){

        alpineScreen(rewards,game,()->{
            if(!game){showWeeklyPath(rewards);return;}
            SvoyApi client=api;
            request(()->(JSONObject)client.json("/api/athlete/rewards",null),
                this::showWeeklyPath,error->showWeeklyPath(rewards));
        });
    }

    private void alpineScreen(JSONObject rewards,boolean game,Runnable trail){
        android.webkit.WebView web=new android.webkit.WebView(this);
        Runnable leave=()->web.evaluateJavascript("typeof backToTrail==='function' && backToTrail()",value->{
            if(web.isAttachedToWindow()&&!"true".equals(value))goBack(this::activityRewardsPage);
        });
        Runnable gameBack=()->web.evaluateJavascript("typeof curlingBack==='function' && curlingBack()",answer->{
            if(web.isAttachedToWindow()&&!"true".equals(answer))goBack(trail);
        });
        page(game?"Кёрлинг":"Путь недели",game?gameBack:leave,false,game);
        currentRoute=()->game?()->alpineScreen(rewards,true,trail):trail;
        scroll.setVisibility(View.GONE);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.setWebViewClient(new android.webkit.WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView v, android.webkit.WebResourceRequest req){
                if(!req.isForMainFrame())return true;
                String action=req.getUrl().getLastPathSegment();
                if(game){
                    if("exit".equals(action))goBack(trail);
                    return true;
                }
                if("play".equals(action))alpineScreen(rewards,true);
                
                else if(action!=null && action.startsWith("claim-") && role==Role.ATHLETE){
                    String kind=action.substring(6);
                    if(!java.util.Arrays.asList("round","centers","game","month","chest").contains(kind))return true;
                    SvoyApi client=api;
                    request(()->(JSONObject)client.json("/api/athlete/rewards/claim",obj("kind",kind,"date",value(rewards,"eventDate"))),updated->{
                        if(!web.isAttachedToWindow())return;
                        for(java.util.Iterator<String> it=updated.keys();it.hasNext();){
                            String key=it.next();
                            try{rewards.put(key,updated.opt(key));}catch(org.json.JSONException ignored){}
                        }
                        web.evaluateJavascript("claimResult("+JSONObject.quote(kind)+","+updated.optInt("stars")+")",null);
                    },error->{
                        if(web.isAttachedToWindow())web.evaluateJavascript("claimResult("+JSONObject.quote(kind)+",null,"+JSONObject.quote(error)+")",null);
                    });
                }
                else if("ranking".equals(action))showAthleteRanking(rewards);
                else if("training".equals(action)){
                    catalogOrigin=trail;
                    favoritesOnly=false;
                    showAllTrainers=true;
                    catalog();
                }
                return true;
            }
        });
        if(game)web.addJavascriptInterface(new CurlingBridge(web),"SvoyCurling");
        web.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){web.onPause();new Handler(Looper.getMainLooper()).post(web::destroy);}
        });
        root.addView(web,root.indexOfChild(footer),new LinearLayout.LayoutParams(-1,0,1));
        web.loadUrl("file:///android_asset/"+(game?"ice.html":"alpine.html?native=1&owner="+Uri.encode(value(state.optJSONObject("user"),"id"))+"&done="+rewards.optInt("weeklyTrainings")+"&stars="+rewards.optInt("stars")+"&date="+Uri.encode(rewards.optString("eventDate",""))+"&rounds="+rewards.optInt("todayRounds")+"&centers="+rewards.optInt("todayCenters")+"&month="+rewards.optInt("monthTrainings")+"&claims="+Uri.encode(rewards.optString("claimed",""))+"&best="+rewards.optInt("curlingBest",-1)+"&chest="+rewards.optBoolean("chestEarned")));
        if(game){
            footer.setVisibility(View.GONE);
            web.setBackgroundColor(0xffe6f3ff);
            UiMotion.enter(web,0,dp(9),235);
            web.setVerticalScrollBarEnabled(false);
            web.setHorizontalScrollBarEnabled(false);
            web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        }else nav(1);
    }

    private final class CurlingBridge {
        private final android.webkit.WebView web;
        CurlingBridge(android.webkit.WebView web){this.web=web;}

        @android.webkit.JavascriptInterface public void pulse(){
            ui.post(()->{if(web.isAttachedToWindow()&&foreground)gentleFeedback(web);});
        }

        @android.webkit.JavascriptInterface public void send(String raw){
            if(raw==null||raw.length()>1024)return;
            ui.post(()->{
                if(!web.isAttachedToWindow()||role!=Role.ATHLETE||account==null)return;
                try{
                    JSONObject input=new JSONObject(raw);
                    int id=input.optInt("id");
                    String action=input.optString("action");
                    if(!"start".equals(action)&&!"throw".equals(action)&&!"rank".equals(action))return;
                    JSONObject data="rank".equals(action)?null:input.optJSONObject("data");
                    if(!"rank".equals(action)&&data==null)return;
                    SvoyApi client=api;
                    request(()->(JSONObject)client.json("/api/curling/"+action,data),
                        result->reply(id,true,result),error->reply(id,false,obj("error",error)));
                }catch(org.json.JSONException ignored){}
            });
        }

        private void reply(int id,boolean ok,JSONObject data){
            if(web.isAttachedToWindow())web.evaluateJavascript("window.curlingResponse("+id+","+ok+","
                +data.toString()+")",null);
        }
    }

    private Bitmap alpineBanner;
    private void snowBanner(String title,String subtitle,Runnable action){
        if(alpineBanner==null){
            try(java.io.InputStream file=getAssets().open("alpine.png")){
                android.graphics.BitmapRegionDecoder decoder=android.graphics.BitmapRegionDecoder.newInstance(file,false);
                alpineBanner=decoder.decodeRegion(new android.graphics.Rect(0,0,1024,304),null);
                decoder.recycle();
            }catch(java.io.IOException ignored){}
        }
        LinearLayout banner=row();
        LinearLayout copy=column();
        banner.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        banner.addView(mascotView(5),new LinearLayout.LayoutParams(dp(92),dp(96)));
        banner.setBackground(shape(0xffff7526,21));
        banner.setClipToOutline(true);
        if(alpineBanner!=null)banner.setBackground(new android.graphics.drawable.BitmapDrawable(getResources(),alpineBanner){
            @Override public void getOutline(android.graphics.Outline outline){outline.setRoundRect(getBounds(),dp(20));}
            @Override public int getIntrinsicHeight(){return -1;}
            @Override public int getIntrinsicWidth(){return -1;}
        });
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(20),dp(9),dp(7),dp(4));
        banner.setMinimumHeight(dp(108));
        TextView heading=text(title,20,Color.WHITE,true);
        heading.setShadowLayer(dp(4),0,dp(1),0x88402211);
        add(copy,heading,0);
        TextView note=text(subtitle,14,Color.WHITE,true);
        note.setShadowLayer(dp(4),0,dp(1),0x88402211);
        add(copy,note,3);
        if(action!=null){pressMotion(banner,.98f);banner.setOnClickListener(v->action.run());}
        add(body,banner,10);
    }

    private void showAthleteRanking(JSONObject rewards){
        page("Рейтинг спортсменов",this::activityRewardsPage);
        int rank=rewards.optInt("rank");
        snowBanner(rank==1?"Вы на первом месте!":rank>0?"Моё место · "+rank:"Мои звёзды",rewards.optInt("stars")+" ★ за всё время",null);
        nav(1);
        LinearLayout panel=card(body);
        sectionHeading(panel,"Рейтинг по звёздам",R.drawable.ui_clipboard_list);
        add(panel,text("Здесь учитываются тренировки, задания и сундуки. При равном счёте место общее.",14,MUTED,false),6);
        addRankingRows(panel,rewards,Integer.MAX_VALUE);
    }

    private String rankingPosition(JSONObject rewards){
        int rank=rewards.optInt("rank");
        return rank>0?"Ваше место · "+rank+"   ★ "+rewards.optInt("stars"):
            "Заработайте звёзды за задание или тренировку.";
    }

    private void addRankingRows(LinearLayout panel,JSONObject rewards,int limit){
        JSONArray leaders=list(rewards,"leaders");
        if(leaders.length()==0){
            add(panel,text("В таблице пока нет участников",14,MUTED,false),8);
            return;
        }
        LinearLayout header=row();
        header.addView(text("Место",13,MUTED,true),new LinearLayout.LayoutParams(dp(56),-2));
        header.addView(text("Участник",13,MUTED,true),new LinearLayout.LayoutParams(0,-2,1));
        header.addView(text("Звёзды",13,MUTED,true));
        add(panel,header,12);
        for(int i=0;i<Math.min(leaders.length(),limit);i++){
            JSONObject leader=leaders.optJSONObject(i);
            if(leader==null) continue;
            boolean you=leader.optBoolean("you");
            LinearLayout line=row();
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(6),dp(10),dp(6),dp(10));
            line.setMinimumHeight(dp(44));
            int rank=leader.optInt("rank");
            if(rank==1)line.setBackground(shape(0xffffebba,16));else if(you)line.setBackground(shape(0xff152849,16));
            TextView medal=text(String.valueOf(rank),14,rank<=3?0xff172844:you?Color.WHITE:MUTED,true);
            medal.setGravity(Gravity.CENTER);
            if(rank<=3)medal.setBackground(shape(rank==1?0xffffca65:rank==2?0xffcedef4:0xffffac7d,18));
            LinearLayout.LayoutParams place=new LinearLayout.LayoutParams(dp(34),dp(34));
            place.rightMargin=dp(16);
            line.addView(medal,place);
            line.addView(text(you?"Вы":"Спортсмен",15,rank==1?0xff482907:you?Color.WHITE:INK,you||rank==1),new LinearLayout.LayoutParams(0,-2,1));
            line.addView(text(leader.optInt("stars")+" ★",15,rank==1?0xff893900:you?0xffffa455:accentText(),true));
            add(panel,line,3);
        }
    }

    private String activityNumber(Long n){
        return n==null?"—":java.text.NumberFormat.getIntegerInstance(RUSSIAN).format(n);
    }

    private TextView metric(LinearLayout parent,String label,int glyph,boolean energy){
        LinearLayout tile=column();
        tile.setPadding(dp(12),dp(12),dp(10),dp(12));
        GradientDrawable glass=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            energy?new int[]{0xff413265,0xff292346}:new int[]{0xff175672,0xff122947});
        glass.setCornerRadius(dp(21));
        glass.setStroke(dp(1),0x52ffffff);
        tile.setBackground(glass);
        int color=energy?0xffffc891:0xff85f4df;
        TextView title=text(label,14,color,true);
        title.setCompoundDrawablesRelative(icon(glyph,color),null,null,null);
        title.setCompoundDrawablePadding(dp(6));
        add(tile,title,0);
        TextView amount=text("—",27,Color.WHITE,true);
        amount.setFontFeatureSettings("tnum");
        amount.setSingleLine(true);
        amount.setAutoSizeTextTypeUniformWithConfiguration(14,30,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        tile.addView(amount,new LinearLayout.LayoutParams(-1,dp(46)));
        LinearLayout.LayoutParams bounds=new LinearLayout.LayoutParams(0,-1,1);
        if(energy)bounds.setMarginStart(dp(8));
        parent.addView(tile,bounds);
        return amount;
    }

    private void startWalking(){
        if(!PhoneSteps.permitted(this)){
            requestPermissions(new String[]{PhoneSteps.ACCESS},94);
            return;
        }
        if(PhoneSteps.sensor(this)==null){
            android.widget.Toast.makeText(this,"Телефон не обнаружил датчик шагов",android.widget.Toast.LENGTH_LONG).show();
        }else{
            try{startForegroundService(new Intent(this,PhoneSteps.class).setAction("start"));}
            catch(RuntimeException ex){android.widget.Toast.makeText(this,"Не удалось запустить шагомер",android.widget.Toast.LENGTH_LONG).show();}
        }
        ui.postDelayed(()->{
            if(refreshActivity!=null)refreshActivity.run();
            if(PhoneSteps.running)offerStepsWidget();
        },800);
    }

    private static final int EXPORT_STEPS=8721;
    private void exportSteps(android.net.Uri uri){
        LocalDate today=LocalDate.now();
        String owner=value(state.optJSONObject("user"),"id");
        readActivityWeek(today,false,week->readActivityWeek(today,true,energy->{
            java.util.function.Consumer<Long[]> save=hours->{
                if(state==null||owner.isEmpty()||!owner.equals(value(state.optJSONObject("user"),"id")))return;
                try{
                    JSONObject data=new JSONObject().put("format","tempo-steps-1").put("owner",owner)
                        .put("day",today.toString()).put("hour",java.time.LocalTime.now().getHour())
                        .put("steps",new JSONArray(week==null?new Long[7]:week))
                        .put("energy",new JSONArray(energy==null?new Long[7]:energy))
                        .put("hours",new JSONArray(hours==null?new Long[24]:hours));
                    request(()->{
                        try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                            if(out==null)throw new java.io.IOException("Файл недоступен");
                            out.write(data.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                        return true;
                    },ok->message("Файл сохранён. Откройте на сайте «Активность» и выберите «Шаги за неделю»."));
                }catch(Exception e){message("Не удалось подготовить файл");}
            };
            if(!PhoneSteps.running&&android.os.Build.VERSION.SDK_INT>=34&&checkSelfPermission(STEP_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
                HealthTotals.hourly(this,today,save);
            else save.accept(PhoneSteps.hourly(this,today));
        }));
    }

    private void activityPanel(){
        LinearLayout panel=card(body);
        TextView date=text("",19,INK,true);
        movementHeader(panel,date);
        LinearLayout metrics=row();
        TextView steps=metric(metrics,"Шаги",R.drawable.ui_steps,false);
        TextView energy=metric(metrics,"Ккал",R.drawable.ui_flame,true);
        add(panel,metrics,8);
        TextView note=text("",14,MUTED,false);
        add(panel,note,12);
        LinearLayout sharing=column();
        sharing.setVisibility(View.GONE);
        add(panel,sharing,0);
        add(sharing,text("Передайте шаги за 7 дней в личный кабинет. Их видите только вы.",14,MUTED,false),10);
        add(sharing,button("Передать шаги на сайт",true,()->{
            LocalDate day=LocalDate.now();
            int origin=screen;
            String owner=value(state.optJSONObject("user"),"id");
            SvoyApi client=api;
            readActivityWeek(day,false,week->{
                if(screen!=origin || state==null || owner.isEmpty() || !owner.equals(value(state.optJSONObject("user"),"id")))return;
                if(week==null || week.length!=7 || java.util.Arrays.stream(week).allMatch(java.util.Objects::isNull)){
                    message("Нет данных шагомера. Проверьте доступ к активности.");return;
                }
                request(()->client.json("/api/activity/week",obj("day",day.toString(),"steps",new JSONArray(week))),
                    result->message("Шаги переданы. Откройте на сайте «Активность» → «Шаги за неделю»."));
            });
        }),10);
        add(sharing,button("Сохранить неделю в файл",false,()->{
            Intent create=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE,"tempo-"+LocalDate.now()+".json");
            try{startActivityForResult(create,EXPORT_STEPS);}
            catch(android.content.ActivityNotFoundException e){message("Нет приложения для сохранения файлов");}
        }),10);
        add(sharing,text("Личный файл содержит идентификатор профиля, шаги и калории за неделю и шаги по часам за сегодня. Не передавайте его другим людям.",13,MUTED,false),6);
        Button walking=button("Включить шагомер",!PhoneSteps.running,()->{
            if(PhoneSteps.running){
                PhoneSteps.disable(this);
                ui.postDelayed(()->{if(refreshActivity!=null)refreshActivity.run();},250);
            }else startWalking();
        });
        add(panel,walking,8);
        if(role==Role.ATHLETE)add(panel,button("Добавить виджет",false,this::pinTempoWidget),8);
        TextView background=text("Настройки работы в фоне  ›",14,accentText(),true);
        background.setMinHeight(dp(48));
        background.setGravity(Gravity.CENTER_VERTICAL);
        background.setFocusable(true);
        background.setOnClickListener(v->{
            try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
            catch(android.content.ActivityNotFoundException e){message("Откройте настройки батареи приложения в Android.");}
        });
        add(panel,background,0);
        TextView connect=text("Подключить Health Connect",15,accentText(),true);
        connect.setMinHeight(dp(48));
        connect.setGravity(Gravity.CENTER_VERTICAL);
        connect.setFocusable(true);
        connect.setOnClickListener(v->{
            java.util.ArrayList<String> missing=new java.util.ArrayList<>();
            for(String permission:new String[]{STEP_ACCESS,ENERGY_ACCESS})
                if(checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED)missing.add(permission);
            if(!missing.isEmpty()){
                if(preference("healthAccessAsked",false)&&!shouldShowRequestPermissionRationale(missing.get(0))){
                    try{
                        startActivity(new Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME,getPackageName()));
                        return;
                    }catch(android.content.ActivityNotFoundException|SecurityException ignored){}
                }
                getPreferences(MODE_PRIVATE).edit().putBoolean("healthAccessAsked",true).apply();
                requestPermissions(missing.toArray(new String[0]),93);
            }
        });
        add(panel,connect,0);
        LinearLayout history=card(body);
        history.setVisibility(View.GONE);
        int[] picked={6};
        Long[][] readings=new Long[2][7];
        LinearLayout graph=row();
        graph.setGravity(Gravity.BOTTOM);
        LinearLayout[] columns=new LinearLayout[7];
        View[] bars=new View[7];
        TextView[] captions=new TextView[7];
        LinearLayout[] lines=new LinearLayout[7];
        LocalDate[] anchor={LocalDate.now()};
        TextView daySummary=text("",14,MUTED,false);
        add(panel,daySummary,8);
        Runnable drawWeek=()->{
            boolean hasSteps=java.util.Arrays.stream(readings[0]).anyMatch(java.util.Objects::nonNull);
            boolean measured=hasSteps || java.util.Arrays.stream(readings[1]).anyMatch(java.util.Objects::nonNull);
            sharing.setVisibility(hasSteps?View.VISIBLE:View.GONE);
            graph.setVisibility(hasSteps?View.VISIBLE:View.GONE);
            history.setVisibility(measured?View.VISIBLE:View.GONE);
            metrics.setVisibility(measured?View.VISIBLE:View.GONE);
            int pos=picked[0];
            LocalDate chosen=anchor[0].minusDays(6-pos);
            date.setText((pos==6?"Сегодня, ":"")+chosen.format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN)));
            int completed=0;
            JSONArray bookings=list(state,"bookings");
            for(int j=0;j<bookings.length();j++){
                JSONObject booking=bookings.optJSONObject(j);
                JSONObject lesson=booking==null?null:booking.optJSONObject("lesson");
                if(lesson!=null&&lesson.optBoolean("finished")&&lesson.optLong("endAt")>0&&
                    Instant.ofEpochMilli(lesson.optLong("endAt")).atZone(ZoneId.systemDefault()).toLocalDate().equals(chosen))completed++;
            }
            daySummary.setText("Завершено тренировок за день: "+completed);
            steps.setText(activityNumber(readings[0][pos]));
            energy.setText(activityNumber(readings[1][pos]));
            long max=1;
            for(Long v:readings[0])if(v!=null)max=Math.max(max,v);
            for(int k=0;k<7;k++){
                LocalDate day=anchor[0].minusDays(6-k);
                Long count=readings[0][k];
                boolean active=k==pos;
                captions[k].setText(day.format(DateTimeFormatter.ofPattern("EE",RUSSIAN)));
                captions[k].setTextColor(active?accentText():MUTED);
                View bar=bars[k];
                int height=count==null?2:Math.max(4,(int)(count*80.0/max));
                bar.getLayoutParams().height=dp(height);
                bar.setBackground(shape(count==null?BORDER:accentText(),6));
                bar.animate().cancel();
                if(bar.isLaidOut() && ValueAnimator.areAnimatorsEnabled())
                    bar.animate().alpha(active?1f:.5f).setDuration(200).setInterpolator(MOTION).start();
                else bar.setAlpha(active?1f:.5f);
                bar.requestLayout();
                columns[k].setSelected(active);
                columns[k].setBackground(shape(active?PALE:WHITE,12));
                columns[k].setContentDescription(day.format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN))+
                    (count==null?", нет данных":", шагов "+count));
                lines[k].setBackground(shape(active?PALE:WHITE,10));
            }
        };
        TextView[][] cells=new TextView[7][3];
        TextView[] totals=new TextView[2];
        {
            sectionHeading(history,"Последние 7 дней",R.drawable.ui_activity);
            for(int k=0;k<7;k++){
                final int index=k;
                LinearLayout col=columns[k]=column();
                col.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
                col.setPadding(0,dp(6),0,dp(6));
                col.addView(bars[k]=new View(this),new LinearLayout.LayoutParams(dp(16),dp(2)));
                captions[k]=text("",12,MUTED,true);
                captions[k].setGravity(Gravity.CENTER);
                add(col,captions[k],6);
                col.setOnClickListener(v->{
                    if(picked[0]==index)return;
                    gentleFeedback(v);
                    picked[0]=index;
                    drawWeek.run();
                    revealElement(steps,4,185);
                    revealElement(energy,4,185);
                    revealElement(daySummary,4,185);
                });
                graph.addView(col,new LinearLayout.LayoutParams(0,dp(128),1));
            }
            graph.setVisibility(View.GONE);
            panel.addView(graph,2,new LinearLayout.LayoutParams(-1,-2));
            for(int i=7;i>=0;i--){
                LinearLayout line=row();
                for(int j=0;j<3;j++){
                    TextView cell=text(i==7?new String[]{"День","Шаги","Ккал"}[j]:"—",i==7?13:15,i==7?MUTED:INK,i==6);
                    cell.setGravity(j==0?Gravity.START:Gravity.END);
                    line.addView(cell,new LinearLayout.LayoutParams(0,-2,j==0?1.35f:1));
                    if(i<7)cells[i][j]=cell;
                }
                line.setPadding(dp(8),dp(8),dp(8),dp(8));
                if(i<7){
                    lines[i]=line;
                    int at=i;
                    line.setOnClickListener(v->columns[at].performClick());
                }
                add(history,line,i==7?10:2);
            }
            LinearLayout totalLine=row();
            totalLine.setPadding(dp(8),dp(12),dp(8),dp(8));
            totalLine.addView(text("Сумма",15,INK,true),new LinearLayout.LayoutParams(0,-2,1.35f));
            for(int i=0;i<2;i++){
                totals[i]=text("—",15,accentText(),true);
                totals[i].setGravity(Gravity.END);
                totalLine.addView(totals[i],new LinearLayout.LayoutParams(0,-2,1));
            }
            add(history,totalLine,4);
            add(history,text("Активные калории не включают расход энергии в покое. Прочерк означает, что данных нет.",13,MUTED,false),10);
            if(android.os.Build.VERSION.SDK_INT>=34){
                add(history,button("Как используются данные",false,()->startActivity(new Intent(this,HealthPrivacyActivity.class))),12);
            }
        }
        refreshActivity=()->{
            int token=++activityRequest;
            activityRefreshAt=android.os.SystemClock.elapsedRealtime()+60000;
            LocalDate today=LocalDate.now();
            if(!today.equals(anchor[0])){
                anchor[0]=today;
                readings[0]=new Long[7];readings[1]=new Long[7];picked[0]=6;
            }
            drawWeek.run();
            for(int i=0;i<7;i++)
                cells[i][0].setText(i==6?"Сегодня":today.minusDays(6-i).format(java.time.format.DateTimeFormatter.ofPattern("EE, d MMM",RUSSIAN)));
            boolean supported=android.os.Build.VERSION.SDK_INT>=34;
            boolean canSteps=supported&&checkSelfPermission(STEP_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED;
            boolean canEnergy=supported&&checkSelfPermission(ENERGY_ACCESS)==android.content.pm.PackageManager.PERMISSION_GRANTED;
            boolean phone=PhoneSteps.running;
            boolean available=phone||!PhoneSteps.permitted(this)||PhoneSteps.sensor(this)!=null;
            walking.setVisibility(available?View.VISIBLE:View.GONE);
            walking.setText(phone?"Остановить шагомер":"Включить шагомер");
            background.setVisibility(phone||PhoneSteps.enabled(this)?View.VISIBLE:View.GONE);
            if(phone)activityRefreshAt=0;
            connect.setVisibility(!phone&&supported&&(!canSteps||!canEnergy)?View.VISIBLE:View.GONE);
            connect.setText(canSteps||canEnergy?"Разрешить второй показатель":"Подключить Health Connect");
            note.setText(!supported?"Для синхронизации нужен Android 14 или новее.":!canSteps&&!canEnergy?
                "Подключите шаги и активные калории с телефона или часов. Данные останутся на устройстве.":"Данные из Health Connect");
            if(phone)note.setText("Шагомер работает в фоне. Если подсчёт прерывается, откройте настройки батареи приложения и разрешите работу без ограничений. Калории рассчитаны примерно.");
            else if(!canSteps&&!canEnergy)note.setText(available?"Включите подсчёт шагов в фоне. Данные останутся на телефоне.":supported?"Нет датчика шагов. Можно подключить Health Connect.":"На телефоне нет датчика шагов.");
            for(int j=0;j<2;j++){
                int index=j;
                boolean allowed=!phone&&(j==0?canSteps:canEnergy);

                java.util.function.Consumer<Long[]> display=values->{
                    if(token!=activityRequest)return;
                    readings[index]=values==null?new Long[7]:values;
                    drawWeek.run();
                    {
                        long sum=0;
                        boolean found=false;
                        for(int i=0;i<7;i++){
                            Long value=values==null?null:values[i];
                            cells[i][index+1].setText(activityNumber(value));
                            if(value!=null){sum+=value;found=true;}
                        }
                        totals[index].setText(found?activityNumber(sum):"—");
                    }
                    if(allowed&&values==null)note.setText("Не удалось прочитать данные. Проверьте доступ в Health Connect.");

                };
                readActivityWeek(today,j==1,display);
            }
        };
        refreshActivity.run();
    }

    private enum BannerTone {
        DAY(0xff102956,0xff19549c,0xff609fff,0xffffa44e),
        SEARCH(0xffffb343,0xffff9539,0xffff572b,0xff0e2347),
        COACH(0xff03363f,0xff006459,0xff22c491,0xff83ffce),
        ACCOUNT(0xff252453,0xff464997,0xff929cff,0xffffc67d);
        final int start, middle, end, button;
        BannerTone(int start,int middle,int end,int button){
            this.start=start;this.middle=middle;this.end=end;this.button=button;
        }
    }

    private final Bitmap[] bannerArt=new Bitmap[16];

    // One target per banner. The illustration gives way to text on small screens.
    private void actionBanner(LinearLayout parent,BannerTone tone,int pose,String label,String title,String action,Runnable open){
        android.content.res.Configuration config=getResources().getConfiguration();
        boolean compact=config.screenWidthDp<365||config.fontScale>1.2f;
        boolean art=config.screenWidthDp>=300&&config.fontScale<1.5f;

        boolean warm=tone==BannerTone.SEARCH;
        boolean calendar=tone==BannerTone.DAY&&pose==10;
        boolean lead=warm||tone==BannerTone.COACH;
        int ink=0xff11284b;
        LinearLayout banner=row();
        boolean festive=tone==BannerTone.DAY || tone==BannerTone.COACH;
        boolean lights=festive && preference(SNOW_ENABLED,true);
        banner.setPadding(dp(compact?14:18),dp(calendar?(lights?18:9):lights?23:16),dp(8),dp(calendar?9:16));
        if(lead){
            banner.setElevation(dp(4));
            if(android.os.Build.VERSION.SDK_INT>=28)banner.setOutlineSpotShadowColor(warm?0xffce4506:0xff025047);
        }
        banner.setGravity(Gravity.CENTER_VERTICAL);
        if(lights)banner.setForeground(new HolidayTrim());
        final Bitmap valley=festive && preference("mountainScene",true)?winterValley:null;
        GradientDrawable panel=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{tone.start,tone.middle,art?tone.end:tone.middle}){
            final android.graphics.Paint brush=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            final android.graphics.Path clip=new android.graphics.Path();
            final android.graphics.Paint mountain=new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
            final android.graphics.Paint shade=new android.graphics.Paint();
            final android.graphics.RectF scene=new android.graphics.RectF();
            @Override protected void onBoundsChange(android.graphics.Rect r){
                super.onBoundsChange(r);
                if(valley==null || r.isEmpty())return;
                float scale=Math.max(r.width()/(float)valley.getWidth(),r.height()/(float)valley.getHeight());
                float width=scale*valley.getWidth(),height=scale*valley.getHeight();
                float top=(r.height()-height)*.63f;
                scene.set((r.width()-width)*.5f,top,(r.width()+width)*.5f,top+height);
                shade.setShader(new android.graphics.LinearGradient(0,0,r.right,0,
                    new int[]{tone.start,tone.middle,tone==BannerTone.COACH?0x9900ab88:0x33193362,tone==BannerTone.COACH?0x9900cf91:0x08193362},
                    new float[]{0f,.38f,.79f,1f},android.graphics.Shader.TileMode.CLAMP));
            }
            @Override public void draw(android.graphics.Canvas c){
                super.draw(c);
                android.graphics.Rect r=getBounds();
                if(r.isEmpty()||!art)return;
                c.save();
                clip.reset();
                clip.addRoundRect(r.left,r.top,r.right,r.bottom,dp(22),dp(22),android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                if(valley!=null){
                    c.drawBitmap(valley,null,scene,mountain);
                    c.drawRect(r,shade);
                    c.restore();return;
                }
                float x=r.right-dp(compact?48:65),y=r.exactCenterY(),radius=dp(compact?44:57);
                brush.setColor(0x44fff8b6);
                brush.setStyle(android.graphics.Paint.Style.FILL);
                c.drawCircle(x,y,radius,brush);
                brush.setStyle(android.graphics.Paint.Style.STROKE);
                brush.setStrokeWidth(dp(1));
                c.drawCircle(x,y,radius+dp(8),brush);
                c.drawCircle(x,y,radius+dp(18),brush);
                if(warm){
                    brush.setStyle(android.graphics.Paint.Style.FILL);
                    brush.setColor(0xfffff8bc);
                    brush.setTextSize(dp(21));
                    c.drawText("✦",x-radius-dp(16),y-radius+dp(16),brush);
                    c.drawText("✦",x+radius-dp(14),y+radius-dp(1),brush);
                    brush.setTextSize(dp(12));
                    c.drawText("✦",x-radius-dp(19),y+radius-dp(2),brush);
                }
                c.restore();
            }
        };
        panel.setCornerRadius(dp(22));
        banner.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),panel,null));
        banner.setClipToOutline(true);
        LinearLayout copy=column();
        banner.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        TextView eyebrow=text(label.toUpperCase(RUSSIAN),12,warm?0xff56260d:0xffe6f4ff,true);
        eyebrow.setLetterSpacing(.08f);
        add(copy,eyebrow,0);
        add(copy,text(title,calendar?19:lead?(compact?22:26):22,warm?ink:Color.WHITE,true),3);
        TextView link=text(action,15,warm||calendar&&role==Role.ATHLETE?Color.WHITE:ink,true);
        link.setPadding(dp(13),dp(lead?10:7),dp(9),dp(lead?10:7));
        link.setGravity(Gravity.CENTER_VERTICAL);
        link.setBackground(shape(calendar&&role==Role.ATHLETE?0xff194578:tone.button,20));
        Drawable arrow=icon(R.drawable.ui_back,link.getCurrentTextColor());
        android.graphics.drawable.RotateDrawable forward=new android.graphics.drawable.RotateDrawable();
        forward.setDrawable(arrow);
        forward.setFromDegrees(180);forward.setToDegrees(180);forward.setLevel(10000);
        forward.setBounds(0,0,dp(18),dp(18));
        link.setCompoundDrawablesRelative(null,null,forward,null);
        link.setCompoundDrawablePadding(dp(3));
        LinearLayout.LayoutParams pill=new LinearLayout.LayoutParams(-2,-2);
        LinearLayout cta=row();
        boolean inline=calendar&&art&&!compact;
        if(inline)banner.addView(cta,new LinearLayout.LayoutParams(-2,-2));
        else add(copy,cta,calendar?5:12);
        if(!art&&config.screenWidthDp>=260){
            pill.width=0;
            pill.weight=1;
        }
        cta.addView(link,pill);
        if(art||config.screenWidthDp>=260){
            if(bannerArt[pose]==null)bannerArt[pose]=artRegion("riko.webp",4,4,pose);
            ImageView image=new ImageView(this);
            image.setImageBitmap(bannerArt[pose]);
            if(lead)UiMotion.enter(image,dp(10),dp(3),320);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int size=dp(calendar?(inline?62:80):lead?(compact?86:124):compact?80:114);
            if(art)banner.addView(image,new LinearLayout.LayoutParams(size,size));
            else cta.addView(image,new LinearLayout.LayoutParams(dp(54),dp(54)));
        }
        banner.setContentDescription(label+". "+title+". "+action);
        banner.setFocusable(true);
        banner.setOnClickListener(v->{gentleFeedback(v);open.run();});
        add(parent,banner,12);
    }

    // Practice is deliberately local. None of the example buttons has a booking ID or an API handler.
    private String guideKey(){
        return "rikoVideo1:"+role.apiRole+":"+value(state.optJSONObject("user"),"id");
    }

    private int guideProgress(){
        return getPreferences(MODE_PRIVATE).getInt(guideKey(),0);
    }

    private void guideInvite(){
        int step=guideProgress();
        if(step<0 || step>=lessonCount())return;
        LinearLayout band=row();
        band.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sky=new GradientDrawable(GradientDrawable.Orientation.BL_TR,
            new int[]{0xff112c58,0xff184078,0xff235388});
        sky.setCornerRadius(dp(22));
        band.setBackground(sky);
        band.setPadding(dp(6),dp(6),dp(3),dp(6));
        LinearLayout start=row();
        start.setGravity(Gravity.CENTER_VERTICAL);
        start.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20ffffff),null,shape(Color.WHITE,18)));
        start.setPadding(0,dp(6),0,dp(6));
        ImageView fox=new ImageView(this);
        if(bannerArt[0]==null)bannerArt[0]=artRegion("riko.webp",4,4,0);
        fox.setImageBitmap(bannerArt[0]);
        fox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.content.res.Configuration config=getResources().getConfiguration();
        int size=dp(config.screenWidthDp<360||config.fontScale>1.2f?54:82);
        start.addView(fox,new LinearLayout.LayoutParams(size,size));
        LinearLayout copy=column();
        copy.setPadding(dp(6),0,0,0);
        add(copy,text(step==0?"Урок с Рико":"Продолжим урок?",18,Color.WHITE,true),0);
        add(copy,text(role==Role.COACH?"Как принять запись":"Как записаться",15,0xffecebff,false),2);
        add(copy,text(step==0?"Смотреть · "+lessonCount()+" видео  ›":"Продолжить · "+(step+1)+" из "+lessonCount()+"  ›",15,0xffffd78e,true),5);
        start.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        start.setOnClickListener(v->{gentleFeedback(v);guideStep(step,this::home);});
        start.setFocusable(true);
        band.addView(start,new LinearLayout.LayoutParams(0,-2,1));
        View hide=accessControl(R.drawable.ui_dismiss_photo,"Скрыть до следующего запуска урока",()->{
            getPreferences(MODE_PRIVATE).edit().putInt(guideKey(),-step-1).apply();
            band.setVisibility(View.GONE);
        });
        LinearLayout.LayoutParams close=new LinearLayout.LayoutParams(dp(48),dp(48));
        close.gravity=Gravity.TOP;
        band.addView(hide,close);
        add(body,band,12);
    }

    private void openGuide(){
        int saved=guideProgress();
        int start=saved<0?-saved-1:saved;
        guideStep(start>=lessonCount()?0:start,this::settings);
    }

    private Runnable refreshLesson;
    private LessonPlayer lessonPlayer;
    private static final String[] ATHLETE_LESSON={
        "На главной нажмите на поиск и введите «Бокс».",
        "Нажмите «Посмотреть тренеров», чтобы увидеть все варианты.",
        "У Анны занятия у метро «Динамо». Откройте её анкету.",
        "Проверьте стоимость и нажмите «Записаться».",
        "Выберите время начала. В примере это 08:10.",
        "Нажмите «Проверить заявку» и сверьте время и цену.",
        "Отправьте заявку. Ответ тренера появится в «Моих тренировках»."
    };
    private static final String[] COACH_LESSON={
        "На главной нажмите «Посмотреть» в блоке новых заявок.",
        "Откройте заявку Михаила. Сверьте время, цену и место занятия.",
        "Если условия подходят, нажмите «Принять тренировку».",
        "Откройте «Расписание» на главной. Занятие уже в календаре."
    };
    private int lessonCount(){return role==Role.COACH?COACH_LESSON.length:ATHLETE_LESSON.length;}

    private void guideStep(int step,Runnable exit){
        final int count=lessonCount();
        final boolean last=step==count-1;
        final String key=guideKey();
        getPreferences(MODE_PRIVATE).edit().putInt(key,step).apply();
        Runnable previous=step==0?exit:()->guideStep(step-1,exit);
        page("Урок с Рико",previous,false,true);
        refreshLesson=()->guideStep(step,exit);
        updateConnectionBanner();
        snowLayer.setVisibility(View.GONE);
        footer.setVisibility(View.GONE);
        final int navy=0xff091e3c, mint=0xff69e5c1, orange=0xffff973d;
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{navy,0xff1a4373,navy}));
        getWindow().getDecorView().setSystemUiVisibility(0);
        getWindow().setStatusBarColor(navy);
        getWindow().setNavigationBarColor(navy);
        android.content.res.Configuration cfg=getResources().getConfiguration();
        boolean split=cfg.screenWidthDp>cfg.screenHeightDp;
        boolean small=cfg.screenHeightDp<700||cfg.fontScale>1.2f;
        body.setPadding(dp(10),0,dp(10),dp(8));
        body.setOrientation(split?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        LinearLayout controls=split?column():body;
        controls.setGravity(Gravity.CENTER_VERTICAL);
        if(split){
            controls.setPadding(dp(10),0,dp(16),0);
            body.addView(controls,new LinearLayout.LayoutParams(0,-1,1));
        }
        LinearLayout bar=row();
        bar.setGravity(Gravity.CENTER);
        bar.addView(accessControl(R.drawable.ui_back,"Назад",previous),new LinearLayout.LayoutParams(dp(46),dp(48)));
        LinearLayout dots=row();
        dots.setGravity(Gravity.CENTER);
        dots.setContentDescription("Видео "+(step+1)+" из "+count);
        for(int i=0;i<count;i++){
            if(i>0){
                View divider=new View(this);
                divider.setBackgroundColor(i<=step?mint:0xff557092);
                dots.addView(divider,new LinearLayout.LayoutParams(0,dp(2),1));
            }
            View dot=new View(this);
            int diameter=dp(i==step?16:10);
            dot.setBackground(shape(i==step?orange:i<step?mint:0xff6584a7,10));
            dots.addView(dot,new LinearLayout.LayoutParams(diameter,diameter));
        }
        dots.setPadding(dp(12),0,dp(12),0);
        bar.addView(dots,new LinearLayout.LayoutParams(0,-2,1));
        bar.addView(accessControl(R.drawable.ui_dismiss_photo,"Закрыть урок",exit),new LinearLayout.LayoutParams(dp(46),dp(48)));
        add(controls,bar,0);
        LinearLayout prompt=row();
        prompt.setGravity(Gravity.CENTER_VERTICAL);
        int pose=new int[]{0,4,6,10,5,1,15}[step];
        ImageView fox=new ImageView(this);
        if(bannerArt[pose]==null)bannerArt[pose]=artRegion("riko.webp",4,4,pose);
        fox.setImageBitmap(bannerArt[pose]);
        int size=dp(small?47:63);
        prompt.addView(fox,new LinearLayout.LayoutParams(size,size));
        LinearLayout label=column();
        label.setPadding(dp(8),dp(3),dp(6),dp(4));
        add(label,text("Рико  ·  Видео "+(step+1)+" из "+count,13,mint,true),0);
        TextView caption=text((role==Role.COACH?COACH_LESSON:ATHLETE_LESSON)[step],small?15:17,Color.WHITE,true);
        add(label,caption,2);
        prompt.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        add(controls,prompt,0);
        android.widget.FrameLayout stage=new android.widget.FrameLayout(this){
            @Override protected void onMeasure(int w,int h){
                if(MeasureSpec.getMode(h)==MeasureSpec.UNSPECIFIED)
                    h=MeasureSpec.makeMeasureSpec(dp(200),MeasureSpec.EXACTLY);
                super.onMeasure(w,h);
            }
        };
        LinearLayout.LayoutParams stageSize=split?new LinearLayout.LayoutParams(dp((int)(cfg.screenHeightDp*.55f)),-1):
            new LinearLayout.LayoutParams(-1,-2,1);
        stageSize.setMargins(0,dp(7),0,dp(7));
        body.addView(stage,stageSize);
        TextView loading=text("Загрузка видео…",15,Color.WHITE,true);
        loading.setGravity(Gravity.CENTER);
        stage.addView(loading,new android.widget.FrameLayout.LayoutParams(-1,-1));
        android.widget.ProgressBar time=new android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        time.setProgressTintList(ColorStateList.valueOf(mint));
        time.setProgressBackgroundTintList(ColorStateList.valueOf(0x405ea3d8));
        time.setMax(100);
        controls.addView(time,new LinearLayout.LayoutParams(-1,dp(10)));
        LinearLayout actions=row();
        Button replay=button("Пауза",false,()->{
            if(loading.getVisibility()==View.VISIBLE)guideStep(step,exit);
            else if(lessonPlayer!=null)lessonPlayer.toggle();
        });
        replay.setEnabled(false);
        replay.setBackground(shape(0xff22466f,15));
        replay.setTextColor(Color.WHITE);
        replay.setPadding(dp(4),dp(8),dp(4),dp(8));
        actions.addView(replay,new LinearLayout.LayoutParams(0,-1,1));
        Button next=accessPrimary(button(last?"Завершить":"Далее",true,()->{
            if(last){
                getPreferences(MODE_PRIVATE).edit().putInt(key,count).apply();
                goBack(exit);
            }else guideStep(step+1,exit);
        }));
        next.setVisibility(View.INVISIBLE);
        next.setEnabled(false);
        next.setMinHeight(dp(50));
        next.setPadding(dp(4),dp(9),dp(4),dp(9));
        LinearLayout.LayoutParams nextSize=new LinearLayout.LayoutParams(0,-2,1.3f);
        nextSize.leftMargin=dp(9);
        android.widget.FrameLayout slot=new android.widget.FrameLayout(this);
        TextView counter=text("",15,0xffd3e9ff,true);
        counter.setGravity(Gravity.CENTER);
        counter.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        slot.addView(counter,new android.widget.FrameLayout.LayoutParams(-1,-1));
        slot.addView(next,new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
        actions.addView(slot,nextSize);
        add(controls,actions,6);
        TextView notice=text("Учебное видео. Данные не отправляются.",12,0xffccddf4,false);
        notice.setGravity(Gravity.CENTER);
        add(controls,notice,6);

        int resource=getResources().getIdentifier("riko_step_"+(step+1),"raw",getPackageName());
        lessonPlayer=new LessonPlayer(this,resource,new LessonPlayer.Listener(){
            @Override public void state(String control,boolean finished,boolean failed){
                loading.setVisibility(failed?View.VISIBLE:View.GONE);
                if(failed)loading.setText("Видео не открылось. Повторите или прочитайте подсказку Рико.");
                replay.setText(control);
                replay.setEnabled(true);
                if((finished||failed)&&!next.isEnabled()){
                    counter.setVisibility(View.GONE);
                    next.setEnabled(true);
                    next.setVisibility(View.VISIBLE);
                    UiMotion.enter(next,0,dp(6),180);
                    next.announceForAccessibility(next.getText());
                }
            }
            private int shown=-1;
            @Override public void progress(int elapsed,int duration){
                time.setProgress(100*elapsed/duration);
                int seconds=elapsed/1000;
                if(seconds!=shown&&counter.getVisibility()==View.VISIBLE){
                    shown=seconds;
                    counter.setText(String.format(java.util.Locale.ROOT,"0:%02d  /  0:%02d",seconds,(duration+999)/1000));
                }
            }
        });
        lessonPlayer.setOutlineProvider(new android.view.ViewOutlineProvider(){
            @Override public void getOutline(View v,android.graphics.Outline o){
                o.setRoundRect(0,0,v.getWidth(),v.getHeight(),dp(14));
            }
        });
        lessonPlayer.setClipToOutline(true);
        stage.addView(lessonPlayer,new android.widget.FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        caption.announceForAccessibility(caption.getText());
    }

    private void findTrainerFromHome(){
        catalogOrigin=currentDestination(this::home);
        showAllTrainers=true;
        favoritesOnly=false;
        catalog(0,true,0);
    }

    private static String trainerWords(String value) {
        return value.toLowerCase(RUSSIAN).replace('ё','е').trim();
    }

    private java.util.List<JSONObject> searchDirectory(String query) {
        String[] parts=trainerWords(query).replaceFirst("^(метро\\s+|м[.]\\s*)","").split("[\\s,./–—-]+");
        java.util.List<JSONObject> found=new java.util.ArrayList<>();
        JSONArray people=directoryCoaches();
        for(int i=0;i<people.length();i++){
            JSONObject person=people.optJSONObject(i);
            if(person==null)continue;
            String words=trainerWords(value(person,"sport")+" "+value(person,"name")+" "+value(person,"specialty")
                +" "+value(person,"place")+" "+stopNames(savedMetro(person,"place")));
            boolean include=true;
            for(String part:parts)if(!words.contains(part)){include=false;break;}
            if(include)found.add(person);
        }
        return found;
    }

    private EditText trainerQuery(LinearLayout panel,String initial) {
        EditText query=field(panel,"",initial,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        android.content.res.Configuration config=getResources().getConfiguration();
        query.setHint(config.screenWidthDp/config.fontScale<285?"Спорт, метро":"Спорт, метро или имя");
        query.setContentDescription("Вид спорта, станция метро или имя тренера");
        query.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(100)});
        query.setTextColor(0xff12284a);
        query.setHintTextColor(0xff526884);
        query.setBackground(shape(Color.WHITE,16));
        query.setCompoundDrawablesRelative(icon(R.drawable.ui_search,0xff235287),null,null,null);
        query.setCompoundDrawablePadding(dp(9));
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        return query;
    }

    private void updateTrainerSearch(EditText field,Runnable update){
        field.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable value){
                field.removeCallbacks(update);
                field.postDelayed(update,125);
            }
        });
    }

    private void trainerCta(Button action) {
        action.setTextSize(17);
        action.setTypeface(Typeface.DEFAULT_BOLD);
        action.setMinHeight(dp(58));
        action.setTextColor(0xff102447);
        action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30122449),shape(0xffff923f,16),null));
        action.setElevation(dp(2));
    }

    // Keep the title, illustration and primary action on a single surface.
    private LinearLayout homeLead(LinearLayout host,int pose,String tag,String title,String subtitle){
        boolean coach=role==Role.COACH;
        LinearLayout panel=column();
        final Bitmap valley=preference("mountainScene",true)?winterValley:null;
        GradientDrawable gradient=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            coach?new int[]{0xff053b40,0xf008554f,0x7b068a72}:new int[]{0xff102950,0xf0184176,0x66245691}){
            final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
            final android.graphics.RectF target=new android.graphics.RectF();
            @Override public void draw(android.graphics.Canvas canvas){
                android.graphics.Rect bounds=getBounds();
                if(valley!=null&&!bounds.isEmpty()){
                    float scale=Math.max((float)bounds.width()/valley.getWidth(),(float)bounds.height()/valley.getHeight());
                    float x=(bounds.width()-valley.getWidth()*scale)/2;
                    float y=(bounds.height()-valley.getHeight()*scale)*.50f;
                    target.set(x,y,bounds.width()-x,bounds.height()-y);
                    canvas.drawBitmap(valley,null,target,paint);
                }
                super.draw(canvas);
            }
        };
        gradient.setCornerRadius(dp(24));
        panel.setBackground(gradient);
        panel.setClipToOutline(true);
        panel.setPadding(dp(16),dp(10),dp(16),dp(16));
        LinearLayout header=row(),copy=column();
        header.setMinimumHeight(dp(94));
        copy.setPadding(0,dp(6),0,dp(9));
        TextView label=text(tag,13,coach?0xff90ffde:0xffffc583,true);
        if(!coach){
            Drawable pin=icon(R.drawable.ui_place_pin,label.getCurrentTextColor());
            pin.setBounds(0,0,dp(16),dp(16));
            label.setCompoundDrawablesRelative(pin,null,null,null);
            label.setCompoundDrawablePadding(dp(4));
        }
        label.setGravity(Gravity.CENTER_VERTICAL);
        add(copy,label,0);
        int width=getResources().getConfiguration().screenWidthDp;
        float scale=getResources().getConfiguration().fontScale;
        TextView heading=text(title,width<360?23:26,Color.WHITE,true);
        heading.setLetterSpacing(-.025f);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        add(copy,heading,4);
        if(!subtitle.isEmpty())add(copy,text(subtitle,14,0xffe4f7ff,false),4);
        header.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        if(width/scale>=310){
            ImageView fox=new ImageView(this);
            if(bannerArt[pose]==null)bannerArt[pose]=artRegion("riko.webp",4,4,pose);
            fox.setImageBitmap(bannerArt[pose]);
            fox.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int size=dp(width/scale<374?80:103);
            header.addView(fox,new LinearLayout.LayoutParams(size,size));
            UiMotion.enter(fox,dp(9),0,290);
        }
        add(panel,header,0);
        add(host,panel,0);
        return panel;
    }

    private void homeButton(LinearLayout parent,Button action){
        trainerCta(action);
        if(role==Role.COACH)action.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x30122449),shape(0xff78f3cd,16),null));
        add(parent,action,10);
    }

    private void trainerFinder(String initial) {
        catalogDuration=60;
        LinearLayout panel=homeLead(body,4,"Москва","Найти тренера","");
        EditText query=trainerQuery(panel,initial);
        Button open=button("Посмотреть тренеров",true,()->{
            String term=input(query);
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(),0);
            if(!term.isEmpty()&&searchDirectory(term).isEmpty())term="";
            quickTrainers(term,0);
        });
        homeButton(panel,open);
        if(homeCompactSearch!=null && homeTitle!=null){
            TextView compact=homeCompactSearch;
            TextView title=homeTitle;
            ScrollView viewport=scroll;
            Runnable updateCompact=()->{
                String term=input(query);
                compact.setText(term.isEmpty()?"Найти тренера":term);
                compact.setContentDescription(term.isEmpty()?"Поиск тренера":"Поиск тренера, запрос "+term);
            };
            updateTrainerSearch(query,updateCompact);
            updateCompact.run();
            compact.setOnClickListener(v->{
                gentleFeedback(v);
                viewport.smoothScrollTo(0,0);
                query.postDelayed(()->{
                    if(!query.isAttachedToWindow() || scroll!=viewport)return;
                    query.requestFocus();
                    query.setSelection(query.length());
                    getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(query,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                },300);
            });
            Runnable updateTransition=()->{
                if(!panel.isAttachedToWindow())return;
                int start=Math.max(dp(32),panel.getTop()+query.getBottom()-dp(105));
                float progress=Math.max(0f,Math.min(1f,(viewport.getScrollY()-start)/(float)dp(72)));
                if(!ValueAnimator.areAnimatorsEnabled())progress=progress>=.5f?1f:0f;
                compact.setVisibility(progress>0f?View.VISIBLE:View.INVISIBLE);
                compact.setAlpha(progress);
                compact.setScaleX(.92f+.08f*progress);
                compact.setScaleY(.92f+.08f*progress);
                compact.setTranslationY(dp(5)*(1f-progress));
                compact.setClickable(progress>=.85f);
                compact.setFocusable(progress>=.85f);
                compact.setImportantForAccessibility(progress>=.85f?View.IMPORTANT_FOR_ACCESSIBILITY_YES:View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                title.setAlpha(1f-progress);
                title.setImportantForAccessibility(progress>=.85f?View.IMPORTANT_FOR_ACCESSIBILITY_NO:View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            };
            viewport.setOnScrollChangeListener((v,x,y,oldX,oldY)->updateTransition.run());
            panel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateTransition.run());
            viewport.post(updateTransition);
        }
        query.setOnEditorActionListener((v,action,e)->{
            if(e!=null&&e.getAction()!=android.view.KeyEvent.ACTION_DOWN)return true;
            open.performClick();
            return true;
        });
        LinearLayout hits=column();
        hits.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(panel,hits,0);
        Runnable suggest=()->{
            if(query.getParent()!=panel)return;
            hits.removeAllViews();
            String term=input(query);
            java.util.List<JSONObject> found=term.isEmpty()?java.util.Collections.emptyList():searchDirectory(term);
            open.setText(!term.isEmpty()&&found.isEmpty()?"Все тренеры":"Посмотреть тренеров");
            if(term.isEmpty())return;
            add(hits,text(found.isEmpty()?"Никого не нашли. Измените запрос или посмотрите всех тренеров.":
                "Найдено тренеров · "+found.size(),14,Color.WHITE,true),12);
            for(int i=0;i<Math.min(3,found.size());i++){
                JSONObject coach=found.get(i);
                boolean example=winterPhoto(coachPhoto(coach));
                String price=coach.optBoolean("negotiable")?"По договорённости":sessionPrice(coach,selectedDuration())+" ₽ за "+selectedDuration()+" мин";
                LinearLayout match=column();
                match.setPadding(dp(12),dp(12),dp(12),dp(12));
                match.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(WHITE,14),null));
                add(match,text(value(coach,"name")+(example?" · Демо":""),16,INK,true),0);
                add(match,text(value(coach,"sport")+" · "+stopNames(savedMetro(coach,"place"))+" · "+price,14,MUTED,false),3);
                match.setOnClickListener(v->trainer(coach,currentDestination(this::home)));
                add(hits,match,8);
            }
        };
        updateTrainerSearch(query,()->{if(query.isAttachedToWindow())suggest.run();});
        if(!initial.isEmpty())suggest.run();
        currentRoute=()->{
            String term=input(query);
            LocalDate day=calendarSelection;
            return ()->{calendarSelection=day;homeWithQuery(term);};
        };
    }

    private void quickTrainers(String initial,int start){
        showAllTrainers=true;favoritesOnly=false;
        page("Тренеры Москвы",this::home);
        int[] index={start};
        LinearLayout panel=card(body);
        EditText query=trainerQuery(panel,initial);
        query.setBackground(surface(Color.WHITE,16));
        back=()->homeWithQuery(input(query));
        Button advanced=button("Все тренеры на карте и фильтры",false,this::findTrainerFromHome);
        add(panel,advanced,8);
        TextView count=text("",14,INK,true);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(panel,count,10);
        LinearLayout tiles=column();
        add(body,tiles,0);
        currentRoute=()->{
            String term=input(query);int n=index[0];
            return ()->quickTrainers(term,n);
        };
        Runnable draw=()->{
            java.util.List<JSONObject> found=searchDirectory(input(query));
            count.setText(found.isEmpty()?"Измените запрос или очистите поиск":"Найдено тренеров · "+found.size());
            showCatalogPage(tiles,index,found);
            if(found.isEmpty())add(tiles,button("Посмотреть всех",true,()->query.setText("")),12);
        };
        updateTrainerSearch(query,()->{
            if(!query.isAttachedToWindow())return;
            index[0]=0;
            draw.run();
        });
        query.setOnEditorActionListener((v,action,e)->{
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0);
            query.clearFocus();
            return true;
        });
        draw.run();
    }

    private void home(){
        homeWithQuery("");
    }

    private void homeWithQuery(String initialQuery) {
        editingPreferredSport=false;
        if(role==Role.ADMIN){users("",1);return;}
        page("Главная",null);
        nav(0);
        currentRoute=()->{
            LocalDate day=calendarSelection;
            return ()->{calendarSelection=day;home();};
        };
        if(role==Role.ATHLETE)trainerFinder(initialQuery);
        LinearLayout daily=column();
        add(body,daily,0);
        Runnable redraw=()->{
            daily.removeAllViews();
            int replies=0,waiting=0;
            Instant now=Instant.now();
            JSONArray items=list(state,"bookings");
            for(int i=0;i<items.length();i++){
                JSONObject item=items.optJSONObject(i);
                if(!"pending".equals(value(item,"status"))||!scheduleStart(item).isAfter(now))continue;
                if(needsBookingReply(item))replies++;
                else waiting++;
            }
            JSONObject next=nextTraining();
            if(role==Role.COACH)coachLead(daily,replies,next);
            boolean priority=replies>0||waiting>0||next!=null;
            if(!priority)homeShortcuts(daily);
            homeAgenda(daily,replies,waiting,next);
            if(priority)homeShortcuts(daily);
        };
        redraw.run();
        // Refresh only the changing section so typing and scroll position survive a calendar update.
        long[] minute={System.currentTimeMillis()/60000};
        calendarDateCheck=()->{
            long now=System.currentTimeMillis()/60000;
            if(now!=minute[0]){
                minute[0]=now;
                redraw.run();
                saveWidgetSchedule();
            }
        };
        guideInvite();
        add(body,text("В конце страницы потяните вверх ещё раз, чтобы открыть следующий раздел.",13,MUTED,false),12);
        final boolean[] loading={false};
        final long[] lastRefresh={0};
        refreshVisible=()->{
            if(!entryVerified || account==null || api==null || loading[0])return;
            long now=android.os.SystemClock.elapsedRealtime();
            if(lastRefresh[0]!=0 && now-lastRefresh[0]<30000)return;
            lastRefresh[0]=now;
            loading[0]=true;
            SvoyApi current=api;
            request(()->(JSONObject)current.json("/api/state",null),snapshot->{
                loading[0]=false;
                if(account!=null&&!hasRoleProfile(snapshot,role,account)){clearExpiredSession();return;}
                String before=homeSnapshot();
                state=snapshot;
                saveWidgetSchedule();
                if(!before.equals(homeSnapshot()))redraw.run();
            },error->loading[0]=false);
        };
        if(internetAvailable())refreshVisible.run();
        if(role==Role.COACH)promptApprovedCoachPhone();
    }

    private String homeSnapshot(){
        return list(state,"bookings").toString()+state.optJSONObject("review")+state.optJSONObject("ownCoach");
    }

    private void coachLead(LinearLayout parent,int replies,JSONObject next){
        String review=value(state.optJSONObject("review"),"status");
        LinearLayout lead;
        if(replies>0){
            lead=homeLead(parent,6,"Ждут вашего ответа",replies+" "+TempoWidget.plural(replies,"заявка","заявки","заявок"),"");
            homeButton(lead,button("Разобрать заявки",true,()->openTrainingSchedule(true)));
        }else if(next!=null){
            lead=homeLead(parent,10,"Ближайшая тренировка · МСК",homeTime(next),homeSession(next));
            homeButton(lead,button("Детали тренировки",true,()->booking(next,currentDestination(this::home))));
        }else if(state.optJSONObject("ownCoach")==null){
            lead=homeLead(parent,6,"Первый шаг","Анкета тренера","Укажите свой вид спорта и место занятий.");
            homeButton(lead,button("Создать анкету",true,()->basicProfile(false)));
        }else if("approved".equals(review)){
            String day=LocalDate.now(MOSCOW).format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN));
            lead=homeLead(parent,10,"Сегодня",day,"Нет запланированных занятий");
            homeButton(lead,button("Открыть календарь",true,this::homeCalendar));
        }else if("pending".equals(review)||"archived".equals(review)){
            boolean archived="archived".equals(review);
            lead=homeLead(parent,4,"Анкета тренера",reviewLabel(review),
                archived?"Для восстановления напишите в поддержку.":"После одобрения вас увидят в поиске.");
            homeButton(lead,button(archived?"Открыть настройки":"Моя анкета",true,archived?this::settings:this::profile));
        }else{
            boolean changes="changes".equals(review);
            lead=homeLead(parent,6,"Публикация в каталоге",changes?"Нужны правки":"Анкета тренера",
                changes?"Прочитайте комментарий в профиле.":"Заполните профиль, чтобы попасть в поиск.");
            homeButton(lead,button(changes?"Посмотреть замечания":"Заполнить анкету",true,changes?this::profile:this::editProfile));
        }
    }

    private String homeTime(JSONObject item){
        java.time.ZonedDateTime time=scheduleStart(item).atZone(MOSCOW);
        LocalDate today=LocalDate.now(MOSCOW);
        String day=time.toLocalDate().equals(today)?"Сегодня":time.toLocalDate().equals(today.plusDays(1))?
            "Завтра":time.format(DateTimeFormatter.ofPattern("d MMM",RUSSIAN));
        return day+" в "+time.format(DateTimeFormatter.ofPattern("HH:mm",RUSSIAN));
    }

    private String homeSession(JSONObject item){
        String person=role==Role.COACH?value(item,"athleteName"):value(bookingCoach(item),"name");
        if(role==Role.COACH&&person.isEmpty())person=value(item.optJSONObject("athlete"),"name");
        String sport=sessionSport(item);
        return (sport.isEmpty()?"":sport+" · ")+(person.isEmpty()?"":person+" · ")+Math.max(1,item.optInt("durationMinutes",60))+"\u00a0мин";
    }

    private void homeAgenda(LinearLayout host,int replies,int waiting,JSONObject next){
        LinearLayout panel=card(host);
        panel.setPadding(dp(16),dp(8),dp(16),dp(5));
        LocalDate today=LocalDate.now(MOSCOW);
        LinearLayout calendar=row();
        calendar.setMinimumHeight(dp(54));
        LinearLayout date=column();
        TextView title=text("Мои тренировки",19,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        add(date,title,0);
        boolean calendarInLead=role==Role.COACH && replies==0 && next==null && coachReviewApproved();
        if(!calendarInLead){
            String day=today.format(DateTimeFormatter.ofPattern("EEEE, d MMMM",RUSSIAN));
            add(date,text(day.substring(0,1).toUpperCase(RUSSIAN)+day.substring(1),13,MUTED,false),2);
        }
        calendar.addView(date,new LinearLayout.LayoutParams(0,-2,1));
        if(!calendarInLead){
            TextView link=text("Календарь",14,accentText(),true);
            link.setGravity(Gravity.CENTER);
            link.setPadding(dp(12),dp(9),dp(12),dp(9));
            link.setBackground(shape(PALE,18));
            if(getResources().getConfiguration().screenWidthDp/getResources().getConfiguration().fontScale<320){
                link.setText("");
                link.setCompoundDrawablesRelative(icon(R.drawable.ui_calendar_days,accentText()),null,null,null);
            }
            calendar.addView(link);
            calendar.setContentDescription("Открыть календарь, "+today.format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN)));
            calendar.setFocusable(true);
            calendar.setOnClickListener(v->{gentleFeedback(v);homeCalendar();});
        }
        add(panel,calendar,0);
        if(next!=null && (role==Role.ATHLETE||replies>0)){
            LinearLayout session=row();
            session.setPadding(dp(12),dp(12),dp(12),dp(12));
            session.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(
                dark?0xff23425e:role==Role.COACH?0xffdff8ef:0xffe6f1ff,16),null));
            ImageView badge=sportPicture(sessionSport(next),dark?0xffa7dcff:0xff205282);
            session.addView(badge,new LinearLayout.LayoutParams(dp(30),dp(30)));
            LinearLayout info=column();
            info.setPadding(dp(12),0,dp(6),0);
            add(info,text(homeTime(next)+"\u00a0МСК",16,INK,true),0);
            add(info,text(homeSession(next),14,MUTED,false),3);
            String place=value(bookingCoach(next),"place");
            if(!place.isEmpty())add(info,text(place,14,MUTED,false),2);
            session.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            ImageView arrow=new ImageView(this);
            arrow.setImageDrawable(icon(R.drawable.ui_back,INK));
            arrow.setRotation(180);
            session.addView(arrow,new LinearLayout.LayoutParams(dp(18),dp(18)));
            session.setFocusable(true);
            session.setOnClickListener(v->{gentleFeedback(v);booking(next,currentDestination(this::home));});
            add(panel,session,6);
        }
        Runnable requests=()->openTrainingSchedule(true,currentDestination(this::home));
        if(replies>0 && role==Role.ATHLETE)settingsRow(panel,R.drawable.ui_clipboard_list,"Предложения тренеров",
            "Ждут вашего ответа · "+replies,requests);
        settingsRow(panel,R.drawable.ui_clock,"Расписание",next==null&&!calendarInLead?"Пока нет предстоящих занятий":"Все занятия и история",
            ()->openTrainingSchedule(false,currentDestination(this::home)));
        if(replies==0 || (role==Role.COACH && waiting>0))settingsRow(panel,R.drawable.ui_clipboard_list,"Заявки на тренировку",
            waiting>0?"Ждут подтверждения · "+waiting:"Нет заявок в ожидании",requests);
    }

    private void homeShortcuts(LinearLayout host){
        boolean coach=role==Role.COACH;
        String[] labels=coach?new String[]{"Анкета","Результаты","На карте"}:new String[]{"По району","На карте","Избранное"};
        int[] icons=coach?new int[]{R.drawable.ui_profile,R.drawable.ui_activity,R.drawable.ui_place_pin}:
            new int[]{R.drawable.ui_search,R.drawable.ui_place_pin,R.drawable.ui_heart_outline};
        Runnable[] actions=coach?new Runnable[]{this::profile,this::activityStatisticsPage,this::homeTrainerMap}:
            new Runnable[]{()->{
                sportOrigin=currentDestination(this::home);
                chosenSport=preferredSport();
                pickSport();
            },this::homeTrainerMap,()->{
                catalogOrigin=currentDestination(this::home);
                favoritesOnly=true;showAllTrainers=true;catalog();
            }};
        int[] tint={0xff235da2,0xff067259,coach?0xff694abc:0xffb53652};
        int[] fill={0xffddecff,0xffd3f7ec,coach?0xffeae3ff:0xffffe1e9};
        boolean stack=getResources().getConfiguration().screenWidthDp/getResources().getConfiguration().fontScale<300;
        LinearLayout group=stack?card(host):row();
        if(!stack)add(host,group,12);
        for(int i=0;i<3;i++){
            if(stack){settingsRow(group,icons[i],labels[i],"",actions[i]);continue;}
            LinearLayout tile=column();
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(2),dp(12),dp(2),dp(11));
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(WHITE,19),null));
            ImageView symbol=new ImageView(this);
            symbol.setImageDrawable(icon(icons[i],tint[i]));
            symbol.setScaleType(ImageView.ScaleType.CENTER);
            symbol.setBackground(shape(fill[i],14));
            tile.addView(symbol,new LinearLayout.LayoutParams(dp(38),dp(38)));
            TextView label=text(labels[i],14,INK,true);
            label.setGravity(Gravity.CENTER);
            add(tile,label,6);
            Runnable open=actions[i];
            tile.setFocusable(true);
            tile.setContentDescription(icons[i]==R.drawable.ui_place_pin?"Тренеры на карте 2ГИС":labels[i]);
            tile.setOnClickListener(v->{gentleFeedback(v);open.run();});
            LinearLayout.LayoutParams cell=new LinearLayout.LayoutParams(0,-1,1);
            if(i>0)cell.setMarginStart(dp(9));
            group.addView(tile,cell);
        }
    }

    private void homeCalendar(){
        page("Расписание",this::home);
        currentRoute=()->this::homeCalendar;
        trainingCalendar();
        add(body,button("Все записи списком",false,()->openTrainingSchedule(false,this::homeCalendar)),12);
    }

    private Button cityMapButton(Runnable back){
        Button open=button("Карта Москвы · 2ГИС",false,()->cityMap(back));
        open.setCompoundDrawablesRelative(icon(R.drawable.ui_place_pin,accentText()),null,null,null);
        open.setCompoundDrawablePadding(dp(6));
        return open;
    }

    private void cityMap(Runnable back){
        page("Москва · 2ГИС",back);
        currentRoute=()->()->cityMap(back);
        scroll.setVisibility(View.GONE);
        TextView hint=text("Нажмите на карту, чтобы выбрать место",14,MUTED,false);
        add(footer,hint,0);
        String[] url={"https://2gis.ru/moscow"};
        Button open=button("Открыть в 2ГИС",false,()->openExternalMap(url[0]));
        add(footer,open,6);
        CoachMapView map=new CoachMapView(this,new JSONArray(),dark,ignored->{},()->{},
            ()->hint.setText("Нет связи с картой. Попробуйте открыть 2ГИС отдельно."),
            obj("point",new JSONArray(java.util.Arrays.asList(37.6176,55.7558)),"selected",false),uri->{
                java.util.List<String> parts=uri.getPathSegments();
                if(parts.size()!=2)return;
                try {
                    double lat=Double.parseDouble(parts.get(0)),lon=Double.parseDouble(parts.get(1));
                    if(!(Math.abs(lat)<=90&&Math.abs(lon)<=180))return;
                    url[0]=twoGisPoint(lat,lon);
                    hint.setText(String.format(java.util.Locale.US,"Точка на карте · %.5f, %.5f",lat,lon));
                    open.setText("Открыть точку в 2ГИС");
                } catch(NumberFormatException ignored){}
            });
        map.setTag("interactive-coach-map");
        root.addView(map,root.indexOfChild(scroll),new LinearLayout.LayoutParams(-1,0,1));
    }

    // Examples are display-only. Never add them to the account snapshot or booking lists.
    private JSONObject winterDirectory;
    private JSONArray directoryCoaches(){
        JSONArray published=list(state,"coaches");
        if(winterDirectory==null){
            try(InputStream input=getAssets().open("winter/profiles.json");
                java.util.Scanner reader=new java.util.Scanner(input,"UTF-8").useDelimiter("\\A")){
                winterDirectory=new JSONObject(reader.next());
            }catch(Exception e){
                android.util.Log.w("SvoyTemp","Could not load sample coaches",e);
                return published;
            }
        }
        if(!java.time.Instant.now().isBefore(java.time.Instant.parse(value(winterDirectory,"until"))))return published;
        JSONArray result=new JSONArray();
        for(int i=0;i<published.length();i++)result.put(published.opt(i));
        JSONArray examples=list(winterDirectory,"profiles");
        for(int i=0;i<examples.length();i++)result.put(examples.opt(i));
        return result;
    }

    private static boolean winterPhoto(String path){
        return path!=null && path.matches("/map/winter/face-[0-9]+[.]webp");
    }

    private void homeTrainerMap(){
        page("Тренеры на карте 2ГИС",this::home);
        currentRoute=()->this::homeTrainerMap;
        int index=root.indexOfChild(scroll);
        scroll.setVisibility(View.GONE);
        LinearLayout panel=column();
        root.addView(panel,index,new LinearLayout.LayoutParams(-1,0,1));
        renderCoachMap(panel,directoryCoaches(),true,this::homeTrainerMap);
    }

    private void sectionHeading(LinearLayout panel,String title,int glyph) {
        TextView label=text(title,19,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(label,true);
        label.setCompoundDrawablesRelative(icon(glyph,accentText()),null,null,null);
        label.setCompoundDrawablePadding(dp(9));
        add(panel,label,0);
    }

    private void coachReport() {
        LinearLayout panel=card(body);
        panel.setPadding(dp(10),dp(12),dp(10),dp(12));
        sectionHeading(panel,"Календарь занятий",R.drawable.ui_calendar_days);
        JSONObject stats=state.optJSONObject("coachStats");
        JSONArray data=list(stats,"yearDays");
        if(data.length()==0)data=list(stats,"reportDays");
        if(data.length()==0)data=list(stats,"days");
        if(data.length()==0){
            add(panel,text("Статистика пока недоступна",15,MUTED,false),12);
            return;
        }
        java.util.TreeMap<LocalDate,JSONObject> records=new java.util.TreeMap<>();
        for(int i=0;i<data.length();i++){
            JSONObject day=data.optJSONObject(i);
            if(day!=null)records.put(LocalDate.parse(value(day,"day")),day);
        }
        if(records.isEmpty())return;
        LinearLayout periodSummary=settingsGroup("За выбранный период");
        LinearLayout yearSummary=records.size()>31?settingsGroup("За последние 12 месяцев"):null;
        LinearLayout audience=stats.has("monthViewers")?settingsGroup("Уникальные посетители"):null;
        if(audience!=null){
            statisticRow(audience,"За 30 дней",stats.optInt("monthViewers"));
            statisticRow(audience,"За всё время",stats.optInt("lifetimeViewers"));
        }
        String discipline=value(state.optJSONObject("ownCoach"),"sport");
        class Report {
            boolean month=true;
            LocalDate selected=records.lastKey();
            void draw(){
                panel.removeViews(1,panel.getChildCount()-1);
                LinearLayout tabs=row();
                tabs.setBackground(shape(PALE,12));
                tabs.setPadding(dp(4),dp(4),dp(4),dp(4));
                for(boolean mode:new boolean[]{false,true}){
                    Button tab=button(mode?"Месяц":"Неделя",mode==month,()->{if(month!=mode){month=mode;draw();slideSection(panel,mode?1:-1);}});
                    tab.setSelected(mode==month);
                    tab.setPadding(dp(3),0,dp(3),0);
                    tabs.addView(tab,new LinearLayout.LayoutParams(0,-2,1));
                }
                add(panel,tabs,14);
                LocalDate first=month?selected.withDayOfMonth(1):selected.minusDays(selected.getDayOfWeek().getValue()-1);
                LocalDate last=month?first.plusMonths(1).minusDays(1):first.plusDays(6);
                LinearLayout nav=row();
                nav.setGravity(Gravity.CENTER_VERTICAL);
                String label=month?first.format(DateTimeFormatter.ofPattern("LLLL yyyy",RUSSIAN)):
                    first.format(DateTimeFormatter.ofPattern("d MMM",RUSSIAN))+" – "+last.format(DateTimeFormatter.ofPattern("d MMM",RUSSIAN));
                for(int dir:new int[]{-1,1}){
                    if(dir==1){
                        TextView period=text(Character.toUpperCase(label.charAt(0))+label.substring(1),17,INK,true);
                        period.setGravity(Gravity.CENTER);
                        nav.addView(period,new LinearLayout.LayoutParams(0,-2,1));
                    }
                    Button arrow=button(dir<0?"‹":"›",false,()->{
                        LocalDate target=month?selected.plusMonths(dir):selected.plusWeeks(dir);
                        selected=target.isAfter(records.lastKey())?records.lastKey():target.isBefore(records.firstKey())?records.firstKey():target;
                        draw();
                        slideSection(panel,dir);
                    });
                    arrow.setContentDescription(dir<0?"Предыдущий период":"Следующий период");
                    arrow.setPadding(0,0,0,0);arrow.setTextSize(24);
                    arrow.setEnabled(dir<0?first.isAfter(records.firstKey()):last.isBefore(records.lastKey()));
                    if(!arrow.isEnabled())arrow.setAlpha(.32f);
                    nav.addView(arrow,new LinearLayout.LayoutParams(dp(44),dp(44)));
                }
                add(panel,nav,12);
                LinearLayout names=row();
                for(String day:new String[]{"Пн","Вт","Ср","Чт","Пт","Сб","Вс"}){
                    TextView name=text(day,13,MUTED,true);name.setGravity(Gravity.CENTER);
                    names.addView(name,new LinearLayout.LayoutParams(0,-2,1));
                }
                add(panel,names,14);
                int total=0,hits=0,daysWithTraining=0;
                int periodDays=month?first.lengthOfMonth():7;
                LinearLayout lastWeek=null;
                for (JSONObject record:records.subMap(first,true,last,true).values()) {
                    if (record.optInt("trainings")>0) daysWithTraining++;
                }
                TextView dayCount=text("Дней с занятиями · "+daysWithTraining+" из "+periodDays,14,accentText(),true);
                dayCount.setContentDescription(daysWithTraining+" из "+periodDays+" дней с занятиями");
                dayCount.setGravity(Gravity.CENTER);
                dayCount.setMinHeight(dp(34));
                dayCount.setPadding(dp(6),dp(4),dp(6),dp(4));
                dayCount.setBackground(shape(PALE,10));
                for(LocalDate monday=first.minusDays(first.getDayOfWeek().getValue()-1);!monday.isAfter(last);monday=monday.plusWeeks(1)){
                    LinearLayout line=row();
                    for(int i=0;i<7;i++){
                        LocalDate date=monday.plusDays(i);
                        JSONObject rec=records.get(date);
                        boolean inside=!date.isBefore(first)&&!date.isAfter(last);
                        int n=rec==null?0:rec.optInt("trainings");
                        if(inside&&rec!=null){total+=n;hits+=rec.optInt("views");}
                        TextView cell=new TextView(CoachActivity.this){
                            @Override protected void onMeasure(int w,int h){
                                super.onMeasure(w,MeasureSpec.makeMeasureSpec(Math.max(MeasureSpec.getSize(w),dp(42)),MeasureSpec.EXACTLY));
                            }
                        };
                        cell.setGravity(Gravity.CENTER);
                        cell.setIncludeFontPadding(false);
                        cell.setTextSize(15);cell.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        cell.setText(String.valueOf(date.getDayOfMonth()));
                        cell.setTextColor(n>=3?0xffffffff:n>0?0xff103d2b:INK);
                        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
                        bg.setCornerRadius(dp(10));
                        bg.setColor(n==0?PALE:n==1?0xffb8eed0:n==2?0xff6fd69c:n==3?0xff218553:0xff105237);
                        if(date.equals(selected))bg.setStroke(dp(2),n>=3?0xff8affb3:accentText());
                        if(n>0&&inside&&!discipline.isEmpty()){
                            Drawable sport=icon(SportIcon.forName(discipline),cell.getCurrentTextColor());
                            sport.setBounds(0,0,dp(20),dp(20));
                            cell.setCompoundDrawables(null,null,null,sport);
                            cell.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,13);
                        }
                        cell.setBackground(bg);
                        if(!inside)cell.setVisibility(View.INVISIBLE);
                        else if(rec==null)cell.setAlpha(.32f);
                        else{
                            cell.setContentDescription(date+" · занятий "+n+" · просмотров "+rec.optInt("views"));
                            cell.setSelected(date.equals(selected));
                            pressMotion(cell,.94f);
                            cell.setOnClickListener(v->{
                                if(date.equals(selected))return;
                                gentleFeedback(v);
                                selected=date;
                                draw();
                            });
                        }
                        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
                        lp.setMargins(dp(2),0,dp(2),0);line.addView(cell,lp);
                    }
                    add(panel,line,6);
                    lastWeek=line;
                }
                if (dayCount.getParent()==null && lastWeek!=null) {
                    LinearLayout footer=row();
                    footer.setGravity(Gravity.END);
                    footer.addView(dayCount,new LinearLayout.LayoutParams(-2,-2));
                    add(panel,footer,6);
                }
                periodSummary.removeAllViews();
                statisticRow(periodSummary,"Занятия",total);
                statisticRow(periodSummary,"Просмотры анкеты",hits);

                JSONObject day=records.get(selected);
                LinearLayout daySummary=column();
                daySummary.setBackground(shape(PALE,12));
                daySummary.setPadding(dp(12),dp(8),dp(12),dp(4));
                TextView date=text(selected.format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN)),15,accentText(),true);
                androidx.core.view.ViewCompat.setAccessibilityHeading(date,true);
                add(daySummary,date,8);
                statisticRow(daySummary,"Занятия",day==null?0:day.optInt("trainings"));
                statisticRow(daySummary,"Просмотры анкеты",day==null?0:day.optInt("views"));
                add(panel,daySummary,12);
                if(panel.isLaidOut())revealElement(daySummary,5,220);
                if(yearSummary!=null && yearSummary.getChildCount()==0){
                    int yearTrainings=0,yearViews=0,activeDays=0;
                    LocalDate yearStart=records.lastKey().minusDays(364);
                    for(JSONObject item:records.tailMap(yearStart,true).values()){
                        int count=item.optInt("trainings");
                        yearTrainings+=count;
                        yearViews+=item.optInt("views");
                        if(count>0)activeDays++;
                    }
                    statisticRow(yearSummary,"Тренировки",yearTrainings);
                    statisticRow(yearSummary,"Просмотры анкеты",yearViews);
                    statisticRow(yearSummary,"Дни с тренировками",activeDays);
                }
            }
        }
        new Report().draw();
    }

    private void statisticRow(LinearLayout group,String title,int value) {
        if (group.getChildCount()>0) {
            View divider=new View(this);
            divider.setBackgroundColor(BORDER);
            group.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        }
        LinearLayout line=row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(48));
        line.setPadding(0,dp(8),0,dp(8));
        line.addView(text(title,15,INK,false),new LinearLayout.LayoutParams(0,-2,1));
        TextView amount=text(String.valueOf(value),17,accentText(),true);
        amount.setPadding(dp(12),0,0,0);
        line.addView(amount,new LinearLayout.LayoutParams(-2,-2));
        add(group,line,0);
    }

    private JSONObject nextTraining(){
        Instant now=Instant.now();
        Instant earliest=null;
        JSONObject next=null;
        JSONArray items=list(state,"bookings");
        for (int index=0;index<items.length();index++) {
            JSONObject item=items.optJSONObject(index);
            if(!"confirmed".equals(value(item,"status"))) continue;
            JSONObject lesson=item.optJSONObject("lesson");
            if(lesson!=null&&lesson.optBoolean("finished"))continue;
            try {
                Instant time=Instant.parse(value(item,"time"));
                if (time.plusSeconds(60L*Math.max(1,item.optInt("durationMinutes",60))).isAfter(now) && (earliest==null || time.isBefore(earliest))) {
                    earliest=time;
                    next=item;
                }
            } catch (java.time.format.DateTimeParseException ignored) {
                // An invalid date cannot be shown as an upcoming training.
            }
        }
        return next;
    }

    private void coachHomeOverview(LinearLayout parent,int pending,boolean includeRequests){
        JSONObject next=nextTraining();
        Instant end=null;
        String time="Подтверждённых тренировок пока нет";
        String athlete="";
        if(next!=null){
            Instant starts=Instant.parse(value(next,"time"));
            end=starts.plusSeconds(60L*Math.max(1,next.optInt("durationMinutes",60)));
            DateTimeFormatter clock=DateTimeFormatter.ofPattern("HH:mm");
            String day=starts.atZone(MOSCOW).format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN));
            String endDay=starts.atZone(MOSCOW).toLocalDate().equals(end.atZone(MOSCOW).toLocalDate())
                ?"":end.atZone(MOSCOW).format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN))+" ";
            time=day+" · "+starts.atZone(MOSCOW).format(clock)+"–"+endDay+end.atZone(MOSCOW).format(clock)+" МСК";
            athlete=value(next,"athleteName");
            if(athlete.isEmpty())athlete=value(next.optJSONObject("athlete"),"name");
        }
        saveWidgetSchedule();

        LinearLayout panel=card(parent);
        if(pending>0)settingsRow(panel,R.drawable.ui_clipboard_list,"Новые записи · "+pending,"Ждут вашего ответа",()->openTrainingSchedule(true));
        sectionHeading(panel,"Ближайшая тренировка",R.drawable.ui_calendar_days);
        add(panel,text(time,17,INK,true),8);
        if(!athlete.isEmpty())add(panel,text(athlete,15,MUTED,false),5);
        add(panel,button(next==null?"Открыть расписание":"Детали тренировки",true,()->{
            if(next==null)openTrainingSchedule(false);
            else booking(next,currentDestination(this::home));
        }),12);
        if(includeRequests&&pending==0)settingsRow(panel,R.drawable.ui_clipboard_list,"Новые записи","Нет заявок без ответа",()->openTrainingSchedule(true));
    }

    private String preferredSportKey() {
        return "preferredSport:" + value(state.optJSONObject("user"), "id");
    }

    private String preferredSport() {
        return getPreferences(MODE_PRIVATE).getString(preferredSportKey(), "");
    }

    private void savePreferredSport() {
        getPreferences(MODE_PRIVATE).edit().putString(preferredSportKey(), chosenSport).apply();
    }

    private void showPreferredSport() {
        String sport = preferredSport();
        LinearLayout panel = card(body);
        add(panel, text("Мой спорт", 20, INK, true), 0);
        if (sport.isEmpty()) {
            add(panel, text("Выбери спорт, чтобы быстрее находить тренеров.", 15, MUTED, false), 7);
        } else {
            add(panel, text(sport, 18, accentText(), true), 7);
            add(panel, text(sportTip(sport), 15, MUTED, false), 5);
        }
        add(panel, button(sport.isEmpty() ? "Выбрать спорт" : "Изменить спорт", false, () -> {
            editingPreferredSport = true;
            chosenSport = sport;
            pickSport();
        }), 8);
    }

    private String sportTip(String sport) {
        switch (sport) {
            case "Бокс": return "На первом занятии попроси тренера показать стойку и перемещения. Уточни заранее, нужны ли свои бинты и перчатки.";
            case "Плавание": return "Перед занятием узнай длину дорожки и правила бассейна. Расскажи тренеру, каким стилем уже умеешь плавать.";
            case "Бег": return "На пробежке с тренером обсуди привычный темп и цель. Начать можно с маршрута, где легко чередовать бег и ходьбу.";
            case "Йога": return "На первом занятии уточни, нужен ли свой коврик, и расскажи тренеру, какие движения тебе пока неудобны.";
            default: return "Перед первой тренировкой расскажи тренеру о своём опыте и цели. Уточни место встречи и спроси, что взять с собой.";
        }
    }

    private void manageMoscowNews() {
        page("Новости Москвы", () -> users("",1));
        SvoyApi current = api;
        request(() -> (JSONObject) current.json("/api/news", null), feed -> {
            int revision = feed.optInt("revision");
            JSONArray items = list(feed,"items");
            add(body,button("Добавить публикацию",true,() -> editMoscowNews(null,-1,revision)),0);
            for (int i=0;i<items.length();i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                int index = i;
                addChatRow(body,value(item,"title"),value(item,"text"),"",false,
                    () -> editMoscowNews(item,index,revision));
            }
        });
    }

    private void editMoscowNews(JSONObject item,int index,int revision) {
        page(index < 0 ? "Новая публикация" : "Редактирование новости",this::manageMoscowNews);
        LinearLayout panel = card(body);
        EditText title = field(panel,"Заголовок",value(item,"title"),InputType.TYPE_CLASS_TEXT);
        EditText content = field(panel,"Текст",value(item,"text"),InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        content.setSingleLine(false);
        submit(panel,"Опубликовать",true,"/api/moderation/news",
            () -> obj("index",index,"revision",revision,"title",input(title),"text",input(content)),
            saved -> manageMoscowNews());
        if (index >= 0) add(panel,button("Удалить публикацию",false,() ->
            themedDialog().setMessage("Удалить публикацию?")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить",(dialog,which) -> {
                    SvoyApi current = api;
                    request(() -> current.json("/api/moderation/news",obj("index",index,"revision",revision,"delete",true)),
                        saved -> manageMoscowNews());
                }).show()),8);
    }

    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    private static final Locale RUSSIAN = Locale.forLanguageTag("ru");

    private void showBookingReplies(LinearLayout panel) {
        JSONArray items=list(state,"bookings");
        int pending=0;
        for (int index=0;index<items.length();index++) {
            if (needsBookingReply(items.optJSONObject(index))&&scheduleStart(items.optJSONObject(index)).isAfter(Instant.now())) pending++;
        }
        if(role==Role.COACH){
            coachHomeOverview(panel,pending,true);
            return;
        }
        if (pending>0) add(panel,button("Предложения ждут ответа · "+pending,true,
            ()->openTrainingSchedule(true)),10);
    }

    private void trainingCalendar() {
        LinearLayout replies=column();
        add(body,replies,0);
        showBookingReplies(replies);
        LinearLayout calendar=column();
        add(body,calendar,16);
        LinearLayout.LayoutParams span=(LinearLayout.LayoutParams)calendar.getLayoutParams();
        span.leftMargin=dp(4)-body.getPaddingLeft();
        span.rightMargin=dp(4)-body.getPaddingRight();
        body.setClipToPadding(false);
        LinearLayout schedule=card(body);
        LocalDate[] shown={LocalDate.now(MOSCOW)};
        LocalDate[] selected={returning&&calendarSelection!=null?calendarSelection:shown[0]};
        renderTrainingCalendar(calendar,schedule,shown[0],selected);
        calendarDateCheck=()->{
            LocalDate now=LocalDate.now(MOSCOW);
            if (!now.equals(shown[0])) {
                if (selected[0].equals(shown[0])) selected[0]=now;
                shown[0]=now;
                renderTrainingCalendar(calendar,schedule,now,selected);
            }
        };
        SvoyApi current=api;
        request(() -> (JSONObject)current.json("/api/state",null),snapshot -> {
            state=snapshot;
            saveWidgetSchedule();
            replies.removeAllViews();
            showBookingReplies(replies);
            shown[0]=LocalDate.now(MOSCOW);
            renderTrainingCalendar(calendar,schedule,shown[0],selected);
        },error -> {});
    }

    private void renderCoachMap(LinearLayout panel,JSONArray coaches,boolean full,Runnable previous) {
        panel.removeAllViews();
        if(!full)sectionHeading(panel,"Тренеры на карте",R.drawable.ui_search);
        JSONArray markers=new JSONArray();
        java.util.List<JSONObject> visibleCoaches=new java.util.ArrayList<>();
        JSONObject stations=athleteCatalog.optJSONObject("stations");
        for (int i=0;i<coaches.length();i++) {
            JSONObject coach=coaches.optJSONObject(i);
            if (coach==null || (!value(coach,"samplePhoto").isEmpty() && !winterPhoto(coachPhoto(coach)))) continue;
            JSONArray exact=coach.optJSONArray("trainingPoint");
            JSONArray point=exact!=null?exact:coach.optJSONArray("point");
            if (point==null && stations!=null) point=stations.optJSONArray(value(coach,"place"));
            if (point==null || point.length()!=2) continue;
            double lat=point.optDouble(0),lon=point.optDouble(1);
            if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat)>=85 || Math.abs(lon)>180) continue;
            String name=value(coach,"name");
            markers.put(obj("point",new JSONArray(java.util.Arrays.asList(lon,lat)),"name",name,
                "initials",initials(name),"demo",winterPhoto(coachPhoto(coach)),"exact",exact!=null));
            visibleCoaches.add(coach);
        }
        LinearLayout slot=column();
        if(full)panel.addView(slot,new LinearLayout.LayoutParams(-1,-1));
        else add(panel,slot,10);
        CoachMapView[] mapRef=new CoachMapView[1];
        Runnable fallback=()->{
            if (!slot.isAttachedToWindow() || slot.getChildCount()==0 || slot.getChildAt(0)!=mapRef[0]) return;
            slot.removeAllViews();
            LinearLayout overview=slot;
            if(full){
                ScrollView offline=pageScroll();
                overview=column();
                offline.addView(overview);
                slot.addView(offline,new LinearLayout.LayoutParams(-1,-1));
            }
            LinearLayout error=card(overview);
            add(error,text("Не удалось загрузить 2ГИС. Проверьте подключение к интернету.",15,MUTED,false),0);
            add(error,button("Повторить",true,()->renderCoachMap(panel,coaches,full,previous)),8);
            add(error,button("Открыть 2ГИС",false,()->openExternalMap("https://2gis.ru/moscow")),8);
            for(JSONObject coach:visibleCoaches)
                settingsRow(error,R.drawable.ui_place_pin,value(coach,"name"),value(coach,"place"),()->trainer(coach,previous));
        };
        CoachMapView map=new CoachMapView(this,markers,dark,selection->{
            java.util.List<JSONObject> group=new java.util.ArrayList<>();
            for (String index:selection.split(",")) {
                if (!index.matches("[0-9]{1,9}")) continue;
                int position=Integer.parseInt(index);
                if (position<visibleCoaches.size()) group.add(visibleCoaches.get(position));
            }
            if (group.size()==1) trainer(group.get(0),currentDestination(previous));
            else if (!group.isEmpty()) {
                String[] names=group.stream().map(item->value(item,"name")).toArray(String[]::new);
                themedDialog().setTitle("Тренеры на этой точке")
                    .setItems(names,(dialog,index)->trainer(group.get(index),currentDestination(previous))).show();
            }
        },()->{
            for (int i=0;i<visibleCoaches.size();i++) {
                int index=i;
                String photo=coachPhoto(visibleCoaches.get(i));
                if (!photo.isEmpty()) loadAvatar(photo,image->mapRef[0].setPortrait(index,image));
            }
        },fallback);
        mapRef[0]=map;
        map.setTag("interactive-coach-map");
        map.setBackground(shape(PAPER,12));
        map.setClipToOutline(true);
        slot.addView(map,new LinearLayout.LayoutParams(-1,full?0:dp(280),full?1:0));
        if(full && "Тренеры на карте 2ГИС".equals(visibleTitle) && visibleCoaches.stream().anyMatch(c->winterPhoto(coachPhoto(c)))){
            TextView note=text("В шапках — демо-тренеры. Нажмите на фото, чтобы открыть анкету.",13,MUTED,false);
            note.setBackgroundColor(PAPER);
            note.setPadding(dp(14),dp(8),dp(14),dp(8));
            add(slot,note,0);
        }
        if(markers.length()==0){
            TextView empty=text("Пока нет тренеров с отмеченным местом занятий",14,INK,false);
            empty.setBackgroundColor(PAPER);
            empty.setPadding(dp(14),dp(10),dp(14),dp(10));
            add(slot,empty,0);
        }
    }

    private String sessionSport(JSONObject booking){
        String sport=value(booking,"sport");
        if(sport.isEmpty())sport=value(booking.optJSONObject("coach"),"sport");
        if(sport.isEmpty())sport=value(bookingCoach(booking),"sport");
        if(sport.isEmpty()&&role==Role.COACH)sport=value(state.optJSONObject("ownCoach"),"sport");
        return sport;
    }

    private Drawable sportSymbol(String name,int tint){
        Drawable symbol=icon(SportIcon.forName(name),tint);
        symbol.setBounds(0,0,dp(30),dp(30));
        return symbol;
    }

    private ImageView sportPicture(String sport,int tint){
        ImageView image=new ImageView(this);
        image.setImageResource(SportIcon.forName(sport));
        image.setColorFilter(tint);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    private void renderTrainingCalendar(LinearLayout calendar,LinearLayout schedule,LocalDate today,LocalDate[] selected) {
        calendarSelection=selected[0];
        calendar.removeAllViews();
        schedule.removeAllViews();
        DateTimeFormatter dateLabel=DateTimeFormatter.ofPattern("d MMMM",RUSSIAN);
        LocalDate monday=selected[0].minusDays(selected[0].getDayOfWeek().getValue()-1L);
        LocalDate sunday=monday.plusDays(6);
        String month=selected[0].format(DateTimeFormatter.ofPattern("LLLL yyyy",RUSSIAN));
        if(monday.getMonth()!=sunday.getMonth()){
            month=monday.format(DateTimeFormatter.ofPattern("d MMM",RUSSIAN))+" – "+sunday.format(DateTimeFormatter.ofPattern("d MMM",RUSSIAN));
        }
        TextView calendarTitle=text(month.substring(0,1).toUpperCase(RUSSIAN)+month.substring(1),18,INK,true);
        calendarTitle.setCompoundDrawablesRelative(icon(R.drawable.ui_calendar_days,accentText()),null,null,null);
        calendarTitle.setCompoundDrawablePadding(dp(8));
        LinearLayout toolbar=row();
        toolbar.setPadding(dp(8),0,dp(8),0);
        toolbar.addView(calendarTitle,new LinearLayout.LayoutParams(0,-2,1));
        for(int direction:new int[]{-1,1}){
            android.widget.ImageButton shift=new android.widget.ImageButton(this);
            pressMotion(shift,.92f);
            shift.setImageDrawable(icon(R.drawable.ui_back,accentText()));
            if(direction>0)shift.setRotation(180);
            shift.setContentDescription(direction>0?"Следующая неделя":"Предыдущая неделя");
            shift.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(WHITE,16),null));
            shift.setOnClickListener(v->{
                gentleFeedback(v);
                selected[0]=selected[0].plusWeeks(direction);
                renderTrainingCalendar(calendar,schedule,today,selected);
                slideSection(calendar.getChildAt(1),direction);
                revealElement(schedule,6,220);
            });
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(dp(48),dp(48));
            slot.setMarginStart(dp(5));
            toolbar.addView(shift,slot);
        }
        add(calendar,toolbar,0);
        LocalDate start=monday;
        LocalDate end=start.plusDays(6);
        java.util.NavigableMap<LocalDate,java.util.List<JSONObject>> perDay=new java.util.TreeMap<>();
        JSONArray entries=list(state,"bookings");
        for (int i=0;i<entries.length();i++) {
            JSONObject item=entries.optJSONObject(i);
            String status=value(item,"status");
            if (!status.equals("confirmed") && !status.equals("pending")) continue;
            try {
                LocalDate date=Instant.parse(value(item,"time")).atZone(MOSCOW).toLocalDate();
                perDay.computeIfAbsent(date,key->new java.util.ArrayList<>()).add(item);
            } catch (java.time.format.DateTimeParseException ignored) {
                // Bookings without a valid date cannot be placed on the calendar.
            }
        }

        Instant now=Instant.now();
        for(java.util.List<JSONObject> list:perDay.values()){
            list.sort(java.util.Comparator.comparing(item->Instant.parse(value(item,"time"))));
        }
        LinearLayout days=new LinearLayout(this){
            float x,y;
            @Override public boolean onInterceptTouchEvent(android.view.MotionEvent e){
                if(e.getActionMasked()==0){x=e.getX();y=e.getY();}
                return e.getActionMasked()==2 && Math.abs(e.getX()-x)>Math.max(dp(12),Math.abs(e.getY()-y)*1.5f);
            }
            @Override public boolean onTouchEvent(android.view.MotionEvent e){
                if(e.getActionMasked()==1 && Math.abs(e.getX()-x)>dp(40) && Math.abs(e.getX()-x)>Math.abs(e.getY()-y)){
                    toolbar.getChildAt(e.getX()<x?2:1).performClick();
                }
                return true;
            }
        };
        days.setTag("horizontal-strip");
        DateTimeFormatter weekday=DateTimeFormatter.ofPattern("EEE",RUSSIAN);
        boolean hasSessions=false;
        for(int i=0;i<7;i++)if(perDay.containsKey(start.plusDays(i)))hasSessions=true;
        for (int i=0;i<7;i++) {
            LocalDate date=start.plusDays(i);
            java.util.List<JSONObject> sessions=perDay.get(date);
            boolean booked=sessions!=null;
            JSONObject featured=null;
            if(booked){
                for(JSONObject session:sessions){
                    if(!"confirmed".equals(value(session,"status")))continue;
                    featured=session;
                    if(Instant.parse(value(session,"time")).plusSeconds(60L*Math.max(1,session.optInt("durationMinutes",120))).isAfter(now))break;
                }
                if(featured==null)featured=sessions.get(0);
            }
            String sport=booked?sessionSport(featured):"";
            boolean isToday=date.equals(today);
            boolean active=date.equals(selected[0]);
            LinearLayout cell=column();
            cell.setGravity(Gravity.CENTER_HORIZONTAL|Gravity.TOP);
            int primary=active?accentText():INK;
            int secondary=active?primary:MUTED;
            TextView day=text(date.format(weekday).toUpperCase(RUSSIAN),11,secondary,true);
            TextView number=text(Integer.toString(date.getDayOfMonth()),18,primary,true);
            day.setGravity(Gravity.CENTER);
            number.setGravity(Gravity.CENTER);
            number.setMaxLines(1);
            number.setAutoSizeTextTypeUniformWithConfiguration(14,Math.max(18,Math.round(18*getResources().getConfiguration().fontScale)),1,android.util.TypedValue.COMPLEX_UNIT_DIP);
            add(cell,day,0);
            add(cell,number,0);
            if(hasSessions){
                ImageView picture=sportPicture(sport,active?primary:accentText());
                picture.setVisibility(booked?View.VISIBLE:View.INVISIBLE);
                picture.setAlpha(booked&&"pending".equals(value(featured,"status"))?.64f:1f);
                LinearLayout.LayoutParams art=new LinearLayout.LayoutParams(-1,dp(36));
                art.topMargin=dp(3);
                cell.addView(picture,art);
                if(booked&&sessions.size()>1){
                    TextView count=text("+"+(sessions.size()-1),11,active?primary:accentText(),true);
                    count.setGravity(Gravity.CENTER);
                    add(cell,count,0);
                }
            }
            GradientDrawable background=shape(active?PALE:WHITE,12);
            if(active)background.setStroke(dp(2),accentText());
            if(!active&&isToday)number.setTextColor(accentText());
            cell.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),background,null));
            cell.setSelected(active);
            cell.setFocusable(true);
            cell.setOnClickListener(view->{
                gentleFeedback(view);
                if(selected[0].equals(date))return;
                selected[0]=date;
                renderTrainingCalendar(calendar,schedule,today,selected);
                revealElement(schedule,5,210);
            });
            cell.setContentDescription(date.format(dateLabel)+(isToday?", сегодня":"")
                +(booked?", "+sport+", занятий: "+sessions.size():""));
            day.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            number.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-1,1);
            cell.setMinimumHeight(dp(62));
            cell.setPadding(0,dp(6),0,dp(6));
            if (i>0) size.setMarginStart(dp(2));
            days.addView(cell,size);
        }
        add(calendar,days,12);

        Button pickDay=button("Выбрать дату",false,()->showTrainingPicker(selected[0],false,(date,time)->{
            selected[0]=date;
            renderTrainingCalendar(calendar,schedule,today,selected);
        }));
        LinearLayout dateActions=column();
        dateActions.setPadding(dp(8),0,dp(8),0);
        add(calendar,dateActions,0);
        if(!selected[0].equals(today)){
            actionPair(dateActions,button("Сегодня",false,()->{
                selected[0]=today;
                renderTrainingCalendar(calendar,schedule,today,selected);
            }),pickDay,8);
        }else add(dateActions,pickDay,8);

        java.util.List<JSONObject> trainings=perDay.get(selected[0]);
        String heading=selected[0].equals(today)?"Тренировки сегодня":"Тренировки · "+selected[0].format(dateLabel);
        add(schedule,text(heading,17,INK,true),0);
        if (trainings==null) {
            add(schedule,text("На этот день занятий нет",15,MUTED,false),6);
            LocalDate following=perDay.higherKey(selected[0]);
            if(following!=null){
                DateTimeFormatter label=following.getYear()==selected[0].getYear()?dateLabel:DateTimeFormatter.ofPattern("d MMMM yyyy",RUSSIAN);
                add(schedule,button("К занятиям · "+following.format(label),false,()->{
                    selected[0]=following;
                    renderTrainingCalendar(calendar,schedule,today,selected);
                }),12);
            }
            return;
        }

        DateTimeFormatter clock=DateTimeFormatter.ofPattern("HH:mm",RUSSIAN).withZone(MOSCOW);
        for (JSONObject item:trainings) {
            JSONObject coach=bookingCoach(item);
            String name=role==Role.COACH?value(item,"athleteName"):value(coach,"name");
            if(role==Role.COACH&&name.isEmpty())name=value(item.optJSONObject("athlete"),"name");
            String sport=sessionSport(item);
            String status=bookingStatusLabel(item);
            LinearLayout entry=row();
            entry.setPadding(dp(8),dp(10),dp(8),dp(10));
            entry.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(PAPER,16),null));
            entry.addView(sportPicture(sport,accentText()),new LinearLayout.LayoutParams(dp(44),dp(44)));
            LinearLayout info=column();
            LinearLayout.LayoutParams infoSize=new LinearLayout.LayoutParams(0,-2,1);
            infoSize.setMarginStart(dp(10));
            entry.addView(info,infoSize);
            Instant startTime=Instant.parse(value(item,"time"));
            Instant finish=startTime.plusSeconds(60L*Math.max(1,item.optInt("durationMinutes",120)));
            String interval=clock.format(startTime)+"–"+clock.format(finish)+" МСК";
            add(info,text(interval,16,INK,true),0);
            add(info,text((sport.isEmpty()?"Тренировка":sport)+(name.isEmpty()?"":" · "+name),14,INK,false),3);
            add(info,text(status,13,MUTED,false),2);
            ImageView arrow=new ImageView(this);
            arrow.setImageDrawable(icon(R.drawable.ui_back,accentText()));
            arrow.setRotation(180);
            entry.addView(arrow,new LinearLayout.LayoutParams(dp(20),dp(20)));
            entry.setFocusable(true);
            entry.setOnClickListener(v->{gentleFeedback(v);booking(item);});
            add(schedule,entry,8);
        }
    }

    private void startTrainingRequests(){
        requestsOrigin=currentDestination(this::home);
        trainingRequests();
    }

    private void trainingRequests() {
        Runnable origin=requestsOrigin==null?this::home:requestsOrigin;
        page("Предложения тренеров",origin);
        currentRoute=()->()->{requestsOrigin=origin;trainingRequests();};
        if (role==Role.ATHLETE&&account!=null) nav(3);
        add(body,text("Загружаем запросы…",15,MUTED,false),0);
        updateState(()->{
            body.removeAllViews();
            JSONArray items=list(state,"trainingRequests");
            if (items.length()==0) {
                LinearLayout info=card(body);
                sectionHeading(info,"Как это работает",R.drawable.ui_search);
                add(info,text("Укажите вид спорта, удобное метро и бюджет. Тренеры увидят ваш запрос и смогут предложить занятие. Вы сами решаете, кому ответить.",15,MUTED,false),8);
            }
            java.util.Map<String,java.util.List<JSONObject>> byRequest=new java.util.HashMap<>();
            JSONArray bookings=list(state,"bookings");
            for(int i=0;i<bookings.length();i++){
                JSONObject offer=bookings.optJSONObject(i);
                String request=value(offer,"requestId");
                if(!request.isEmpty() && "pending".equals(value(offer,"status")))
                    byRequest.computeIfAbsent(request,key->new java.util.ArrayList<>()).add(offer);
            }
            for (int i=0;i<items.length();i++) {
                JSONObject item=items.optJSONObject(i);
                if (item==null) continue;
                LinearLayout tile=card(body);
                add(tile,text(value(item,"sport")+" · "+stopNames(savedMetro(item,"metro")),18,INK,true),0);
                detail(tile,"Описание",value(item,"description"));
                detail(tile,"Бюджет",value(item,"budget")+" ₽");
                java.util.List<JSONObject> offers=byRequest.get(value(item,"id"));
                if(offers!=null) scheduleSection(tile,"Предложения",offers,this::trainingRequests);
                else {
                    String status=value(item,"status");
                    add(tile,text("matched".equals(status)?"Тренер выбран":"closed".equals(status)
                        ?"Поиск завершён":"Пока нет предложений",14,MUTED,false),10);
                }
            }
            add(footer,button("Указать свои условия",true,this::newTrainingRequest),0);
        });
    }

    private void newTrainingRequest() {
        JSONArray stops=savedMetro(state.optJSONObject("user"),"preferredMetro");
        if(stops.length()==0&&!chosenStation.isEmpty())stops.put(obj("name",chosenStation,"line",""));
        renderTrainingRequest("",chosenSport,stops,"","");
    }

    private void renderTrainingRequest(String name,String sport,JSONArray initialStops,String amount,String notes) {
        page("Условия тренировки",this::trainingRequests);
        if (role==Role.ATHLETE&&account!=null) nav(3);
        LinearLayout form=card(body);
        add(form,text("Запрос увидят тренеры. Публикация не бронирует занятие.",15,MUTED,false),0);
        EditText title=field(form,"Что хотите найти",name,InputType.TYPE_CLASS_TEXT);
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        title.setHint("Например, персональная тренировка");
        JSONArray[] chosen={initialStops};
        EditText budget=field(form,"Бюджет, ₽",amount,InputType.TYPE_CLASS_NUMBER);
        EditText description=field(form,"Описание",notes,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        description.setFilters(new InputFilter[]{new InputFilter.LengthFilter(510)});
        Runnable origin=requestsOrigin;
        currentRoute=()->{
            String draftTitle=input(title), draftBudget=input(budget), draftNotes=input(description);
            return ()->{requestsOrigin=origin;renderTrainingRequest(draftTitle,sport,chosen[0],draftBudget,draftNotes);};
        };
        Button sportButton=button(sport.isEmpty()?"Выбрать спорт":"Спорт · "+sport,false,()->{
            String draftTitle=input(title), draftBudget=input(budget), draftNotes=input(description);
            Runnable restore=()->renderTrainingRequest(draftTitle,sport,chosen[0],draftBudget,draftNotes);
            page("Вид спорта",restore);
            sportPage(sport,picked->renderTrainingRequest(draftTitle,picked,chosen[0],draftBudget,draftNotes));
        });
        Button stationButton=button(stopButtonText(chosen[0]),false,()->{});
        stationButton.setOnClickListener(v->chooseStops(chosen[0],false,false,stops->{
            chosen[0]=stops;stationButton.setText(stopButtonText(stops));
        }));
        int position=form.indexOfChild(budget)-1;
        for(Button option:new Button[]{sportButton,stationButton}){
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,-2);
            size.topMargin=dp(8);
            form.addView(option,position++,size);
        }
        submit(footer,"Опубликовать для тренеров",true,"/api/training-requests",()->{
            if(input(title).isEmpty()){message("Напишите, что хотите найти.");return null;}
            if(sport.isEmpty()){message("Выберите вид спорта.");return null;}
            if(chosen[0].length()==0){message("Выберите станцию метро.");return null;}
            try {
                int rubles=Integer.parseInt(input(budget));
                if(rubles<0||rubles>100000)throw new NumberFormatException();
                String note=input(description);
                String details=input(title)+(note.isEmpty()?"":"\n"+note);
                return obj("sport",sport,"metro",primaryStop(chosen[0],"name"),"metroStops",metroPayload(chosen[0]),"budget",rubles,"description",details);
            } catch (NumberFormatException error) {
                message("Введите бюджет от 0 до 100 000 ₽.");
                return null;
            }
        },result->trainingRequests());
    }

    private void endPinChange() {
        changingPin=false;
        if (biometricPrompt!=null) biometricPrompt.cancel();
        credentialSuccess=null;
        biometricPrompt=null;
        if (appLock!=null) appLock.dismiss();
        appLock=null;
    }

    private void showAppLock() {
        if (appLock!=null) return;
        showCodeStep(preference("appCodeConfigured",false)?2:0,"");
    }

    private void showCodeStep(int step,String firstCode) {
        if (appLock!=null) appLock.dismiss();
        boolean biometric=canUseBiometric();
        boolean biometricEnabled=biometric && preference("appCodeBiometric",true);
        int codeLength = step==2 && getPreferences(MODE_PRIVATE).getInt("appCodeLength",6)!=4?6:4;
        android.app.Dialog gate=new android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar);
        gate.setCancelable(false);
        appLock=gate;

        ScrollView wrapper=new ScrollView(this);
        wrapper.setFillViewport(true);
        decorateScene(wrapper);
        LinearLayout panel=column();
        panel.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0xaa102452,0xd5091b41,0xc8112a56}){
            final android.graphics.Paint bulb=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            final int[] lights={0xffffb446,0xff85e9fb,0xffff9170,0xffb49aff};
            @Override public void draw(android.graphics.Canvas canvas){
                super.draw(canvas);
                float width=getBounds().width();
                float prevX=0,prevY=dp(3);
                bulb.setStrokeWidth(dp(1));
                for(int i=1;i<=16;i++){
                    float t=i/16f,x=width*t,y=dp(3)+dp(16)*4*t*(1-t);
                    bulb.setColor(0x9910254e);
                    canvas.drawLine(prevX,prevY,x,y,bulb);
                    prevX=x;prevY=y;
                    if(i==16)break;
                    bulb.setColor(lights[i%lights.length]);
                    bulb.setAlpha(45);
                    canvas.drawCircle(x,y+dp(3),dp(7),bulb);
                    bulb.setAlpha(255);
                    canvas.drawCircle(x,y+dp(3),dp(3),bulb);
                }
            }
        });
        panel.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(20),dp(32),dp(20),dp(16));
        wrapper.addView(panel,new ScrollView.LayoutParams(-1,-2));
        LinearLayout updates=column();
        updates.setTag("lock-updates");
        panel.addView(updates,new LinearLayout.LayoutParams(-1,-2));
        gate.setOnDismissListener(ignored->ui.post(this::renderRelease));
        int available=getResources().getConfiguration().screenHeightDp;
        int keyHeight=available<550?48:56;

        ImageView fox=mascotView(4);
        int foxSize=Math.max(68,Math.min(168,available-488));
        panel.addView(fox,new LinearLayout.LayoutParams(-1,dp(foxSize)));
        TextView title=text(step==0?"Придумай код":step==1?"Повтори код":"Введи код приложения",
            22,Color.WHITE,true);
        if (changingPin) title.setText(step==2?"Введи текущий PIN":step==0?"Придумай новый PIN":"Повтори новый PIN");
        title.setGravity(Gravity.CENTER);
        add(panel,title,12);
        TextView hint=text(step==0?"Четыре цифры для входа в приложение":
            step==1?"Введи те же четыре цифры ещё раз":
                codeLength==6?"Введи прежний код, чтобы перейти на четыре цифры":"Код защищает твой профиль",
            14,0xffd2e6ff,false);
        if (changingPin && step==2) hint.setText(biometricEnabled?"Введи код приложения или нажми на отпечаток":"Подтверди смену кода приложения");
        hint.setGravity(Gravity.CENTER);
        add(panel,hint,5);

        LinearLayout indicators=row();
        indicators.setGravity(Gravity.CENTER);
        View[] dots=new View[codeLength];
        for (int i=0;i<dots.length;i++) {
            dots[i]=new View(this);
            dots[i].setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(dp(11),dp(11));
            slot.setMargins(dp(6),0,dp(6),0);
            indicators.addView(dots[i],slot);
        }
        add(panel,indicators,17);

        TextView error=text("",14,0xffffa699,false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setGravity(Gravity.CENTER);
        error.setMinHeight(dp(24));
        add(panel,error,5);
        StringBuilder digits=new StringBuilder(codeLength);
        boolean[] checking={false};
        Runnable paintDots=()->{
            for (int i=0;i<dots.length;i++) {
                dots[i].setBackground(shape(i<digits.length()?(role==Role.COACH?0xffc3ff45:0xffff944f):0xff829cc4,8));
            }
            indicators.setContentDescription("Введено цифр: "+digits.length()+" из "+codeLength);
        };
        paintDots.run();
        Result<String> reset=reason->{
            digits.setLength(0);
            checking[0]=false;
            paintDots.run();
            error.setText(reason);
        };
        Result<String> digit=value->{
            if (credentialSuccess!=null || checking[0] || digits.length()>=codeLength) return;
            error.setText("");
            digits.append(value);
            paintDots.run();
            if (digits.length()!=codeLength) return;
            String code=digits.toString();
            if (step==0) {
                showCodeStep(1,code);
            } else if (step==1) {
                if (code.equals(firstCode)) {
                    reset.accept("");
                    if (changingPin) saveConfirmedAppCode(code,preference("appCodeBiometric",false),checking);
                    else chooseAppCodeBiometric(code,biometric,checking);
                } else reset.accept("Коды различаются. Попробуй ещё раз.");
            } else {
                checking[0]=true;
                verifyAppCode(code,reset);
            }
        };

        LinearLayout keys=column();
        add(panel,keys,7);
        for (int r=0;r<4;r++) {
            LinearLayout line=row();
            for (int c=0;c<3;c++) {
                int number=r*3+c+1;
                Button key;
                if (number==10) {
                    key=codeKey("⌫","Удалить цифру",()->{
                        if (checking[0] || digits.length()==0) return;
                        digits.deleteCharAt(digits.length()-1);
                        paintDots.run();
                    });
                } else if (number==12) {
                    key=codeKey("","Подтвердить по биометрии",()->{
                        if (!checking[0] && gate==appLock) requestDeviceUnlock(()->{
                            if (gate==appLock && foreground) finishExistingAppCode();
                        },true);
                    });
                    key.setCompoundDrawables(null,icon(R.drawable.ui_fingerprint,role==Role.COACH?0xffc3ff45:0xffff9449),null,null);
                    key.setPadding(0,Math.max(0,(dp(keyHeight)-key.getCompoundDrawables()[1].getBounds().height())/2),0,0);
                    key.setVisibility(step==2 && biometricEnabled?View.VISIBLE:View.INVISIBLE);
                } else {
                    String label=number==11?"0":String.valueOf(number);
                    key=codeKey(label,label,()->digit.accept(label));
                }
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,dp(keyHeight),1);
                size.setMargins(dp(4),0,dp(4),0);
                line.addView(key,size);
            }
            add(keys,line,5);
        }
        LinearLayout actions=row();
        actions.setGravity(Gravity.CENTER);
        if (changingPin) {
            actions.addView(codeKey("Отмена","Отменить смену PIN",()->{
                if (!checking[0] && gate==appLock) endPinChange();
            }),new LinearLayout.LayoutParams(0,dp(48),1));
        } else actions.addView(codeKey("Закрыть","Закрыть приложение",this::finish),
            new LinearLayout.LayoutParams(0,dp(48),1));
        if (step!=0 && (!changingPin || step==1)) {
            String label=step==1?"Заново":"Забыли код?";
            actions.addView(codeKey(label,label,()->{
                if (checking[0] || credentialSuccess!=null) return;
                if (step==1) showCodeStep(0,"");
                else requestDeviceUnlock(()->showCodeStep(0,""),false);
            }),new LinearLayout.LayoutParams(0,dp(48),1));
        }
        for(int i=0;i<actions.getChildCount();i++){
            LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)actions.getChildAt(i).getLayoutParams();
            lp.setMargins(dp(4),0,dp(4),0);
        }
        add(panel,actions,10);
        gate.setContentView(wrapper);
        android.view.Window window=gate.getWindow();
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(0xff102452);
        window.setNavigationBarColor(0xff102452);
        window.getDecorView().setSystemUiVisibility(0);
        gate.show();
        window.setLayout(-1,-1);
        renderRelease();
        if (!changingPin && step==2 && biometricEnabled && updatePrompt==null) {
            ui.post(()->{
                if (foreground && appLock==gate && gate.isShowing()) requestDeviceUnlock(this::finishExistingAppCode,true);
            });
        }
    }

    private Button codeKey(String label,String description,Runnable action) {
        Button key=button(label,false,action);
        key.setContentDescription(description);
        key.setTextSize(label.length()<=1?26:14);
        key.setTextColor(0xffffffff);
        key.setMinWidth(0);
        key.setMinHeight(0);
        key.setPadding(0,0,0,0);
        pressMotion(key,.96f);
        GradientDrawable tile=shape(label.length()>1?0x80213761:0xdc244577,18);
        tile.setStroke(dp(1),0x556eaaf3);
        key.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55ffffff),tile,null));
        key.setGravity(Gravity.CENTER);
        return key;
    }

    private boolean canUseBiometric() {
        if (android.os.Build.VERSION.SDK_INT<30) return false;
        return getSystemService(android.hardware.biometrics.BiometricManager.class).canAuthenticate(
            android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            ==android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS;
    }

    private static synchronized byte[] bindPin(byte[] digest,boolean create) throws Exception {
        String alias="svoy.pin.v2";
        java.security.KeyStore store=java.security.KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key key=store.getKey(alias,null);
        if(key==null && create){
            javax.crypto.KeyGenerator generator=javax.crypto.KeyGenerator.getInstance("HmacSHA256","AndroidKeyStore");
            generator.init(new android.security.keystore.KeyGenParameterSpec.Builder(alias,
                android.security.keystore.KeyProperties.PURPOSE_SIGN).setKeySize(256).build());
            key=generator.generateKey();
        }
        if(key==null)throw new java.security.InvalidKeyException();
        javax.crypto.Mac mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(key);
        return mac.doFinal(digest);
    }

    private static byte[] appCodeHash(String code,byte[] salt) throws Exception {
        javax.crypto.spec.PBEKeySpec spec=new javax.crypto.spec.PBEKeySpec(code.toCharArray(),salt,120000,256);
        try {
            return javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private void chooseAppCodeBiometric(String code,boolean available,boolean[] checking) {
        if (!available) {
            saveConfirmedAppCode(code,false,checking);
            return;
        }
        android.app.AlertDialog choice=themedDialog().setTitle("Вход по биометрии")
            .setMessage("Можно включить отпечаток или распознавание лица. PIN останется доступен.")
            .setNegativeButton("Пропустить", (dialog,which)->saveConfirmedAppCode(code,false,checking))
            .setPositiveButton("Включить",null).create();
        choice.show();
        choice.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->
            requestDeviceUnlock(()->{
                choice.dismiss();
                saveConfirmedAppCode(code,true,checking);
            },true));
    }

    private void saveConfirmedAppCode(String code,boolean biometric,boolean[] checking) {
        checking[0]=true;
        byte[] salt=new byte[16];
        new SecureRandom().nextBytes(salt);
        android.app.Dialog activeGate=appLock;
        request(()->bindPin(appCodeHash(code,salt),true),hash->{
            if (activeGate==null || appLock!=activeGate) return;
            getPreferences(MODE_PRIVATE).edit().putBoolean("appCodeConfigured",true)
                .putInt("appCodeLength",4)
                .putBoolean("appCodeBiometric",biometric)
                .putString("appCodeSalt",java.util.Base64.getEncoder().encodeToString(salt))
                .putString("devicePinV2",java.util.Base64.getEncoder().encodeToString(hash)).remove("appCodeHash")
                .remove("appCodeFailures").remove("appCodeRetryAt").apply();
            if (changingPin) {
                endPinChange();
                android.widget.Toast.makeText(this,"PIN изменён",android.widget.Toast.LENGTH_SHORT).show();
            } else completeAppUnlock();
        },error->{
            if (appLock!=activeGate) return;
            checking[0]=false;
            message("Не удалось сохранить PIN. Попробуй ещё раз.");
        });
    }

    private void verifyAppCode(String code,Result<String> failed) {
        SharedPreferences prefs=getPreferences(MODE_PRIVATE);
        if (prefs.getLong("appCodeRetryAt",0)>System.currentTimeMillis()) {
            failed.accept("Слишком много попыток. Подожди 30 секунд.");
            return;
        }
        android.app.Dialog activeGate=appLock;
        request(()->{
            java.util.Base64.Decoder base64=java.util.Base64.getDecoder();
            byte[] digest=appCodeHash(code,base64.decode(prefs.getString("appCodeSalt","")));
            if(prefs.contains("devicePinV2"))
                return MessageDigest.isEqual(bindPin(digest,false),base64.decode(prefs.getString("devicePinV2","")));
            if(!MessageDigest.isEqual(digest,base64.decode(prefs.getString("appCodeHash",""))))return false;
            String bound=java.util.Base64.getEncoder().encodeToString(bindPin(digest,true));
            return prefs.edit().putString("devicePinV2",bound).remove("appCodeHash").commit();
        },matches->{
            if (appLock!=activeGate) return;
            if (matches) {
                prefs.edit().remove("appCodeFailures").remove("appCodeRetryAt").apply();
                finishExistingAppCode();
                return;
            }
            int attempts=prefs.getInt("appCodeFailures",0)+1;
            SharedPreferences.Editor update=prefs.edit();
            if (attempts>=5) update.putInt("appCodeFailures",0)
                .putLong("appCodeRetryAt",System.currentTimeMillis()+30000);
            else update.putInt("appCodeFailures",attempts);
            update.apply();
            failed.accept(attempts>=5?"Подожди 30 секунд перед новой попыткой":"Неверный код");
        },error->failed.accept("Не удалось проверить код"));
    }

    private void finishExistingAppCode() {
        if (changingPin) {
            if (entryVerified && foreground) showCodeStep(0,"");
            return;
        }
        if (getPreferences(MODE_PRIVATE).getInt("appCodeLength",6)!=4) showCodeStep(0,"");
        else completeAppUnlock();
    }

    private boolean checkingUnlock;
    private void completeAppUnlock() {
        if(checkingUnlock)return;
        if(account==null){finishVerifiedUnlock();return;}
        if(!internetAvailable()){if(appLock!=null){appLock.dismiss();appLock=null;}showConnectionScreen();return;}
        checkingUnlock=true;
        SvoyApi current=api;
        Role active=role;
        request(()->{
            JSONObject session=(JSONObject)current.json("/api/auth/session",null);
            JSONObject identity=session.optJSONObject("account");
            if(identity==null)return null;
            JSONObject snapshot=(JSONObject)current.json("/api/state",null);
            return hasRoleProfile(snapshot,active,identity)?snapshot:null;
        },snapshot->{
            checkingUnlock=false;
            if(snapshot==null){clearExpiredSession();return;}
            state=snapshot;
            saveWidgetSchedule();
            finishVerifiedUnlock();
        },error->{checkingUnlock=false;if(appLock!=null){appLock.dismiss();appLock=null;}showConnectionScreen();});
    }

    private void finishVerifiedUnlock() {
        entryVerified=true;
        appLock.dismiss();
        appLock=null;
        Runnable destination=afterEntryUnlock;
        afterEntryUnlock=null;
        if (destination!=null) destination.run();
        else if(refreshActivity!=null)refreshActivity.run();
        openNotificationInbox();
        refreshUnread();

        if(role!=Role.ADMIN && !getPreferences(MODE_PRIVATE).contains(HAPTIC_CHOICE)
            && preference("tactileFeedback",true) && hasMotor()){
            ui.postDelayed(()->{
                if(updatePrompt==null && hasWindowFocus() && !getPreferences(MODE_PRIVATE).contains(HAPTIC_CHOICE))
                    requestTouchFeedback();
            },900);
        }
    }

    private void openNotificationInbox() {
        if(openTrainingSearch&&foreground&&entryVerified&&account!=null&&role==Role.ATHLETE){
            openTrainingSearch=false;
            sportOrigin=currentDestination(this::home);
            pickSport();
            return;
        }
        JSONObject user=state.optJSONObject("user");
        if ((!notificationInboxRequested&&!widgetSteps&&widgetSchedule==null) || !foreground || !entryVerified || account==null || user==null
            || role==Role.ADMIN || user.optBoolean("needsCoachProfile") || user.optBoolean("needsAthleteProfile")
            || user.optBoolean("needsAthletePhoto")) return;
        if(widgetSchedule!=null){
            boolean requests="requests".equals(widgetSchedule);
            widgetSchedule=null;
            openTrainingSchedule(requests);
            return;
        }
        if(widgetSteps){
            widgetSteps=false;
            if(role==Role.ATHLETE){page("Шаги и калории",this::activityPage);nav(1);activityPanel();}
            return;
        }
        notificationInboxRequested=false;
        if(swipeTab!=2)switchTab(1,this::inbox);
    }

    private void showTestNotification(){
        android.app.NotificationManager manager=getSystemService(android.app.NotificationManager.class);
        String id=ChatNotificationJob.channelId(this);
        if(!ChatNotificationJob.canNotify(this)){
            requestAlert("");
            return;
        }
        ChatNotificationJob.ensureChatChannel(this);
        if(manager.getNotificationChannel(id).getImportance()<android.app.NotificationManager.IMPORTANCE_HIGH){
            themedDialog().setTitle("Показывать сообщения сверху?")
                .setMessage(alertHint(id))
                .setPositiveButton("Открыть настройки",(dialog,which)->requestAlert(id))
                .setNegativeButton("Позже",null).show();
            return;
        }
        removeNotice(messageNotice);
        messageNotice=topNotice("Тест · новое сообщение",false,this::inbox,()->{});
        manager.notify(563,new android.app.Notification.Builder(this,id)
            .setSmallIcon(R.drawable.ui_chats)
            .setContentTitle("Свой темп")
            .setContentText("Проверка уведомлений чата")
            .setTimeoutAfter(15000)
            .setAutoCancel(true)
            .build());
    }

    private void openChatNotificationSettings(){
        requestAlert(ChatNotificationJob.canNotify(this)?ChatNotificationJob.channelId(this):"");
    }

    private void requestAlert(String channel){
        String permission=android.Manifest.permission.POST_NOTIFICATIONS;
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED
                && (!preference("notificationPermissionAsked",false)||shouldShowRequestPermissionRationale(permission))){
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationPermissionAsked",true).apply();
            requestPermissions(new String[]{permission},32);
            return;
        }
        if(channel.equals(ChatNotificationJob.channelId(this)))ChatNotificationJob.ensureChatChannel(this);
        if(channel.equals(ReleaseAlert.CHANNEL))ReleaseAlert.channel(this);
        openAlertPage(channel);
    }

    private void openAlertPage(String channel){
        Intent app=new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName());
        if(!channel.isEmpty()){
            Intent target=new Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName())
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID,channel);
            try{startActivityForResult(target,33);return;}
            catch(android.content.ActivityNotFoundException|SecurityException ignored){}
        }
        try{startActivityForResult(app,33);}
        catch(android.content.ActivityNotFoundException|SecurityException ignored){
            startActivityForResult(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:"+getPackageName())),33);
        }
    }

    private void requestDeviceUnlock(Runnable success,boolean biometricOnly) {
        if (credentialSuccess != null) return;
        android.app.KeyguardManager keyguard = getSystemService(android.app.KeyguardManager.class);
        if (!keyguard.isDeviceSecure()) {
            themedDialog().setTitle("Настрой блокировку экрана")
                .setMessage("Добавь PIN, пароль или графический ключ в настройках Android.")
                .setNegativeButton("Закрыть", null)
                .setPositiveButton("Настройки", (dialog, which) ->
                    startActivity(new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))).show();
            return;
        }
        credentialSuccess = success;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.os.CancellationSignal prompt=new android.os.CancellationSignal();
            biometricPrompt=prompt;
            android.hardware.biometrics.BiometricPrompt.Builder builder=new android.hardware.biometrics.BiometricPrompt.Builder(this)
                .setTitle("Подтверди, что это ты")
                .setAllowedAuthenticators(biometricOnly?android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
                    :android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
            if (biometricOnly) builder.setNegativeButton("Использовать PIN",getMainExecutor(),(dialog,which)->{if (biometricPrompt==prompt) finishDeviceUnlock(false);});
            builder.build().authenticate(biometricPrompt,getMainExecutor(),
                    new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(
                            android.hardware.biometrics.BiometricPrompt.AuthenticationResult result) {
                            if (biometricPrompt==prompt) finishDeviceUnlock(true);
                        }
                        @Override public void onAuthenticationError(int code, CharSequence error) {
                            if (biometricPrompt==prompt) finishDeviceUnlock(false);
                        }
                    });
        } else {
            Intent unlock = keyguard.createConfirmDeviceCredentialIntent(getString(R.string.app_name), "Подтверди код устройства");
            if (unlock == null) finishDeviceUnlock(false);
            else startActivityForResult(unlock, DEVICE_UNLOCK_REQUEST);
        }
    }

    private void finishDeviceUnlock(boolean unlocked) {
        Runnable success = credentialSuccess;
        credentialSuccess = null;
        biometricPrompt = null;
        if (unlocked && success != null && !isFinishing()) success.run();
    }

    private void showTextTransition(int size) {
        Runnable apply=()->{applyTextScale(size); settings();};
        if(!ValueAnimator.areAnimatorsEnabled()){apply.run();return;}
        android.view.ViewGroup decor=(android.view.ViewGroup)getWindow().getDecorView();
        View shade=new View(this);
        shade.setBackgroundColor(PAPER);
        shade.setClickable(true);
        shade.setAlpha(0f);
        decor.addView(shade,new android.view.ViewGroup.LayoutParams(-1,-1));
        shade.animate().alpha(1).setDuration(145).setInterpolator(MOTION).withEndAction(()->{
            try { if(!isFinishing()&&!isDestroyed()&&settingsVisible) apply.run(); }
            finally { shade.animate().alpha(0).setDuration(260).withEndAction(()->decor.removeView(shade)).start(); }
        }).start();
    }

    private static final int UPDATE_INSTALL_PERMISSION = 97;
    private static final long MAX_UPDATE_BYTES = 100L * 1024 * 1024;
    private java.io.File pendingUpdate;

    private java.io.File downloadUpdate(String origin, String edition, int version, java.util.function.IntConsumer progress) throws Exception {
        long deadline=android.os.SystemClock.elapsedRealtime()+120_000;
        java.io.File folder = new java.io.File(getCacheDir(), "updates");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new java.io.IOException();
        java.io.File apk = new java.io.File(folder, "application.apk");
        java.io.File partial = java.io.File.createTempFile("update-", ".apk", folder);
        javax.net.ssl.HttpsURLConnection connection = null;
        try {
            java.net.URL endpoint = new java.net.URL(origin + "/app-updates/" + edition + "-" + version + ".apk");
            connection = (javax.net.ssl.HttpsURLConnection) endpoint.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(20000);
            if (connection.getResponseCode() != 200) throw new java.io.IOException();
            long expected = connection.getContentLengthLong();
            long size = 0;
            int lastProgress = -1;
            try (InputStream input = connection.getInputStream();
                    java.io.FileOutputStream output = new java.io.FileOutputStream(partial)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if(android.os.SystemClock.elapsedRealtime()>deadline)throw new java.io.IOException("Download deadline");
                    size += read;
                    if(expected>0){
                        int percent=(int)Math.min(99,100*size/expected);
                        if(percent!=lastProgress){lastProgress=percent;progress.accept(percent);}
                    }
                    if (size > MAX_UPDATE_BYTES) throw new java.io.IOException();
                    output.write(buffer, 0, read);
                }
            }
            if (size == 0 || (expected >= 0 && size != expected)) throw new java.io.IOException();
            android.content.pm.PackageManager manager=getPackageManager();
            int flags=android.os.Build.VERSION.SDK_INT>=28
                ? android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                : android.content.pm.PackageManager.GET_SIGNATURES;
            android.content.pm.PackageInfo info=manager.getPackageArchiveInfo(partial.getAbsolutePath(),flags);
            android.content.pm.PackageInfo installed=manager.getPackageInfo(getPackageName(),flags);
            if(info==null || !getPackageName().equals(info.packageName) || info.versionCode!=version
                || !matchingUpdateSigners(installed,info)){
                throw new java.io.IOException("Unexpected update identity");
            }
            java.nio.file.Files.move(partial.toPath(), apk.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return apk;
        } finally {
            if (connection != null) connection.disconnect();
            partial.delete();
        }
    }

    private boolean matchingUpdateSigners(android.content.pm.PackageInfo installed,
                                           android.content.pm.PackageInfo candidate){
        android.content.pm.Signature[] trusted;
        android.content.pm.Signature[] supplied;
        if(android.os.Build.VERSION.SDK_INT>=28){
            if(installed.signingInfo==null||candidate.signingInfo==null)return false;
            trusted=installed.signingInfo.getApkContentsSigners();
            supplied=candidate.signingInfo.getApkContentsSigners();
        }else{
            trusted=installed.signatures;
            supplied=candidate.signatures;
        }
        return trusted!=null && trusted.length>0 && supplied!=null
            && new java.util.HashSet<>(java.util.Arrays.asList(trusted))
                .equals(new java.util.HashSet<>(java.util.Arrays.asList(supplied)));
    }

    private void installDownloadedUpdate() {
        if (pendingUpdate == null || !pendingUpdate.isFile()) return;
        try {
            Uri apk = androidx.core.content.FileProvider.getUriForFile(this, getPackageName() + ".updates", pendingUpdate);
            Intent install = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(apk,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.setClipData(android.content.ClipData.newRawUri("APK", apk));
            startActivity(install);
        } catch (android.content.ActivityNotFoundException error) {
            themedDialog().setMessage("Не удалось открыть установщик Android. Откройте скачанный APK вручную.").setPositiveButton("Понятно",null).show();
        }
    }

    private int pendingUpdateVersion;

    private void offerDownloadedUpdate(Button check, TextView status, java.io.File apk, int version) {
        pendingUpdateVersion = version;
        pendingUpdate = apk;
        check.setEnabled(true);
        status.setText("Обновление скачано");
        if (getPackageManager().canRequestPackageInstalls()) {
            installDownloadedUpdate();
        } else {
            themedDialog().setTitle("Разрешить установку")
                .setMessage("Разрешите этому приложению устанавливать обновления. Когда вернётесь, откроется установщик.")
                .setNegativeButton("Позже", null)
                .setPositiveButton("Открыть настройки", (d, w) -> {
                    try {
                        startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())), UPDATE_INSTALL_PERMISSION);
                    } catch (android.content.ActivityNotFoundException error) {
                        status.setText("Настройки установки недоступны на этом устройстве");
                    }
                }).show();
        }
    }

    private boolean updateCheckRunning;
    private long nextUpdateCheck;
    private final SharedPreferences.OnSharedPreferenceChangeListener releaseListener=(prefs,key)->{
        if("latest".equals(key)||"closed".equals(key)){
            availableRelease=null;
            renderRelease();
        }
    };
    private LinearLayout releaseHost(){
        if(appLock!=null && appLock.isShowing()){
            LinearLayout holder=appLock.getWindow().getDecorView().findViewWithTag("lock-updates");
            if(holder!=null)return holder;
        }
        return root;
    }
    private JSONObject availableRelease;
    private void renderRelease(){
        if(root==null || !foreground || isDestroyed() || isFinishing())return;
        if(availableRelease==null){
            try{availableRelease=new JSONObject(ReleaseAlert.prefs(this).getString("latest","{}"));}
            catch(org.json.JSONException ignored){return;}
        }
        int version=availableRelease.optInt("versionCode");
        if(version<=BuildConfig.VERSION_CODE || ReleaseAlert.hidden(this,version)){
            removeNotice(releaseNotice);
            releaseNotice=null;
            ReleaseAlert.cancel(this);
            return;
        }
        if(ReleaseAlert.OPEN.equals(getIntent().getAction()) && (appLock!=null || entryVerified || account==null&&!offlineEntry)){
            getIntent().setAction(null);
            if(updatePrompt==null)showUpdatePrompt(ReleaseAlert.ORIGIN,ReleaseAlert.EDITION,version,
                availableRelease.optString("versionName"),availableRelease.optJSONArray("changes"));
        }
        if(releaseNotice!=null && releaseNotice.getParent()==releaseHost() && Integer.valueOf(version).equals(releaseNotice.getTag()))return;
        removeNotice(releaseNotice);
        String name=availableRelease.optString("versionName",String.valueOf(version));
        releaseNotice=topNotice("Обновить приложение · "+name,true,
            ()->showUpdatePrompt(BuildConfig.COACH_EDITION?Role.COACH.origin:Role.ATHLETE.origin,
                BuildConfig.COACH_EDITION?"coach":"athlete",version,name,availableRelease.optJSONArray("changes")),
            ()->ReleaseAlert.close(this,version));
        releaseNotice.setTag(version);
    }
    private android.app.Dialog updatePrompt;

    static JSONObject readAppUpdate(String origin, String edition) throws Exception {
        java.net.URL endpoint = new java.net.URL(origin + "/app-updates/latest.json");
        javax.net.ssl.HttpsURLConnection connection =
            (javax.net.ssl.HttpsURLConnection) endpoint.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setUseCaches(false);
        try {
            if (connection.getResponseCode() != 200) throw new java.io.IOException();
            try (InputStream input = connection.getInputStream()) {
                byte[] data = new byte[4096];
                int length = 0;
                while (length < data.length) {
                    int read = input.read(data, length, data.length - length);
                    if (read < 0) break;
                    length += read;
                }
                JSONObject update = new JSONObject(new String(data, 0, length, java.nio.charset.StandardCharsets.UTF_8));
                if (!edition.equals(update.getString("edition"))) throw new java.io.IOException();
                return update;
            }
        } finally {
            connection.disconnect();
        }
    }

    private void checkAppUpdate(Button check, TextView status) {
        if (updatePrompt != null) return;
        if (updateCheckRunning) {
            if(check!=null){
                check.setEnabled(false);
                status.setText("Проверяем обновления…");
                ui.postDelayed(()->{
                    check.setEnabled(true);
                    if(check.isAttachedToWindow()&&updatePrompt==null)checkAppUpdate(check,status);
                    else status.setText("");
                },500);
            }
            return;
        }
        boolean manual = check != null;
        long now = android.os.SystemClock.elapsedRealtime();
        if (!manual && now < nextUpdateCheck) return;
        nextUpdateCheck = now + 60_000;
        updateCheckRunning = true;
        if (manual) {
            check.setEnabled(false);
            status.setText("Проверяем обновления…");
        }
        String edition = BuildConfig.COACH_EDITION ? "coach" : "athlete";
        String origin = BuildConfig.COACH_EDITION ? Role.COACH.origin : Role.ATHLETE.origin;
        io.execute(() -> {
            JSONObject result;
            try { result = readAppUpdate(origin, edition); }
            catch (Exception error) { result = null; }
            JSONObject update = result;
            ui.post(() -> {
                updateCheckRunning = false;
                if (isFinishing() || isDestroyed()) return;
                if (manual) check.setEnabled(true);
                if (update == null) {
                    if (manual) status.setText("Не удалось проверить обновления. Попробуйте ещё раз.");
                    return;
                }
                int version = update.optInt("versionCode");
                if(version<=0)return;
                availableRelease=update;
                ReleaseAlert.receive(this,update);
                renderRelease();
                if (version <= BuildConfig.VERSION_CODE) {
                    if (manual) status.setText("Установлена последняя версия");
                    return;
                }
                String name = update.optString("versionName", Integer.toString(version));
                if (manual) status.setText("Доступна версия " + name);
                if(!foreground || updatePrompt!=null)return;
                Runnable open=()->showUpdatePrompt(origin,edition,version,name,update.optJSONArray("changes"));
                if(manual)open.run();
            });
        });
    }

    private View releaseNotice, messageNotice;
    private final Runnable updatePoll=new Runnable(){
        public void run(){
            ui.removeCallbacks(this);
            if(updatePrompt==null)checkAppUpdate(null,null);
            ui.postDelayed(this,65000);
        }
    };
    private void removeNotice(View view){
        if(view!=null && view.getParent() instanceof android.view.ViewGroup)
            ((android.view.ViewGroup)view.getParent()).removeView(view);
    }
    private View topNotice(String title,boolean release,Runnable open,Runnable dismiss){
        android.widget.FrameLayout host=findViewById(android.R.id.content);
        LinearLayout bar=row();
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14),dp(4),dp(4),dp(4));
        bar.setBackground(surface(WHITE,18));
        bar.setElevation(dp(release?12:16));
        TextView label=text(title,15,INK,true);
        label.setCompoundDrawablesRelative(icon(release?R.drawable.ui_download:R.drawable.ui_chats,accentText()),null,null,null);
        label.setCompoundDrawablePadding(dp(10));
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bar.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        bar.setOnClickListener(v->{if(!release){removeNotice(bar);messageNotice=null;}open.run();});
        Button close=button("×",false,()->{removeNotice(bar);if(!release)messageNotice=null;dismiss.run();});
        close.setContentDescription("Закрыть уведомление");
        close.setPadding(0,0,0,0);
        bar.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        android.widget.FrameLayout.LayoutParams size=new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.TOP);
        size.setMargins(dp(12),dp(10),dp(12),0);
        if(release){
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(-1,-2);
            slot.setMargins(dp(12),0,dp(12),dp(6));
            LinearLayout target=releaseHost();
            target.addView(bar,target==root?Math.min(1,root.getChildCount()):0,slot);
        }else{
            bar.setOnApplyWindowInsetsListener((view,insets)->{
                int top=android.os.Build.VERSION.SDK_INT>=30?
                    insets.getInsets(android.view.WindowInsets.Type.statusBars()|android.view.WindowInsets.Type.displayCutout()).top:
                    insets.getStableInsetTop();
                int margin=top+dp(10);
                if(size.topMargin!=margin){
                    size.topMargin=margin;
                    view.setLayoutParams(size);
                }
                return insets;
            });
            host.addView(bar,size);
            bar.requestApplyInsets();
        }
        bar.setTranslationY(-dp(90));
        bar.animate().translationY(0).setDuration(240).start();
        if(!release)ui.postDelayed(()->{
            removeNotice(bar);
            if(messageNotice==bar)messageNotice=null;
        },8500);
        return bar;
    }

    private void showUpdatePrompt(String origin, String edition, int version, String name, JSONArray changes) {
        android.app.Dialog dialog = new android.app.Dialog(this, dark
            ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        updatePrompt = dialog;
        dialog.setOnDismissListener(ignored -> {
            updatePrompt = null;
            renderRelease();
        });
        LinearLayout layout = column();
        decorateScene(layout,true);
        layout.setPadding(dp(20),dp(16),dp(20),dp(16));
        Button close = button("×",false,dialog::dismiss);
        close.setContentDescription("Закрыть обновление");
        LinearLayout.LayoutParams closeSize = new LinearLayout.LayoutParams(dp(48),dp(48));
        closeSize.gravity = Gravity.END;
        layout.addView(close,closeSize);

        ScrollView content = pageScroll();
        content.setFillViewport(true);
        layout.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout wrapper=column();
        wrapper.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(wrapper);
        LinearLayout center=card(wrapper);
        center.setGravity(Gravity.CENTER_VERTICAL);
        ImageView fox=mascotView(4);
        center.addView(fox,new LinearLayout.LayoutParams(-1,dp(126)));
        TextView heading = text("Доступно обновление",23,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        revealElement(heading,7,285);
        heading.setGravity(Gravity.CENTER);
        add(center,heading,0);
        TextView release=text("Версия " + name,17,accentText(),true);
        release.setGravity(Gravity.CENTER);
        add(center,release,6);
        LinearLayout notes=column();
        add(center,notes,0);
        if(changes!=null&&changes.length()>0){
            add(notes,text("Что нового",18,INK,true),20);
            for(int i=0;i<Math.min(8,changes.length());i++){
                String change=changes.optString(i);
                if(!change.isEmpty())add(notes,text("• "+change,15,INK,false),6);
            }
        }
        TextView status = text("Скачайте обновление и подтвердите установку в Android.",16,MUTED,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(center,status,12);
        Button download = button("Скачать новую версию",true,()->{});
        add(center,download,20);
        Button direct=button("Скачать через браузер",false,()->{
            Uri address=Uri.parse(origin+"/app-updates/"+edition+"-"+version+".apk");
            try{startActivity(new Intent(Intent.ACTION_VIEW,address));}
            catch(android.content.ActivityNotFoundException error){status.setText("Браузер недоступен.");}
        });
        add(center,direct,8);
        Runnable ready = () -> {
            heading.setText("Всё готово!");
            notes.setVisibility(View.GONE);
            status.setGravity(Gravity.CENTER);
            status.setTextColor(dark ? 0xff9af5cc : 0xff126044);
            status.setBackground(shape(dark ? 0xff173e36 : 0xffdef8ec,18));
            status.setPadding(dp(8),dp(10),dp(8),dp(10));
            status.setText("Обновление скачано");
            download.setText("Установить обновление");
            download.setBackground(shape(0xffff913e,20));
            download.setTextColor(0xff102141);
            content.scrollTo(0,0);
        };
        download.setOnClickListener(v -> {
            download.setEnabled(false);
            status.setText("Скачиваем обновление…");
            io.execute(() -> {
                java.io.File result;
                try {
                    result = pendingUpdateVersion == version && pendingUpdate != null && pendingUpdate.isFile()
                        ? pendingUpdate : downloadUpdate(origin,edition,version,percent->ui.post(()->{
                            if(dialog.isShowing())status.setText("Скачиваем обновление · "+percent+"%");
                        }));
                } catch (Exception error) { result = null; }
                java.io.File apk = result;
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                    if (apk == null) {
                        download.setEnabled(true);
                        status.setText("Не удалось скачать обновление. Попробуйте ещё раз.");
                        return;
                    }
                    ready.run();
                    offerDownloadedUpdate(download,status,apk,version);
                });
            });
        });
        if (pendingUpdateVersion == version && pendingUpdate != null && pendingUpdate.isFile()) ready.run();
        dialog.setContentView(layout);
        dialog.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        dialog.show();
    }

    private void settingChoice(LinearLayout panel,String label,String[] choices,int selected,
                               java.util.function.IntConsumer apply){
        settingChoice(panel,label,choices,selected,apply,null);
    }

    private void settingChoice(LinearLayout panel,String label,String[] choices,int selected,
                               java.util.function.IntConsumer apply,String badge){
        LinearLayout line=row();
        line.setMinimumHeight(dp(58));
        line.setPadding(dp(4),dp(6),dp(8),dp(6));
        if(badge!=null){
            TextView symbol=text(badge,19,accentText(),true);
            symbol.setGravity(Gravity.CENTER);
            symbol.setBackground(shape(PALE,14));
            symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams badgeSize=new LinearLayout.LayoutParams(dp(42),dp(42));
            badgeSize.setMarginEnd(dp(12));
            line.addView(symbol,badgeSize);
        }
        LinearLayout copy=column();
        add(copy,text(label,16,INK,true),0);
        add(copy,text(choices[selected],14,MUTED,false),1);
        line.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        ImageView arrow=new ImageView(this);
        arrow.setImageDrawable(icon(R.drawable.ui_back,accentText()));
        arrow.setRotation(180);
        line.addView(arrow,new LinearLayout.LayoutParams(dp(22),dp(22)));
        line.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),null,shape(WHITE,12)));
        line.setFocusable(true);
        line.setOnClickListener(view->showSettingChoices(label,choices,selected,apply));
        add(panel,line,4);
    }

    private void showSettingChoices(String label,String[] choices,int selected,
                                    java.util.function.IntConsumer apply){
        android.app.Dialog dialog=new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ScrollView viewport=new ScrollView(this);
        LinearLayout panel=column();
        panel.setBackground(shape(WHITE,24));
        panel.setPadding(dp(18),dp(10),dp(18),dp(18));
        viewport.addView(panel);
        LinearLayout header=row();
        TextView title=text(label,21,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        Button close=button("×",false,dialog::dismiss);
        close.setContentDescription("Закрыть");
        header.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(panel,header,0);
        for(int i=0;i<choices.length;i++){
            int index=i;
            boolean active=i==selected;
            Button option=button(choices[i],false,()->{
                dialog.dismiss();
                if(index!=selected)apply.accept(index);
            });
            option.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            option.setPadding(dp(14),dp(10),dp(12),dp(10));
            option.setTextColor(active?accentText():INK);
            option.setSelected(active);
            if(android.os.Build.VERSION.SDK_INT>=30)
                option.setStateDescription(active?"Выбрано":null);
            option.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),
                active?surface(PALE,14):shape(PAPER,14),null));
            if(active)option.setText("✓  "+choices[i]);
            add(panel,option,8);
        }
        dialog.setContentView(viewport);
        presentFilterSheet(dialog,viewport);
    }

    private void presentFilterSheet(android.app.Dialog dialog,View sheet){
        android.view.Window window=dialog.getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setGravity(Gravity.BOTTOM);
        window.setWindowAnimations(R.style.FilterMotion);
        window.setDimAmount(.38f);
        android.view.WindowManager.LayoutParams params=window.getAttributes();
        params.width=Math.min(dp(560),getResources().getDisplayMetrics().widthPixels-dp(20));
        params.height=-2;
        params.y=dp(10);
        window.setAttributes(params);
        if(ValueAnimator.areAnimatorsEnabled()){
            sheet.setAlpha(0f);
            sheet.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
                @Override public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                    if(b<=t)return;
                    v.removeOnLayoutChangeListener(this);
                    v.setTranslationY(Math.min(dp(132),(b-t)*.36f));
                    v.animate().translationY(0).alpha(1).setDuration(350).setInterpolator(MOTION).start();
                }
            });
        }
        dialog.show();
    }

    private LinearLayout settingsGroup(String title){
        TextView caption=text(title,16,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(caption,true);
        caption.setPadding(dp(10),dp(10),dp(10),dp(5));
        LinearLayout group=card(body);
        group.setPadding(dp(10),dp(5),dp(10),dp(6));
        if("Аккаунт".equals(title)){
            LinearLayout label=row();
            label.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
            label.addView(mascotView(1),new LinearLayout.LayoutParams(dp(96),dp(76)));
            add(group,label,0);
        }else add(group,caption,0);
        return group;
    }

    private void settingsRow(LinearLayout group,int glyph,String title,String value,Runnable action){
        ImageView arrow=new ImageView(this);
        arrow.setImageDrawable(icon(R.drawable.ui_back,MUTED));
        arrow.setRotation(180);
        arrow.setLayoutParams(new LinearLayout.LayoutParams(dp(18),dp(18)));
        settingsRow(group,glyph,title,value,arrow,action);
    }

    private void settingsRow(LinearLayout group,int glyph,String title,String value,View end,Runnable action){
        if(group.getChildCount()>0 && !(group.getChildAt(group.getChildCount()-1) instanceof TextView)){
            View divider=new View(this);
            divider.setBackgroundColor(BORDER);
            LinearLayout.LayoutParams rule=new LinearLayout.LayoutParams(-1,1);
            rule.setMarginStart(dp(46));
            group.addView(divider,rule);
        }
        LinearLayout line=row();
        line.setMinimumHeight(dp(64));
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0,dp(7),0,dp(7));
        ImageView symbol=new ImageView(this);
        int shade=glyph==R.drawable.ui_sun_moon||glyph==R.drawable.ui_bell_ring?0xffffe2ca:
            glyph==R.drawable.ui_type||glyph==R.drawable.ui_vibrate?0xffe6dfff:
            glyph==R.drawable.ui_steps||glyph==R.drawable.ui_shield_check?0xffc7f5e7:0xffd5eaff;
        int ink=shade==0xffffe2ca?0xffa53c00:shade==0xffe6dfff?0xff6137ad:
            shade==0xffc7f5e7?0xff05654c:0xff21568f;
        symbol.setImageDrawable(icon(glyph,ink));
        symbol.setScaleType(ImageView.ScaleType.CENTER);
        symbol.setBackground(shape(shade,13));
        LinearLayout.LayoutParams badge=new LinearLayout.LayoutParams(dp(36),dp(36));
        badge.setMarginEnd(dp(10));
        line.addView(symbol,badge);
        boolean stack=getResources().getConfiguration().fontScale>1.1f ||
            getResources().getConfiguration().screenWidthDp<380 || value.length()>12;
        LinearLayout labels=stack?column():row();
        labels.addView(text(title,16,INK,true),new LinearLayout.LayoutParams(stack?-1:0,-2,stack?0:1));
        if(!value.isEmpty()){
            TextView current=text(value,14,MUTED,false);
            if(!stack)current.setMaxWidth(dp(112));
            else current.setPadding(0,dp(2),0,0);
            labels.addView(current);
        }
        labels.setPadding(0,0,dp(7),0);
        line.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        line.addView(end);
        line.setFocusable(true);
        line.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),null,shape(WHITE,12)));
        line.setOnClickListener(v->{gentleFeedback(v);action.run();});
        add(group,line,0);
    }

    private void styleSwitch(Switch toggle){
        toggle.setSwitchMinWidth(dp(46));
        toggle.setMinHeight(dp(48));
        toggle.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        toggle.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},
            new int[]{role==Role.COACH?0xff167762:0xffcc4f08,dark?0xff5d7290:0xff8194af}));
    }

    private void appearanceSettings(String[] modes,String[] themes,int initial,int size){
        page("Оформление",this::settings);
        settingsVisible=true;
        int[] sizes={0,115,130,150};
        int[] selected={initial,size==150?3:size==130?2:size==115?1:0};
        String[][] labels={{"Система","Светлая","Тёмная","Снежная"},{"Авто","115%","130%","150%"}};
        String[] headings={"Тема","Размер текста"};
        Button[][] buttons=new Button[2][4];
        LinearLayout sample=column();
        sample.setPadding(dp(18),dp(18),dp(18),dp(18));
        TextView caption=text("",14,MUTED,false);
        Runnable preview=()->{
            for(int g=0;g<2;g++)for(int j=0;j<4;j++){
                Button b=buttons[g][j];
                boolean active=selected[g]==j;
                b.setSelected(active);
                b.setTextColor(active?(dark?PAPER:Color.WHITE):INK);
                b.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(active?accentText():WHITE,14),null));
            }
            boolean night=selected[0]==2||selected[0]==0&&
                (getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int fill=night?0xff1e2326:selected[0]==3?0xffe6f1fc:Color.WHITE;
            int ink=night?Color.WHITE:0xff172232;
            int tint=role==Role.COACH?(night?0xff93e4ad:0xff21643c):(night?0xffff984b:0xffad4209);
            float scale=selected[1]==0?getBaseContext().getResources().getConfiguration().fontScale:sizes[selected[1]]/100f;
            caption.setText(themes[selected[0]]+" · "+Math.round(scale*100)+"%");
            sample.removeAllViews();
            sample.setBackground(shape(fill,18));
            TextView sport=text("Бокс",18,ink,true);
            sport.setCompoundDrawablesRelative(sportSymbol("Бокс",tint),null,null,null);
            sport.setCompoundDrawablePadding(dp(8));
            TextView interval=text("Сегодня · 17:00 – 18:00",16,tint,true);
            TextView place=text("Павелецкая · 60 мин",14,ink,false);
            sport.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,18*scale);
            interval.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,16*scale);
            place.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,14*scale);
            add(sample,sport,0);add(sample,interval,10);add(sample,place,5);
        };
        for(int g=0;g<2;g++){
            int group=g;
            add(body,text(headings[g],17,INK,true),20);
            int columns=getResources().getConfiguration().screenWidthDp/getResources().getConfiguration().fontScale<(g==0?380:300)?2:4;
            LinearLayout line=null;
            for(int j=0;j<4;j++){
                if(j%columns==0){line=row();add(body,line,8);}
                int index=j;
                Button b=button(labels[g][j],false,()->{selected[group]=index;preview.run();});
                buttons[g][j]=b;
                b.setTextSize(14);
                b.setPadding(dp(1),dp(8),dp(1),dp(8));
                b.setMinHeight(dp(48));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
                if(j%columns!=0)lp.setMarginStart(dp(5));
                line.addView(b,lp);
            }
        }
        add(body,text("Предпросмотр",17,INK,true),22);
        add(body,caption,4);
        add(body,sample,10);
        LinearLayout snowPanel=card(body);
        snowPanel.setPadding(dp(14),dp(2),dp(10),dp(2));
        Switch snow=new Switch(this);
        styleSwitch(snow);
        snow.setChecked(preference(SNOW_ENABLED,true));
        snow.setContentDescription("Падающий снег");
        settingsRow(snowPanel,R.drawable.ui_snowflake,"Падающий снег","",snow,snow::toggle);
        preview.run();
        add(footer,button("Применить",true,()->{
            getPreferences(MODE_PRIVATE).edit().putString("themeMode",modes[selected[0]]).putBoolean(SNOW_ENABLED,snow.isChecked()).apply();
            snowLayer.setVisibility(snow.isChecked()?View.VISIBLE:View.GONE);
            getSharedPreferences(TEXT_SCALE_PREFS,MODE_PRIVATE).edit().putInt(TEXT_SCALE_KEY,sizes[selected[1]]).apply();
            showTextTransition(sizes[selected[1]]);
        }),0);
        footer.setVisibility(View.VISIBLE);
    }

    private void settings() {
        page("Настройки",null);
        settingsVisible=true;
        nav(4);
        LinearLayout appearance=settingsGroup("Оформление");
        String[] modes={"system","light","dark","winter"};
        String[] themes={"Системная","Светлая","Тёмная","Снежная"};
        int mode=Math.max(0,java.util.Arrays.asList(modes).indexOf(getPreferences(MODE_PRIVATE).getString("themeMode",BuildConfig.COACH_EDITION?"winter":"system")));
        int size=getSharedPreferences(TEXT_SCALE_PREFS,MODE_PRIVATE).getInt(TEXT_SCALE_KEY,0);
        Runnable customize=()->appearanceSettings(modes,themes,mode,size);
        settingsRow(appearance,R.drawable.ui_sun_moon,"Тема",themes[mode],customize);
        settingsRow(appearance,R.drawable.ui_type,"Размер текста",size==0?"Системный":size+"%",customize);
        Switch snow=new Switch(this);
        snow.setContentDescription("Падающий снег");
        snow.setMinHeight(dp(48));
        styleSwitch(snow);

        snow.setChecked(preference(SNOW_ENABLED,true));
        snow.setOnCheckedChangeListener((v,enabled)->{
            getPreferences(MODE_PRIVATE).edit().putBoolean(SNOW_ENABLED,enabled).apply();
            snowLayer.setVisibility(enabled?View.VISIBLE:View.GONE);
        });
        settingsRow(appearance,R.drawable.ui_snowflake,"Падающий снег","",snow,snow::toggle);
        Switch mountains=new Switch(this);
        mountains.setContentDescription("Горный фон");
        styleSwitch(mountains);
        mountains.setChecked(preference("mountainScene",true));
        mountains.setOnCheckedChangeListener((v,enabled)->{
            getPreferences(MODE_PRIVATE).edit().putBoolean("mountainScene",enabled).apply();
            decorateScene((View)root.getParent());
        });
        if(role!=Role.ADMIN)settingsRow(appearance,R.drawable.ui_mountains,"Горный фон","",mountains,mountains::toggle);
        if(role!=Role.ADMIN)settingsRow(appearance,R.drawable.ui_life_buoy,"Урок с Рико",lessonCount()+" видео",this::openGuide);
        LinearLayout options=settingsGroup("Звук и активность");
        settingsRow(options,R.drawable.ui_bell_ring,"Уведомления Android",
            getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()?"Вкл":"Выкл",this::notificationSettings);
        settingsRow(options,R.drawable.ui_vibrate,"Звук и вибрация","",this::feedbackSettings);
        settingsRow(options,R.drawable.ui_chats,"Звук в чате",preference("chatSound",true)?TONES[selectedTone()]:"Без звука",this::chatSettings);
        if(role!=Role.ADMIN){
            settingsRow(options,R.drawable.ui_calendar_days,"Виджет на главный экран","Выбрать размер · 2×2, 4×1, 4×2",this::pinTempoWidget);
        }
        if(role!=Role.ADMIN)settingsRow(options,R.drawable.ui_steps,"Шагомер",PhoneSteps.running?"Вкл":"Выкл",()->{page("Шаги и калории",this::settings);nav(4);activityPanel();});
        LinearLayout accountPanel=settingsGroup("Аккаунт");
        if(role!=Role.ADMIN)settingsRow(accountPanel,R.drawable.ui_shield_check,"Телефон аккаунта","Привязать или сменить номер",()->accountPhone(this::settings));
        settingsRow(accountPanel,R.drawable.ui_shield_check,"Приватность и вход","",this::privacySettings);
        settingsRow(accountPanel,R.drawable.ui_headset,"Поддержка","",()->openThread("support","","Поддержка",this::settings));
        if(role!=Role.ADMIN){
            LinearLayout updates=card(body);
            LinearLayout top=row();
            ImageView mascot=new ImageView(this); brandIcon(mascot); mascot.setClipToOutline(true);
            LinearLayout.LayoutParams portrait=new LinearLayout.LayoutParams(dp(46),dp(46));
            portrait.rightMargin=dp(10);
            top.addView(mascot,portrait);
            TextView version=text("Версия "+BuildConfig.VERSION_NAME,16,INK,true);
            LinearLayout info=column();
            add(info,text(getString(R.string.app_name),17,INK,true),0);
            version.setTextSize(13);
            version.setTextColor(MUTED);
            add(info,version,2);
            top.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            TextView status=text("",14,MUTED,false);
            Button check=button("Проверить",false,()->{});
            check.setMinHeight(dp(48));
            check.setContentDescription("Проверить обновления");
            check.setOnClickListener(v->checkAppUpdate(check,status));
            add(updates,top,0);
            check.setText("Проверить обновления");
            add(updates,check,12);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            status.setVisibility(View.GONE);
            status.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){}
                public void afterTextChanged(android.text.Editable s){status.setVisibility(s.length()==0?View.GONE:View.VISIBLE);}
            });
            add(updates,status,6);
        }
        logoutButton(accountPanel);
    }

    private void feedbackSettings(){
        page("Звук и вибрация",this::settings);
        LinearLayout feedbackPanel=card(body);
        sectionHeading(feedbackPanel,"Вибрация при касании",R.drawable.ui_vibrate);
        TextView status=text("",15,MUTED,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(feedbackPanel,status,10);
        Button choice=button("Разрешить вибрацию",true,()->{
            if(preference(HAPTIC_CHOICE,false))setTouchChoice(false);
            else requestTouchFeedback();
        });
        Button test=button("Тест вибрации",true,()->testVibration(status));
        Button system=button("Настройки вибрации Android",false,this::openVibrationSettings);
        add(feedbackPanel,test,14);
        add(feedbackPanel,system,8);
        add(feedbackPanel,choice,8);
        LinearLayout strength=column();
        add(feedbackPanel,strength,8);
        preferenceSwitch(strength,"Усиленный отклик","Увеличивает силу вибрации","strongFeedback",false,checked->{});
        refreshHaptics=()->{
            boolean supported=hasMotor();
            boolean allowed=preference(HAPTIC_CHOICE,false);
            boolean ready=supported&&allowed&&systemTouchEnabled();
            status.setText(!supported?"Вибромотор недоступен на этом устройстве.":touchState()==0?
                "Отклик на касания выключен в Android. Включите его в настройках телефона.":!allowed?
                "Разрешите лёгкую вибрацию при нажатии кнопок и выборе времени.":!ready?
                "Android не сообщает состояние вибрации. Проверьте отклик тестом.":
                "Отклик разрешён. Проверьте вибрацию кнопкой ниже.");
            choice.setEnabled(supported);
            choice.setText(allowed?"Отключить в приложении":"Разрешить вибрацию");
            choice.setBackgroundTintList(ColorStateList.valueOf(allowed?PALE:accentText()));
            choice.setTextColor(allowed?accentText():dark?PAPER:Color.WHITE);
            test.setVisibility(supported&&allowed&&touchState()!=0?View.VISIBLE:View.GONE);
            system.setVisibility(supported?View.VISIBLE:View.GONE);
            strength.setVisibility(ready?View.VISIBLE:View.GONE);
        };
        refreshHaptics.run();
        LinearLayout audio=card(body);
        sectionHeading(audio,"Звук",R.drawable.ui_bell_ring);
        preferenceSwitch(audio,"Звук выбора времени","Щелчок при выборе часа и минут","timePickerSound",true,checked->{});
    }

    private void notificationSettings(){
        page("Уведомления",this::settings);
        alertPanel(false);
        if(role==Role.ATHLETE && !BuildConfig.COACH_EDITION){
            LinearLayout reminders=card(body);
            sectionHeading(reminders,"Напоминания",R.drawable.ui_bell_ring);
            android.widget.Switch reminder=new android.widget.Switch(this);
            reminder.setText("Идеи для тренировок");
            reminder.setTextColor(INK);
            reminder.setTextSize(16);
            reminder.setMinHeight(dp(48));
            reminder.setSwitchPadding(dp(12));
            reminder.setThumbTintList(choiceColors());
            reminder.setChecked(TrainingReminder.enabled(this));
            reminder.setOnCheckedChangeListener((view,enabled)->{
                TrainingReminder.enable(this,enabled);
                if(enabled&&android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},98);
            });
            add(reminders,reminder,0);
            add(reminders,text("Каждый день около 17:00 и 19:00 МСК",14,MUTED,false),6);
        }
    }

    private void chatSettings(){
        page("Чаты",this::settings);
        LinearLayout sound=card(body);
        sectionHeading(sound,"Звук в чате",R.drawable.ui_chats);
        preferenceSwitch(sound,"Звук сообщений","При получении сообщения в открытом чате","chatSound",true,checked->{
            if(!checked)stopMessageSound();
        });
        settingsRow(sound,R.drawable.ui_bell_ring,"Мелодия в чате",TONES[selectedTone()],this::chooseChatTone);
        LinearLayout background=card(body);
        sectionHeading(background,"Уведомления Android",R.drawable.ui_bell_ring);
        add(background,button("Тест уведомления",false,this::showTestNotification),8);
        settingsRow(background,R.drawable.ui_chats,"Звук вне чата","Системные настройки уведомлений",this::openChatNotificationSettings);
    }

    private static final String[] TONES={"Мягкий звон","Две капли","Короткий сигнал","Снежинки","Рассвет","Маримба","Северное сияние"};
    private static final int[] TONE_AUDIO={R.raw.chat_soft_chime,R.raw.chat_two_drops,R.raw.chat_notification,R.raw.chat_snow,R.raw.chat_dawn,R.raw.chat_wood,R.raw.chat_aurora};
    private int selectedTone(){
        int index=getPreferences(MODE_PRIVATE).getInt("chatTone",0);
        return index>=0 && index<TONES.length?index:0;
    }
    private void chooseChatTone(){
        int[] choice={selectedTone()};
        android.app.Dialog dialog=new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel=column();
        panel.setBackground(shape(WHITE,26));
        panel.setPadding(dp(16),dp(14),dp(16),dp(16));
        LinearLayout header=row(), copy=column();
        header.setGravity(Gravity.CENTER_VERTICAL);
        add(copy,text("Мелодия в чате",21,INK,true),0);
        add(copy,text("Нажмите для прослушивания. Сохраните выбор для чата и уведомлений.",14,MUTED,false),4);
        header.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(mascotView(3),new LinearLayout.LayoutParams(dp(58),dp(64)));
        add(panel,header,0);
        ScrollView list=new ScrollView(this);
        LinearLayout rows=column();
        list.addView(rows);
        LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,-2,1);
        space.topMargin=dp(10);
        panel.addView(list,space);

        int[] colors={0xffc65312,0xff2071be,0xff008479,0xff5072c4,0xffc84463,0xff94601a,0xff8050bf};
        String[] times={"0,6","0,4","0,3","1,9","2,1","1,5","2,4"};
        LinearLayout[] items=new LinearLayout[TONES.length];
        View[] marks=new View[TONES.length];
        Runnable highlight=()->{
            for(int i=0;i<items.length;i++){
                boolean selected=choice[0]==i;
                items[i].setSelected(selected);
                items[i].setBackground(selected?shape(dark?0xff462d20:0xffffecdc,16):null);
                GradientDrawable circle=shape(selected?0xffff852e:Color.TRANSPARENT,12);
                circle.setStroke(dp(2),selected?0xffff852e:dark?0xff688098:0xffc4d2df);
                marks[i].setBackground(circle);
                marks[i].invalidate();
            }
        };
        for(int i=0;i<items.length;i++){
            int index=i;
            LinearLayout item=items[i]=row();
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(10),dp(8),dp(12),dp(8));
            item.setMinimumHeight(dp(56));
            item.setFocusable(true);
            item.setContentDescription(TONES[i]+", "+times[i]+" с. Прослушать");
            View wave=new View(this){
                final android.graphics.Paint pen=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(android.graphics.Canvas canvas){
                    super.onDraw(canvas);
                    pen.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                    pen.setStrokeWidth(dp(2));
                    pen.setColor(dark?Color.WHITE:colors[index]);
                    boolean playing=choice[0]==index && messageSound!=null && messageSound.isPlaying();
                    for(int k=0;k<5;k++){
                        double phase=k*1.72+index*.8+(playing?android.os.SystemClock.uptimeMillis()*.014:0);
                        float h=dp(3)+(float)(dp(6)*(.5+.5*Math.cos(phase)));
                        float x=getWidth()/2f+(k-2)*dp(4);
                        canvas.drawLine(x,getHeight()/2f-h,x,getHeight()/2f+h,pen);
                    }
                    if(playing)postInvalidateOnAnimation();
                }
            };
            wave.setBackground(shape((colors[i]&0xffffff)|(dark?0x99000000:0x1d000000),12));
            item.addView(wave,new LinearLayout.LayoutParams(dp(38),dp(38)));
            TextView label=text(TONES[i],16,INK,true);
            label.setPadding(dp(12),0,dp(4),0);
            item.addView(label,new LinearLayout.LayoutParams(0,-2,1));
            TextView duration=text(times[i]+" с",13,MUTED,false);
            duration.setPadding(0,0,dp(12),0);
            item.addView(duration);
            marks[i]=new View(this){
                final android.graphics.Paint pen=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(android.graphics.Canvas canvas){
                    if(choice[0]!=index)return;
                    pen.setColor(0xff15243e);
                    pen.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                    pen.setStrokeWidth(dp(2));
                    float w=getWidth();
                    canvas.drawLine(.26f*w,.51f*w,.43f*w,.68f*w,pen);
                    canvas.drawLine(.43f*w,.68f*w,.75f*w,.33f*w,pen);
                }
            };
            item.addView(marks[i],new LinearLayout.LayoutParams(dp(22),dp(22)));
            item.setOnClickListener(v->{
                choice[0]=index;
                highlight.run();
                playMessageSound(index);
                wave.invalidate();
                revealElement(marks[index],0,160);
            });
            add(rows,item,2);
        }
        highlight.run();
        actionPair(panel,button("Отмена",false,dialog::dismiss),button("Сохранить",true,()->{
            getPreferences(MODE_PRIVATE).edit().putInt("chatTone",choice[0]).apply();
            boolean applied=ChatNotificationJob.selectAlert(this,TONE_AUDIO[choice[0]],TONES[choice[0]]);
            dialog.dismiss();
            chatSettings();
            String result="Сохранено · "+TONES[choice[0]];
            if(!preference("chatSound",true))result+=". Звук в чате выключен";
            if(!applied)result+=". Проверьте звук в настройках Android";
            android.widget.Toast.makeText(this,result,android.widget.Toast.LENGTH_LONG).show();
        }),10);
        dialog.setContentView(panel);
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        dialog.setOnDismissListener(d->stopMessageSound());
        dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(440),getResources().getDisplayMetrics().widthPixels-dp(28)),-2);
        list.post(()->list.scrollTo(0,Math.max(0,items[choice[0]].getTop()-dp(80))));
    }

    private void privacySettings(){
        page("Приватность и вход",this::settings);
        LinearLayout security = card(body);
        sectionHeading(security,"Защита приложения",R.drawable.ui_fingerprint);
        add(security,text("При входе можно использовать код приложения или настроенную биометрию Android.",15,MUTED,false),6);

        if (preference("appCodeConfigured",false)) {
            add(security,button("Изменить PIN-код",false,()->{
                if (!entryVerified || !foreground || appLock!=null || credentialSuccess!=null) return;
                changingPin=true;
                showCodeStep(2,"");
            }),12);
        }

        LinearLayout privacy=card(body);
        sectionHeading(privacy,"Приватность",R.drawable.ui_fingerprint);
        add(privacy,text("Цель и подготовку видит тренер в личном чате. Запрос на удаление аккаунта рассматривает поддержка.",14,MUTED,false),6);
        add(privacy,button("История поиска метро",false,this::searchHistory),8);
        add(privacy,button("Политика конфиденциальности",false,()->showUsageTerms(this::privacySettings)),8);
        add(privacy,button("Запросить удаление аккаунта",false,()->themedDialog()
            .setTitle("Запросить удаление аккаунта?")
            .setMessage("Запрос будет отправлен в поддержку. Там подскажут, как подтвердить удаление.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Отправить запрос",(d,w)->{
                SvoyApi client=api;
                request(()->client.json("/api/support",obj("text","Прошу удалить мой аккаунт и связанные персональные данные.")),
                    result->openThread("support","","Поддержка",this::privacySettings));
            }).show()),8);

    }

    private boolean preference(String key,boolean defaultValue) {
        return getPreferences(MODE_PRIVATE).getBoolean(key,defaultValue);
    }

    private void preferenceSwitch(LinearLayout panel,String title,String hint,String key,boolean fallback,Result<Boolean> change) {
        Switch control=new Switch(this);
        control.setText(title);
        if(SNOW_ENABLED.equals(key))control.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        control.setTextSize(16);
        control.setSwitchPadding(dp(12));
        control.setTextColor(INK);
        int[][] states = {{android.R.attr.state_checked}, {}};
        control.setThumbTintList(new ColorStateList(states,new int[]{accentText(),MUTED}));
        control.setTrackTintList(new ColorStateList(states,new int[]{PALE,BORDER}));
        control.setMinHeight(dp(48));
        control.setChecked(preference(key,fallback));
        control.setOnCheckedChangeListener((button,checked)->{
            getPreferences(MODE_PRIVATE).edit().putBoolean(key,checked).apply();
            gentleFeedback(button);
            change.accept(checked);
        });
        add(panel,control,4);
        add(panel,text(hint,13,MUTED,false),0);
    }

    private void playMessageSound() { playMessageSound(selectedTone()); }

    private void playMessageSound(int tone) {
        stopMessageSound();
        messageSound=android.media.MediaPlayer.create(this,TONE_AUDIO[tone]);
        if (messageSound==null) return;
        messageSound.setOnCompletionListener(player->{
            if (messageSound==player) stopMessageSound();
        });
        messageSound.start();
    }

    private void stopMessageSound() {
        if (messageSound==null) return;
        messageSound.release();
        messageSound=null;
    }

    private void detail(LinearLayout panel, String label, String content) {
        if (content.isEmpty()) return;
        add(panel, text(label, 13, MUTED, false), 10);
        add(panel, text(content, 16, INK, false), 2);
    }

    private static String reviewLabel(String value) {
        switch (value) {
            case "draft": return "Не опубликована";
            case "archived": return "В архиве";
            case "pending": return "На проверке";
            case "approved": return "Опубликована";
            case "changes": return "На доработке";
            default: return value;
        }
    }

    private static String date(long time, String format) {
        return time <= 0 ? "" : new SimpleDateFormat(format, Locale.forLanguageTag("ru"))
            .format(new Date(time));
    }

    private static String trainingDate(String iso) {
        try {
            return DateTimeFormatter.ofPattern("d MMMM, HH:mm", Locale.forLanguageTag("ru"))
                .withZone(ZoneId.of("Europe/Moscow")).format(Instant.parse(iso)) + " (МСК)";
        } catch (Exception ignored) {
            return "";
        }
    }

    private void openTrainingSchedule(boolean onlyAwaitingReply) {
        openTrainingSchedule(onlyAwaitingReply,this::home);
    }
    private void openTrainingSchedule(boolean onlyAwaitingReply,Runnable previousPage) {
        updateState(() -> {
            page(onlyAwaitingReply?"Заявки на тренировку":"Расписание",previousPage);
            renderTrainingSchedule(onlyAwaitingReply?ScheduleView.REQUESTS:ScheduleView.ALL,()->openTrainingSchedule(onlyAwaitingReply,previousPage));
        });
    }

    private enum ScheduleView { ACTIVITY, ALL, REQUESTS }

    private void renderTrainingSchedule(ScheduleView view,Runnable returnToSchedule){
        boolean onlyAwaitingReply=view==ScheduleView.REQUESTS;
        JSONArray items = list(state,"bookings");
        java.util.List<JSONObject> upcoming=new java.util.ArrayList<>(),history=new java.util.ArrayList<>();
        Instant now=Instant.now();
        Instant historyStart=now.atZone(MOSCOW).toLocalDate().minusDays(6).atStartOfDay(MOSCOW).toInstant();
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)continue;
            String status=value(item,"status");
            if(onlyAwaitingReply && !"pending".equals(status))continue;
            JSONObject lesson=item.optJSONObject("lesson");
            Instant start=scheduleStart(item);
            boolean active=("confirmed".equals(status)||"pending".equals(status))
                &&(lesson==null||!lesson.optBoolean("finished"))
                &&start.plusSeconds(60L*Math.max(1,item.optInt("durationMinutes",120))).isAfter(now);
            if(active)upcoming.add(item);
            else if(view!=ScheduleView.ACTIVITY || (!start.isBefore(historyStart)&&!start.isAfter(now)))history.add(item);
        }
        java.util.Comparator<JSONObject> byTime=java.util.Comparator.comparing(this::scheduleStart);
        upcoming.sort(byTime);
        history.sort(byTime.reversed());
        if(view==ScheduleView.ACTIVITY){
            recentScheduleCard("Ближайшие",upcoming,"Пока нет запланированных тренировок",returnToSchedule);
            recentScheduleCard("История за 7 дней",history,"За последние 7 дней тренировок не было",returnToSchedule);
            add(body,button("Вся история и расписание",false,()->openTrainingSchedule(false,returnToSchedule)),10);
            return;
        }
        LinearLayout panel=card(body);
        boolean empty=upcoming.isEmpty()&&history.isEmpty();
        if(view==ScheduleView.ALL){
            java.util.List<JSONObject> pending=new java.util.ArrayList<>();
            for(JSONObject booking:upcoming)if("pending".equals(value(booking,"status")))pending.add(booking);
            upcoming.removeAll(pending);
            scheduleSection(panel,"Подтверждённые тренировки",upcoming,returnToSchedule);
            scheduleSection(panel,"Ждут подтверждения",pending,returnToSchedule);
        }else scheduleSection(panel,"Ближайшие",upcoming,returnToSchedule);
        scheduleSection(panel,"История",history,returnToSchedule);
        if (empty) add(panel,text(onlyAwaitingReply?"Нет заявок, ожидающих подтверждения."
            :"Запланированных тренировок пока нет.",14,MUTED,false),0);
    }

    private void recentScheduleCard(String title,java.util.List<JSONObject> rows,String empty,Runnable previous){
        LinearLayout panel=card(body);
        if(rows.isEmpty()){
            TextView heading=text(title,17,INK,true);
            androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
            add(panel,heading,0);
            add(panel,text(empty,14,MUTED,false),8);
        }else scheduleSection(panel,title,rows,previous);
    }

    private Instant scheduleStart(JSONObject item){
        try{return Instant.parse(value(item,"time"));}
        catch(java.time.format.DateTimeParseException invalid){return Instant.EPOCH;}
    }

    private long visitQrAvailableAt(JSONObject visit){
        long advertised=visit.optLong("qrAvailableAt",0);
        if(advertised>0)return advertised;
        Instant start=scheduleStart(visit);
        return start.equals(Instant.EPOCH)?0:start.toEpochMilli()-5*60*1000L;
    }

    private boolean visitQrPending(JSONObject visit){
        return !visit.optBoolean("checked") && !visit.optBoolean("finished") &&
            (visit.optBoolean("qrPending") || visitQrAvailableAt(visit)>System.currentTimeMillis());
    }

    private boolean visitHasQr(JSONObject visit){
        return !visitQrPending(visit) && !value(visit,"qr").isEmpty();
    }

    private void scheduleSection(LinearLayout panel,String label,java.util.List<JSONObject> rows,Runnable previous){
        if(rows.isEmpty())return;
        TextView heading=text(label+" · "+rows.size(),17,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        add(panel,heading,panel.getChildCount()==0?0:18);
        for(JSONObject item:rows){
            String name=role==Role.COACH?value(item,"athleteName"):value(bookingCoach(item),"name");
            if(role==Role.COACH && name.isEmpty())name=value(item.optJSONObject("athlete"),"name");
            String sport=sessionSport(item);
            String title=sport.isEmpty()?"Тренировка":sport;
            String date=trainingDate(value(item,"time"));
            LinearLayout row=contactRow(name.isEmpty()?title:name+" · "+title,
                date.isEmpty()?"Время уточняется":date,"",false);
            LinearLayout copy=(LinearLayout)row.getChildAt(1);
            boolean urgent=needsBookingReply(item);
            add(copy,text(bookingStatusLabel(item),13,urgent?accentText():MUTED,urgent),3);
            ImageView arrow=new ImageView(this);
            arrow.setImageDrawable(icon(R.drawable.ui_back,MUTED));
            arrow.setRotation(180);
            row.addView(arrow,new LinearLayout.LayoutParams(dp(18),dp(18)));
            row.setPadding(dp(8),dp(10),dp(8),dp(10));
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(PAPER,16),null));
            row.setFocusable(true);
            row.setOnClickListener(v->{gentleFeedback(v);booking(item,rememberPosition(previous));});
            add(panel,row,8);
        }
    }

    private boolean needsBookingReply(JSONObject item) {
        if (!"pending".equals(value(item,"status"))) return false;
        String own=value(state.optJSONObject("user"),"id");
        if (own.isEmpty() || (!own.equals(value(item,"coachId")) && !own.equals(value(item,"athleteId")))) return false;
        JSONArray agreed=list(item,"agreed");
        for (int index=0;index<agreed.length();index++) {
            if (own.equals(agreed.optString(index))) return false;
        }
        return true;
    }

    private String bookingStatusLabel(JSONObject item) {
        JSONObject lesson=item.optJSONObject("lesson");
        if(lesson!=null && lesson.optBoolean("finished"))return "Завершена";
        switch (value(item,"status")) {
            case "pending": return needsBookingReply(item)?"Ждёт вашего ответа":"Ждёт ответа второго участника";
            case "confirmed": return "Подтверждена";
            case "cancelled": return "Отменена";
            case "declined": return "Отклонена";
            case "expired": return "Время предложения истекло";
            default: return "Статус не указан";
        }
    }

    private void openBookingFromChat(String id, Runnable back) {
        updateState(()->{
            JSONArray bookings=list(state,"bookings");
            for (int i=0;i<bookings.length();i++) {
                JSONObject item=bookings.optJSONObject(i);
                if (id.equals(value(item,"id"))) {
                    booking(item,back);
                    return;
                }
            }
            message("Предложение о тренировке недоступно.");
        });
    }

    private JSONObject bookingCoach(JSONObject booking) {
        String id=value(booking,"coachId");
        JSONObject profile=catalogCoach(id);
        if(profile!=null)return profile;
        JSONObject own=state.optJSONObject("ownCoach");
        if(!id.isEmpty()&&id.equals(value(own,"id")))return own;
        return booking==null?null:booking.optJSONObject("coach");
    }

    private JSONObject bookingForMessage(JSONObject message,String peer) {
        JSONObject training=message.optJSONObject("training");
        if(training==null)return null;
        JSONObject match=null;
        int matches=0;
        JSONArray bookings=list(state,"bookings");
        for(int i=0;i<bookings.length();i++){
            JSONObject booking=bookings.optJSONObject(i);
            if(!peer.equals(value(booking,"coachId"))&&!peer.equals(value(booking,"athleteId")))continue;
            if(value(message,"id").equals(value(booking,"id")))return booking;
            if(value(training,"time").equals(value(booking,"time"))){
                match=booking;
                matches++;
            }
        }
        return matches==1?match:null;
    }

    private void bookingMap(JSONObject coach,String place) {
        bookingMap(coach,place,currentDestination(this::home));
    }

    private void bookingMap(JSONObject coach,String place,Runnable previous) {
        JSONArray point=coach==null?null:coach.optJSONArray("trainingPoint");
        boolean exact=point!=null&&point.length()==2&&Double.isFinite(point.optDouble(0))
            &&Double.isFinite(point.optDouble(1))&&Math.abs(point.optDouble(0))<=90&&Math.abs(point.optDouble(1))<=180;
        String location=exact?point.optDouble(0)+","+point.optDouble(1):"Москва, "+place;
        page("Место встречи · 2ГИС",previous);
        currentRoute=()->()->bookingMap(coach,place,previous);
        LinearLayout destination=card(body);
        sectionHeading(destination,"Место встречи",R.drawable.ui_search);
        add(destination,text(place.isEmpty()?location:place,19,INK,true),8);
        if(!exact)add(destination,text("Указан район или станция метро. Точный адрес уточните у тренера.",14,MUTED,false),5);
        if(exact){
            trainingLocation(destination,coach);
        } else {
            add(destination,button("Найти в 2ГИС",true,()->openExternalMap(
                "https://2gis.ru/moscow/search/"+Uri.encode(location))),12);
            add(destination,cityMapButton(()->bookingMap(coach,place,previous)),8);
        }
    }

    private void openExternalMap(String url){
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
        catch(android.content.ActivityNotFoundException error){message("Нет приложения для открытия этой карты.");}
    }

    static String twoGisPoint(double latitude,double longitude){
        return "https://2gis.ru/moscow/search/"+Uri.encode(latitude+","+longitude)
            +"?m="+Uri.encode(longitude+","+latitude+"/16");
    }

    private void calendarEvent(JSONObject item,String place){
        long start=scheduleStart(item).toEpochMilli();
        String sport=sessionSport(item);
        Intent event=new Intent(Intent.ACTION_INSERT,CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE,sport.isEmpty()?"Тренировка":"Тренировка · "+sport)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME,start)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME,start+60000L*Math.max(1,item.optInt("durationMinutes",120)))
            .putExtra(CalendarContract.Events.EVENT_LOCATION,place);
        try{startActivity(event);}
        catch(android.content.ActivityNotFoundException | SecurityException unavailable){
            android.widget.Toast.makeText(this,"Не удалось открыть календарь телефона",android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void booking(JSONObject item) {
        booking(item,currentDestination(this::home));
    }

    private void booking(JSONObject item,Runnable back) {
        page("Тренировка",back);
        currentRoute=()->()->booking(item,back);
        if (role==Role.ATHLETE&&account!=null) nav(0);
        LinearLayout panel = card(body);
        JSONObject coach=bookingCoach(item);
        if(role==Role.COACH){
            String athlete=value(item,"athleteName");
            if(athlete.isEmpty())athlete=value(item.optJSONObject("athlete"),"name");
            add(panel,contactRow(athlete.isEmpty()?"Спортсмен":athlete,sessionSport(item),"",false),0);
        }else if(coach!=null){
            String name=value(coach,"name");
            add(panel,contactRow(name,value(coach,"sport"),coachPhoto(coach),false),0);
        }
        String place=value(coach,"place");
        String meeting=value(item,"adminDetails");
        String status=value(item,"status");
        JSONObject previous=item.optJSONObject("previous");
        boolean updated=previous!=null && !value(previous,"time").equals(value(item,"time"));
        add(panel,text(bookingStatusLabel(item),14,accentText(),true),10);
        add(panel,text(trainingDate(value(item,"time")),19,INK,true),5);
        if("confirmed".equals(status)&&item.optJSONObject("lesson")==null&&scheduleStart(item).isAfter(Instant.now()))
            settingsRow(panel,R.drawable.ui_calendar_days,"Добавить в календарь","",()->calendarEvent(item,place));
        if(updated&&"pending".equals(status))detail(panel,"Предыдущее время",trainingDate(value(previous,"time")));

        LinearLayout conditions=card(body);
        sectionHeading(conditions,"Условия занятия",R.drawable.ui_clipboard_list);
        String price=value(item,"price");
        if(price.isEmpty())price=value(item,"total");
        bookingInfoRow(conditions,"Стоимость",price.isEmpty()?"Уточняется":price+" ₽");
        bookingInfoRow(conditions,"Длительность",item.optInt("durationMinutes",120)+" мин");
        bookingInfoRow(conditions,"Формат",item.optBoolean("group")?"Групповая":"Личная");

        LinearLayout location=card(body);
        sectionHeading(location,"Место встречи",R.drawable.ui_place_pin);
        add(location,text(place.isEmpty()?"Уточните в чате":place,16,INK,true),8);
        if(!meeting.isEmpty())detail(location,"Как добраться",meeting);
        if(!place.isEmpty())settingsRow(location,R.drawable.ui_search,"На карте","",()->bookingMap(coach,place));

        LinearLayout actions=card(body);
        sectionHeading(actions,"Действия",R.drawable.ui_clipboard_list);
        if(role==Role.ATHLETE&&"confirmed".equals(status)
                &&(item.optJSONObject("lesson")==null||!item.optJSONObject("lesson").optBoolean("finished"))){

            settingsRow(actions,R.drawable.ui_chats,"Контакт тренера","",()->openBookingContact(value(item,"id"),value(item,"coachId"),value(coach,"name"),value(coach,"sport"),()->booking(item,back)));
        }
        if(role==Role.ATHLETE&&"confirmed".equals(status)&&item.optJSONObject("lesson")==null&&!value(item,"coachId").isEmpty())
            add(actions,attendanceButton(item,value(item,"coachId")),10);
        if(item.optJSONObject("lesson")!=null){
            lessonControls(actions,value(item,"id"),item.optJSONObject("lesson"),value(coach,"name"),()->openBookingFromChat(value(item,"id"),back));
            return;
        }
        if(role==Role.COACH&&"confirmed".equals(status)&&!value(item,"id").isEmpty())
            add(actions,visitScanButton(item),10);
        if (needsBookingReply(item)) {
            bookingAction(actions,item,updated?"Принять новое время":"Принять тренировку","accept",back);
        }
        if (role==Role.COACH && "pending".equals(status)) {
            add(actions,button("Предложить другое время",false,()->proposeBookingTime(item,back)),12);
        }
        if ("pending".equals(status) || "confirmed".equals(status)) {
            LinearLayout management=card(body);
            if(role==Role.ATHLETE){
                settingsRow(management,R.drawable.ui_calendar_days,"Отменить запись","",()->themedDialog()
                        .setTitle("Отменить запись?")
                        .setMessage("Тренер получит уведомление об отмене.")
                        .setNegativeButton("Оставить запись",null)
                        .setPositiveButton("Отменить запись",(confirm,which)->{
                            SvoyApi client=api;
                            request(()->client.json("/api/respond",obj("id",value(item,"id"),
                                "version",item.optInt("version"),"action","cancel")),r->back.run());
                        }).show());
            }else bookingAction(management,item,"Отменить","cancel",back);
        }
        if(actions.getChildCount()==1)body.removeView(actions);
    }

    private void bookingInfoRow(LinearLayout panel,String label,String content){
        LinearLayout line=row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(38));
        line.addView(text(label,14,MUTED,false),new LinearLayout.LayoutParams(0,-2,1));
        line.addView(text(content,15,INK,true),new LinearLayout.LayoutParams(-2,-2));
        add(panel,line,3);
    }

    private void proposeBookingTime(JSONObject item,Runnable back) {
        int price=item.optInt("price",-1);
        if (price<0) {
            message("Стоимость тренировки недоступна.");
            return;
        }
        Instant original;
        try {
            original=Instant.parse(value(item,"time"));
        } catch (java.time.format.DateTimeParseException error) {
            message("Не удалось прочитать время тренировки.");
            return;
        }
        showTrainingPicker(original.atZone(MOSCOW).toLocalDate(),true,null,null,null,false,item.optInt("durationMinutes",120),
            price+" ₽ · Спортсмену нужно подтвердить перенос.",original,(date,time)->{
            Instant proposed=date.atTime(time).atZone(MOSCOW).toInstant();
            if (proposed.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
                .equals(original.truncatedTo(java.time.temporal.ChronoUnit.MINUTES))) {
                message("Выберите другое время.");
                return;
            }
            String iso=proposed.toString();
            String id=value(item,"id");
            SvoyApi current=api;
            request(()->current.json("/api/respond",obj(
                "id",id,"action","propose","time",iso,"price",price,"version",item.optInt("version"))),
                result->openBookingFromChat(id,back));
        });
    }

    private void bookingAction(LinearLayout panel,JSONObject item,String label,String action,Runnable back) {
        String id=value(item,"id");
        submit(panel,label,action.equals("accept"),"/api/respond",
            ()->obj("id",id,"action",action,"version",item.optInt("version")),
            result->openBookingFromChat(id,back));
    }

    private java.util.function.Supplier<Runnable> searchRoute(Runnable render){
        return ()->{
            JSONArray centers=searchStops;
            String sport=chosenSport, station=chosenStation, place=practicePlace;
            int radius=searchRadius;
            boolean editing=editingPreferredSport;
            Runnable origin=sportOrigin;
            return ()->{
                searchStops=centers;chosenSport=sport;chosenStation=station;practicePlace=place;searchRadius=radius;
                editingPreferredSport=editing;sportOrigin=origin;
                render.run();
            };
        };
    }

    private void pickSport() {
        page(editingPreferredSport?"Вид спорта":"1 из 3 · Спорт", editingPreferredSport?()->{
            editingPreferredSport=false;
            profile();
        }:sportOrigin==null?this::home:sportOrigin);
        currentRoute=searchRoute(this::pickSport);
        if (account!=null) nav(0);
        sportPage(chosenSport,sport->{chosenSport=sport;finishSportChoice();});
    }

    private void pickStation() {
        page("2 из 3 · Метро",this::pickSport);
        currentRoute=searchRoute(this::pickStation);
        JSONArray draft=new JSONArray();
        for(int i=0;i<searchStops.length();i++)draft.put(searchStops.opt(i));
        add(body,button("Найти метро рядом · 2 км",false,()->chooseStops(draft,false,true,true,stops->{
            searchStops=stops;
            chosenStation=primaryStop(stops,"name");pickRadius();
        })),6);
        if (account!=null) nav(0);
        JSONObject stations=athleteCatalog.optJSONObject("stations");
        if (stations==null) {message("Список станций недоступен.");return;}
        JSONObject lines=athleteCatalog.optJSONObject("lines");
        java.util.ArrayList<String> choices=new java.util.ArrayList<>();
        stations.keys().forEachRemaining(choices::add);
        choices.sort(java.text.Collator.getInstance(Locale.forLanguageTag("ru")));
        java.util.Set<String> selected=new java.util.LinkedHashSet<>();
        for(int i=0;i<draft.length();i++)selected.add(value(draft.optJSONObject(i),"name"));
        LinearLayout search=column();
        search.setPadding(dp(16),dp(8),dp(16),0);
        root.addView(search,root.indexOfChild(scroll),new LinearLayout.LayoutParams(-1,-2));
        EditText query=field(search,lines==null?"Поиск по названию":"Поиск станции или линии","",InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        scroll.setFillViewport(false);
        LinearLayout results=column();
        add(body,results,0);
        Button more=button("Показать ещё",false,()->{});
        add(body,more,8);
        int[] limit={40};
        Button next=button("Указать радиус",true,()->{
            if(draft.length()==0)return;
            searchStops=draft;
            chosenStation=primaryStop(draft,"name");
            pickRadius();
        });
        Runnable refresh=()->{
            next.setEnabled(!selected.isEmpty());
            next.setText(selected.isEmpty()?"Выберите одну или несколько станций":"Указать радиус · "+selected.size());
        };
        refresh.run();
        add(footer,next,0);
        Runnable render=()->{
            results.removeAllViews();
            int shown=0;
            String searchText=input(query);
            boolean hasMore=false;
            for (String item:choices) {
                JSONArray routes=lines==null?null:lines.optJSONArray(item);
                if (!metroMatches(item,"",routes,searchText)) continue;
                if (shown++>=limit[0]) {
                    hasMore=true;
                    break;
                }
                LinearLayout option=row();
                option.setPadding(dp(12),dp(8),dp(12),dp(8));
                option.setMinimumHeight(dp(lines==null?48:64));
                option.setBackground(surface(selected.contains(item)?PALE:WHITE,11));
                option.setSelected(selected.contains(item));
                option.setFocusable(true);
                LinearLayout label=column();
                option.addView(label,new LinearLayout.LayoutParams(0,-2,1));
                TextView optionTitle=text(item,15,INK,true);
                if(lines==null){
                    optionTitle.setCompoundDrawablesRelative(sportSymbol(item,accentText()),null,null,null);
                    optionTitle.setCompoundDrawablePadding(dp(10));
                }
                add(label,optionTitle,0);
                if (routes!=null) {
                    LinearLayout lineInfo=row();
                    lineInfo.addView(metroLineIcons(routes),new LinearLayout.LayoutParams(-2,-2));
                    lineInfo.addView(text(metroLineLabel(routes),13,MUTED,false),new LinearLayout.LayoutParams(0,-2,1));
                    add(label,lineInfo,3);
                }
                CheckBox radio=new CheckBox(this);
                radio.setChecked(selected.contains(item));
                radio.setButtonTintList(choiceColors());
                radio.setOnClickListener(v->option.performClick());
                radio.setFocusable(false);
                radio.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                option.addView(radio,new LinearLayout.LayoutParams(dp(34),dp(32)));
                option.setOnClickListener(view->{
                    gentleFeedback(view);
                    if(selected.remove(item)){
                        for(int i=draft.length()-1;i>=0;i--)
                            if(item.equals(value(draft.optJSONObject(i),"name")))draft.remove(i);
                    }else{
                        selected.add(item);
                        draft.put(obj("name",item,"line","","coords",stations.optJSONArray(item)));
                    }
                    radio.setChecked(selected.contains(item));
                    selectOption(option,radio.isChecked(),11);
                    refresh.run();
                });
                add(results,option,5);
            }
            more.setVisibility(hasMore?View.VISIBLE:View.GONE);
            if (results.getChildCount()==0) add(results,text("Совпадений нет",15,MUTED,false),8);
        };
        more.setOnClickListener(view->{limit[0]+=40;render.run();});
        query.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {
                limit[0]=40;
                render.run();
                scroll.scrollTo(0,0);
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        render.run();
    }

    private static final java.util.Map<String,String> METRO_LINE_CODES=java.util.Map.ofEntries(
        java.util.Map.entry("Сокольническая","1"),java.util.Map.entry("Замоскворецкая","2"),
        java.util.Map.entry("Арбатско-Покровская","3"),java.util.Map.entry("Филевская","4"),
        java.util.Map.entry("Кольцевая","5"),java.util.Map.entry("Калужско-Рижская","6"),
        java.util.Map.entry("Таганско-Краснопресненская","7"),java.util.Map.entry("Калининская","8"),
        java.util.Map.entry("Солнцевская","8A"),java.util.Map.entry("Серпуховско-Тимирязевская","9"),
        java.util.Map.entry("Люблинско-Дмитровская","10"),java.util.Map.entry("Большая кольцевая линия","11"),
        java.util.Map.entry("Бутовская","12"),java.util.Map.entry("МЦК","14"),
        java.util.Map.entry("Некрасовская","15"),java.util.Map.entry("Троицкая","16"),
        java.util.Map.entry("Рублёво-Архангельская","17"),
        java.util.Map.entry("МЦД-1","D1"),java.util.Map.entry("МЦД-2","D2"),
        java.util.Map.entry("МЦД-3","D3"),java.util.Map.entry("МЦД-4","D4"));

    private boolean metroMatches(String station,String line,JSONArray codes,String query) {
        if (stationMatches(station,query)) return true;
        if (codes==null) return false;
        String label=station+" "+line+" "+metroLineLabel(codes);
        for (String word:query.trim().split("\\s+")) {
            if (word.matches("(?iu)(?:d)?[0-9]+[aа]?")) {
                String code=word.toUpperCase(Locale.ROOT).replace('А','A');
                boolean found=false;
                for (int i=0;i<codes.length();i++) found|=code.equals(codes.optString(i));
                if (!found) return false;
            } else if (!word.isEmpty() && !matches(label+" "+(label.contains("БКЛ")?"BKL":""),word)) return false;
        }
        return true;
    }

    private String metroLineLabel(JSONArray lines) {
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        for (int i=0;i<lines.length();i++) {
            String line=lines.optString(i);
            if (line.isEmpty()) continue;
            if ("11".equals(line)) labels.add("11 БКЛ");
            else if ("14".equals(line)) labels.add("14 МЦК");
            else if (line.startsWith("D")) labels.add("МЦД "+line);
            else labels.add("Линия "+line);
        }
        return android.text.TextUtils.join(" · ",labels);
    }

    private LinearLayout metroLineIcons(JSONArray lines) {
        LinearLayout row=row();
        for (int i=0;i<lines.length();i++) {
            String code=lines.optString(i);
            Bitmap bitmap=avatars.get("metro:"+code);
            if (bitmap==null) {
                try (InputStream asset=getAssets().open("metro-icons/"+code+".png")) {
                    bitmap=BitmapFactory.decodeStream(asset);
                    if (bitmap!=null) avatars.put("metro:"+code,bitmap);
                } catch (java.io.IOException ignored) {}
            }
            if (bitmap==null) continue;
            ImageView icon=new ImageView(this);
            icon.setImageBitmap(bitmap);
            icon.setContentDescription("Линия "+code);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(
                dp(18f*bitmap.getWidth()/bitmap.getHeight()),dp(18));
            size.rightMargin=dp(5);
            row.addView(icon,size);
        }
        return row;
    }

    private void pickRadius() {
        page("3 из 3 · Радиус",this::pickStation);
        currentRoute=searchRoute(this::pickRadius);
        if (role==Role.ATHLETE&&account!=null) nav(0);
        int scrollIndex=root.indexOfChild(scroll);
        scroll.removeView(body);
        root.removeView(scroll);
        root.addView(body,scrollIndex,new LinearLayout.LayoutParams(-1,0,1));
        body.setPadding(dp(4),dp(8),dp(4),dp(4));
        LinearLayout panel=column();
        panel.setPadding(dp(12),dp(9),dp(12),dp(9));
        panel.setBackground(surface(WHITE,18));
        body.addView(panel,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout heading=row();
        TextView station=text(searchCenterLabel(),16,INK,true);
        heading.addView(station,new LinearLayout.LayoutParams(0,-2,1));
        add(panel,heading,0);
        TextView distance=text("Радиус · "+searchRadius+" км",16,accentText(),true);
        add(panel,distance,6);
        SeekBar radius=new SeekBar(this);
        radius.setMin(1);
        radius.setMax(25);
        radius.setProgress(searchRadius);
        radius.setContentDescription("Радиус поиска в километрах");
        JSONObject stations=athleteCatalog.optJSONObject("stations");
        JSONArray point=searchStops.length()>0?searchStops.optJSONObject(0).optJSONArray("coords"):stations==null?null:stations.optJSONArray(chosenStation);
        String hint=searchStops.length()>1?"Радиус действует для каждой станции. На карте показана первая.":"Расстояние по прямой";
        TextView mapHint=text(hint,12,MUTED,false);
        CoachMapView map=point==null?null:new CoachMapView(this,new JSONArray(),dark,ignored->{},
            ()->mapHint.setText(hint),
            ()->mapHint.setText("Карта недоступна. Радиус поиска можно изменить ползунком."),
            obj("point",new JSONArray(java.util.Arrays.asList(point.optDouble(1),point.optDouble(0))),"radius",searchRadius),null);
        radius.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {  }
            public void onProgressChanged(SeekBar bar,int progress,boolean fromUser) {
                searchRadius=progress;
                distance.setText("Радиус · "+progress+" км");
                if (map!=null) map.radius(progress);
            }
        });
        add(panel,radius,6);
        if (map!=null) {
            map.setBackground(shape(PAPER,10));
            map.setClipToOutline(true);
            panel.addView(map,new LinearLayout.LayoutParams(-1,0,1));
            map.radius(searchRadius);

        }
        add(panel,mapHint,4);
        if(getResources().getConfiguration().screenHeightDp>440)add(footer,text("Место занятия",14,INK,true),0);
        android.widget.RadioGroup places=new android.widget.RadioGroup(this);
        places.setOrientation(LinearLayout.HORIZONTAL);
        for (String place:new String[]{"У тренера","В моём районе"}) {
            android.widget.RadioButton item=new android.widget.RadioButton(this);
            item.setId(View.generateViewId());
            item.setText(place);
            item.setTextSize(13);
            item.setMaxLines(2);
            item.setTextColor(INK);
            item.setMinHeight(dp(48));
            places.addView(item,new android.widget.RadioGroup.LayoutParams(0,-2,1));
            if (place.equals(practicePlace)) places.check(item.getId());
            item.setButtonTintList(choiceColors());
            item.setOnClickListener(view->{gentleFeedback(view);practicePlace=place;});
        }
        add(footer,places,0);
        add(footer,button("Показать тренеров",true,()->{
            catalogOrigin=currentDestination(this::pickRadius);
            showAllTrainers=false;
            favoritesOnly=false;
            catalog();
        }),3);
    }

    private int catalogDuration=60;

    private java.util.List<Integer> bookingDurations(){
        return state.optBoolean("hourlyBookingSupported")
            ? java.util.Arrays.asList(30,60,90,120) : java.util.Arrays.asList(30,90,120);
    }

    private String[] durationLabels(){
        return bookingDurations().stream().map(minutes->minutes+" минут").toArray(String[]::new);
    }

    private int selectedDuration(){
        return bookingDurations().contains(catalogDuration)?catalogDuration:120;
    }

    private int catalogSort;

    private void catalog() { catalog(0,false,0); }

    private final class CatalogSheet {
        final LinearLayout map=column();
        Runnable openFilters;
        final ScrollView listView=scroll;
        final Button toggle,filter;
        final int[] page;
        float fraction,target,lastOpen=.5f;
        android.animation.ValueAnimator motion;
        boolean dragging;
        final float[] stops={0f,1f/3f,.5f,2f/3f,.8f};
        int total;
        String points;

        CatalogSheet(int[] page,float initial){
            this.page=page;
            int index=root.indexOfChild(listView);
            root.addView(map,index,new LinearLayout.LayoutParams(-1,0,1));
            LinearLayout sheet=column();
            sheet.setBackgroundColor(WHITE);
            sheet.setPadding(dp(12),dp(10),dp(12),dp(8));
            View grip=new View(CoachActivity.this);
            grip.setBackground(shape(MUTED,3));
            grip.setAlpha(.45f);
            LinearLayout.LayoutParams gripSize=new LinearLayout.LayoutParams(dp(48),dp(5));
            gripSize.gravity=Gravity.CENTER_HORIZONTAL;
            sheet.addView(grip,gripSize);
            LinearLayout bar=row();
            toggle=button("",true,this::toggleList);
            bar.addView(toggle,new LinearLayout.LayoutParams(0,-2,1));
            filter=button("Фильтры",false,()->openFilters.run());
            LinearLayout.LayoutParams filterSize=new LinearLayout.LayoutParams(-2,-2);
            filterSize.setMarginStart(dp(8));
            bar.addView(filter,filterSize);
            add(sheet,bar,10);
            root.addView(sheet,index+1,new LinearLayout.LayoutParams(-1,-2));
            View.OnTouchListener drag=new View.OnTouchListener(){
                final int slop=android.view.ViewConfiguration.get(CoachActivity.this).getScaledTouchSlop();
                float down,start;
                int span;
                android.view.VelocityTracker speed;
                public boolean onTouch(View v,android.view.MotionEvent e){
                    int action=e.getActionMasked();
                    if(action==android.view.MotionEvent.ACTION_DOWN){
                        if(speed!=null)speed.recycle();
                        speed=android.view.VelocityTracker.obtain();
                        down=e.getRawY();
                        dragging=false;
                        span=Math.max(1,map.getHeight()+listView.getHeight());
                    }
                    if(speed==null)return false;
                    android.view.MotionEvent raw=android.view.MotionEvent.obtain(e);
                    raw.offsetLocation(e.getRawX()-e.getX(),e.getRawY()-e.getY());
                    speed.addMovement(raw);
                    raw.recycle();
                    float dy=down-e.getRawY();
                    if(action==android.view.MotionEvent.ACTION_MOVE){
                        if(!dragging&&Math.abs(dy)>slop){
                            dragging=true;
                            if(motion!=null)motion.cancel();
                            start=fraction;
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if(dragging)position(start+dy/span);
                    }
                    if(action==android.view.MotionEvent.ACTION_UP||action==android.view.MotionEvent.ACTION_CANCEL){
                        speed.computeCurrentVelocity(1000);
                        float velocity=-speed.getYVelocity();
                        speed.recycle();speed=null;
                        if(action==android.view.MotionEvent.ACTION_CANCEL)settle(target);
                        else if(!dragging)v.performClick();
                        else{
                            float goal=fraction;
                            if(Math.abs(velocity)>dp(650)){
                                float projected=fraction+Math.max(-.18f,Math.min(.18f,velocity*.105f/span));
                                float best=Float.MAX_VALUE;
                                for(float stop:stops){
                                    if((stop-fraction)*Math.signum(velocity)<=.015f)continue;
                                    if(Math.abs(stop-projected)<best){goal=stop;best=Math.abs(stop-projected);}
                                }
                            }else{
                                for(float stop:stops)if(Math.abs(stop-fraction)<.045f)goal=stop;
                            }
                            settle(goal);
                        }
                        dragging=false;
                    }
                    return true;
                }
            };
            sheet.setOnClickListener(v->toggleList());
            sheet.setOnTouchListener(drag);
            toggle.setOnTouchListener(drag);
            sheet.setTag("horizontal-strip");
            sheet.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                public void onViewAttachedToWindow(View v){}
                public void onViewDetachedFromWindow(View v){if(motion!=null)motion.cancel();}
            });
            position(0);
            target=initial;
            label();
            if(initial>0)map.post(()->{if(map.isAttachedToWindow()&&!dragging&&target==initial)settle(initial);});
        }

        void position(float value){
            fraction=Math.max(0,Math.min(.8f,value));
            ((LinearLayout.LayoutParams)map.getLayoutParams()).weight=1-fraction;
            ((LinearLayout.LayoutParams)listView.getLayoutParams()).weight=fraction;
            listView.setVisibility(fraction==0?View.GONE:View.VISIBLE);
            map.requestLayout();
        }
        void label(){
            toggle.setText(target>0?"Карта ↓":"Список · "+total+" ↑");
            toggle.setContentDescription(target>0?"Развернуть карту":"Открыть список тренеров, найдено "+total);
        }
        void toggleList(){settle(target>0?0:lastOpen);}
        void settle(float goal){
            if(motion!=null)motion.cancel();
            target=goal<.17f?0:Math.min(goal,.8f);
            if(target>0)lastOpen=target;
            label();
            float distance=Math.abs(target-fraction);
            if(distance<.001f){position(target);return;}
            motion=android.animation.ValueAnimator.ofFloat(fraction,target);
            motion.setDuration(180+Math.round(250*distance));
            motion.setInterpolator(new android.view.animation.PathInterpolator(.22f,.75f,.2f,1f));
            motion.addUpdateListener(a->position((float)a.getAnimatedValue()));
            motion.start();
        }

        void restore(){catalog(page[0],target,listView.getScrollY());}

        void update(java.util.List<JSONObject> items){
            total=items.size();
            label();
            JSONArray coaches=new JSONArray(items);
            String key=coaches.toString();
            if(key.equals(points))return;
            points=key;
            renderCoachMap(map,coaches,true,this::restore);
        }
    }

    private int sessionPrice(JSONObject coach,int duration) {
        return (coach.optInt("price")*duration+59)/60;
    }

    private String coachTags(JSONObject coach) {
        JSONArray tags=list(coach,"specializationTags");
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        for(int i=0;i<tags.length();i++)labels.add(tags.optString(i));
        return String.join(" · ",labels);
    }

    private void catalog(int initialPage,boolean open,int offset) {
        catalog(initialPage,open?.5f:0f,offset);
    }

    private void catalog(int initialPage,float open,int offset) {
        page(showAllTrainers?"Все тренеры":"Подходящие тренеры",account==null?()->auth(false):catalogOrigin!=null?catalogOrigin:showAllTrainers||chosenStation.isEmpty()?this::home:this::pickRadius);
        if (account!=null&&!showAllTrainers) nav(0);
        int[] currentPage={initialPage};
        CatalogSheet sheet=showAllTrainers?new CatalogSheet(currentPage,open):null;
        if (!showAllTrainers) add(body,text(chosenSport+(chosenStation.isEmpty()?"":" · "+searchCenterLabel()+" · до "+searchRadius+" км · "+practicePlace),15,MUTED,false),0);
        LinearLayout results=column();
        add(body,results,8);
        results.setTag(sheet);
        currentRoute=()->{
            int index=currentPage[0], offsetY=sheet==null?0:sheet.listView.getScrollY();
            float expanded=sheet==null?0:sheet.target;
            boolean all=showAllTrainers, favorites=favoritesOnly;
            int duration=catalogDuration,sort=catalogSort;
            Runnable origin=catalogOrigin;
            return searchRoute(()->{
                catalogOrigin=origin;showAllTrainers=all;favoritesOnly=favorites;
                catalogDuration=duration;catalogSort=sort;
                catalog(index,expanded,offsetY);
            }).get();
        };
        if(sheet!=null) sheet.openFilters=()->showCatalogFilters(results,currentPage);
        if(sheet==null){
            LinearLayout options=column();
            options.setBackground(surface(WHITE,20));
            options.setPadding(dp(12),dp(8),dp(12),dp(12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
            lp.topMargin=dp(12);
            body.addView(options,body.indexOfChild(results),lp);
            Runnable refresh=()->{currentPage[0]=0;renderCatalog(results,currentPage);};
            if(role==Role.ATHLETE&&account!=null){
                Switch favorites=new Switch(this);
                favorites.setText("Только избранные");
                favorites.setTextColor(INK);
                favorites.setTextSize(16);
                favorites.setMinHeight(dp(48));
                favorites.setSwitchPadding(dp(8));
                favorites.setCompoundDrawablePadding(dp(10));
                favorites.setChecked(favoritesOnly);
                Runnable heart=()->favorites.setCompoundDrawablesRelative(icon(favoritesOnly?R.drawable.ui_heart_filled:R.drawable.ui_heart_outline,accentText()),null,null,null);
                heart.run();
                favorites.setOnCheckedChangeListener((v,on)->{
                    favoritesOnly=on;heart.run();gentleFeedback(v);refresh.run();
                });
                add(options,favorites,0);
            }
            String[] order={"Сортировка","Сначала дешевле","Сначала дороже","По рейтингу"};
            Button duration=button(selectedDuration()+" мин",false,()->{});
            Button sorting=button(order[catalogSort],false,()->{});
            for(Button key:new Button[]{duration,sorting}){
                key.setCompoundDrawablesRelative(null,null,icon(R.drawable.ui_dropdown,accentText()),null);
                key.setCompoundDrawablePadding(dp(4));
            }
            duration.setOnClickListener(v->catalogChoice("Длительность занятия",durationLabels(),bookingDurations().indexOf(selectedDuration()),i->{
                catalogDuration=bookingDurations().get(i);duration.setText(catalogDuration+" мин");refresh.run();
            }));
            sorting.setOnClickListener(v->catalogChoice("Сортировка",new String[]{"По умолчанию",order[1],order[2],order[3]},catalogSort,i->{
                catalogSort=i;sorting.setText(order[i]);refresh.run();
            }));
            actionPair(options,duration,sorting,6);
        }
        if(offset>0){
            ScrollView savedList=scroll;
            results.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
                public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                    if(b-t<=dp(60)||savedList.getHeight()==0)return;
                    v.removeOnLayoutChangeListener(this);
                    savedList.post(()->{if(v.isAttachedToWindow())savedList.scrollTo(0,offset);});
                }
            });
        }
        if (state.has("coaches")) renderCatalog(results,currentPage);
        else add(results,text("Загружаем тренеров…",15,MUTED,false),0);
        SvoyApi current=api;
        request(()->(JSONObject)current.json("/api/state",null),snapshot->{
            state=snapshot;
            saveWidgetSchedule();
            renderCatalog(results,currentPage);
        },error->{
            if(state.has("coaches")){message("Не удалось обновить список. Показываем сохранённые данные.");return;}
            if(sheet!=null)sheet.settle(.5f);
            results.removeAllViews();
            add(results,text(error,15,unreadColor(),false),0);
            add(results,button("Повторить",false,this::catalog),8);
        });
    }

    private void catalogChoice(String title,String[] names,int selected,java.util.function.IntConsumer select){
        android.app.Dialog dialog=new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ScrollView viewport=pageScroll();
        LinearLayout panel=column();
        panel.setBackground(surface(WHITE,24));
        panel.setPadding(dp(18),dp(18),dp(18),dp(14));
        viewport.addView(panel);
        add(panel,text(title,20,INK,true),0);
        for(int i=0;i<names.length;i++){
            int index=i;
            Button choice=button(names[i],i==selected,()->{select.accept(index);dialog.dismiss();});
            choice.setSelected(i==selected);
            choice.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            if(i==selected)choice.setCompoundDrawablesRelative(null,null,icon(R.drawable.ui_message_sent,choice.getCurrentTextColor()),null);
            add(panel,choice,10);
        }
        add(panel,button("Отмена",false,dialog::dismiss),12);
        dialog.setContentView(viewport);
        presentFilterSheet(dialog,viewport);
    }

    private void showCatalogFilters(LinearLayout results,int[] currentPage){
        android.app.Dialog dialog=new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ScrollView viewport=pageScroll();
        LinearLayout panel=column();
        panel.setBackground(shape(WHITE,24));
        panel.setPadding(dp(18),dp(12),dp(18),dp(18));
        viewport.addView(panel);
        dialog.setContentView(viewport);
        Runnable refresh=()->{
            currentPage[0]=0;
            renderCatalog(results,currentPage);
        };
        Runnable draw=new Runnable(){
            @Override public void run(){
                panel.removeAllViews();
                LinearLayout header=row();
                TextView heading=text("Фильтры",22,INK,true);
                androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        revealElement(heading,7,285);
                header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
                Button close=button("×",false,dialog::dismiss);
                close.setContentDescription("Закрыть фильтры");
                header.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
                add(panel,header,0);
                if(role==Role.ATHLETE&&account!=null){
                    settingChoice(panel,"Тренеры",new String[]{"Все","Только избранные"},favoritesOnly?1:0,index->{
                        favoritesOnly=index==1;
                        refresh.run();
                        run();
                    });
                }
                settingChoice(panel,"Длительность",durationLabels(),
                    bookingDurations().indexOf(selectedDuration()),index->{
                        catalogDuration=bookingDurations().get(index);
                        refresh.run();
                        run();
                    });
                settingChoice(panel,"Сортировка",new String[]{"По умолчанию","Сначала дешевле","Сначала дороже","По рейтингу"},
                    catalogSort,index->{
                        catalogSort=index;
                        refresh.run();
                        run();
                    });
                add(panel,button("Спорт и метро",false,()->{
                    dialog.dismiss();
                    sportOrigin=currentDestination(CoachActivity.this::catalog);
                    chosenSport=preferredSport();
                    pickSport();
                }),10);
                add(panel,button("Готово",true,dialog::dismiss),8);
            }
        };
        draw.run();
        presentFilterSheet(dialog,viewport);
    }

    private void renderCatalog(LinearLayout results,int[] currentPage) {
        results.removeAllViews();
        JSONArray coaches=showAllTrainers&&!favoritesOnly?directoryCoaches():list(state,"coaches");
        java.util.List<JSONObject> matchesList=new java.util.ArrayList<>();
        for (int i=0;i<coaches.length();i++) {
            JSONObject coach=coaches.optJSONObject(i);
            if (coach==null || (role==Role.ATHLETE&&favoritesOnly&&!favoriteCoach(value(coach,"id")))) continue;
            String station=value(coach,"place");
            if (!showAllTrainers && (!matches(value(coach,"sport"),chosenSport) || !chosenStation.isEmpty()&&metroDistance(coach)>searchRadius)) continue;
            matchesList.add(coach);
        }
        CatalogSheet sheet=(CatalogSheet)results.getTag();
        if(sheet!=null)sheet.update(matchesList);
        if(favoritesOnly&&matchesList.isEmpty()){
            add(results,text("Пока нет избранных тренеров в этом списке. Добавить тренера можно из его анкеты.",15,MUTED,false),8);
            return;
        }
        if(catalogSort==1 || catalogSort==2)matchesList.sort((left,right)->
            (catalogSort==1?1:-1)*Integer.compare(sessionPrice(left,selectedDuration()),sessionPrice(right,selectedDuration())));
        if(catalogSort==3)matchesList.sort(java.util.Comparator
            .comparingDouble((JSONObject item)->item.optDouble("rating",0)).reversed()
            .thenComparing(java.util.Comparator.comparingInt((JSONObject item)->item.optInt("ratingCount")).reversed()));
        showCatalogPage(results,currentPage,matchesList);
    }

    private void showCatalogPage(LinearLayout results,int[] currentPage,java.util.List<JSONObject> coaches) {
        results.removeAllViews();
        java.util.List<JSONObject> saved=new java.util.ArrayList<>();
        java.util.List<JSONObject> ordinary=new java.util.ArrayList<>();
        for(JSONObject coach:coaches){
            String id=value(coach,"id");
            if(role==Role.ATHLETE && account!=null && showAllTrainers && !favoritesOnly
                    && !id.isEmpty() && !demoCoach(coach) && favoriteCoach(id))saved.add(coach);
            else ordinary.add(coach);
        }
        int shown=ordinary.size();
        int pages=Math.max(1,(shown+9)/10);
        int index=Math.max(0,Math.min(currentPage[0],pages-1));
        currentPage[0]=index;
        CatalogSheet sheet=(CatalogSheet)results.getTag();
        Runnable resume=sheet==null?()->catalog(index,true,0):sheet::restore;
        if(!saved.isEmpty()){
                TextView label=text("Избранные тренеры",19,INK,true);
                androidx.core.view.ViewCompat.setAccessibilityHeading(label,true);
                add(results,label,8);
                android.widget.HorizontalScrollView strip=new android.widget.HorizontalScrollView(this);
                strip.setHorizontalScrollBarEnabled(false);
                strip.setTag("horizontal-strip");
                LinearLayout list=row();
                strip.addView(list);
                for(JSONObject coach:saved){
                    LinearLayout item=row();
                    item.setGravity(Gravity.CENTER_VERTICAL);
                    item.setPadding(dp(10),dp(8),dp(14),dp(8));
                    item.setMinimumHeight(dp(58));
                    item.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),surface(WHITE,18),null));
                    View portrait=avatar(value(coach,"name"),coachPhoto(coach),false,40);
                    portrait.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    item.addView(portrait,new LinearLayout.LayoutParams(dp(40),portraitHeight(40)));
                    LinearLayout info=column();
                    info.setPadding(dp(8),0,0,0);
                    TextView name=text(value(coach,"name"),15,INK,true);
                    name.setMaxLines(1);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    add(info,name,0);
                    TextView sport=text(value(coach,"sport"),13,MUTED,false);
                    sport.setMaxLines(1);
                    sport.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    add(info,sport,2);
                    item.addView(info,new LinearLayout.LayoutParams(dp(135),-2));
                    android.widget.ImageButton remove=new android.widget.ImageButton(this);
                    remove.setPadding(dp(11),dp(11),dp(11),dp(11));
                    remove.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(PALE,24),null));
                    remove.setImageDrawable(icon(R.drawable.ui_heart_filled,0xffdd3b59));
                    remove.setContentDescription("Убрать из избранного "+value(coach,"name"));
                    remove.setOnClickListener(v->{
                        gentleFeedback(v);
                        favoriteCoaches().edit().putBoolean(favoriteKey(value(coach,"id")),false).apply();
                        showCatalogPage(results,currentPage,coaches);
                    });
                    item.addView(remove,new LinearLayout.LayoutParams(dp(48),dp(48)));
                    item.setFocusable(true);
                    item.setContentDescription("Открыть анкету "+value(coach,"name"));
                    item.setOnClickListener(v->{gentleFeedback(v);trainer(coach,currentDestination(resume));});
                    LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(-2,-2);
                    slot.setMarginEnd(dp(8));
                    list.addView(item,slot);
                }
                add(results,strip,8);
                if(shown>0){
                    TextView all=text("Все тренеры",19,INK,true);
                    androidx.core.view.ViewCompat.setAccessibilityHeading(all,true);
                    add(results,all,16);
                }
        }
        if(pages>1) {
            LinearLayout controls=row();
            int first=Math.max(0,Math.min(index-1,pages-3));
            for(int i=-1;i<=3;i++) {
                int target=i==-1?index-1:i==3?index+1:first+i;
                if(i>=0 && i<3 && target>=pages)continue;
                String label=i==-1?"‹":i==3?"›":String.valueOf(target+1);
                Button tab=button(label,i>=0&&i<3&&target==index,()->{
                    int direction=Integer.compare(target,currentPage[0]);
                    currentPage[0]=target;
                    showCatalogPage(results,currentPage,coaches);
                    if(direction!=0)slideSection(results,direction);
                    scroll.scrollTo(0,0);
                });
                tab.setPadding(0,dp(6),0,dp(6));
                tab.setContentDescription(i==-1?"Предыдущая страница":i==3?"Следующая страница":"Страница "+label);
                tab.setEnabled(target>=0 && target<pages);
                tab.setSelected(target==index);
                if(!tab.isEnabled())tab.setAlpha(.4f);
                LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);
                if(i!=-1)params.leftMargin=dp(4);
                controls.addView(tab,params);
            }
            add(results,text("Страница "+(index+1)+" из "+pages,14,MUTED,false),6);
            add(results,controls,8);
        }
        for(int i=index*10;i<Math.min(shown,index*10+10);i++){
            JSONObject coach=ordinary.get(i);
            String station=value(coach,"place");
            String name=value(coach,"name");
            LinearLayout tile=card(results);
            LinearLayout headline=row();
            headline.addView(contactRow(name,value(coach,"sport")+" · "+stopNames(savedMetro(coach,"place")),coachPhoto(coach),false),new LinearLayout.LayoutParams(0,-2,1));
            String coachId=value(coach,"id");
            if(role==Role.ATHLETE && account!=null && !coachId.isEmpty() && !demoCoach(coach)){
                android.widget.ImageButton heart=new android.widget.ImageButton(this);
                heart.setPadding(dp(11),dp(11),dp(11),dp(11));
                heart.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(PALE,24),null));
                boolean isSaved=favoriteCoach(coachId);
                heart.setImageDrawable(icon(isSaved?R.drawable.ui_heart_filled:R.drawable.ui_heart_outline,isSaved?0xffdd3b59:accentText()));
                heart.setContentDescription((isSaved?"Убрать из избранного ":"Добавить в избранное ")+name);
                heart.setSelected(isSaved);
                heart.setOnClickListener(v->{
                    gentleFeedback(v);
                    boolean selected=!favoriteCoach(coachId);
                    favoriteCoaches().edit().putBoolean(favoriteKey(coachId),selected).apply();
                    if(selected)favoriteSnow(v);
                    if(favoritesOnly && !selected)coaches.remove(coach);
                    showCatalogPage(results,currentPage,coaches);
                });
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(dp(48),dp(48));
                size.setMarginStart(dp(6));
                headline.addView(heart,size);
            }
            add(tile,headline,0);
            if(demoCoach(coach))add(tile,text("Демо-анкета · запись недоступна",14,MUTED,false),6);
            String price=value(coach,"price");
            if(coach.optBoolean("negotiable"))add(tile,text("Цена по договорённости",15,accentText(),true),10);
            else if (!price.isEmpty()) add(tile,text(sessionPrice(coach,selectedDuration())+" ₽ за "+selectedDuration()+" мин",15,accentText(),true),10);
            if(coach.optInt("ratingCount")>0)add(tile,text("★ "+String.format(RUSSIAN,"%.1f",coach.optDouble("rating"))+" · "+coach.optInt("ratingCount")+" оценок",14,MUTED,false),5);
            String years=value(coach,"years");
            if(!years.isEmpty()){
                try{
                    int count=Integer.parseInt(years);
                    if(count>0 && count<=80)add(tile,text("Опыт · "+count+" "+TempoWidget.plural(count,"год","года","лет"),14,MUTED,false),6);
                }catch(NumberFormatException ignored){}
            }
            if(!coachTags(coach).isEmpty())add(tile,text(coachTags(coach),14,MUTED,false),6);
            catalogReviews(tile,coach);
            Button details=button("Открыть анкету",false,()->trainer(coach,currentDestination(resume)));
            details.setTextColor(0xff12477e);
            details.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20244781),shape(0xffdcecff,15),null));
            details.setTypeface(Typeface.DEFAULT_BOLD);
            add(tile,details,10);
        }
        if (shown==0 && saved.isEmpty()) {
            add(results,text("Подходящих тренеров пока нет.",15,MUTED,false),12);
            if (!showAllTrainers) add(results,button("Все тренеры",false,()->{
                catalogOrigin=currentDestination(this::pickRadius);
                showAllTrainers=true;
                catalog();
            }),8);
        }
    }

    private void catalogReviews(LinearLayout tile,JSONObject coach){
        String id=value(coach,"id");
        if(api==null || id.isEmpty() || demoCoach(coach) || coach.optInt("ratingCount")<=0)return;
        String key=id+":"+coach.optInt("ratingCount");
        LinearLayout section=column();
        add(tile,section,4);
        JSONObject cached=catalogReviewCache.get(key);
        if(cached!=null){renderCatalogReviews(section,cached);return;}
        java.util.List<LinearLayout> waiting=catalogReviewWaiters.get(key);
        if(waiting!=null){waiting.add(section);return;}
        waiting=new java.util.ArrayList<>();
        waiting.add(section);
        catalogReviewWaiters.put(key,waiting);
        SvoyApi client=api;
        request(()->(JSONObject)client.json("/api/coach-reviews?id="+Uri.encode(id),null),data->{
            java.util.List<LinearLayout> targets=catalogReviewWaiters.remove(key);
            catalogReviewCache.put(key,data);
            if(targets!=null)for(LinearLayout target:targets)
                if(target.isAttachedToWindow())renderCatalogReviews(target,data);
        },error->catalogReviewWaiters.remove(key));
    }

    private void renderCatalogReviews(LinearLayout section,JSONObject data){
        section.removeAllViews();
        JSONArray items=list(data,"items");
        int count=Math.min(3,items.length());
        if(count==0)return;
        TextView title=text("Отзывы",15,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        add(section,title,10);
        for(int i=0;i<count;i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)continue;
            LinearLayout header=row();
            ImageView portrait=new ImageView(this);
            portrait.setImageDrawable(icon(R.drawable.ui_profile,accentText()));
            portrait.setScaleType(ImageView.ScaleType.CENTER);
            portrait.setBackground(shape(PALE,18));
            portrait.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            header.addView(portrait,new LinearLayout.LayoutParams(dp(32),dp(32)));
            LinearLayout copy=column();
            copy.setPadding(dp(8),0,0,0);
            add(copy,text("Спортсмен",14,INK,true),0);
            String when=date(item.optLong("at"),"d MMM yyyy");
            int stars=Math.max(0,Math.min(5,item.optInt("stars")));
            add(copy,text("★★★★★".substring(0,stars)+"☆☆☆☆☆".substring(stars)
                +(when.isEmpty()?"":" · "+when),13,MUTED,false),2);
            header.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
            add(section,header,10);
            String review=value(item,"text").trim();
            if(!review.isEmpty()){
                TextView body=text(review,14,INK,false);
                body.setMaxLines(3);
                body.setEllipsize(android.text.TextUtils.TruncateAt.END);
                add(section,body,4);
            }
        }
    }

    private double metroDistance(JSONObject coach){
        JSONArray stops=savedMetro(coach,"place");
        double closest=Double.POSITIVE_INFINITY;
        for(int i=0;i<stops.length();i++)closest=Math.min(closest,stationDistance(value(stops.optJSONObject(i),"name")));
        return closest;
    }

    private String searchCenterLabel(){
        return searchStops.length()>1?chosenStation+" и ещё "+(searchStops.length()-1):chosenStation;
    }

    private double stationDistance(String station) {
        JSONObject stations=athleteCatalog.optJSONObject("stations");
        if (stations==null) return Double.POSITIVE_INFINITY;
        JSONArray from=stations.optJSONArray(chosenStation);
        JSONArray to=stations.optJSONArray(station);
        if (to==null) {
            java.util.Iterator<String> names=stations.keys();
            while (names.hasNext()) {
                String name=names.next();
                if (matches(name,station) && !station.isEmpty()) {to=stations.optJSONArray(name);break;}
            }
        }
        if(to==null)return Double.POSITIVE_INFINITY;
        if(searchStops.length()==0)return pointDistance(from,to);
        double best=Double.POSITIVE_INFINITY;
        for(int i=0;i<searchStops.length();i++){
            best=Math.min(best,pointDistance(searchStops.optJSONObject(i).optJSONArray("coords"),to));
        }
        return best;
    }

    private static double pointDistance(JSONArray from,JSONArray to){
        if(from==null)return Double.POSITIVE_INFINITY;
        return Math.hypot((from.optDouble(0)-to.optDouble(0))*111.195,
            (from.optDouble(1)-to.optDouble(1))*111.195*Math.cos(Math.toRadians(from.optDouble(0))));
    }

    private boolean demoCoach(JSONObject coach){
        return coach!=null && (coach.optBoolean("isDemo") || !value(coach,"samplePhoto").isEmpty() || winterPhoto(coachPhoto(coach)));
    }

    private String coachPhoto(JSONObject coach) {
        return coach.optBoolean("hasPhoto")&&!value(coach,"id").isEmpty()?"/photo/"+Uri.encode(value(coach,"id")):value(coach,"samplePhoto");
    }

    private static String initials(String name) {
        String clean=name.trim();
        StringBuilder letters=new StringBuilder();
        for (String part:clean.split("\\s+",3)) {
            if (!part.isEmpty()) letters.appendCodePoint(part.codePointAt(0));
            if (letters.codePointCount(0,letters.length())==2) break;
        }
        return letters.length()==0?"?":letters.toString().toUpperCase(Locale.ROOT);
    }

    private int portraitHeight(int width){
        return dp(winterTheme?width*1.25f:width);
    }

    private View avatar(String name,String photoPath,boolean support,int dimension) {
        android.widget.FrameLayout avatar=new android.widget.FrameLayout(this);
        avatar.setBackground(surface(PALE,dimension/2));
        avatar.setClipToOutline(true);
        TextView mark=text(initials(name),dimension<=32?13:18,accentText(),true);
        mark.setGravity(Gravity.CENTER);
        mark.setSingleLine(true);
        mark.setIncludeFontPadding(false);
        mark.setAutoSizeTextTypeUniformWithConfiguration(9,dimension<=32?11:dimension<=44?16:24,1,android.util.TypedValue.COMPLEX_UNIT_DIP);
        avatar.addView(mark,new android.widget.FrameLayout.LayoutParams(-1,-1));
        ImageView picture=new ImageView(this);
        picture.setScaleType(support?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
        picture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        avatar.addView(picture,new android.widget.FrameLayout.LayoutParams(-1,-1));
        if (support) {
            mark.setVisibility(View.GONE);
            avatar.setBackground(shape(Color.TRANSPARENT,dimension/2));
            picture.setImageResource(R.drawable.ui_support_avatar);
        }
        else if (!photoPath.isEmpty()) loadAvatar(photoPath,picture::setImageBitmap);
        if(winterPhoto(photoPath)){
            // Reserve the crown above the circle instead of cropping the cap into the photo.
            android.widget.FrameLayout portrait=new android.widget.FrameLayout(this);
            int size=dp(dimension);
            portrait.addView(avatar,new android.widget.FrameLayout.LayoutParams(size,size,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
            ImageView cap=new ImageView(this);
            cap.setImageResource(R.drawable.winter_cap);
            cap.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            portrait.addView(cap,new android.widget.FrameLayout.LayoutParams(size,Math.round(size*.6f),Gravity.TOP|Gravity.CENTER_HORIZONTAL));
            return portrait;
        }
        if(!winterTheme || support)return avatar;
        android.widget.FrameLayout festive=new android.widget.FrameLayout(this);
        int size=dp(dimension);
        festive.addView(avatar,new android.widget.FrameLayout.LayoutParams(size*9/10,size*9/10,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        ImageView hat=new ImageView(this);
        hat.setImageResource(R.drawable.ui_santa_cap);
        hat.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        festive.addView(hat,new android.widget.FrameLayout.LayoutParams(size,Math.round(size*24f/44),Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        return festive;
    }

    private void loadAvatar(String path,Result<Bitmap> done) {
        Bitmap cached=avatars.get(path);
        if (cached!=null) {
            done.accept(cached);
            return;
        }
        java.util.List<Result<Bitmap>> waiting=avatarLoads.get(path);
        if (waiting!=null) {
            waiting.add(done);
            return;
        }
        java.util.List<Result<Bitmap>> batch=new java.util.ArrayList<>();
        batch.add(done);
        avatarLoads.put(path,batch);
        SvoyApi current=api;
        requestOn(photoWorkers,()->{
            if(winterPhoto(path)){
                try(InputStream file=getAssets().open(path.substring("/map/".length()))){
                    return BitmapFactory.decodeStream(file);
                }
            }
            byte[] bytes=current.image(path);
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
            options.inSampleSize=1;
            while (Math.max(options.outHeight,options.outWidth)/options.inSampleSize>512) options.inSampleSize*=2;
            options.inJustDecodeBounds=false;
            return BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
        },bitmap->{
            if (!avatarLoads.remove(path,batch)||bitmap==null) return;
            avatars.put(path,bitmap);
            for (Result<Bitmap> result:batch) result.accept(bitmap);
        },error->avatarLoads.remove(path,batch));
    }

    private LinearLayout contactRow(String name,String description,String photoPath,boolean support) {
        return contactRow(name,description,photoPath,support,false);
    }

    private LinearLayout contactRow(String name,String description,String photoPath,boolean support,boolean compact) {
        LinearLayout line=row();
        line.addView(avatar(name,photoPath,support,44),new LinearLayout.LayoutParams(dp(44),winterPhoto(photoPath)?dp(60):support?dp(44):portraitHeight(44)));
        LinearLayout copy=column();
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-2,1);
        size.leftMargin=dp(12);
        line.addView(copy,size);
        TextView heading=text(name,compact?16:17,INK,true);
        if(compact){
            heading.setMaxLines(2);
            heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        add(copy,heading,0);
        if (!description.isEmpty()) {
            TextView secondary=text(description,14,MUTED,false);
            secondary.setMaxLines(compact?1:2);
            secondary.setEllipsize(android.text.TextUtils.TruncateAt.END);
            add(copy,secondary,2);
        }
        return line;
    }

    private static boolean matches(String content, String sought) {
        return content.toLowerCase(Locale.ROOT).replace('ё', 'е')
            .contains(sought.toLowerCase(Locale.ROOT).replace('ё', 'е'));
    }

    private void resumeDetails(LinearLayout panel, JSONObject coach) {
        resumeDetails(panel,coach,false);
    }

    private void resumeDetails(LinearLayout panel,JSONObject coach,boolean booking){
        detail(panel, "Спорт", value(coach, "sport"));
        detail(panel, "Метро", stopNames(savedMetro(coach,"place")));
        if(booking){
            add(panel,text("Длительность и стоимость",15,MUTED,true),14);
            Button session=button("",false,()->{});
            session.setCompoundDrawablesRelative(null,null,icon(R.drawable.ui_dropdown,accentText()),null);
            session.setCompoundDrawablePadding(dp(6));
            java.util.List<Integer> durations=bookingDurations();
            String[] options=durations.stream().map(minutes->minutes+" мин · "+
                (coach.optBoolean("negotiable")?"По договорённости":
                java.text.NumberFormat.getIntegerInstance(RUSSIAN).format(sessionPrice(coach,minutes))+" ₽")).toArray(String[]::new);
            session.setText(options[durations.indexOf(selectedDuration())]);
            session.setOnClickListener(v->catalogChoice("Длительность занятия",options,durations.indexOf(selectedDuration()),i->{
                catalogDuration=durations.get(i);
                session.setText(options[i]);
            }));
            add(panel,session,6);
        }else if(coach.optBoolean("negotiable"))detail(panel,"Стоимость","По договорённости");
        else if (!value(coach, "price").isEmpty()) detail(panel, "За 60 минут", value(coach, "price") + " ₽");
        detail(panel, "Специализация", value(coach, "specialty"));
        detail(panel, "Направления тренировок", coachTags(coach));
        detail(panel, "Навыки", value(coach, "skills"));
        detail(panel, "Опыт", value(coach, "experience"));
        detail(panel, "Стаж, лет", value(coach, "years"));
        detail(panel, "Места работы и обучение", value(coach, "workHistory"));
        detail(panel, "Грамоты и сертификаты", value(coach, "certificates"));
        int count = Math.min(20, coach.optInt("certificatePhotoCount", coach.optBoolean("hasCertificate") ? 1 : 0));
        for (int i = 0; i < count; i++) {
            int index = i;
            add(panel, button("Открыть документ " + (index + 1), false, () -> openCertificate(coach, index)), 6);
        }
        trainingLocation(panel,coach);
    }

    private void trainingLocation(LinearLayout panel,JSONObject coach) {
        if (coach==null) return;
        JSONArray point=coach.optJSONArray("trainingPoint");
        boolean exact=point!=null;
        if (!exact) point=coach.optJSONArray("point");
        if (point==null || point.length()!=2) return;
        double latitude=point.optDouble(0), longitude=point.optDouble(1);
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
            || Math.abs(latitude)>=85 || Math.abs(longitude)>180) return;
        String title=exact?"Место занятий":"Район занятий · метро";
        add(panel,text(title,17,INK,true),12);
        Runnable openLocation=()->openTrainingLocation(latitude,longitude);
        LinearLayout mapPanel=column();
        add(panel,mapPanel,10);
        String name=value(coach,"name");
        JSONArray marker=new JSONArray().put(obj("point",new JSONArray(java.util.Arrays.asList(longitude,latitude)),
            "name",name.isEmpty()?title:name,"initials",initials(name),"exact",exact));
        CoachMapView[] mapRef=new CoachMapView[1];
        Runnable fallback=()->{
            if (!mapPanel.isAttachedToWindow() || mapPanel.getChildCount()==0
                || mapPanel.getChildAt(0)!=mapRef[0]) return;
            mapPanel.removeAllViews();
            add(mapPanel,text("Нет связи с 2ГИС. Откройте место по кнопке ниже.",14,MUTED,false),0);
        };
        String photo=coachPhoto(coach);
        CoachMapView map=new CoachMapView(this,marker,dark,ignored->openLocation.run(),()->{
            if (!photo.isEmpty()) loadAvatar(photo,bitmap->mapRef[0].setPortrait(0,bitmap));
        },fallback);
        mapRef[0]=map;
        map.setTag("interactive-coach-map");
        map.setContentDescription(title+" · 2ГИС");
        map.setBackground(shape(PAPER,12));
        map.setClipToOutline(true);
        mapPanel.addView(map,new LinearLayout.LayoutParams(-1,dp(232)));
        add(panel,button(exact?"Открыть место в 2ГИС":"Открыть метро в 2ГИС",
            false,()->openExternalMap(twoGisPoint(latitude,longitude))),8);
    }

    private void openTrainingLocation(double latitude,double longitude) {
        openExternalMap(twoGisPoint(latitude,longitude));
    }

    private void openCertificate(JSONObject coach, int index) {
        SvoyApi current = api;
        String path = "/certificate/" + Uri.encode(value(coach, "id")) + "/" + index;
        request(() -> {
            byte[] data = current.image(path);
            Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (image == null) throw new IllegalArgumentException("Invalid certificate");
            return image;
        }, this::showChatPicture);
    }

    private void coachReviews(String id){
        if(api==null||id.isEmpty())return;
        LinearLayout reviews=card(body);
        TextView heading=text("Отзывы",19,INK,true);
        add(reviews,heading,0);
        SvoyApi client=api;
        request(()->(JSONObject)client.json("/api/coach-reviews?id="+Uri.encode(id),null),data->{
            JSONArray entries=list(data,"items");
            if(entries.length()==0){add(reviews,text("Пока нет отзывов",15,MUTED,false),8);return;}
            heading.setText(String.format(RUSSIAN,"★ %.1f из 5 · Отзывы (%d)",data.optDouble("average"),entries.length()));
            int[] index={0};
            Button more=button("Ещё отзывы",false,()->{});
            Runnable show=()->{
                reviews.removeView(more);
                int end=Math.min(entries.length(),index[0]+5);
                while(index[0]<end){
                    JSONObject entry=entries.optJSONObject(index[0]++);
                    int n=entry.optInt("stars");
                    add(reviews,text("★★★★★".substring(0,n)+"☆☆☆☆☆".substring(n)+"  ·  "+date(entry.optLong("at"),"d MMM yyyy"),15,accentText(),true),14);
                    if(!value(entry,"text").isEmpty())add(reviews,text(value(entry,"text"),16,INK,false),5);
                }
                if(index[0]<entries.length())add(reviews,more,12);
            };
            more.setOnClickListener(v->show.run());
            show.run();
        },e->add(reviews,text("Не удалось загрузить отзывы",14,MUTED,false),8));
    }

    private void lessonControls(LinearLayout tile,String id,JSONObject lesson,String trainerName,Runnable reload){
        if(lesson.optBoolean("finished")){
            boolean reviewed=lesson.optBoolean("rated");
            String label=reviewed?"Завершена · отзыв опубликован":"Тренировка завершена";
            add(tile,text(label,14,accentText(),true),4);
            if(role==Role.ATHLETE&&!lesson.optBoolean("rated"))
                add(tile,button("Оценить тренера",true,()->rateCoach(id,trainerName,reload)),8);

            return;
        }
        add(tile,text("Идёт тренировка · до "+Instant.ofEpochMilli(lesson.optLong("endAt")).atZone(MOSCOW).format(DateTimeFormatter.ofPattern("HH:mm"))+" МСК",16,accentText(),true),6);
        if(role==Role.COACH)add(tile,button("Завершить тренировку",false,()->
            themedDialog().setTitle("Завершить тренировку?")
                .setMessage("Спортсмен сможет оставить отзыв.")
                .setNegativeButton("Назад",null).setPositiveButton("Завершить",(d,w)->{
                    SvoyApi client=api;
                    request(()->client.json("/api/lesson/finish",obj("id",id)),r->{
                        android.widget.Toast.makeText(this,"Тренировка завершена",android.widget.Toast.LENGTH_SHORT).show();
                        reload.run();
                    });
                }).show()),8);
    }

    private Bitmap decodeTrainingQr(String encoded){
        try{
            byte[] bytes=android.util.Base64.decode(encoded,0);
            return BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        }catch(IllegalArgumentException invalid){return null;}
    }

    private android.app.Dialog showTrainingQr(Bitmap qr){
        if(qr==null){message("Не удалось открыть QR-код.");return null;}
        android.app.Dialog full=new android.app.Dialog(this,android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout layout=column();
        decorateScene(layout);
        add(layout,button("Закрыть QR-код",false,full::dismiss),8);
        ImageView code=new ImageView(this);
        code.setBackgroundColor(Color.WHITE);
        code.setImageBitmap(qr);
        code.setScaleType(ImageView.ScaleType.FIT_CENTER);
        code.setContentDescription("QR-код тренировки");
        layout.addView(code,new LinearLayout.LayoutParams(-1,0,1));
        full.setContentView(layout);
        full.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        full.show();
        full.getWindow().setLayout(-1,-1);
        return full;
    }

    private void rateCoach(String id,String name,Runnable reload){
        android.app.Dialog sheet=new android.app.Dialog(this);
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ScrollView viewport=new ScrollView(this);
        LinearLayout box=column();
        viewport.addView(box);
        box.setPadding(dp(18),dp(16),dp(18),dp(20));
        box.setBackground(shape(WHITE,24));
        LinearLayout header=row();
        TextView title=text("Оцените тренера",21,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        Button close=button("×",false,sheet::dismiss);
        close.setContentDescription("Закрыть");
        header.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(box,header,0);
        if(!name.isEmpty())add(box,text(name,16,MUTED,false),4);
        LinearLayout rating=column();
        rating.setBackground(shape(PAPER,18));
        rating.setPadding(0,dp(5),0,dp(14));
        add(box,rating,16);
        LinearLayout stars=row();
        add(rating,stars,0);
        TextView caption=text("Выберите от 1 до 5 звёзд",15,MUTED,true);
        caption.setGravity(Gravity.CENTER);
        caption.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(rating,caption,0);
        String[] labels={"Очень плохо","Плохо","Нормально","Хорошо","Отлично"};
        int[] score={0};
        Button send=button("Опубликовать оценку",true,()->{});
        send.setEnabled(false);
        send.setAlpha(.48f);
        for(int i=1;i<=5;i++){
            int n=i;
            android.widget.ImageButton star=new android.widget.ImageButton(this);
            pressMotion(star,.92f);
            star.setBackgroundResource(android.R.color.transparent);
            star.setScaleType(ImageView.ScaleType.FIT_CENTER);
            star.setPadding(dp(5),dp(9),dp(5),dp(9));
            star.setImageDrawable(icon(R.drawable.rating_star,MUTED));
            star.setContentDescription(n+" из 5. "+labels[n-1]);
            star.setOnClickListener(v->{
                gentleFeedback(v);
                int previousScore=score[0];
                score[0]=n;
                for(int j=0;j<5;j++){
                    android.widget.ImageButton cell=(android.widget.ImageButton)stars.getChildAt(j);
                    cell.setImageDrawable(icon(j<n?R.drawable.rating_full:R.drawable.rating_star,j<n?accentText():MUTED));
                    cell.setSelected(j==n-1);
                    if(j<n && (j>=previousScore||j==n-1))UiMotion.accent(cell,Math.max(0,j-previousScore)*35);
                }
                caption.setText(labels[n-1]+" · "+n+" из 5");
                caption.setTextColor(accentText());
                revealElement(caption,4,190);
                send.setEnabled(true);
                send.setAlpha(1f);
            });
            stars.addView(star,new LinearLayout.LayoutParams(0,dp(62),1));
        }
        add(box,text("Отзыв · необязательно",15,INK,true),18);
        EditText review=new EditText(this);
        review.setHint("Как прошла тренировка?");
        review.setTextSize(16);
        review.setGravity(Gravity.TOP|Gravity.START);
        review.setTextColor(INK);review.setHintTextColor(MUTED);
        review.setBackground(fieldSurface());review.setPadding(dp(12),dp(12),dp(12),dp(12));
        review.setMinLines(3);review.setMaxLines(5);
        review.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1000)});
        add(box,review,8);
        add(box,text("В профиле тренера оценка и отзыв появятся без вашего имени.",14,MUTED,false),10);
        TextView errorText=text("",14,INK,true);
        errorText.setVisibility(View.GONE);
        errorText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(box,errorText,8);
        add(box,send,16);
        sheet.setContentView(viewport);
        sheet.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        sheet.show();
        android.view.Window window=sheet.getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        android.view.WindowManager.LayoutParams params=window.getAttributes();
        params.gravity=Gravity.BOTTOM;
        params.width=Math.min(dp(520),getResources().getDisplayMetrics().widthPixels-dp(16));
        params.height=-2;
        params.y=dp(8);
        window.setAttributes(params);
        send.setOnClickListener(v->{
            send.setEnabled(false);
            send.setText("Отправляем…");
            errorText.setVisibility(View.GONE);
            review.setEnabled(false);
            for(int i=0;i<5;i++)stars.getChildAt(i).setEnabled(false);
            SvoyApi client=api;
            JSONObject payload=obj("id",id,"stars",score[0],"text",input(review));
            request(()->client.json("/api/lesson/rate",payload),r->{
                sheet.dismiss();
                android.widget.Toast.makeText(this,"Спасибо за оценку!",android.widget.Toast.LENGTH_SHORT).show();
                reload.run();
            },error->{
                send.setEnabled(true);
                send.setText("Опубликовать оценку");
                review.setEnabled(true);
                for(int i=0;i<5;i++)stars.getChildAt(i).setEnabled(true);
                errorText.setText(error);
                errorText.setVisibility(View.VISIBLE);
            });
        });
    }

    private void trainer(JSONObject coach) {
        trainer(coach,this::catalog);
    }

    private void trainer(JSONObject coach,Runnable previous) {
        page("Анкета тренера",previous);
        currentRoute=()->()->trainer(coach,previous);
        LinearLayout panel = card(body);
        String fullName=java.util.stream.Stream.of(value(coach,"lastName"),value(coach,"firstName"),
            value(coach,"patronymic")).filter(part->!part.isEmpty()).collect(java.util.stream.Collectors.joining(" "));
        if (fullName.isEmpty()) fullName=value(coach,"name");
        LinearLayout identity=column();
        identity.setGravity(Gravity.CENTER_HORIZONTAL);
        View portrait=avatar(fullName,coachPhoto(coach),false,96);
        String photo=coachPhoto(coach);
        portrait.setContentDescription(photo.isEmpty()?"Инициалы тренера":"Фото тренера");
        identity.addView(portrait,new LinearLayout.LayoutParams(dp(96),winterPhoto(photo)?dp(131):portraitHeight(96)));
        TextView heading=text(fullName,22,INK,true);
        heading.setGravity(Gravity.CENTER);
        add(identity,heading,8);
        String birthYear=value(coach,"birthYear");
        if (!birthYear.isEmpty()) {
            TextView year=text("Год рождения · "+birthYear,14,MUTED,false);
            year.setGravity(Gravity.CENTER);
            add(identity,year,4);
        }
        add(panel,identity,0);
        if(winterPhoto(photo)){
            add(panel,text("Демо-анкета · запись и чат недоступны",14,accentText(),true),10);
            resumeDetails(panel,coach);
            return;
        }
        String id=value(coach,"id");
        boolean canBook=role==Role.ATHLETE && !id.isEmpty() && value(coach,"samplePhoto").isEmpty()
            && !id.equals(value(state.optJSONObject("account"),"ownCoachId"));
        resumeDetails(panel,coach,canBook);
        coachReviews(id);
        if(!canBook)return;
        if(api!=null){
            SvoyApi current=api;
            request(()->current.json("/api/profile-view",obj("id",id)),result->{},error->{});
        }
        if (account==null) {
            add(footer,button("Войти, чтобы записаться",true,()->auth(false)),0);
            return;
        }
        Button favorite=button("",false,()->{});
        Runnable updateFavorite=()->{
            boolean selected=favoriteCoach(id);
            favorite.setText(selected?"В избранном":"В избранное");
            favorite.setSelected(selected);
            favorite.setCompoundDrawablesRelative(icon(selected?R.drawable.ui_heart_filled:R.drawable.ui_heart_outline,selected?0xffdd3b59:accentText()),null,null,null);
            favorite.setCompoundDrawablePadding(dp(8));
            favorite.setContentDescription(selected?"Убрать тренера из избранного":"Добавить тренера в избранное");
        };
        updateFavorite.run();
        favorite.setOnClickListener(v->{
            gentleFeedback(v);
            boolean selected=!favoriteCoach(id);
            favoriteCoaches().edit().putBoolean(favoriteKey(id),selected).apply();
            updateFavorite.run();
            if(selected)favoriteSnow(v);
        });
        add(panel,favorite,12);
        Button book=button("Записаться",true,()->selectTime(coach,()->trainer(coach,previous)));
        trainerCta(book);
        Button chat=button("Написать",false,()->openThread(id,"",value(coach,"name"),()->trainer(coach,previous)));
        LinearLayout booking=row();
        booking.setGravity(Gravity.CENTER_VERTICAL);
        book.setCompoundDrawablesRelative(icon(R.drawable.ui_calendar_days,book.getCurrentTextColor()),null,null,null);
        book.setCompoundDrawablePadding(dp(6));
        booking.addView(book,new LinearLayout.LayoutParams(0,-2,1));
        chat.setText("");
        chat.setContentDescription("Написать тренеру");
        chat.setTooltipText("Написать тренеру");
        chat.setPadding(0,0,0,0);
        chat.setForeground(icon(R.drawable.ui_chats,chat.getCurrentTextColor()));
        chat.setForegroundGravity(Gravity.CENTER);
        LinearLayout.LayoutParams chatSize=new LinearLayout.LayoutParams(dp(54),dp(54));
        chatSize.setMarginStart(dp(10));
        booking.addView(chat,chatSize);
        add(footer,booking,0);
    }

    private void selectTime(JSONObject coach,Runnable origin) {
        if(coach.optBoolean("groupTraining")){
            catalogChoice("Формат занятия",new String[]{"Личная тренировка","Групповая тренировка"},
                -1,i->selectTime(coach,i==1,origin));
        }else selectTime(coach,false,origin);
    }

    private void selectTime(JSONObject coach,boolean group,Runnable origin) {
        selectTime(coach,group,selectedDuration(),origin);
    }

    private void selectTime(JSONObject coach,boolean group,int duration,Runnable origin) {
        if(!coach.optBoolean("negotiable")){
            bookAtPrice(coach,group,duration,origin,sessionPrice(coach,duration));return;
        }
        page("Предложить цену",origin);
        LinearLayout panel=profileSection(value(coach,"name"),"Тренер подтвердит сумму или предложит другую.");
        EditText amount=field(panel,"За "+duration+" мин, ₽","",InputType.TYPE_CLASS_NUMBER);
        add(panel,button("Выбрать время",true,()->{
            if(!input(amount).matches("[0-9]{1,6}")||Integer.parseInt(input(amount))<1||Integer.parseInt(input(amount))>100000){
                amount.setError("Укажите сумму от 1 до 100 000 ₽");return;
            }
            bookAtPrice(coach,group,duration,origin,Integer.parseInt(input(amount)));
        }),10);
    }

    private void bookAtPrice(JSONObject coach,boolean group,int duration,Runnable origin,int total){
        showTrainingPicker(LocalDate.now(MOSCOW).plusDays(1),true,null,null,value(coach,"id"),group,duration,
            value(coach,"name")+"\n"+value(coach,"sport")+(group?" · Групповая":" · Личная")+" · "+duration+" мин\n"+value(coach,"place")+"\nСтоимость   "+java.text.NumberFormat.getIntegerInstance(RUSSIAN).format(total)+" ₽",null,(date,time)->{
            String iso=date.atTime(time).atZone(MOSCOW).toInstant().toString();
            SvoyApi current=api;
            request(()->(JSONObject)current.json("/api/bookings",
                obj("group",group,"coachId",value(coach,"id"),"total",total,"proposedPrice",coach.optBoolean("negotiable"),"durationMinutes",duration,"time",iso)),result->{
                String peer=value(result,"chatPeerId");
                if(!peer.isEmpty()&&peer.equals(openPeer)&&refreshVisible!=null){
                    refreshVisible.run();
                    scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
                    android.widget.Toast.makeText(this,"Заявка отправлена тренеру",android.widget.Toast.LENGTH_SHORT).show();
                }else {
                    page("Заявка отправлена",origin);
                    LinearLayout sent=card(body);
                    sectionHeading(sent,"Ждём ответа тренера",R.drawable.ui_calendar_days);
                    add(sent,text(value(coach,"name")+" · "+date.format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN))+" · "+time+" МСК",16,INK,true),10);
                    add(sent,button("Мои тренировки",true,()->openTrainingSchedule(false,origin)),12);
                    if(!peer.isEmpty())add(sent,button("Написать тренеру",false,()->openThread(peer,"",value(coach,"name"),origin)),8);
                }
            });
        });
    }

    private void showTrainingPicker(LocalDate initial,boolean withTime,
            java.util.function.BiConsumer<LocalDate,java.time.LocalTime> onSelected) {
        showTrainingPicker(initial,withTime,null,null,onSelected);
    }

    private void showTrainingPicker(LocalDate initial,boolean withTime,LocalDate minDate,LocalDate maxDate,
            java.util.function.BiConsumer<LocalDate,java.time.LocalTime> onSelected) {
        showTrainingPicker(initial,withTime,minDate,maxDate,null,null,onSelected);
    }

    private void showTrainingPicker(LocalDate initial,boolean withTime,LocalDate minDate,LocalDate maxDate,
            String summary,Instant original,java.util.function.BiConsumer<LocalDate,java.time.LocalTime> onSelected) {
        showTrainingPicker(initial,withTime,minDate,maxDate,null,false,120,summary,original,onSelected);
    }

    private void showTrainingPicker(LocalDate initial,boolean withTime,LocalDate minDate,LocalDate maxDate,
            String availabilityCoach,boolean group,int duration,String summary,Instant original,
            java.util.function.BiConsumer<LocalDate,java.time.LocalTime> onSelected) {
        if (withTime && initial.isBefore(LocalDate.now(MOSCOW))) initial=LocalDate.now(MOSCOW);
        android.app.Dialog dialog=new android.app.Dialog(this,dark
            ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout container=column();
        decorateScene(container);
        container.setPadding(dp(12),dp(8),dp(12),dp(12));
        android.widget.ImageButton close=new android.widget.ImageButton(this);
        pressMotion(close,.92f);
        close.setImageDrawable(icon(R.drawable.ui_back,INK));
        close.setContentDescription("Назад");
        close.setBackground(shape(WHITE,24));
        LinearLayout pickerHeader=row();
        pickerHeader.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        String heading=withTime?(original==null?"Дата и время":"Перенос занятия"):"Выберите день";
        TextView title=text(heading,20,INK,true);
        title.setPadding(dp(10),0,0,0);
        pickerHeader.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        TextView progress=text("1 / 2",14,accentText(),true);
        if(summary!=null)pickerHeader.addView(progress);
        add(container,pickerHeader,0);
        ScrollView pickerScroll=pageScroll();
        LinearLayout content=column();
        pickerScroll.addView(content);
        container.addView(pickerScroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView chosenLabel=text("",16,INK,true);
        chosenLabel.setGravity(Gravity.CENTER);
        if(!withTime)add(content,chosenLabel,8);
        TextView invalid=text("",14,ERROR,true);
        invalid.setVisibility(View.GONE);
        add(container,invalid,4);
        String dateAction=withTime?(summary==null?"Подтвердить время":"Проверить заявку"):maxDate!=null?"Показать отчёт":"Показать тренировки";
        Button next=button(dateAction,true,()->{});
        Runnable[] drawTimes=new Runnable[1];
        LocalDate today=LocalDate.now(MOSCOW);
        LocalDate[] selected={initial};
        LocalDate[] start={initial.minusDays(initial.getDayOfWeek().getValue()-1)};
        LinearLayout calendar=column();
        add(content,calendar,12);
        LinearLayout grid=column();
        TextView period=text("",14,INK,true);
        period.setGravity(Gravity.CENTER);
        Runnable[] render={null};
        Button earlier=button("‹",false,()->{ start[0]=start[0].minusWeeks(1); selected[0]=start[0]; if(withTime&&selected[0].isBefore(today))selected[0]=today; if(minDate!=null&&selected[0].isBefore(minDate))selected[0]=minDate; render[0].run(); slideSection(grid,-1); });
        earlier.setContentDescription("Предыдущая неделя");
        Button later=button("›",false,()->{ start[0]=start[0].plusWeeks(1); selected[0]=start[0]; render[0].run(); slideSection(grid,1); });
        later.setContentDescription("Следующая неделя");
        LinearLayout controls=row();
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(earlier,new LinearLayout.LayoutParams(dp(48),dp(48)));
        controls.addView(period,new LinearLayout.LayoutParams(0,-2,1));
        controls.addView(later,new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(calendar,controls,0);
        add(calendar,grid,8);
        DateTimeFormatter shortDate=DateTimeFormatter.ofPattern("d MMM",RUSSIAN);
        DateTimeFormatter longDate=DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",RUSSIAN);
        render[0]=()->{
            chosenLabel.setText(selected[0].format(longDate));
            period.setText(start[0].format(shortDate)+" — "+start[0].plusDays(6).format(shortDate));
            earlier.setEnabled((withTime? !start[0].minusDays(1).isBefore(today):true)
                &&(minDate==null||!start[0].minusDays(1).isBefore(minDate)));
            later.setEnabled(maxDate==null||!start[0].plusDays(7).isAfter(maxDate));
            grid.removeAllViews();
            String[] week={"Пн","Вт","Ср","Чт","Пт","Сб","Вс"};
            LinearLayout line=row();
            for (int day=0;day<7;day++) {
                LocalDate date=start[0].plusDays(day);
                boolean active=date.equals(selected[0]);
                Button cell=button(week[day]+"\n"+date.getDayOfMonth(),active,()->{
                    selected[0]=date;
                    render[0].run();
                });
                cell.setTextSize(15);
                cell.setLineSpacing(dp(4),1);
                cell.setPadding(0,dp(9),0,dp(9));
                cell.setMinHeight(dp(72));
                pressMotion(cell,.96f);
                cell.setEnabled((!withTime || !date.isBefore(today))
                    &&(minDate==null||!date.isBefore(minDate))
                    &&(maxDate==null||!date.isAfter(maxDate)));
                cell.setAlpha(cell.isEnabled()?1f:.38f);
                cell.setSelected(active);
                cell.setContentDescription(date.format(longDate)+(active?", выбрано":""));
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-2,1);
                size.setMargins(dp(2),0,dp(2),0);
                line.addView(cell,size);
            }
            add(grid,line,0);
            if(withTime&&drawTimes[0]!=null)drawTimes[0].run();
        };
        LinearLayout timePanel=column();
        add(content,timePanel,14);
        java.time.LocalTime[] chosen={original==null?null:original.atZone(MOSCOW).toLocalTime().withSecond(0).withNano(0)};
        java.util.Map<LocalDate,java.util.Set<String>> busyByDay=new java.util.HashMap<>();
        java.util.Set<LocalDate> loadingDays=new java.util.HashSet<>();
        drawTimes[0]=()->{
            timePanel.removeAllViews();
            invalid.setVisibility(View.GONE);
            next.setEnabled(false);
            next.setText(dateAction);
            LocalDate day=selected[0];
            if(availabilityCoach!=null&&!busyByDay.containsKey(day)){
                add(timePanel,text("Проверяем расписание…",15,MUTED,false),12);
                if(!loadingDays.add(day))return;
                SvoyApi client=api;
                request(()->(JSONObject)client.json("/api/booking-availability",
                    obj("coachId",availabilityCoach,"date",day.toString(),"group",group,"durationMinutes",duration)),result->{
                        loadingDays.remove(day);
                        JSONArray busy=list(result,"busy");
                        java.util.Set<String> slots=new java.util.HashSet<>();
                        for(int i=0;i<busy.length();i++)slots.add(busy.optString(i));
                        busyByDay.put(day,slots);
                        if(dialog.isShowing()&&day.equals(selected[0])&&timePanel.getVisibility()==View.VISIBLE)drawTimes[0].run();
                    },error->{
                        loadingDays.remove(day);
                        if(!dialog.isShowing()||!day.equals(selected[0]))return;
                        timePanel.removeAllViews();
                        add(timePanel,text("Не удалось проверить расписание",16,MUTED,false),8);
                        add(timePanel,button("Повторить",false,drawTimes[0]),10);
                    });
                return;
            }
            java.util.Set<String> busy=busyByDay.getOrDefault(day,java.util.Collections.emptySet());
            java.util.List<java.time.LocalTime> options=new java.util.ArrayList<>();
            for(int i=0;i<=75;i++){
                java.time.LocalTime slot=java.time.LocalTime.of(8,0).plusMinutes(10L*i);
                if(!selected[0].atTime(slot).atZone(MOSCOW).toInstant().isAfter(Instant.now()))continue;
                if(busy.contains(slot.toString()))continue;
                options.add(slot);
            }
            if(options.isEmpty()){
                chosen[0]=null;
                add(timePanel,text("Свободного времени нет. Выберите другой день.",16,MUTED,false),12);
                return;
            }
            if(!options.contains(chosen[0]))chosen[0]=options.get(0);
            next.setEnabled(true);
            LinearLayout panel=column();
            panel.setBackground(surface(WHITE,22));
            panel.setPadding(dp(12),dp(14),dp(12),dp(12));
            add(timePanel,panel,0);
            TextView dayTitle=text(day.format(DateTimeFormatter.ofPattern("d MMMM",RUSSIAN))+" · "+duration+" мин · МСК",16,INK,true);
            dayTitle.setGravity(Gravity.CENTER);
            add(panel,dayTitle,0);
            LinearLayout labels=row();
            for(String label:new String[]{"Начало","Окончание"}){
                TextView caption=text(label,14,MUTED,true);
                caption.setGravity(Gravity.CENTER);
                labels.addView(caption,new LinearLayout.LayoutParams(0,-2,1));
            }
            add(panel,labels,14);
            android.widget.FrameLayout dial=new android.widget.FrameLayout(this);
            int step=dp(46);
            View band=new View(this);
            band.setBackground(shape(dark?0xff503328:0xffffead7,16));
            dial.addView(band,new android.widget.FrameLayout.LayoutParams(-1,step,Gravity.CENTER));
            LinearLayout wheels=row();
            dial.addView(wheels,new android.widget.FrameLayout.LayoutParams(-1,-1));
            TextView to=text("до",15,MUTED,false);
            to.setGravity(Gravity.CENTER);
            dial.addView(to,new android.widget.FrameLayout.LayoutParams(dp(32),step,Gravity.CENTER));
            panel.addView(dial,new LinearLayout.LayoutParams(-1,5*step));
            int[] position={options.indexOf(chosen[0])};
            boolean sound=preference("timePickerSound",true);
            Runnable sync=()->{
                chosen[0]=options.get(position[0]);
                next.setText(dateAction+" · "+chosen[0]+"–"+chosen[0].plusMinutes(duration));
                invalid.setVisibility(View.GONE);
                for(int i=0;i<wheels.getChildCount();i++){
                    View wheel=wheels.getChildAt(i);
                    wheel.setContentDescription((i==0?"Начало ":"Окончание ")+chosen[0].plusMinutes(i*duration));
                    wheel.invalidate();
                }
            };
            for(int part=0;part<2;part++){
                int offset=part*duration;
                View wheel=new View(this){
                    final android.graphics.Paint ink=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    float start,shift;
                    int first;
                    boolean moved;
                    void select(int index){
                        int target=Math.max(0,Math.min(options.size()-1,index));
                        if(target==position[0])return;
                        position[0]=target;
                        sync.run();
                        if(sound)playSoundEffect(android.view.SoundEffectConstants.CLICK);
                    }
                    @Override protected void onDraw(android.graphics.Canvas canvas){
                        ink.setTextAlign(android.graphics.Paint.Align.CENTER);
                        ink.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                        for(int j=-3;j<=3;j++){
                            int at=position[0]+j;
                            if(at<0||at>=options.size())continue;
                            float delta=j*step+shift;
                            float weight=Math.max(0,1-Math.abs(delta)/step);
                            ink.setTextSize(Math.min(getWidth()*.255f,dp(18)+weight*dp(9)));
                            ink.setColor(weight>.5f?accentText():MUTED);
                            ink.setAlpha(Math.max(0,255-(int)(Math.abs(delta)*90/step)));
                            canvas.drawText(options.get(at).plusMinutes(offset).toString(),getWidth()/2f,
                                getHeight()/2f+delta-(ink.ascent()+ink.descent())/2,ink);
                        }
                    }
                    @Override public boolean performClick(){
                        super.performClick();
                        select(position[0]+1);
                        return true;
                    }
                    @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info){
                        super.onInitializeAccessibilityNodeInfo(info);
                        info.setScrollable(true);
                        if(position[0]>0)info.addAction(8192);
                        if(position[0]<options.size()-1)info.addAction(4096);
                    }
                    @Override public boolean performAccessibilityAction(int action,android.os.Bundle args){
                        if(action==4096||action==8192){select(position[0]+(action==4096?1:-1));return true;}
                        return super.performAccessibilityAction(action,args);
                    }
                    @Override public boolean onTouchEvent(android.view.MotionEvent e){
                        float y=e.getY();
                        switch(e.getActionMasked()){
                            case 0:
                                getParent().requestDisallowInterceptTouchEvent(true);
                                first=position[0]; start=y; moved=false; break;
                            case 2:
                                if(Math.abs(y-start)>dp(5))moved=true;
                                if(moved){
                                    int target=first+Math.round((start-y)/step);
                                    select(target);
                                    shift=target==position[0]?y-start+(position[0]-first)*step:0;
                                    invalidate();
                                }
                                break;
                            case 1:
                            case 3:
                                getParent().requestDisallowInterceptTouchEvent(false);
                                if(!moved&&e.getActionMasked()==1)select(first+Math.round((y-getHeight()/2f)/step));
                                shift=0; invalidate(); break;
                        }
                        return true;
                    }
                };
                wheel.setFocusable(true);
                wheel.setClickable(true);
                wheel.setSoundEffectsEnabled(sound);
                wheels.addView(wheel,new LinearLayout.LayoutParams(0,-1,1));
            }
            sync.run();
            TextView hint=text(options.size()==1?"Остался один свободный интервал":"Прокрутите время или нажмите на него",13,MUTED,false);
            hint.setGravity(Gravity.CENTER);
            add(panel,hint,4);

        };
        LinearLayout review=column();
        review.setVisibility(View.GONE);
        add(content,review,18);
        TextView finalTime=text("",23,accentText(),true);
        if(summary!=null){
            review.setBackground(surface(WHITE,18));
            review.setPadding(dp(16),dp(16),dp(16),dp(16));
            add(review,chosenLabel,0);
            finalTime.setGravity(Gravity.CENTER);
            add(review,finalTime,6);
            if(availabilityCoach!=null)add(review,text("Тренер получит заявку. Дождитесь подтверждения в разделе «Мои тренировки».",15,MUTED,false),10);
            LinearLayout info=column();
            info.setBackground(shape(WHITE,18));
            info.setPadding(dp(16),dp(14),dp(16),dp(14));
            int i=0;
            for(String part:summary.split("\n")){
                if(part.trim().isEmpty())continue;
                boolean price=part.startsWith("Стоимость");
                add(info,text(part,i==0?17:15,price?accentText():i==1?MUTED:INK,i==0||price),i==0?0:6);
                i++;
            }
            add(content,info,12);
        }
        Runnable goBack=()->{
            if(review.getVisibility()!=View.VISIBLE){dialog.dismiss();return;}
            review.setVisibility(View.GONE);
            calendar.setVisibility(View.VISIBLE);
            timePanel.setVisibility(View.VISIBLE);
            progress.setText("1 / 2");
            title.setText(heading);
            drawTimes[0].run();
            invalid.setVisibility(View.GONE);
            pickerScroll.scrollTo(0,0);
            slideSection(content,-1);
        };
        if(summary!=null)add(review,button("Изменить дату и время",false,goBack),14);
        close.setOnClickListener(view->goBack.run());
        if(android.os.Build.VERSION.SDK_INT>=33){
            dialog.setOnShowListener(d->dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,goBack::run));
        }
        dialog.setOnKeyListener((d,key,event)->{
            if (key!=KeyEvent.KEYCODE_BACK || calendar.getVisibility()==View.VISIBLE) return false;
            if (event.getAction()==KeyEvent.ACTION_UP) goBack.run();
            return true;
        });
        next.setOnClickListener(view->{
            gentleFeedback(view);
            java.time.LocalTime time=withTime?chosen[0]
                :java.time.LocalTime.MIDNIGHT;
            if(withTime&&time!=null&&busyByDay.getOrDefault(selected[0],java.util.Collections.emptySet()).contains(time.toString())){
                invalid.setText("Это время занято. Выберите другой интервал.");
                invalid.setVisibility(View.VISIBLE);
                return;
            }
            if(withTime && time==null){ invalid.setText("Выберите время");invalid.setVisibility(View.VISIBLE);return;}
            if (withTime && !selected[0].atTime(time).atZone(MOSCOW).toInstant().isAfter(Instant.now())) {
                invalid.setText("Выберите время в будущем.");
                invalid.setVisibility(View.VISIBLE);
                return;
            }
            if (summary!=null && review.getVisibility()!=View.VISIBLE) {
                if(original!=null && selected[0].atTime(time).atZone(MOSCOW).toInstant()
                    .equals(original.truncatedTo(java.time.temporal.ChronoUnit.MINUTES))){
                    invalid.setText("Выберите другое время.");
                    invalid.setVisibility(View.VISIBLE);
                    return;
                }
                invalid.setVisibility(View.GONE);
                timePanel.setVisibility(View.GONE);
                calendar.setVisibility(View.GONE);
                progress.setText("2 / 2");
                title.setText(original==null?"Проверьте заявку":"Проверьте перенос");
                finalTime.setText(time+" – "+time.plusMinutes(duration)+" МСК");
                review.setVisibility(View.VISIBLE);
                slideSection(review,1);
                next.setText(original==null?"Отправить заявку":"Предложить перенос");
                pickerScroll.scrollTo(0,0);
                return;
            }
            if(!next.isEnabled())return;
            next.setEnabled(false);
            dialog.dismiss();
            onSelected.accept(selected[0],time);
        });
        add(container,next,8);
        dialog.setContentView(container);
        dialog.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        dialog.show();
        render[0].run();
        android.view.Window window=dialog.getWindow();
        window.setLayout(-1,-1);
        window.setStatusBarColor(PAPER);
        window.setNavigationBarColor(PAPER);
        window.getDecorView().setSystemUiVisibility(dark?0:
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    private boolean coachReviewApproved(){
        return role==Role.COACH&&state.optJSONObject("ownCoach")!=null
            &&"approved".equals(value(state.optJSONObject("review"),"status"));
    }

    private long nextCoachReviewRefresh;

    private void refreshCoachReview(){
        if(role!=Role.COACH||!entryVerified||account==null||appLock!=null||!"Главная".equals(visibleTitle)
                ||state.optJSONObject("ownCoach")==null||coachReviewApproved()||!internetAvailable())return;
        long now=android.os.SystemClock.elapsedRealtime();
        if(now<nextCoachReviewRefresh)return;
        nextCoachReviewRefresh=now+30000;
        SvoyApi client=api;
        request(()->(JSONObject)client.json("/api/state",null),snapshot->{
            state=snapshot;
            saveWidgetSchedule();
            if(coachReviewApproved())home();
        },error->{});
    }

    private void promptApprovedCoachPhone(){
        if(role!=Role.COACH||!entryVerified||state.optJSONObject("ownCoach")==null)return;
        if(!coachReviewApproved())return;
        LinearLayout prompt=column();
        add(body,prompt,0);
        SvoyApi current=api;
        request(()->(JSONObject)current.json("/api/account/phone",null),result->{
            if(result.optBoolean("enabled")&&value(result,"phone").isEmpty()&&entryVerified&&appLock==null&&prompt.isAttachedToWindow())
                actionBanner(prompt,BannerTone.ACCOUNT,11,"Контакт для связи","Подтвердите номер","Привязать",()->accountPhone(this::home));
        },error->{});
    }

    private void accountPhone(Runnable back){
        page("Телефон аккаунта",back);
        currentRoute=()->()->accountPhone(back);
        LinearLayout panel=card(body);
        TextView loading=text("Проверяем привязку…",15,MUTED,false);
        add(panel,loading,0);
        SvoyApi client=api;
        Runnable refresh=()->accountPhone(back);
        request(()->(JSONObject)client.json("/api/account/phone",null),result->{
            panel.removeView(loading);
            String confirmed=value(result,"phone");
            boolean linked=!confirmed.isEmpty();
            sectionHeading(panel,linked?"Номер подтверждён":"Номер не привязан",R.drawable.ui_shield_check);
            if(linked)add(panel,text("+"+confirmed,21,INK,true),10);
            add(panel,text(linked?"С этим номером можно войти в аккаунт. При смене старый номер останется привязан до подтверждения нового.":
                "Привяжите номер для входа. Для профилей спортсмена и тренера в одном аккаунте достаточно одной проверки.",15,MUTED,false),10);
            if(result.optBoolean("enabled")){
                add(panel,button(linked?"Сменить номер":"Привязать номер",true,()->coachPhoneNumber(refresh,refresh)),14);
            }else add(panel,text("Подтверждение временно недоступно.",15,MUTED,false),10);
        },error->{
            loading.setText(error);
            add(panel,button("Повторить",false,refresh),10);
        });
    }

    private void openBookingContact(String id,String peer,String name,String sport,Runnable previous){
        page("Контакты тренера",previous);
        currentRoute=()->()->openBookingContact(id,peer,name,sport,previous);
        LinearLayout identity=card(body);
        JSONObject coach=catalogCoach(peer);
        add(identity,contactRow(name.isEmpty()?"Тренер":name,sport,coach==null?"":coachPhoto(coach),false),0);
        if(!peer.isEmpty()){
            LinearLayout chat=card(body);
            settingsRow(chat,R.drawable.ui_chats,"Написать тренеру","Чат",()->openThread(peer,"",name,
                ()->openBookingContact(id,peer,name,sport,previous)));
        }
        LinearLayout phone=card(body);
        sectionHeading(phone,"Телефон",R.drawable.ui_profile);
        TextView loading=text("Проверяем доступность номера…",14,MUTED,false);
        add(phone,loading,8);
        SvoyApi client=api;
        request(()->(JSONObject)client.json("/api/booking-contact",obj("id",id)),contact->{
            if(!phone.isAttachedToWindow())return;
            String number=value(contact,"phone");
            if(!number.matches("7[0-9]{10}")){
                loading.setText("Тренер ещё не подтвердил номер. Напишите ему в чат.");
                return;
            }
            loading.setText("+"+number);
            loading.setTextSize(20);
            loading.setTextColor(INK);
            add(phone,button("Позвонить",true,()->{
                try{startActivity(new Intent(Intent.ACTION_DIAL,Uri.parse("tel:+"+number)));}
                catch(android.content.ActivityNotFoundException e){message("На устройстве нет приложения для звонков.");}
            }),10);
            settingsRow(phone,R.drawable.ui_clipboard_list,"Скопировать номер","",()->{
                android.content.ClipboardManager clipboard=getSystemService(android.content.ClipboardManager.class);
                if(clipboard!=null){clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Телефон тренера","+"+number));message("Номер скопирован");}
            });
        },error->{if(phone.isAttachedToWindow())loading.setText("Номер недоступен. Вы можете связаться с тренером в чате.");});
    }

    private void coachPhoneNumber(Runnable after,Runnable back){
        phoneForm(after,back,"+7",false);
    }

    private String loginPhoneHint;
    private boolean setupAfterPhone;

    private void completePrimary(JSONObject proof){
        if(!proof.optBoolean("mfa")){
            // Earlier servers use the established session directly during a rolling update.
            activate(false,true);
            return;
        }
        Runnable restart=role==Role.COACH?this::coachEntry:this::athleteEntry;
        boolean phone=proof.optBoolean("phone"),totp=proof.optBoolean("totp");
        boolean enroll=proof.optBoolean("enroll"),bind=proof.optBoolean("phoneFirst");
        String mask=value(proof,"masked");
        Runnable again=()->completePrimary(proof);
        Runnable startPhone=()->{
            setupAfterPhone=false;
            loginPhoneHint=mask.isEmpty()?"Укажите свой номер и нажмите «Продолжить». После проверки привяжем его к аккаунту.":"Введите привязанный номер "+mask+".";
            phoneForm(()->activate(false,true),totp?again:restart,"+7",true);
        };
        if(!totp&&phone){startPhone.run();return;}
        if(!phone){authenticator(proof,restart);return;}
        LinearLayout form=guidedAccessCard(4,"Защита аккаунта",enroll?
            "Выберите, как подтверждать вход: звонком со своего номера или кодом из Google Authenticator.":
            "Нажмите на удобный способ и подтвердите вход.",10,restart);
        add(form,accessPrimary(button("Google Authenticator",true,()->{
            if(bind){
                setupAfterPhone=true;
                loginPhoneHint="Для подключения приложения сначала подтвердите номер "+mask+".";
                phoneForm(()->authenticator(proof,again),again,"+7",true);
            }else authenticator(proof,again);
        })),16);
        add(form,text(bind?"Для подключения сначала подтвердите привязанный номер.":"Шестизначный код из приложения, без SMS.",14,MUTED,false),6);
        add(form,button(mask.isEmpty()?"По телефону":"Телефон "+mask,false,startPhone),16);
        add(form,text("Позвоните с привязанного номера для подтверждения.",14,MUTED,false),6);
    }

    private void authenticator(JSONObject proof,Runnable back){
        LinearLayout form=guidedAccessCard(4,"Google Authenticator","Откройте Google Authenticator и введите шестизначный код.",11,back);
        SvoyApi client=api;
        message("Готовим проверку…");
        request(()->(JSONObject)client.json("/api/auth/factor/totp",obj()),data->{
            message("");
            String key=value(data,"secret");
            authHeading(form,key.isEmpty()?"Код из приложения":"Подключите Authenticator",key.isEmpty()?"Введите текущий код для «Свой темп».":"В Google Authenticator нажмите «+» и введите ключ вручную. С другого устройства можно отсканировать QR-код.");
            if(!key.isEmpty()){
                ImageView qr=new ImageView(this);
                qr.setImageBitmap(decodeTrainingQr(value(data,"qr")));
                qr.setContentDescription("QR-код для Google Authenticator");
                form.addView(qr,new LinearLayout.LayoutParams(-1,dp(162)));
                TextView secret=text(key,15,INK,true);
                secret.setTypeface(android.graphics.Typeface.MONOSPACE);
                secret.setTextIsSelectable(true);
                secret.setGravity(Gravity.CENTER);
                add(form,secret,8);
                add(form,text("Не передавайте ключ и QR-код другим людям.",13,MUTED,false),6);
            }
            EditText code=field(form,"Код из приложения","",InputType.TYPE_CLASS_NUMBER);
            code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
            Button verify=submit(form,role==Role.COACH?"Продолжить":"Войти",true,"/api/auth/factor/confirm",
                ()->completeCode(code,6)?obj("code",input(code)):null,this::completePrimary);
            doneSubmits(code,verify);
        },this::message);
    }

    private void phoneForm(Runnable after,Runnable back,String number,boolean login){
        boolean guided=login&&role!=Role.ADMIN;
        if(!guided)page(login?"Подтверждение входа":"Телефон аккаунта",back);
        LinearLayout form=guided?guidedAccessCard(4,"Подтвердите телефон",loginPhoneHint,11,back):authCard();
        if(!guided)authHeading(form,login?"Проверка телефона":"Подтвердите номер",login?loginPhoneHint:"Укажите номер, с которого вы сможете позвонить для подтверждения.");
        EditText phone=field(form,"Номер телефона",number,InputType.TYPE_CLASS_PHONE);
        phone.setAutofillHints(View.AUTOFILL_HINT_PHONE);
        phone.setSelection(phone.length());
        phone.setHint("+7 900 000-00-00");
        phone.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        add(form,text("Подтверждение звонком",16,INK,true),12);
        add(form,text("На следующем шаге вы получите номер, на который нужно позвонить с указанного телефона.",14,MUTED,false),6);
        String[] draft={number};
        Button proceed=submit(form,"Продолжить",true,login?"/api/auth/phone/captcha":"/api/account/phone/captcha",()->{
            String digits=input(phone).replaceAll("[+ ()  -]","");
            if(digits.matches("[0-9]{10}"))digits="7"+digits;
            if(!digits.matches("[78][0-9]{10}")){
                authInputError(phone,"Проверьте номер. Пример +7 900 000-00-00");
                phone.requestFocus();
                return null;
            }
            draft[0]="+7"+digits.substring(1);
            return obj("number",draft[0],"setup",login&&setupAfterPhone,"paid",false,"sms",false,"callCheck",true);
        },challenge->coachPhoneCaptcha(challenge,after,back,draft[0],login));
        if(guided)accessPrimary(proceed);
        doneSubmits(phone,proceed);
        if(login)add(form,button("Войти по почте",false,()->auth(false)),10);

    }

    private void coachPhoneCaptcha(JSONObject challenge,Runnable after,Runnable back,String number,boolean login){
        Runnable change=()->phoneForm(after,back,number,login);
        boolean guided=login&&role!=Role.ADMIN;
        if(!guided)page("Проверка безопасности",change);
        LinearLayout form=guided?guidedAccessCard(4,"Проверка безопасности",
            "Введите шесть цифр с картинки. Затем покажу номер для звонка.",4,change):authCard();
        boolean transfer=challenge.optBoolean("transfer");
        if(!guided)authHeading(form,transfer?"Перенос номера":"Проверка безопасности",transfer
            ?"Номер привязан к другому аккаунту."
            :"Введите шесть цифр с картинки. Затем появится номер для звонка.");
        Bitmap picture=decodeTrainingQr(value(challenge,"image"));
        if(picture==null){message("Капча не загрузилась. Попробуйте ещё раз.");return;}
        ImageView image=new ImageView(this);
        image.setImageBitmap(picture);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("Цифры для проверки безопасности");
        form.addView(image,new LinearLayout.LayoutParams(-1,dp(guided?108:90)));
        EditText[] digits=captchaDigits(form);
        Button sendCode=submit(form,transfer?"Подтвердить перенос":"Показать номер для звонка",true,login?"/api/auth/phone/send":"/api/account/phone/send",
            ()->{
                StringBuilder entered=new StringBuilder();
                for(EditText digit:digits){
                    if(input(digit).isEmpty()){digit.requestFocus();message("Введите шесть цифр с картинки.");return null;}
                    entered.append(input(digit));
                }
                return obj("challengeId",value(challenge,"challengeId"),"code",entered.toString(),"transfer",transfer);
            },
            result->coachPhoneVerify(result,after,change,login));
        if(guided)accessPrimary(sendCode);
        doneSubmits(digits[5],sendCode);
        if(login)add(form,button("Войти по почте",false,()->auth(false)),8);
        add(form,button("Изменить номер или обновить капчу",false,change),8);
    }

    private void coachPhoneVerify(JSONObject challenge,Runnable after,Runnable change,boolean login){
        if("callcheck".equals(value(challenge,"method"))){
            phoneCallCheck(challenge,after,change,login);
            return;
        }
        boolean call="call".equals(value(challenge,"method"));
        int length=call?4:6;
        boolean guided=login&&role!=Role.ADMIN;
        String title=call?"Код из звонка":"Код из SMS";
        if(!guided)page(title,change);
        LinearLayout form=guided?guidedAccessCard(4,title,call?"Введите последние четыре цифры номера, с которого вам позвонили.":"Введите код из SMS в течение 10 минут. Никому его не сообщайте.",11,change):authCard();
        if(!guided)authHeading(form,call?"Введите последние 4 цифры номера, с которого вам позвонили":"Введите код из SMS",call
            ?"Откройте список входящих вызовов и введите последние четыре цифры номера, с которого поступил звонок. Код действует 10 минут."
            :"Код действует 10 минут. Никому его не сообщайте.");
        EditText code=field(form,call?"Четыре цифры":"Шесть цифр","",InputType.TYPE_CLASS_NUMBER);
        if(!call)code.setAutofillHints("smsOTPCode");
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        Button confirm=submit(form,login&&!setupAfterPhone?"Войти":"Подтвердить номер",true,login?"/api/auth/phone/verify":"/api/account/phone/verify",
            ()->completeCode(code,length)?obj("challengeId",value(challenge,"challengeId"),"code",input(code)):null,
            result->{
                if(!login)android.widget.Toast.makeText(this,"Номер подтверждён",android.widget.Toast.LENGTH_SHORT).show();
                after.run();
            });
        if(guided)accessPrimary(confirm);
        doneSubmits(code,confirm);
        if(!call){
            Button retry=button("Запросить SMS повторно",false,change);
            add(form,retry,8);
            long ready=android.os.SystemClock.elapsedRealtime()+30000;
            retry.post(new Runnable(){
                public void run(){
                    if(!retry.isAttachedToWindow())return;
                    long seconds=(ready-android.os.SystemClock.elapsedRealtime()+999)/1000;
                    retry.setEnabled(seconds<=0);
                    retry.setText(seconds>0?"Повторить через "+seconds+" с":"Запросить SMS повторно");
                    if(seconds>0)retry.postDelayed(this,1000);
                }
            });
        }
        add(form,button("Изменить номер или способ",false,change),8);
    }

    private void phoneCallCheck(JSONObject challenge,Runnable after,Runnable change,boolean login){
        boolean guided=login&&role!=Role.ADMIN;
        if(!guided)page("Подтверждение звонком",change);
        LinearLayout form=guided?guidedAccessCard(4,"Подтверждение звонком",
            "Позвоните в течение 5 минут с указанного номера. Затем вернитесь в приложение.",11,change):card(body);
        currentRoute=()->()->phoneCallCheck(challenge,after,change,login);
        if(!guided)sectionHeading(form,"Позвоните со своего номера",R.drawable.ui_profile);
        if(!guided)add(form,text("Нажмите «Позвонить» и сделайте вызов в течение 5 минут. Если у вас две SIM-карты, выберите ту, чей номер указали.",16,MUTED,false),8);
        String number=value(challenge,"callPhone");
        add(form,text(number,23,INK,true),12);
        boolean[] dialed={false};
        Button dial=button("Позвонить",true,()->{dialed[0]=true;dialVerification(number);});
        add(form,guided?accessPrimary(dial):dial,10);
        String backup=value(challenge,"callPhone2");
        if(!backup.isEmpty())settingsRow(form,R.drawable.ui_profile,"Запасной номер",backup,()->{dialed[0]=true;dialVerification(backup);});
        LinearLayout check=guided?column():card(body);
        if(guided)add(form,check,16);
        check.setGravity(Gravity.CENTER_HORIZONTAL);
        android.widget.ProgressBar spinner=new android.widget.ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(accentText()));
        check.addView(spinner,new LinearLayout.LayoutParams(dp(36),dp(36)));
        TextView waiting=text("Нажмите «Позвонить»",18,INK,true);
        waiting.setGravity(Gravity.CENTER);
        waiting.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(check,waiting,10);
        TextView description=text("После звонка подтверждение произойдёт автоматически.",14,MUTED,false);
        description.setGravity(Gravity.CENTER);
        add(check,description,5);
        add(check,button("Изменить номер",false,change),10);

        int routeScreen=screen;
        long expires=challenge.optLong("expiresAt",System.currentTimeMillis()+300000);
        SvoyApi client=api;
        Runnable poll=new Runnable(){
            @Override public void run(){
                if(screen!=routeScreen||!check.isAttachedToWindow())return;
                if(System.currentTimeMillis()>expires){
                    spinner.setVisibility(View.GONE);
                    waiting.setText("Время подтверждения истекло");
                    description.setText("Нажмите «Изменить номер», чтобы получить новый номер для звонка.");
                    return;
                }
                if(!foreground||(!login&&!entryVerified)||appLock!=null){
                    ui.postDelayed(this,1000);
                    return;
                }
                request(()->{
                    try{return (JSONObject)client.json(login?"/api/auth/phone/verify":"/api/account/phone/verify",
                        obj("challengeId",value(challenge,"challengeId"),"code",""));}
                    catch(SvoyApi.Failure error){return obj("pollStatus",error.status);}
                },result->{
                    if(!check.isAttachedToWindow())return;
                    int status=result.optInt("pollStatus",0);
                    if(status==0&&(login?(result.optBoolean("verified")||result.optBoolean("mfa")):!value(result,"phone").isEmpty())){
                        spinner.setVisibility(View.GONE);
                        ImageView success=new ImageView(CoachActivity.this);
                        success.setImageDrawable(icon(R.drawable.ui_shield_check,accentText()));
                        check.addView(success,0,new LinearLayout.LayoutParams(dp(58),dp(58)));
                        success.setScaleX(.5f);
                        success.setScaleY(.5f);
                        success.setAlpha(0f);
                        success.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320).start();
                        waiting.setText("Номер подтверждён");
                        description.setText("Переходим дальше…");
                        ui.postDelayed(()->{if(screen==routeScreen&&check.isAttachedToWindow())after.run();},900);
                        return;
                    }
                    if(status==410||status==401||status==403||status==409){
                        spinner.setVisibility(View.GONE);
                        waiting.setText(status==410?"Время подтверждения истекло":"Не удалось подтвердить номер");
                        description.setText("Начните проверку заново.");
                        return;
                    }
                    long left=Math.max(0,(expires-System.currentTimeMillis())/1000);
                    waiting.setText((status==502?"Повторяем проверку":dialed[0]?"Проверяем звонок":"Нажмите «Позвонить»")
                        +String.format(RUSSIAN," · %d:%02d",left/60,left%60));
                    ui.postDelayed(this,login?11000:3500);
                },error->{
                    waiting.setText("Нет связи. Повторяем проверку…");
                    ui.postDelayed(this,login?11000:5000);
                });
            }
        };
        check.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View view){}
            public void onViewDetachedFromWindow(View view){ui.removeCallbacks(poll);}
        });
        ui.postDelayed(poll,500);
    }

    private void dialVerification(String number){
        if(!number.matches("\\+[0-9]{8,15}"))return;
        try{startActivity(new Intent(Intent.ACTION_DIAL,Uri.parse("tel:"+number)));}
        catch(android.content.ActivityNotFoundException error){message("На устройстве нет приложения для звонков.");}
    }

    private void profileOverview() {
        int done=0,planned=0;
        JSONArray bookings=list(state,"bookings");
        for(int i=0;i<bookings.length();i++){
            JSONObject item=bookings.optJSONObject(i);
            if(item==null)continue;
            JSONObject lesson=item.optJSONObject("lesson");
            if(lesson!=null&&lesson.optBoolean("finished"))done++;
            else if("confirmed".equals(value(item,"status"))){
                try{if(Instant.parse(value(item,"time")).isAfter(Instant.now()))planned++;}
                catch(java.time.format.DateTimeParseException ignored){}
            }
        }
        LinearLayout summary=row();
        for(int i=0;i<2;i++){
            boolean future=i==0;
            LinearLayout tile=column();
            tile.setPadding(dp(14),dp(13),dp(12),dp(13));
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(WHITE,18),null));
            TextView count=text(String.valueOf(future?planned:done),25,INK,true);
            count.setCompoundDrawablesRelative(null,null,icon(future?R.drawable.ui_calendar_days:R.drawable.ui_activity,accentText()),null);
            add(tile,count,0);
            add(tile,text(future?"Впереди":"Завершено",14,MUTED,false),3);
            tile.setFocusable(true);
            tile.setOnClickListener(v->{
                gentleFeedback(v);
                if(future)openTrainingSchedule(false,this::profile);
                else switchTab(-1,this::activityPage);
            });
            LinearLayout.LayoutParams slot=new LinearLayout.LayoutParams(0,-1,1);
            if(!future)slot.setMarginStart(dp(10));
            summary.addView(tile,slot);
        }
        add(body,summary,12);
        LinearLayout menu=card(body);
        sectionHeading(menu,"Мои тренировки",R.drawable.ui_dumbbell);
        profileLink(menu,"Расписание",R.drawable.ui_calendar_days,()->openTrainingSchedule(false,this::profile));
        profileLink(menu,"Заявки на тренировку",R.drawable.ui_clipboard_list,()->openTrainingSchedule(true,this::profile));
        if(role==Role.ATHLETE){
            profileLink(menu,"Избранные тренеры",R.drawable.ui_heart_outline,()->{
                catalogOrigin=currentDestination(this::profile);
                favoritesOnly=true;showAllTrainers=true;catalog();
            });
            profileLink(menu,"Получить предложения тренеров",R.drawable.ui_search,this::startTrainingRequests);
        }

    }

    private void profileLink(LinearLayout panel,String label,int glyph,Runnable open){
        TextView action=text(label,16,INK,false);
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setMinHeight(dp(52));
        action.setCompoundDrawablePadding(dp(12));
        action.setCompoundDrawablesRelative(icon(glyph,accentText()),null,null,null);
        action.setPadding(dp(4),dp(8),0,dp(8));
        LinearLayout line=row();
        line.addView(action,new LinearLayout.LayoutParams(0,-2,1));
        ImageView arrow=new ImageView(this);
        arrow.setImageDrawable(icon(R.drawable.ui_back,MUTED));
        arrow.setRotation(180);
        line.addView(arrow,new LinearLayout.LayoutParams(dp(18),dp(18)));
        line.setFocusable(true);
        line.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),null,shape(WHITE,12)));
        line.setOnClickListener(v->{gentleFeedback(v);open.run();});
        add(panel,line,3);
    }

    private void profile() {
        page("Профиль", null);
        nav(3);
        JSONObject user = state.optJSONObject("user");
        JSONObject resume = state.optJSONObject("ownCoach");
        if (role==Role.ATHLETE) {
            showAthleteProfile(user);
            return;
        }
        LinearLayout identity = featuredPanel();
        String name = resume == null ? value(user, "name") : value(resume, "name");
        LinearLayout person=contactRow(name.isEmpty()?role.label:name,"",
            resume==null?"":coachPhoto(resume),false);
        add(identity,person,0);
        String review=value(state.optJSONObject("review"),"status");
        if (resume!=null && !review.isEmpty()) {
            TextView badge=text("Анкета · "+reviewLabel(review),14,accentText(),true);
            badge.setBackground(shape(PALE,12));
            badge.setPadding(dp(12),dp(9),dp(12),dp(9));
            add(identity,badge,12);
        }
        add(identity,button("Базовый профиль",true,()->basicProfile(false)),12);
        if(resume!=null){
            boolean live="approved".equals(review), pending="pending".equals(review);
            LinearLayout market=settingsGroup("Публикация в каталоге");
            String reason=value(state.optJSONObject("review"),"text");
            if("archived".equals(review)){
                add(market,text("Анкета в архиве. Для восстановления обратитесь в поддержку через настройки.",15,MUTED,false),8);
                add(market,button("Открыть настройки",false,this::settings),10);
            }else{
                String description=live?"Ваша анкета видна в поиске и на карте.":pending?"После одобрения анкета появится в поиске и на карте.":
                    "changes".equals(review)?"Исправьте анкету и отправьте её повторно.":"Подтвердите телефон и отправьте полный профиль с фото, опытом и документом о квалификации.";
                add(market,text(description,15,MUTED,false),8);
                if("changes".equals(review)&&!reason.isEmpty())add(market,text("Комментарий модератора\n"+reason,16,INK,true),10);
                if(live||pending)add(market,text("Изменения профиля потребуют новой проверки. До одобрения анкета будет скрыта.",14,MUTED,false),8);
                add(market,button(live||pending?"Изменить полный профиль":"changes".equals(review)?"Исправить анкету":"Заполнить полный профиль",true,this::editProfile),12);
            }
        }
        actionBanner(body,BannerTone.ACCOUNT,11,"Вход по номеру","Телефон аккаунта","Открыть",()->accountPhone(this::profile));
        if(resume!=null)settingsRow(identity,R.drawable.ui_profile,"Как видит спортсмен","",this::coachPublicProfilePage);
        if(role==Role.COACH)profileOverview();
        LinearLayout details=settingsGroup("Мои данные");
        settingsRow(details,R.drawable.ui_profile,"Личные данные","",this::profilePersonalPage);
        if(resume!=null){

            settingsRow(details,R.drawable.ui_heart_outline,"Отзывы","",this::coachReviewsPage);
        }
    }

    private void profilePersonalPage(){
        page("Личные данные",this::profile);
        JSONObject user=state.optJSONObject("user");
        JSONObject resume=state.optJSONObject("ownCoach");
        JSONObject person=resume==null?user:resume;
        LinearLayout details=card(body);
        profileLine(details,"Электронная почта",value(account,"email"));
        profileLine(details,"Имя",value(person,"firstName"));
        profileLine(details,"Фамилия",value(person,"lastName"));
        profileLine(details,"Отчество",value(person,"patronymic"));
        if(role==Role.ATHLETE){
            profileLine(details,"Цель тренировок",value(user,"goal"));
            profileLine(details,"Уровень подготовки",value(user,"preparation"));
            String birthday=displayBirthDate(user);
            if(birthday.isEmpty())profileLine(details,"Год рождения",value(user,"birthYear"));
            else profileLine(details,"Дата рождения",birthday);
            showPreferredSport();
        }
        add(body,button("Редактировать",true,this::editProfile),12);
    }

    private void coachPublicProfilePage(){
        page("Публичная анкета",this::profile);
        JSONObject resume=state.optJSONObject("ownCoach");
        if(resume==null){add(body,button("Создать анкету",true,()->basicProfile(false)),0);return;}
        resumeDetails(card(body),resume);
        add(body,button("Редактировать анкету",true,this::editProfile),12);
    }

    private void coachReviewsPage(){
        page("Отзывы",this::profile);
        coachReviews(value(state.optJSONObject("user"),"id"));
    }

    private void showAthleteProfile(JSONObject user) {
        LinearLayout identity=featuredPanel();
        LinearLayout heading=row();
        heading.setGravity(Gravity.CENTER_VERTICAL);
        add(identity,heading,0);
        String name=value(user,"name");
        String photo=user!=null && user.optBoolean("hasAthletePhoto")?"/api/athlete/photo":"";
        View portrait=avatar(name,photo,false,72);
        portrait.setContentDescription("Изменить фото профиля");
        pressMotion(portrait,.95f);
        portrait.setOnClickListener(view->athletePhotoActions());
        heading.addView(portrait,new LinearLayout.LayoutParams(dp(72),portraitHeight(72)));
        LinearLayout title=column();
        LinearLayout.LayoutParams titleSize=new LinearLayout.LayoutParams(0,-2,1);
        titleSize.setMarginStart(dp(14));
        heading.addView(title,titleSize);
        add(title,text(name.isEmpty()?"Спортсмен":name,19,INK,true),0);
        TextView editPhoto=text("Изменить фото",14,accentText(),true);
        editPhoto.setMinHeight(dp(48));
        editPhoto.setGravity(Gravity.CENTER_VERTICAL);
        editPhoto.setFocusable(true);
        editPhoto.setOnClickListener(view->athletePhotoActions());
        add(title,editPhoto,0);

        add(identity,button("Базовый профиль",true,()->basicProfile(false)),10);
        settingsRow(identity,R.drawable.ui_clipboard_list,"Полный профиль","Цель и подготовка",this::editProfile);
        actionBanner(body,BannerTone.ACCOUNT,11,"Вход по номеру","Телефон аккаунта","Открыть",()->accountPhone(this::profile));

        profileOverview();
        LinearLayout details=settingsGroup("Мои данные");
        settingsRow(details,R.drawable.ui_profile,"Личные данные","",this::profilePersonalPage);
    }

    private void profileLine(LinearLayout parent,String label,String content) {
        if (content.isEmpty()) return;
        LinearLayout line=column();
        View divider=new View(this);
        divider.setBackgroundColor(BORDER);
        line.addView(divider,new LinearLayout.LayoutParams(-1,dp(1)));
        add(line,text(label,13,MUTED,false),6);
        if("Электронная почта".equals(label)){
            TextView address=text(content,16,INK,false);
            address.setMaxLines(1);
            address.setTextDirection(View.TEXT_DIRECTION_LTR);
            address.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
            address.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            address.setHorizontallyScrolling(false);
            address.setAutoSizeTextTypeUniformWithConfiguration(13,Math.max(16,Math.round(address.getTextSize()/getResources().getDisplayMetrics().density)),1,android.util.TypedValue.COMPLEX_UNIT_DIP);
            add(line,address,3);
            line.setMinimumHeight(dp(52));
            line.setOnClickListener(v->themedDialog()
                .setTitle(label).setMessage(content)
                .setPositiveButton("Скопировать",(d,which)->{
                    android.content.ClipboardManager clipboard=getSystemService(android.content.ClipboardManager.class);
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label,content));
                }).setNegativeButton("Закрыть",null).show());
        }else add(line,text(content,16,INK,false),2);
        add(parent,line,8);
    }

    private void logoutButton(LinearLayout parent) {
        Button logout=submit(parent, "Выйти из аккаунта", false, "/api/logout", () -> {
            JSONObject body=new JSONObject();
            try { body.put("androidPushToken", ChatPushService.settings(this).getString("registeredToken","")); }
            catch (JSONException impossible) { throw new IllegalStateException(impossible); }
            return body;
        }, result -> {
            ChatPushService.settings(this).edit().clear().apply();
            stopEvents();
            ChatNotificationJob.cancel(this);
            getSharedPreferences(ChatNotificationJob.seenStore(role==Role.COACH),MODE_PRIVATE).edit().clear().apply();
            getSystemService(android.app.NotificationManager.class).cancel(21);
            unreadPrimed=false;
            unreadMessages=0;
            chatDrafts.clear();
            lastUnreadByPeer.clear();
            account = null;
            CoachOverviewWidget.clear(this);
            afterEntryUnlock=null;
            entryVerified=false;
            avatars.evictAll();
            state = new JSONObject();
            ((PrivacyApp)getApplication()).reset();
            recreate();
        });
        logout.setTextColor(unreadColor());
    }

    private void editProfile() {
        editProfile(false);
    }

    private void editProfile(boolean locateMetro) {
        page("Полный профиль", this::profile);
        currentRoute=()->this::editProfile;
        if (role==Role.ATHLETE) nav(3);
        showProfileForm(state.optJSONObject("ownCoach"),state.optJSONObject("user"),role==Role.COACH,false,locateMetro);
    }

    private void openCoachSetup(boolean demo) {
        page("Создание профиля",demo||swipeTab==3?this::profile:this::home);
        showProfileForm(null,demo?null:state.optJSONObject("user"),true,demo,false);
    }

    private LinearLayout profileSection(String title,String description) {
        LinearLayout section=card(body);
        add(section,text(title,21,INK,true),0);
        if (!description.isEmpty()) add(section,text(description,14,MUTED,false),6);
        return section;
    }

    private static boolean profileNumber(String value,int min,int max){
        if(!value.matches("[0-9]{1,9}"))return false;
        int n=Integer.parseInt(value);
        return n>=min&&n<=max;
    }

    private static final String[] COACH_SECTIONS={"ФИО","Вид спорта","Фото","Опыт","Место и цена","Сертификаты"};

    private final class CoachProfilePath {
        final TextView label=text("",15,INK,true);
        final TextView percent=text("",18,accentText(),true);
        final ProfileCounter counter=new ProfileCounter(percent,0);
        final TextView[] dots=new TextView[COACH_SECTIONS.length];
        final View[] links=new View[dots.length-1];
        final java.util.function.IntConsumer jump;
        int current, mask=-1;

        CoachProfilePath(LinearLayout track,java.util.function.IntConsumer jump){
            this.jump=jump;
            LinearLayout header=row();
            profileRibbon(track,label,percent);
            percent.setCompoundDrawablesRelative(null,null,icon(R.drawable.ui_dropdown,0xff142544),null);
            percent.setCompoundDrawablePadding(dp(5));
            header.addView(label,new LinearLayout.LayoutParams(0,-2,1));
            percent.setFontFeatureSettings("tnum");
            header.addView(percent);
            header.setMinimumHeight(dp(48));
            header.setOnClickListener(v->choose());
            add(track,header,0);
            track.setPadding(dp(12),dp(2),dp(12),dp(8));
            LinearLayout path=row();
            android.widget.FrameLayout rail=new android.widget.FrameLayout(CoachActivity.this);
            LinearLayout connectors=row();
            connectors.addView(new View(CoachActivity.this),new LinearLayout.LayoutParams(0,1,.5f));
            for(int i=0;i<links.length;i++){
                links[i]=new View(CoachActivity.this);
                connectors.addView(links[i],new LinearLayout.LayoutParams(0,dp(3),1));
            }
            connectors.addView(new View(CoachActivity.this),new LinearLayout.LayoutParams(0,1,.5f));
            rail.addView(connectors,new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
            rail.addView(path);
            add(track,rail,0);
            // Equal touch areas, including the space between neighbouring circles.
            for(int i=0;i<dots.length;i++){
                int index=i;
                android.widget.FrameLayout cell=new android.widget.FrameLayout(CoachActivity.this);
                TextView dot=dots[i]=text("",15,INK,true);
                dot.setGravity(Gravity.CENTER);
                dot.setIncludeFontPadding(false);
                dot.setAutoSizeTextTypeUniformWithConfiguration(11,17,1,android.util.TypedValue.COMPLEX_UNIT_DIP);
                cell.addView(dot,new android.widget.FrameLayout.LayoutParams(dp(36),dp(36),Gravity.CENTER));
                cell.setOnClickListener(v->jump.accept(index+1));
                path.addView(cell,new LinearLayout.LayoutParams(0,dp(48),1));
            }
        }

        void paintDot(TextView dot,int index){
            boolean done=(mask&(1<<index))!=0, active=current==index+1;
            dot.setText(done?"":String.valueOf(index+1));
            dot.setTextColor(active?0xff102344:Color.WHITE);
            GradientDrawable circle=shape(active?0xffffac65:0x25ffffff,13);
            circle.setStroke(dp(active?2:1),active?0xfff68136:0x66ffffff);
            if(done){
                Drawable check=getDrawable(R.drawable.profile_done);
                if(active){
                    android.graphics.drawable.LayerDrawable ring=new android.graphics.drawable.LayerDrawable(new Drawable[]{circle,check});
                    ring.setLayerInset(1,dp(3),dp(3),dp(3),dp(3));
                    dot.setBackground(ring);
                }else dot.setBackground(check);
            }else dot.setBackground(circle);
        }

        void render(int step,int completed){
            if(current==step&&mask==completed)return;
            current=step;
            int count=Integer.bitCount(completed);
            int target=Math.round(count*100f/dots.length);
            label.setText(step+" / "+dots.length+"   "+COACH_SECTIONS[step-1]);
            ((View)label.getParent()).setContentDescription("Выбрать раздел. "+label.getText()+", заполнено "+count+" из "+dots.length+", "+target+"%");
            if(mask!=completed)counter.move(target);
            int previous=mask;
            mask=completed;
            for(int i=0;i<dots.length;i++){
                boolean done=(completed&(1<<i))!=0;
                paintDot(dots[i],i);
                View cell=(View)dots[i].getParent();
                cell.setSelected(i+1==step);
                cell.setContentDescription("Шаг "+(i+1)+". "+COACH_SECTIONS[i]+(done?", заполнено":", не заполнено"));
                if(i<links.length)links[i].setBackgroundColor(done?0xff5fe0c7:0x55ffffff);
                if(done&&(previous&(1<<i))==0)revealElement(dots[i],3,190);
            }
        }

        void choose(){
            android.app.Dialog dialog=new android.app.Dialog(CoachActivity.this);
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            ScrollView scroll=new ScrollView(CoachActivity.this);
            LinearLayout panel=column();
            panel.setBackground(shape(WHITE,24));
            panel.setPadding(dp(14),dp(12),dp(14),dp(14));
            scroll.addView(panel);
            LinearLayout header=row();
            header.addView(text("Разделы профиля",20,INK,true),new LinearLayout.LayoutParams(0,-2,1));
            Button close=button("×",false,dialog::dismiss);
            close.setContentDescription("Закрыть");
            header.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
            add(panel,header,0);
            int count=Integer.bitCount(mask);
            add(panel,text(label.getText()+"  ·  "+Math.round(count*100f/dots.length)+"%",15,accentText(),true),2);
            for(int i=0;i<dots.length;i++){
                int index=i;
                boolean active=current==i+1;
                LinearLayout option=row();
                option.setPadding(dp(10),dp(9),dp(10),dp(9));
                option.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(active?PALE:WHITE,16),null));
                TextView dot=text("",15,INK,true);
                dot.setGravity(Gravity.CENTER);
                paintDot(dot,i);
                option.addView(dot,new LinearLayout.LayoutParams(dp(36),dp(36)));
                TextView name=text(COACH_SECTIONS[i],16,active?accentText():INK,true);
                name.setPadding(dp(12),0,dp(6),0);
                option.addView(name,new LinearLayout.LayoutParams(0,-2,1));
                ImageView arrow=new ImageView(CoachActivity.this);
                arrow.setImageDrawable(icon(R.drawable.ui_back,active?accentText():MUTED));
                arrow.setRotation(180);
                option.addView(arrow,new LinearLayout.LayoutParams(dp(20),dp(20)));
                option.setContentDescription(((View)dots[i].getParent()).getContentDescription());
                option.setSelected(active);
                option.setOnClickListener(v->{dialog.dismiss();jump.accept(index+1);});
                add(panel,option,i==0?10:4);
            }
            dialog.setContentView(scroll);
            presentFilterSheet(dialog,scroll);
        }
    }

    private void showProfileForm(JSONObject resume, JSONObject person,boolean wizard,boolean demo,boolean locateMetro) {
        boolean trainer=role==Role.COACH;
        LinearLayout track=wizard?card(body):null;
        LinearLayout welcome=column(); // Index zero is retained for existing saved drafts.
        LinearLayout form=trainer?profileSection("Введите ваше ФИО","Фамилия, имя и отчество идут в этом порядке."):card(body);
        JSONObject names = resume == null ? person : resume;
        EditText last = field(form, "Фамилия", value(names, "lastName"), InputType.TYPE_CLASS_TEXT);
        EditText first = field(form, "Имя", value(names, "firstName"), InputType.TYPE_CLASS_TEXT);
        EditText middle = field(form, "Отчество", value(names, "patronymic"), InputType.TYPE_CLASS_TEXT);
        attachNameSuggestions(first,last,middle);
        if (!trainer) {
            EditText[] date=state.optBoolean("athleteBirthDateSupported")?birthDateField(form,person):null;
            EditText goal = field(form, "Цель тренировок", value(person, "goal"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            goal.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(240)});
            EditText preparation=field(form,"Уровень подготовки",value(person,"preparation"),InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            preparation.setHint("Например, занимаюсь полгода, готовлюсь к первому старту");
            preparation.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(400)});
            JSONArray[] preferred={savedMetro(person,"preferredMetro")};
            add(form,text("Удобное метро",15,INK,true),12);
            Button pick=button("",false,()->{});
            Runnable showPreferred=stationEditor(form,pick,preferred,()->{});
            if (locateMetro) chooseStops(preferred[0],true,false,true,stops->{
                preferred[0]=stops;
                showPreferred.run();
                pick.post(()->pick.requestRectangleOnScreen(new android.graphics.Rect(0,0,pick.getWidth(),pick.getHeight()+dp(80))));
                message("Чтобы применить выбор, сохраните профиль.");
            });
            submit(form, "Сохранить профиль", true, "/api/athlete", () -> {
                JSONObject data=obj("firstName",input(first),"lastName",input(last),"patronymic",input(middle),
                    "goal",input(goal),"preparation",input(preparation),"preferredMetro",primaryStop(preferred[0],"name"),"metroStops",metroPayload(preferred[0]));
                if (date==null || java.util.Arrays.stream(date).allMatch(part->input(part).isEmpty()) && displayBirthDate(person).isEmpty()) return data;
                String birthday=readBirthDate(date);
                if (birthday==null) return null;
                try {
                    data.put("birthDate",birthday);
                } catch (org.json.JSONException error) {
                    throw new IllegalStateException(error);
                }
                return data;
            },result -> updateState(this::profile));
            return;
        }

        EditText birthYear=state.optBoolean("coachBirthYearSupported")
            ? field(form,"Год рождения",value(resume,"birthYear"),InputType.TYPE_CLASS_NUMBER):null;
        if (birthYear!=null) {
            birthYear.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(4)});
            birthYear.setHint("ГГГГ");
        }
        LinearLayout discipline=profileSection("Какой вы тренер?","Выберите вид спорта или напишите свой.");
        EditText sport=field(discipline,"Вид спорта",value(resume,"sport"),InputType.TYPE_CLASS_TEXT);
        add(discipline,button("Выбрать из списка",false,()->chooseSport(sport)),8);
        Runnable[] saveDraft={()->{}};
        LinearLayout portrait=profileSection("Фото тренера","Выберите снимок, на котором хорошо видно лицо.");
        String[] photo = {null};
        TextView photoStatus = text(resume != null && resume.optBoolean("hasPhoto") ? "Фотография добавлена" : "Добавьте фотографию лица", 14, MUTED, false);
        add(portrait, photoStatus, 12);
        ImageView preview=new ImageView(this);
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setBackground(shape(PALE,55));
        preview.setClipToOutline(true);
        LinearLayout.LayoutParams portraitSize=new LinearLayout.LayoutParams(dp(110),dp(110));
        portraitSize.gravity=Gravity.CENTER_HORIZONTAL;
        portraitSize.topMargin=dp(10);
        portrait.addView(preview,portraitSize);
        preview.setVisibility(View.GONE);
        if(resume!=null&&resume.optBoolean("hasPhoto")){
            String existingPhoto=coachPhoto(resume);
            if(!existingPhoto.isEmpty())loadAvatar(existingPhoto,image->{
                if(image!=null){preview.setImageBitmap(image);preview.setVisibility(View.VISIBLE);}
            });
        }
        Result<String> applyPhoto=data->{
            photo[0]=data;
            int comma=data.indexOf(',');
            byte[] bytes=android.util.Base64.decode(data.substring(comma+1),android.util.Base64.DEFAULT);
            Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            if (image!=null) {
                preview.setImageBitmap(image);
                preview.setVisibility(View.VISIBLE);
            }
            photoStatus.setText("Фотография выбрана");
            saveDraft[0].run();
        };
        add(portrait,button("Сделать фото",false,()->openProfileCamera(applyPhoto)),8);
        add(portrait,button("Выбрать из галереи",false,()->pickProfilePhoto(applyPhoto)),8);
        LinearLayout expertise=profileSection("Специализация и опыт","Расскажите, чему вы учите и где получили опыт.");
        EditText years = field(expertise, "Стаж, лет", value(resume, "years"), InputType.TYPE_CLASS_NUMBER);
        int multi = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        EditText specialty = field(expertise, "Специализация", value(resume, "specialty"), multi);
        EditText skills = field(expertise, "Что вы умеете", value(resume, "skills"), multi);
        EditText experience = field(expertise, "Опыт", value(resume, "experience"), multi);
        EditText work = field(expertise, "Места работы и обучение", value(resume, "workHistory"), multi);
        LinearLayout locationSection=profileSection("Место и стоимость","Укажите метро, цену занятия и радиус выезда.");
        JSONArray[] station={savedMetro(resume,"place")};
        Button metro=button("",false,()->{});
        Runnable showStations=stationEditor(locationSection,metro,station,()->saveDraft[0].run());
        EditText price = field(locationSection, "Цена за 60 минут, ₽", value(resume, "price"), InputType.TYPE_CLASS_NUMBER);
        CheckBox groupTraining=new CheckBox(this);
        groupTraining.setText("Провожу также групповые тренировки");
        groupTraining.setTextColor(INK);
        groupTraining.setChecked(resume!=null&&resume.optBoolean("groupTraining"));
        add(locationSection,groupTraining,8);
        EditText travel = field(locationSection, "Радиус выезда, км", value(resume, "travel"), InputType.TYPE_CLASS_NUMBER);
        LinearLayout credentials=profileSection("Сертификаты","Опишите квалификацию и прикрепите хотя бы один документ. Можно добавить до 20 файлов.");
        EditText tags=field(credentials,"Теги специализации",coachTags(resume).replace(" · ",", "),InputType.TYPE_CLASS_TEXT);
        tags.setHint("Техника, снижение веса, подготовка к турнирам");
        EditText certificates=field(credentials,"Образование, грамоты и сертификаты",value(resume,"certificates"),multi);
        int existing=resume==null?0:resume.optInt("certificatePhotoCount",resume.optBoolean("hasCertificate")?1:0);
        JSONArray[] documents={new JSONArray()};
        LinearLayout documentList=column();
        add(credentials,documentList,8);
        Button addDocument=button("Прикрепить документ",false,()->{});
        Runnable[] renderDocuments={null};
        renderDocuments[0]=()->{
            documentList.removeAllViews();
            for (int index=0;index<existing;index++) {
                int attachment=index;
                add(documentList,button("Документ "+(index+1),false,()->openCertificate(resume,attachment)),6);
            }
            for (int index=0;index<documents[0].length();index++) {
                int attachment=index;
                LinearLayout tile=column();
                tile.setBackground(surface(PALE,12));
                tile.setPadding(dp(10),dp(8),dp(10),dp(8));
                add(tile,text("Документ "+(existing+index+1),15,INK,true),0);
                add(tile,button("Убрать",false,()->{
                    documents[0].remove(attachment);
                    renderDocuments[0].run();
                    saveDraft[0].run();
                }),4);
                add(documentList,tile,6);
            }
            addDocument.setEnabled(existing+documents[0].length()<20);
        };
        addDocument.setOnClickListener(view->{
            certificateDemo = demo;
            certificateResult=data->{
                if (existing+documents[0].length()>=20) return;
                documents[0].put(data.optString(0));
                renderDocuments[0].run();
                saveDraft[0].run();
            };
            Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(picker,CERTIFICATE_REQUEST);
        });
        add(credentials,addDocument,8);
        renderDocuments[0].run();
        java.util.Map<String,EditText> draftFields=new java.util.LinkedHashMap<>();
        draftFields.put("lastName",last);
        draftFields.put("firstName",first);
        draftFields.put("patronymic",middle);
        if (birthYear!=null) draftFields.put("birthYear",birthYear);
        draftFields.put("sport",sport);
        draftFields.put("years",years);
        draftFields.put("specialty",specialty);
        draftFields.put("skills",skills);
        draftFields.put("experience",experience);
        draftFields.put("workHistory",work);
        draftFields.put("price",price);
        draftFields.put("travel",travel);
        draftFields.put("certificates",certificates);
        draftFields.put("specializationTags",tags);
        SharedPreferences drafts=getSharedPreferences("coach_drafts",MODE_PRIVATE);
        String draftKey=demo?"demo":value(person,"id");
        JSONObject draft=state.optJSONObject("coachDraft");
        try {
            String local=drafts.getString(draftKey,"");
            if (!local.isEmpty()) draft=new JSONObject(local);
            else if (demo) draft=null;
        } catch (org.json.JSONException ignored) {
            // Keep the last server draft if the local copy cannot be read.
        }
        int[] savedStep={0};
        if (draft!=null) {
            savedStep[0]=draft.optInt("step");
            for (java.util.Map.Entry<String,EditText> field:draftFields.entrySet()) {
                if (draft.has(field.getKey())) field.getValue().setText(value(draft,field.getKey()));
            }
            if (draft.has("place")) {
                station[0]=savedMetro(draft,"place");
                showStations.run();
            }
            if(draft.has("groupTraining"))groupTraining.setChecked(draft.optBoolean("groupTraining"));
            JSONArray savedDocuments=draft.optJSONArray("certificatePhotos");
            if (savedDocuments!=null) documents[0]=savedDocuments;
            if (draft.optString("photo").length()>0) applyPhoto.accept(draft.optString("photo"));
            renderDocuments[0].run();
        }
        java.util.function.IntFunction<String> missing=section->{
            switch(section){
                case 1:
                    for(EditText field:new EditText[]{first,last,middle}){
                        String name=input(field);
                        if(field==middle&&(name.isEmpty()||name.matches("[-–—]")))continue;
                        if(name.length()>60||!name.matches("[А-Яа-яЁё]+(?:[ -][А-Яа-яЁё]+)*"))
                            return "Проверьте ФИО. Введите имя и фамилию кириллицей.";
                    }
                    if(birthYear!=null&&(input(birthYear).length()!=4||!profileNumber(input(birthYear),1900,LocalDate.now(MOSCOW).getYear())))
                        return "Введите корректный год рождения.";
                    break;
                case 2:
                    if(!validSport(input(sport)))return "Выберите спорт или введите его название.";
                    break;
                case 3:
                    if(photo[0]==null&&(resume==null||!resume.optBoolean("hasPhoto")))return "Добавьте фотографию лица.";
                    break;
                case 4:
                    if(input(specialty).isEmpty()||input(skills).isEmpty()||input(work).isEmpty())
                        return "Укажите специализацию, навыки и места работы или обучения.";
                    if(!profileNumber(input(years),0,80))return "Укажите стаж от 0 до 80 лет.";
                    if(input(specialty).length()>80||input(skills).length()>600||input(work).length()>600||input(experience).length()>600)
                        return "Специализация — до 80 символов, остальные поля — до 600.";
                    break;
                case 5:
                    if(station[0].length()==0)return "Выберите хотя бы одну станцию метро.";
                    if(!profileNumber(input(travel),0,25))return "Укажите радиус выезда от 0 до 25 км.";
                    boolean byAgreement=input(price).isEmpty()&&resume!=null&&resume.optBoolean("basicProfile");
                    if(!byAgreement&&!profileNumber(input(price),0,100000))
                        return "Укажите цену от 0 до 100 000 ₽.";
                    break;
                case 6:
                    if(input(certificates).isEmpty()||existing+documents[0].length()==0)
                        return "Опишите квалификацию и прикрепите документ.";
                    if(input(certificates).length()>400)return "Сократите описание квалификации до 400 символов.";
                    java.util.Set<String> uniqueTags=new java.util.HashSet<>();
                    for(String part:input(tags).split(",")){
                        String tag=part.trim().toLowerCase(RUSSIAN);
                        if(tag.isEmpty()||!uniqueTags.add(tag))continue;
                        if(tag.length()>32||uniqueTags.size()>8)return "Добавьте до восьми тегов по 32 символа.";
                    }
                    break;
            }
            return null;
        };
        Runnable[] updatePath={()->{}};
        java.util.function.IntConsumer[] selectStep={ignored->{}};
        SvoyApi draftApi=api;
        Runnable[] pendingUpload={null};
        saveDraft[0]=()->{
            updatePath[0].run();
            JSONObject snapshot=obj("step",savedStep[0],"place",primaryStop(station[0],"name"),"stationLine",primaryStop(station[0],"line"),"metroStops",metroPayload(station[0]),
                "photo",photo[0],"certificatePhotos",documents[0],"groupTraining",groupTraining.isChecked());
            try {
                for (java.util.Map.Entry<String,EditText> field:draftFields.entrySet()) {
                    snapshot.put(field.getKey(),input(field.getValue()));
                }
            } catch (org.json.JSONException error) {
                throw new IllegalStateException(error);
            }
            String serialized=snapshot.toString();
            drafts.edit().putString(draftKey,serialized).apply();
            if (demo) return;
            if (pendingUpload[0]!=null) ui.removeCallbacks(pendingUpload[0]);
            pendingUpload[0]=()->{
                if (draftUploads.isShutdown()) return;
                draftUploads.execute(()->{
                    try { draftApi.json("/api/coach-draft",new JSONObject(serialized)); }
                    catch (Exception ignored) { /* The local copy can be restored without a connection. */ }
                });
            };
            ui.postDelayed(pendingUpload[0],650);
        };
        android.text.TextWatcher watcher=new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence text,int start,int before,int count) { saveDraft[0].run(); }
            @Override public void afterTextChanged(android.text.Editable text) {}
        };
        for (EditText field:draftFields.values()) field.addTextChangedListener(watcher);
        groupTraining.setOnCheckedChangeListener((view,checked)->saveDraft[0].run());
        if (!demo) add(credentials,text("Анкета появится в каталоге после одобрения. Для отправки нужен подтверждённый телефон.",15,MUTED,false),12);
        if (!demo && "archived".equals(value(state.optJSONObject("review"),"status"))) add(credentials,text("Анкета в архиве. Для восстановления обратитесь в поддержку.",15,INK,true),10);
        else if (!demo) submit(credentials,"Отправить на проверку", true, "/api/coach", () -> {
            for(int i=1;i<=COACH_SECTIONS.length;i++){
                String issue=missing.apply(i);
                if(issue!=null){
                    selectStep[0].accept(i);
                    message(issue);
                    return null;
                }
            }
            String enteredYear=birthYear==null?"":input(birthYear);
            try {
                JSONObject data = obj("firstName", input(first), "lastName", input(last),
                    "patronymic", input(middle).isEmpty() ? "-" : input(middle), "sport", input(sport),
                    "place",primaryStop(station[0],"name"),"stationLine",primaryStop(station[0],"line"),"metroStops",metroPayload(station[0]), "price", input(price).isEmpty()?JSONObject.NULL:Integer.parseInt(input(price)),
                    "groupTraining",groupTraining.isChecked(),"travel", Integer.parseInt(input(travel)), "years", Integer.parseInt(input(years)),
                    "specialty", input(specialty), "skills", input(skills), "experience", input(experience),
                    "workHistory", input(work), "certificates", input(certificates),"specializationTags",input(tags));
                if (!enteredYear.isEmpty()) data.put("birthYear",Integer.parseInt(enteredYear));
                if (photo[0] != null) data.put("photo", photo[0]);

                if (documents[0].length()>0) data.put("certificatePhotosAppend",documents[0]);
                return data;
            } catch (Exception invalid) {
                message("Укажите цену, радиус и стаж целыми числами.");
                return null;
            }
        }, result -> {
            if (pendingUpload[0]!=null) ui.removeCallbacks(pendingUpload[0]);
            drafts.edit().remove(draftKey).apply();
            draftUploads.execute(()->{
                try { draftApi.json("/api/coach-draft",obj("clear",true)); }
                catch (Exception ignored) {}
            });
            updateState(resume==null?this::finishCoachProfilePhone:this::profile);
        });
        else add(credentials,button("Завершить демо",true,this::profile),12);
        if (wizard) {
            LinearLayout[] sections={welcome,form,discipline,portrait,expertise,locationSection,credentials};
            int[] step=savedStep;
            step[0]=Math.max(1,Math.min(step[0],sections.length-1));
            Button previous=button("Назад",false,()->{});
            Button next=button("Продолжить",true,()->{});
            int[] visibleStep={step[0]};
            CoachProfilePath path=new CoachProfilePath(track,index->selectStep[0].accept(index));
            TextView coachTip=registrationTip(track);
            String[] coachSteps={"","Проверьте ФИО и перейдите к выбору спорта.",
                "Укажите свою дисциплину. По ней вас найдут спортсмены.",
                "Добавьте портрет. Он появится в анкете и на карте.",
                "Расскажите, с кем работаете и чему научите.",
                "Выберите станцию и отметьте место занятий на карте. Проверьте стоимость.",
                "Прикрепите документ и отправьте анкету на проверку. После одобрения она появится на карте."};
            updatePath[0]=()->{
                int completed=0;
                for(int i=1;i<=COACH_SECTIONS.length;i++)
                    if(missing.apply(i)==null)completed|=1<<(i-1);
                path.render(step[0],completed);
            };
            Runnable showStep=()->{
                updatePath[0].run();
                coachTip.setText(coachSteps[step[0]]);
                for (int i=0;i<sections.length;i++) sections[i].setVisibility(i==step[0]?View.VISIBLE:View.GONE);
                if(visibleStep[0]!=step[0]){
                    slideSection(sections[step[0]],Integer.compare(step[0],visibleStep[0]));
                    visibleStep[0]=step[0];
                }
                previous.setVisibility(step[0]==1?View.GONE:View.VISIBLE);
                next.setVisibility(step[0]==sections.length-1?View.GONE:View.VISIBLE);
                scroll.scrollTo(0,0);
            };
            selectStep[0]=index->{
                if(index<1||index>=sections.length)return;
                View focus=getCurrentFocus();
                if(focus!=null){
                    getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(),0);
                    focus.clearFocus();
                }
                message("");
                if(index!=step[0]){
                    step[0]=index;
                    saveDraft[0].run();
                }
                showStep.run();
            };
            previous.setOnClickListener(view->selectStep[0].accept(step[0]-1));
            next.setOnClickListener(view->{
                String issue=missing.apply(step[0]);
                if(!demo&&issue!=null){message(issue);return;}
                selectStep[0].accept(step[0]+1);
            });
            actionPair(footer,previous,next,0);
            if (locateMetro && resume!=null) step[0]=5;
            showStep.run();
            if (locateMetro) chooseStops(station[0],false,false,true,stops->{
                station[0]=stops;
                showStations.run();
                saveDraft[0].run();
                message("Метро добавлено в черновик. Завершите заполнение анкеты.");
            });
        }
    }

    private void finishCoachProfilePhone(){
        page("Телефон тренера",this::profile);
        LinearLayout panel=card(body);
        sectionHeading(panel,"Подтверждение телефона",R.drawable.ui_profile);
        add(panel,text("Анкета сохранена. Подтвердите контактный номер для спортсменов.",16,MUTED,false),8);
        SvoyApi current=api;
        request(()->(JSONObject)current.json("/api/account/phone",null),result->{
            if(!panel.isAttachedToWindow())return;
            String confirmed=value(result,"phone");
            if(!confirmed.isEmpty()){
                add(panel,text("+"+confirmed,20,INK,true),10);
                add(panel,button("Готово",true,this::profile),10);
                add(panel,button("Сменить номер",false,()->coachPhoneNumber(this::profile,this::finishCoachProfilePhone)),8);
            }else if(result.optBoolean("enabled")){
                add(panel,button("Указать номер",true,()->coachPhoneNumber(this::profile,this::finishCoachProfilePhone)),10);
            }else add(panel,text("Подтверждение временно недоступно. Ваши данные сохранены.",14,MUTED,false),8);
        });
    }

    private static boolean stationMatches(String name,String query) {
        String normalized=query.trim().replaceFirst("(?iu)^(?:метро\\s+|м\\.\\s*)","");
        String station=name.replaceAll("[\\p{Pd}\\s]+"," ");
        return matches(station,normalized.replaceAll("[\\p{Pd}\\s]+"," "));
    }

    private MetroPicker openMetro;
    private static final int REQUEST_METRO_LOCATION=197;
    // A profile saved by an older client can have just a station name.
    private static JSONArray metroPayload(JSONArray stops){
        return stops.length()!=0 && primaryStop(stops,"line").isEmpty()?null:stops;
    }
    private static String primaryStop(JSONArray stops,String field) {
        return value(stops.optJSONObject(0),field);
    }
    private static JSONArray savedMetro(JSONObject data,String legacy){
        JSONArray stops=list(data,"metroStops");
        if(stops.length()==0 && !value(data,legacy).isEmpty()){
            stops=new JSONArray().put(obj("name",value(data,legacy),"line",value(data,"stationLine")));
        }
        return stops;
    }
    private static String stopNames(JSONArray stops){
        java.util.Set<String> names=new java.util.LinkedHashSet<>();
        for(int i=0;i<stops.length();i++){
            JSONObject stop=stops.optJSONObject(i);
            String line=METRO_LINE_CODES.getOrDefault(value(stop,"line"),"");
            names.add(value(stop,"name")+(line.isEmpty()?"":" · "+line));
        }
        return android.text.TextUtils.join(", ",names);
    }
    private Runnable stationEditor(LinearLayout form,Button pick,JSONArray[] selected,Runnable changed){
        LinearLayout lines=column();
        add(form,lines,0);
        add(form,pick,8);
        Runnable draw=new Runnable(){
            public void run(){
                lines.removeAllViews();
                pick.setText(selected[0].length()==0?"Выбрать станции":"Изменить станции");
                profileStations(lines,selected[0],index->{
                    selected[0].remove(index);run();changed.run();
                });
            }
        };
        draw.run();
        pick.setOnClickListener(v->chooseStops(selected[0],role==Role.ATHLETE,false,items->{
            selected[0]=items;draw.run();changed.run();
        }));
        return draw;
    }

    private void profileStations(LinearLayout parent,JSONArray stops,java.util.function.IntConsumer remove){
        for(int i=0;i<stops.length();i++){
            int index=i;
            JSONObject stop=stops.optJSONObject(i);
            String name=value(stop,"name"),line=value(stop,"line");
            LinearLayout item=row();
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setBackground(surface(PALE,16));
            item.setPadding(dp(12),dp(6),dp(4),dp(6));
            JSONArray codes=metroCodes(line);
            LinearLayout icons=metroLineIcons(codes);
            if(icons.getChildCount()>0){
                View badge=icons.getChildAt(0);
                badge.getLayoutParams().width=dp(26);
                badge.getLayoutParams().height=dp(26);
                item.addView(icons);
            }else if(codes.length()>0)item.addView(text(codes.optString(0)+" ",15,INK,true));
            LinearLayout labels=new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(text(name,15,INK,true));
            if(codes.length()>0&&!line.equals(codes.optString(0)))labels.addView(text(line+(i==0?" · основная":""),12,MUTED,false));
            else if(i==0)labels.addView(text("Основная",12,MUTED,false));
            if(codes.length()==0&&!line.isEmpty())labels.addView(text(line,12,MUTED,false));
            item.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            if(remove!=null){
                TextView cross=text("×",22,MUTED,false);
                cross.setGravity(Gravity.CENTER);
                cross.setContentDescription("Убрать "+name+", "+line);
                cross.setOnClickListener(v->remove.accept(index));
                item.addView(cross,new LinearLayout.LayoutParams(dp(48),dp(48)));
            }
            add(parent,item,6);
        }
    }
    private String stopButtonText(JSONArray stops){
        return stops.length()==0?"Выбрать станции метро":"Метро · "+stopNames(stops);
    }
    private void chooseStops(JSONArray stops,boolean optional,boolean searchMode,java.util.function.Consumer<JSONArray> save){
        chooseStops(stops,optional,searchMode,false,save);
    }
    private void chooseStops(JSONArray stops,boolean optional,boolean searchMode,boolean locate,java.util.function.Consumer<JSONArray> save){
        request(()->{
            try(InputStream stream=getAssets().open("metro.json");
                java.util.Scanner scanner=new java.util.Scanner(stream,"UTF-8")){
                JSONArray directory=new JSONArray(scanner.useDelimiter("\\A").next());
                // Both assets come from the same package. Preserve the station/line
                // identity used by the API even if one of the files gets reordered.
                try(InputStream points=getAssets().open("metro-points.json");
                    java.util.Scanner reader=new java.util.Scanner(points,"UTF-8")){
                    JSONArray map=new JSONArray(reader.useDelimiter("\\A").next());
                    java.util.Map<String,JSONArray> marks=new java.util.HashMap<>();
                    for(int i=0;i<map.length();i++){
                        JSONArray mark=map.getJSONArray(i);
                        marks.put(mark.getString(0)+"|"+mark.getString(1),mark);
                    }
                    for(int i=0;i<directory.length();i++){
                        JSONArray station=directory.getJSONArray(i);
                        JSONArray mark=marks.get(station.getString(0)+"|"+station.getString(3));
                        if(mark!=null)station.put(5,mark.optString(5,"")).put(6,mark.optString(7,""));
                    }
                }
                return directory;
            }
        }, data->{
            if(openMetro!=null||isFinishing()||isDestroyed())return;
            openMetro=new MetroPicker(data,stops,optional,searchMode,save);
            openMetro.show();
            if (locate) openMetro.near.performClick();
        });
    }

    final class MetroPicker implements android.location.LocationListener {
        final android.app.Dialog dialog=new android.app.Dialog(CoachActivity.this,dark
            ?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        final java.util.List<JSONArray> stations=new java.util.ArrayList<>();
        final java.util.Set<JSONArray> picked=new java.util.LinkedHashSet<>();
        final java.util.Map<JSONArray,Long> metres=new java.util.HashMap<>();
        final java.util.Set<JSONArray> nearest=new java.util.HashSet<>();
        final android.location.LocationManager manager=getSystemService(android.location.LocationManager.class);
        final boolean optional,searchMode;
        final TextView status=text("",14,MUTED,false);
        final android.widget.ListView results=new android.widget.ListView(CoachActivity.this);
        final StationAdapter adapter=new StationAdapter();
        final LinearLayout actions=row();
        final LinearLayout tools=column();
        final boolean compact=getResources().getConfiguration().screenWidthDp<360 ||
            getResources().getConfiguration().fontScale>1.2f;
        final Button closest;
        JSONArray suggested;
        final LinearLayout content=column();
        final EditText query;
        final LinearLayout chosen=row();
        final android.widget.HorizontalScrollView tray=new android.widget.HorizontalScrollView(CoachActivity.this);
        final Button apply,near;
        Button savePoint;
        final Runnable timeout=()->failed("Не удалось определить место. Выбери станции вручную.");
        boolean locating=false;
        MetroPicker(JSONArray directory,JSONArray initial,boolean optional,boolean searchMode,java.util.function.Consumer<JSONArray> save){
            this.optional=optional;this.searchMode=searchMode;
            for(int i=0;i<directory.length();i++){
                JSONArray row=directory.optJSONArray(i);
                if(row!=null && row.length()>=4)stations.add(row);
            }
            java.text.Collator alphabet=java.text.Collator.getInstance(RUSSIAN);
            stations.sort((a,b)->alphabet.compare(a.optString(0),b.optString(0)));
            for(int i=0;i<initial.length();i++){
                JSONObject old=initial.optJSONObject(i);
                for(JSONArray station:stations){
                    if(station.optString(0).equals(value(old,"name")) &&
                       (value(old,"line").isEmpty()||station.optString(3).equals(value(old,"line")))){
                        picked.add(station);break;
                    }
                }
            }
            decorateScene(content);
            content.setPadding(dp(12),dp(8),dp(12),dp(12));
            content.setFocusableInTouchMode(true);
            LinearLayout header=row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            android.widget.ImageButton back=new android.widget.ImageButton(CoachActivity.this);
            back.setImageDrawable(icon(R.drawable.ui_back,INK));
            back.setBackground(shape(WHITE,24));
            back.setOnClickListener(v->dialog.dismiss());
            back.setContentDescription("Закрыть");
            header.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));
            TextView heading=text(searchMode?"Станции для поиска":"Удобные станции",20,INK,true);
            heading.setPadding(dp(12),0,0,0);
            header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
            add(content,header,0);
            near=button(compact?"Рядом":"Рядом · 2 км",true,()->{
                clearSearch();
                if(!metres.isEmpty()){failed("Можно выбрать станции и на других линиях.");return;}
                if(!permitted()){
                    requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION,
                        android.Manifest.permission.ACCESS_FINE_LOCATION},REQUEST_METRO_LOCATION);
                } else locate();
            });
            actionIcon(near,R.drawable.ui_nearby);
            near.setContentDescription("Найти ближайшие станции в радиусе двух километров");
            actions.addView(near,new LinearLayout.LayoutParams(0,-1,1.25f));
            Button scheme=button("Схема",false,this::openScheme);
            actionIcon(scheme,R.drawable.ui_scheme);
            scheme.setContentDescription("Открыть схему метро, МЦК и МЦД");
            LinearLayout.LayoutParams mapSize=new LinearLayout.LayoutParams(0,-1,1);mapSize.leftMargin=dp(8);
            actions.addView(scheme,mapSize);add(content,actions,10);
            actions.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                if(r-l!=or-ol){centreIcon(near);centreIcon(scheme);}
            });
            status.setText(searchMode?"Выберите станции для поиска.":"Первая выбранная станция станет основной.");
            status.setTextSize(13);
            tools.setPadding(dp(9),dp(6),dp(9),dp(6));
            tools.setBackground(shape(WHITE,16));
            status.setGravity(Gravity.CENTER);
            add(tools,status,0);
            closest=button("Выбрать ближайшую",false,()->{
                if(suggested==null)return;
                java.util.Set<JSONArray> others=new java.util.LinkedHashSet<>(picked);
                picked.clear();picked.add(suggested);picked.addAll(others);
                updateApply();tray.post(()->tray.scrollTo(0,0));
            });
            closest.setVisibility(View.GONE);
            closest.setTextSize(14);
            add(tools,closest,5);
            savePoint=button("Сохранить точку в истории",false,()->{});
            savePoint.setTextSize(13);savePoint.setMinHeight(dp(44));savePoint.setVisibility(View.GONE);
            add(tools,savePoint,4);
            query=field(content,"","",InputType.TYPE_CLASS_TEXT,8);
            query.setHint("Станция или линия");
            query.setCompoundDrawablesRelative(icon(R.drawable.ui_search,MUTED),null,null,null);
            query.setCompoundDrawablePadding(dp(9));
            query.setSingleLine(true);
            query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            tray.addView(chosen);
            tray.setHorizontalScrollBarEnabled(false);
            add(content,tray,5);
            query.setOnEditorActionListener((v,id,e)->{
                if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
                hideSearchKeyboard();return true;
            });
            content.setOnApplyWindowInsetsListener((view,insets)->{
                boolean typing=android.os.Build.VERSION.SDK_INT>=30
                    ?insets.isVisible(android.view.WindowInsets.Type.ime())
                    :insets.getSystemWindowInsetBottom()>dp(100);
                actions.setVisibility(typing?View.GONE:View.VISIBLE);
                tools.setVisibility(typing||query.length()>0?View.GONE:View.VISIBLE);
                closest.setVisibility(typing||suggested==null?View.GONE:View.VISIBLE);
                savePoint.setVisibility(!typing&&suggested!=null&&account!=null?View.VISIBLE:View.GONE);
                return insets;
            });
            results.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            results.setDividerHeight(dp(6));
            results.setPadding(0,dp(6),0,0);
            results.addHeaderView(tools,null,false);
            results.setAdapter(adapter);
            content.addView(results,new LinearLayout.LayoutParams(-1,0,1));
            apply=button("Готово",true,()->{
                JSONArray out=new JSONArray();
                for(JSONArray station:picked){
                    JSONObject entry=obj("name",station.optString(0),"line",station.optString(3));
                    if(searchMode)try{entry.put("coords",new JSONArray().put(station.opt(1)).put(station.opt(2)));}catch(org.json.JSONException e){throw new IllegalStateException(e);}
                    out.put(entry);
                }
                dialog.dismiss();
                save.accept(out);
            });
            add(content,apply,6);
            query.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void afterTextChanged(android.text.Editable s){}
                public void onTextChanged(CharSequence s,int start,int before,int count){render();}
            });
            dialog.setOnDismissListener(ignored->{stop();if(openMetro==this)openMetro=null;});
        }
        void actionIcon(Button b,int id){
            b.setTextSize(14);b.setCompoundDrawablePadding(dp(6));
            b.setPadding(dp(8),dp(10),dp(8),dp(10));
            b.setCompoundDrawablesRelative(icon(id,b.getTextColors().getDefaultColor()),null,null,null);

            b.post(()->centreIcon(b));
        }
        void centreIcon(Button b){
            int width=(int)Math.ceil(b.getPaint().measureText(b.getText().toString()))+dp(28);
            int pad=Math.max(dp(6),(b.getWidth()-width)/2-dp(2));
            b.setPadding(pad,b.getPaddingTop(),pad,b.getPaddingBottom());
        }
        void styleWindow(android.app.Dialog target,boolean night){
            android.view.Window win=target.getWindow();
            win.setStatusBarColor(night?PAPER:0xffe6f1ff);
            win.setNavigationBarColor(night?PAPER:Color.WHITE);
            win.getDecorView().setSystemUiVisibility(night?0:
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        void hideSearchKeyboard(){
            getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(),0);
            content.requestFocus();
        }
        void clearSearch(){
            hideSearchKeyboard();
            if(query.length()>0)query.setText("");
        }
        void openScheme(){
            hideSearchKeyboard();
            android.app.Dialog full=new android.app.Dialog(CoachActivity.this,android.R.style.Theme_Material_Light_NoActionBar);
            android.webkit.WebView web=new android.webkit.WebView(CoachActivity.this);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setAllowFileAccess(false);web.getSettings().setAllowContentAccess(false);
            web.setOnTouchListener((v,event)->{
                int action=event.getActionMasked();
                v.getParent().requestDisallowInterceptTouchEvent(action!=android.view.MotionEvent.ACTION_UP&&action!=android.view.MotionEvent.ACTION_CANCEL);
                return false;
            });
            // The map owns gestures so pinch never scales the header or buttons.
            web.getSettings().setSupportZoom(false);
            web.setOverScrollMode(View.OVER_SCROLL_NEVER);
            String base="https://appassets.androidplatform.net/";
            web.setWebViewClient(new android.webkit.WebViewClient(){
                @Override public android.webkit.WebResourceResponse shouldInterceptRequest(android.webkit.WebView v, android.webkit.WebResourceRequest request){
                    String url=request.getUrl().toString().split("#",2)[0];
                    String type=url.equals(base+"metro-map.html")?"text/html":
                        url.equals(base+"metro-scheme.webp")?"image/webp":
                        url.equals(base+"metro-points.json")?"application/json":null;
                    if(type!=null)try{
                        return new android.webkit.WebResourceResponse(type,type.startsWith("image")?null:"UTF-8",getAssets().open(url.substring(base.length())));
                    }catch(java.io.IOException ignored){}
                    return new android.webkit.WebResourceResponse("text/plain","UTF-8",404,"Not found",null,null);
                }
                @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView v,android.webkit.WebResourceRequest request){
                    Uri u=request.getUrl();
                    if(!request.isForMainFrame()||!"svoymetro".equals(u.getScheme())||!"picker".equals(u.getHost()))return true;
                    String data=u.getQueryParameter("stations");
                    if(data!=null)try{
                        JSONArray pairs=new JSONArray(data);
                        if(pairs.length()>stations.size())return true;
                        java.util.Set<JSONArray> draft=new java.util.LinkedHashSet<>();
                        for(int i=0;i<pairs.length();i++){
                            JSONArray pair=pairs.getJSONArray(i);
                            for(JSONArray station:stations){
                                if(station.optString(0).equals(pair.getString(0))&&station.optString(3).equals(pair.getString(1))){
                                    draft.add(station);break;
                                }
                            }
                        }
                        if(draft.size()!=pairs.length())return true;
                        picked.clear();picked.addAll(draft);
                        clearSearch();failed("Первая выбранная станция станет основной.");
                        tray.post(()->tray.scrollTo(0,0));
                    }catch(org.json.JSONException e){return true;}
                    full.dismiss();return true;
                }
                @Override public void onReceivedError(android.webkit.WebView v,android.webkit.WebResourceRequest r,android.webkit.WebResourceError error){
                    if(r.isForMainFrame()){full.dismiss();status.setText("Схема недоступна. Выберите станцию по названию.");}
                }
            });
            JSONArray pairs=new JSONArray();
            for(JSONArray station:picked)pairs.put(new JSONArray().put(station.optString(0)).put(station.optString(3)));
            android.widget.FrameLayout page=new android.widget.FrameLayout(CoachActivity.this);
            page.addView(web,new android.widget.FrameLayout.LayoutParams(-1,-1));
            android.widget.ProgressBar loading=new android.widget.ProgressBar(CoachActivity.this);
            loading.setContentDescription("Загрузка схемы метро");
            page.addView(loading,new android.widget.FrameLayout.LayoutParams(dp(42),dp(42),Gravity.CENTER));
            web.setWebChromeClient(new android.webkit.WebChromeClient(){
                @Override public void onProgressChanged(android.webkit.WebView view,int progress){
                    if(progress==100)loading.setVisibility(View.GONE);
                }
            });
            full.setContentView(page);full.setOnDismissListener(d->{web.stopLoading();web.destroy();});
            full.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            full.show();styleWindow(full,false);
            web.loadUrl(base+"metro-map.html#android=1&multi=1&coach="+(role==Role.COACH?1:0)+"&selected="+Uri.encode(pairs.toString()));
        }
        void show(){
            render();
            dialog.setContentView(content);content.requestFocus();
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            dialog.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
            dialog.show();dialog.getWindow().setLayout(-1,-1);styleWindow(dialog,dark);
        }
        boolean permitted(){
            return checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)==android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        void stop(){
            locating=false;ui.removeCallbacks(timeout);
            if(manager!=null)try{manager.removeUpdates(this);}catch(SecurityException ignored){}
        }
        void failed(String reason){
            stop();metres.clear();nearest.clear();near.setEnabled(true);savePoint.setVisibility(View.GONE);savePoint.setOnClickListener(null);
            suggested=null;closest.setVisibility(View.GONE);
            near.setText(compact?"Рядом":"Рядом · 2 км");actionIcon(near,R.drawable.ui_nearby);
            near.setContentDescription("Найти ближайшие станции в радиусе двух километров");status.setText(reason);render();
        }
        void locate(){
            if(!dialog.isShowing())return;
            if(!permitted()){failed("Нет доступа к геолокации. Выбери вручную.");return;}
            locating=true;
            near.setEnabled(false);status.setText("Определяем место. Поиск выполняется на телефоне.");
            boolean started=false;
            if(manager!=null)for(String provider:new String[]{"network","gps"}){
                try{
                    if(manager.isProviderEnabled(provider)){
                        manager.requestLocationUpdates(provider,0L,0f,this,Looper.getMainLooper());
                        started=true;
                    }
                }catch(SecurityException|IllegalArgumentException ignored){}
            }
            if(started)ui.postDelayed(timeout,15000L);
            else failed("Геолокация недоступна. Выбери станцию вручную.");
        }
        @Override public void onLocationChanged(android.location.Location pos){
            if(!locating || !dialog.isShowing() || android.os.SystemClock.elapsedRealtimeNanos()-pos.getElapsedRealtimeNanos()>30000000000L)return;
            if(pos.hasAccuracy()&&pos.getAccuracy()>2000){status.setText("Низкая точность. Уточняем место…");return;}
            stop();
            java.util.Map<String,JSONArray> best=new java.util.HashMap<>();
            for(JSONArray station:stations){
                double a=Math.toRadians(pos.getLatitude()),b=Math.toRadians(station.optDouble(1));
                double dLat=Math.sin((a-b)/2),dLon=Math.sin(Math.toRadians(pos.getLongitude()-station.optDouble(2))/2);
                double distance=12742000*Math.asin(Math.sqrt(dLat*dLat+Math.cos(a)*Math.cos(b)*dLon*dLon));
                if(!(distance<=2000))continue;
                metres.put(station,Math.round(distance));
                String line=station.optString(3);
                if(!best.containsKey(line)||metres.get(best.get(line))>metres.get(station))best.put(line,station);
            }
            if(metres.isEmpty()){failed("В радиусе 2 км станций нет. Выбери вручную.");return;}
            nearest.addAll(best.values());
            if(account!=null){
                savePoint.setVisibility(View.VISIBLE);
                savePoint.setOnClickListener(v->saveSearchPoint(pos.getLatitude(),pos.getLongitude(),status));
            }
            near.setEnabled(true);near.setText(compact?"Все":"Все станции");
            near.setContentDescription("Показать все станции Москвы");
            actionIcon(near,R.drawable.ui_station_list);
            suggested=java.util.Collections.min(nearest,java.util.Comparator.comparingLong(metres::get));
            closest.setVisibility(View.VISIBLE);
            status.setText("До 2 км по прямой. Точность ±"+Math.round(pos.getAccuracy())+" м.");
            if(query.length()==0)render();else query.setText("");
        }
        @Override public void onProviderDisabled(String name){}
        @Override public void onProviderEnabled(String name){}
        @Override public void onStatusChanged(String name,int status,Bundle extras){}
        void updateApply(){
            tray.setVisibility(picked.isEmpty()?View.GONE:View.VISIBLE);
            chosen.removeAllViews();
            for(JSONArray station:picked){
                String name=station.optString(0),line=station.optString(3);
                LinearLayout chip=row();
                chip.setGravity(Gravity.CENTER_VERTICAL);
                chip.setPadding(dp(9),0,dp(9),0);
                chip.setMinimumHeight(dp(44));
                chip.setBackground(surface(PALE,16));
                chip.addView(metroLineIcons(metroCodes(line)));
                chip.addView(text(name,14,INK,true));
                TextView remove=text("×",21,accentText(),true);
                remove.setPadding(dp(8),0,0,0);
                chip.addView(remove);
                chip.setContentDescription("Убрать "+name+", "+line);
                chip.setFocusable(true);
                chip.setOnClickListener(v->{picked.remove(station);if(expanded==station)expanded=null;render();});
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
                lp.rightMargin=dp(6);
                chosen.addView(chip,lp);
            }
            if(suggested!=null){
                boolean primary=!picked.isEmpty()&&suggested==picked.iterator().next();
                closest.setText((primary?"Основная":picked.isEmpty()?"Выбрать ближайшую":"Сделать основной")+" · "+suggested.optString(0)+" · "+metres.get(suggested)+" м");
                closest.setEnabled(!primary);
            }
            adapter.notifyDataSetChanged();
            apply.setEnabled(optional||!picked.isEmpty());
            apply.setText(picked.isEmpty()?(optional?"Без станции":"Готово"):"Готово · "+picked.size());
        }
        JSONArray expanded;
        void render(){
            adapter.rows.clear();
            String term=input(query);
            if(!term.isEmpty())tools.setVisibility(View.GONE);
            else if(!query.hasFocus())tools.setVisibility(View.VISIBLE);
            boolean nearby=term.isEmpty()&&!metres.isEmpty();
            java.util.List<JSONArray> visible=new java.util.ArrayList<>();
            for(JSONArray station:stations){
                String line=station.optString(3);
                if(nearby&&!metres.containsKey(station))continue;
                if(term.isEmpty()||metroMatches(station.optString(0),line,metroCodes(line),term)
                   ||(!station.optString(6).isEmpty()&&stationMatches(station.optString(6),term)))visible.add(station);
            }
            java.util.Set<String> hubs=new java.util.HashSet<>();
            if(!term.isEmpty()&&visible.size()<=6){
                for(JSONArray station:visible)hubs.add(station.optString(5));
            }
            if(expanded!=null&&picked.contains(expanded)&&visible.contains(expanded))hubs.add(expanded.optString(5));
            hubs.remove("");
            if(nearby)visible.sort(java.util.Comparator.<JSONArray>comparingInt(s->nearest.contains(s)?0:1).thenComparingLong(metres::get));
            // Keep a selected interchange together, without duplicating any
            // station further down the alphabetical list.
            if(term.isEmpty()&&!nearby&&expanded!=null&&picked.contains(expanded)&&!expanded.optString(5).isEmpty()){
                String hub=expanded.optString(5);
                java.util.List<JSONArray> transfers=new java.util.ArrayList<>();
                for(JSONArray station:visible)
                    if(station!=expanded&&hub.equals(station.optString(5)))transfers.add(station);
                visible.removeAll(transfers);
                visible.addAll(visible.indexOf(expanded)+1,transfers);
            }
            boolean first=true,extra=true;
            for(JSONArray station:visible){
                if(nearby&&nearest.contains(station)&&first){adapter.rows.add("Ближайшие на разных линиях");first=false;}
                if(nearby&&!nearest.contains(station)&&extra){adapter.rows.add("Ещё в радиусе 2 км");extra=false;}
                adapter.rows.add(station);
            }
            boolean firstTransfer=true;
            for(JSONArray other:stations){
                if(!hubs.contains(other.optString(5))||visible.contains(other))continue;
                if(firstTransfer){adapter.rows.add("Пересадки");firstTransfer=false;}
                adapter.rows.add(other);
            }
            if(visible.isEmpty())adapter.rows.add("Станции не найдены. Проверьте название.");
            updateApply();results.setSelection(0);
        }
        final class StationAdapter extends android.widget.BaseAdapter{
            final java.util.List<Object> rows=new java.util.ArrayList<>();
            public int getCount(){return rows.size();}
            public Object getItem(int i){return rows.get(i);}
            public long getItemId(int i){return i;}
            public int getViewTypeCount(){return 2;}
            public int getItemViewType(int i){return rows.get(i) instanceof String?0:1;}
            public boolean areAllItemsEnabled(){return false;}
            public boolean isEnabled(int i){return getItemViewType(i)==1;}
            public View getView(int i,View recycled,android.view.ViewGroup parent){
                if(!isEnabled(i)){
                    TextView title=text((String)getItem(i),14,INK,true);
                    title.setBackground(shape(WHITE,14));title.setPadding(dp(12),dp(7),dp(12),dp(7));
                    return title;
                }
                StationRow item=recycled==null?new StationRow():(StationRow)recycled;
                item.bind((JSONArray)getItem(i));
                return item;
            }
        }
        final class StationRow extends LinearLayout{
            final LinearLayout badge=row();
            final TextView name=text("",16,INK,true),line=text("",13,MUTED,false),distance=text("",14,INK,true);
            final CheckBox check=new CheckBox(CoachActivity.this);
            JSONArray station;
            StationRow(){
                super(CoachActivity.this);
                setGravity(Gravity.CENTER_VERTICAL);setPadding(dp(12),dp(8),dp(4),dp(8));
                addView(badge);
                LinearLayout names=column();addView(names,new LinearLayout.LayoutParams(0,-2,1));
                add(names,name,0);add(names,line,2);
                addView(distance);
                check.setButtonTintList(ColorStateList.valueOf(accentText()));
                check.setFocusable(false);
                check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                check.setOnClickListener(v->performClick());
                addView(check,new LinearLayout.LayoutParams(dp(48),dp(48)));
                setOnClickListener(v->{
                    boolean added=!picked.remove(station);
                    if(added)picked.add(station);
                    if(added){
                        if(expanded==null||!station.optString(5).equals(expanded.optString(5)))expanded=station;
                    }else if(expanded==station)expanded=null;
                    bind(station);
                    int first=results.getFirstVisiblePosition();
                    int top=results.getChildCount()==0?0:results.getChildAt(0).getTop();
                    render();
                    results.setSelectionFromTop(first,top);
                    if(added)tray.post(()->tray.scrollTo(chosen.getWidth(),0));
                });
            }
            void bind(JSONArray data){
                station=data;
                name.setText(data.optString(0));line.setText(data.optString(3));
                badge.removeAllViews();badge.addView(metroLineIcons(metroCodes(data.optString(3))));
                distance.setText(metres.containsKey(data)?metres.get(data)+" м":"");
                boolean on=picked.contains(data);
                check.setChecked(on);setBackground(surface(on?PALE:WHITE,16));
                setContentDescription(name.getText()+", "+line.getText()+" "+distance.getText()+(on?", выбрана":", выбрать"));
            }
        }
    }

    private JSONArray metroCodes(String line) {
        JSONArray codes=new JSONArray();
        String code=METRO_LINE_CODES.getOrDefault(line,"");
        if (!code.isEmpty()) codes.put(code);else if(METRO_LINE_CODES.containsValue(line))codes.put(line);
        return codes;
    }

    private android.app.Dialog visitScanner;
    private String pendingScan;
    private void scanVisit(String booking){
        if(role!=Role.COACH || !entryVerified || visitScanner!=null)return;
        if(checkSelfPermission(android.Manifest.permission.CAMERA)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            pendingScan=booking;
            requestPermissions(new String[]{android.Manifest.permission.CAMERA},87);
            return;
        }
        SvoyApi client=api;
        android.app.Dialog sheet=new android.app.Dialog(this);
        visitScanner=sheet;
        com.journeyapps.barcodescanner.DecoratedBarcodeView preview=new com.journeyapps.barcodescanner.DecoratedBarcodeView(this);
        preview.setStatusText("");
        preview.getViewFinder().setVisibility(View.INVISIBLE);
        preview.getBarcodeView().setDecoderFactory(new com.journeyapps.barcodescanner.DefaultDecoderFactory(
            java.util.Collections.singleton(com.google.zxing.BarcodeFormat.QR_CODE)));
        LinearLayout box=column();
        box.setBackgroundColor(PAPER);
        box.setPadding(dp(16),dp(16),dp(16),dp(16));
        TextView heading=text("Сканирование QR-кода",22,INK,true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading,true);
        add(box,heading,0);
        TextView guidance=text("Попросите спортсмена открыть код тренировки и наведите на него камеру.",15,MUTED,false);
        add(box,guidance,6);
        android.widget.FrameLayout camera=new android.widget.FrameLayout(this);
        camera.setBackground(shape(0xff102447,20));
        camera.setClipToOutline(true);
        camera.addView(preview,new android.widget.FrameLayout.LayoutParams(-1,-1));
        camera.addView(new VisitScanOverlay(this),new android.widget.FrameLayout.LayoutParams(-1,-1));
        LinearLayout.LayoutParams cameraSize=new LinearLayout.LayoutParams(-1,0,1);
        cameraSize.topMargin=dp(16);
        box.addView(camera,cameraSize);
        TextView status=text("Расположите QR-код внутри рамки",14,MUTED,false);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(box,status,12);
        add(box,button("Закрыть",false,sheet::dismiss),8);
        sheet.setContentView(box);
        sheet.setOnDismissListener(d->{preview.pause();visitScanner=null;});
        sheet.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        sheet.show();
        sheet.getWindow().setLayout(-1,-1);
        preview.decodeContinuous(scan->{
            if(!sheet.isShowing() || !foreground || !entryVerified)return;
            if(scan.getText()==null || !scan.getText().matches("svtp:[A-Za-z0-9_-]{43}")){
                status.setText("Нужен QR-код из карточки тренировки");
                return;
            }
            sheet.dismiss();
            request(()->client.json("/api/attendance",obj("id",booking,"code",scan.getText())),result->{
                android.widget.Toast.makeText(this,"Тренировка началась",android.widget.Toast.LENGTH_SHORT).show();
                if(refreshVisible!=null)refreshVisible.run();
            });
        });
        preview.resume();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent intent) {
        super.onActivityResult(requestCode, resultCode, intent);
        if(requestCode==SAVE_CHAT_FILE){
            byte[] file=savingDocument;savingDocument=null;
            if(file!=null&&screen==saveOnScreen&&resultCode==RESULT_OK&&intent!=null&&intent.getData()!=null)writeChatDocument(file,intent.getData());
            return;
        }
        if(requestCode==PICK_CHAT_IMAGE){
            Result<Uri> receive=pickedChatImage;
            pickedChatImage=null;
            if(receive!=null&&screen==pickedOnScreen&&resultCode==RESULT_OK&&intent!=null&&intent.getData()!=null)receive.accept(intent.getData());
            return;
        }
        if(requestCode==EXPORT_STEPS){
            if(resultCode==RESULT_OK&&intent!=null&&intent.getData()!=null&&state!=null)exportSteps(intent.getData());
            return;
        }
        if (requestCode == UPDATE_INSTALL_PERMISSION) {
            if (getPackageManager().canRequestPackageInstalls()) installDownloadedUpdate();
            return;
        }
        if (requestCode == DEVICE_UNLOCK_REQUEST) {
            finishDeviceUnlock(resultCode == RESULT_OK);
            return;
        }
        if (requestCode==33) {
            finishNotificationPermission();
            return;
        }
        if (requestCode == CERTIFICATE_REQUEST) {
            Result<JSONArray> destination = certificateResult;
            certificateResult = null;
            if (resultCode != RESULT_OK || intent == null || destination == null) return;
            android.content.ClipData clip = intent.getClipData();
            int count = clip == null ? 1 : clip.getItemCount();
            if (count > 3) { message("Выберите не больше трёх фото."); return; }
            SvoyApi certificateApi = api;
            boolean previewOnly = certificateDemo;
            request(() -> {
                JSONArray photos = new JSONArray();
                for (int i = 0; i < count; i++) {
                    Uri uri = clip == null ? intent.getData() : clip.getItemAt(i).getUri();
                    String photo = encodeSelectedPhoto(uri);
                    if (!previewOnly) certificateApi.json("/api/coach-certificate/check", obj("photo", photo));
                    photos.put(photo);
                }
                return photos;
            }, destination);
            return;
        }
        if (requestCode != PHOTO_REQUEST) return;
        Result<String> destination = photoResult;
        photoResult = null;
        Uri uri = intent == null ? null : intent.getData();
        if (resultCode != RESULT_OK || uri == null || destination == null) return;
        request(() -> readAvatar(uri), photo -> {
            FaceCameraDialog preview=new FaceCameraDialog(this,io,destination::accept,()->pickProfilePhoto(destination));
            preview.show();
            preview.showPhoto(photo,false);
        }, error -> message("Не удалось открыть фотографию."));

    }

    private Bitmap readAvatar(Uri uri) throws Exception {
        if (android.os.Build.VERSION.SDK_INT>=28) {
            android.graphics.ImageDecoder.Source source=android.graphics.ImageDecoder.createSource(getContentResolver(),uri);
            Bitmap decoded=android.graphics.ImageDecoder.decodeBitmap(source,(decoder,info,image)->{
                int width=info.getSize().getWidth(), height=info.getSize().getHeight();
                float scale=Math.min(1,1200f/Math.max(width,height));
                decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetSize(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)));
            });
            int side=Math.min(decoded.getWidth(),decoded.getHeight());
            if (side<96) {
                decoded.recycle();
                throw new java.io.IOException("Photo is too small");
            }
            Bitmap crop=Bitmap.createBitmap(decoded,(decoded.getWidth()-side)/2,(decoded.getHeight()-side)/2,side,side);
            if (crop!=decoded) decoded.recycle();
            Bitmap avatar=side>512?Bitmap.createScaledBitmap(crop,512,512,true):crop;
            if (avatar!=crop) crop.recycle();
            return avatar;
        }
        try (InputStream source=getContentResolver().openInputStream(uri);
             ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            if (source==null) throw new java.io.IOException("Missing image");
            byte[] buffer=new byte[8192];
            int count;
            while ((count=source.read(buffer))!=-1) {
                if (bytes.size()+count>24*1024*1024) throw new java.io.IOException("Image too large");
                bytes.write(buffer,0,count);
            }
            Bitmap photo=FaceCameraDialog.squarePhoto(bytes.toByteArray(),false);
            if (photo==null) throw new java.io.IOException("Invalid image");
            return photo;
        }
    }

    private String encodeSelectedPhoto(Uri uri) throws Exception {
        if(uri==null||!externalDocument(uri))throw new java.io.IOException();
        try(InputStream source=getContentResolver().openInputStream(uri);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
            if(source==null)throw new java.io.IOException();
            byte[] buffer=new byte[16384];
            for(int n;(n=source.read(buffer))!=-1;){
                if(bytes.size()+n>24*1024*1024)throw new SvoyApi.Failure(413,"Выберите фото документа до 24 МБ.","size");
                bytes.write(buffer,0,n);
            }
            Bitmap image=PhotoPixels.decode(bytes.toByteArray(),900);
            try{
                byte[] clean=PhotoPixels.jpeg(image,270*1024,82);
                if(clean==null)throw new SvoyApi.Failure(413,"Выберите снимок меньшего размера.","size");
                return java.util.Base64.getEncoder().encodeToString(clean);
            }finally{image.recycle();}
        }
    }

    private void stopEvents() {
        eventGeneration.incrementAndGet();
        streamLive = false;
        HttpURLConnection previous = events;
        events = null;
        if (previous != null) {
            // Closing a blocked stream can wait for a read to finish.
            io.execute(previous::disconnect);
        }
    }

    private void watchChat() {
        JSONObject user = state.optJSONObject("user");
        if (!foreground || role == null || role == Role.ADMIN || user == null || user.optBoolean("needsCoachProfile")) return;
        stopEvents();
        int generation = eventGeneration.get();
        SvoyApi current = api;
        stream.execute(() -> {
            HttpURLConnection connection = null;
            try {
                if (generation != eventGeneration.get()) return;
                connection = current.events();
                events = connection;
                SvoyApi.listen(connection, () -> ui.post(() -> {
                    if (generation != eventGeneration.get()) return;
                    streamLive = true;
                    if (refreshVisible != null) refreshVisible.run();
                    refreshUnread();
                }));
            } catch (Exception ignored) {
                // The foreground timer keeps the visible inbox current during reconnects.
            } finally {
                if (connection != null) connection.disconnect();
                if (events == connection) events = null;
                ui.post(() -> {
                    if (generation != eventGeneration.get() || !foreground) return;
                    streamLive = false;
                    ui.postDelayed(() -> { if (generation == eventGeneration.get()) watchChat(); }, 12000);
                });
            }
        });
    }

    private void refreshUnread() {
        if (!foreground || !entryVerified || !internetAvailable() || account==null || (role!=Role.ATHLETE && role!=Role.COACH) || unreadLoading ||
            state.optJSONObject("user")==null) return;
        registerChatPush();
        unreadLoading=true;
        SvoyApi current=api;
        io.execute(()->{
            JSONArray dialogs=null;
            long started=android.os.SystemClock.elapsedRealtime();
            try { dialogs=(JSONArray)current.json("/api/chats",null); }
            catch (Exception ignored) { /* Retry on the next event or foreground tick. */ }
            JSONArray result=dialogs;
            long elapsed=android.os.SystemClock.elapsedRealtime()-started;
            ui.post(()->{
                if (current!=api) return;
                unreadLoading=false;
                if (!foreground || !entryVerified || account==null) return;
                if(result!=null||elapsed>=2500)recordResponseTime(elapsed);
                if(result==null)return;
                applyUnread(result);
            });
        });
    }

    private boolean pushRegistrationInProgress;
    private long nextPushRegistrationCheck;

    private void registerChatPush() {
        if (pushRegistrationInProgress || !ChatNotificationJob.canNotify(this)
            || android.os.SystemClock.elapsedRealtime()<nextPushRegistrationCheck) return;
        String recipient=value(state.optJSONObject("user"),"id");
        if (recipient.isEmpty()) return;
        pushRegistrationInProgress=true;
        nextPushRegistrationCheck=android.os.SystemClock.elapsedRealtime()+60_000;
        SvoyApi current=api;
        SharedPreferences settings=ChatPushService.settings(this);
        com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (!task.isSuccessful() || current!=api || !recipient.equals(value(state.optJSONObject("user"),"id"))) {
                pushRegistrationInProgress=false;
                return;
            }
            String token=task.getResult();
            if (recipient.equals(settings.getString("recipient","")) && token.equals(settings.getString("registeredToken",""))) {
                pushRegistrationInProgress=false;
                return;
            }
            io.execute(() -> {
                boolean registered=false;
                try {
                    current.json("/api/push/android",new JSONObject().put("token",token).put("recipient",recipient));
                    registered=true;
                } catch (Exception ignored) { /* Retry on the next foreground check. */ }
                boolean saved=registered;
                ui.post(() -> {
                    pushRegistrationInProgress=false;
                    if (saved && current==api && recipient.equals(value(state.optJSONObject("user"),"id"))) {
                        settings.edit().putString("recipient",recipient).putString("registeredToken",token).apply();
                        ChatNotificationJob.cancel(this);
                    }
                });
            });
        });
    }

    private void applyUnread(JSONArray dialogs) {
        int unread=0;
        boolean notify=false;
        SharedPreferences seen=getSharedPreferences("banner_seen_"+value(state.optJSONObject("user"),"id"),MODE_PRIVATE);
        unreadMessages=0;
        java.util.Map<String,String> next=new java.util.HashMap<>();
        for (int i=0;i<dialogs.length();i++) {
            JSONObject dialog=dialogs.optJSONObject(i);
            if (dialog==null || dialog.optInt("unread")<=0) continue;
            unread+=dialog.optInt("unread");
            String peer=value(dialog.optJSONObject("peer"),"id");
            String message=value(dialog.optJSONObject("last"),"id");
            if (peer.isEmpty() || message.isEmpty()) continue;
            next.put(peer,message);
            String prior=unreadPrimed?lastUnreadByPeer.get(peer):seen.getString(peer,"");
            if (!peer.equals(openPeer) && !message.equals(prior)) {
                if(!notify && foreground && entryVerified && role!=Role.ADMIN){
                    String sender="support".equals(peer)?"Поддержка":value(dialog.optJSONObject("peer"),"name");
                    removeNotice(messageNotice);
                    messageNotice=topNotice("Новое сообщение от "+sender,false,
                        ()->openThread(peer,"",sender,this::inbox),()->{});
                }
                notify=true;
            }
        }
        lastUnreadByPeer.clear();
        lastUnreadByPeer.putAll(next);
        SharedPreferences.Editor background=getSharedPreferences(ChatNotificationJob.seenStore(role==Role.COACH),MODE_PRIVATE).edit().clear();
        for (java.util.Map.Entry<String,String> entry:next.entrySet()) background.putString(entry.getKey(),entry.getValue());
        background.apply();
        if(!next.equals(seen.getAll())){
            SharedPreferences.Editor shown=seen.edit().clear();
            for(java.util.Map.Entry<String,String> entry:next.entrySet())shown.putString(entry.getKey(),entry.getValue());
            shown.apply();
        }
        unreadPrimed=true;
        unreadMessages=unread;
        updateChatTab();
        if (notify && !ChatPushService.settings(this).contains("registeredToken")) {
            ChatNotificationJob.notifyMessage(this,role==Role.COACH,unread);
        } else {
            ChatNotificationJob.updateBadge(this,role==Role.COACH,unread);
        }
    }

    private void addChatRow(LinearLayout parent,String title,String preview,String photo,boolean support,Runnable open) {
        addChatRow(parent,title,preview,photo,support,0,"",open,null,null);
    }

    private void addChatRow(LinearLayout parent,String title,String preview,String photo,boolean support,int unread,String lastTime,Runnable open,String favoriteId,Runnable reorder) {
        LinearLayout item=contactRow(title,preview,photo,support,true);
        if(!support && (favoriteId!=null||reorder!=null) && role!=Role.ADMIN){
            LinearLayout copy=(LinearLayout)item.getChildAt(1);
            TextView name=(TextView)copy.getChildAt(0);
            name.setTextSize(16);
            name.setMaxLines(getResources().getConfiguration().fontScale>1.15f?2:1);
            name.setContentDescription(title);
            if(copy.getChildCount()>1){
                TextView snippet=(TextView)copy.getChildAt(1);
                snippet.setMaxLines(2);
                snippet.setTextSize(14);
                snippet.setTextColor(unread>0?INK:MUTED);
            }
        }
        item.setTag(title+" "+preview);
        item.setActivated(unread>0);
        item.setSelected(favoriteId!=null&&favoriteCoach(favoriteId));
        if (!lastTime.isEmpty() || favoriteId!=null || unread>0) {
            LinearLayout detail=column();
            detail.setGravity(Gravity.END);
            LinearLayout.LayoutParams detailSize=new LinearLayout.LayoutParams(-2,-2);
            detailSize.gravity=Gravity.CENTER_VERTICAL;
            detailSize.setMarginStart(dp(8));
            item.addView(detail,detailSize);
            if (!lastTime.isEmpty()) {
                TextView time=text(lastTime,12,unread>0?accentText():MUTED,unread>0);
                time.setGravity(Gravity.CENTER);
                time.setMinWidth(dp(48));
                time.setSingleLine(true);
                detail.addView(time,new LinearLayout.LayoutParams(-2,-2));
            }
            if (unread>0) {
                TextView badge=text(unread>99?"99+":Integer.toString(unread),11,dark?PAPER:Color.WHITE,true);
                badge.setContentDescription("Непрочитанных сообщений: "+unread);
                badge.setGravity(Gravity.CENTER);
                badge.setMinWidth(dp(24));
                badge.setPadding(dp(6),0,dp(6),0);
                GradientDrawable bubble=shape(accentText(),24);
                bubble.setStroke(dp(2),WHITE);
                badge.setBackground(bubble);
                badge.setMinHeight(dp(24));
                android.widget.FrameLayout photoBox=new android.widget.FrameLayout(this);
                View portrait=item.getChildAt(0);
                item.removeViewAt(0);
                photoBox.addView(portrait,new android.widget.FrameLayout.LayoutParams(dp(44),portraitHeight(44),Gravity.CENTER_VERTICAL|Gravity.START));
                photoBox.addView(badge,new android.widget.FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END));
                item.addView(photoBox,0,new LinearLayout.LayoutParams(dp(52),Math.max(dp(54),portraitHeight(44))));
            }
            if(favoriteId!=null){
                boolean saved=favoriteCoach(favoriteId);
                android.widget.ImageButton heart=new android.widget.ImageButton(this);
                pressMotion(heart,.92f);
                heart.setImageDrawable(icon(saved?R.drawable.ui_heart_filled:R.drawable.ui_heart_outline,saved?0xffe33958:MUTED));
                heart.setScaleType(ImageView.ScaleType.CENTER);
                heart.setPadding(0,0,0,0);
                heart.setSelected(saved);
                String action=saved?"Убрать из избранного":"Добавить в избранное";
                heart.setContentDescription(action+": "+title);
                heart.setTooltipText(action);
                int circle=saved?0xffffe2e8:(dark?0xff253753:0xffe2efff);
                heart.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),
                    new android.graphics.drawable.InsetDrawable(shape(circle,22),dp(5)),shape(WHITE,24)));
                heart.setOnClickListener(view->{
                    gentleFeedback(view);
                    favoriteCoaches().edit().putBoolean(favoriteKey(favoriteId),!saved).apply();
                    boolean wasFocused=view.hasFocus();
                    if(!saved)favoriteSnow(view);
                    reorder.run();
                    View replacement=parent.findViewWithTag("favorite:"+favoriteId);
                    if(replacement!=null && replacement.getVisibility()==View.VISIBLE && ValueAnimator.areAnimatorsEnabled()){
                        replacement.setScaleX(.65f);
                        replacement.setScaleY(.65f);
                        replacement.animate().scaleX(1).scaleY(1).setDuration(320)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
                    }
                    if(wasFocused&&replacement!=null)replacement.requestFocus();
                });
                heart.setTag("favorite:"+favoriteId);
                LinearLayout.LayoutParams heartSize=new LinearLayout.LayoutParams(dp(48),dp(48));
                heartSize.topMargin=0;
                detail.addView(heart,heartSize);
            }
        }
        item.setPadding(dp(12),dp(9),dp(8),dp(9));
        item.setMinimumHeight(dp(76));
        item.setFocusable(true);
        GradientDrawable tile=shape(unread>0?PALE:WHITE,18);
        if(item.isSelected()){
            tile.setColors(dark?new int[]{0xff392d46,0xff202f49}:new int[]{0xffffe9dc,0xfffff5ef,0xffffe6ed});
            tile.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
            tile.setStroke(dp(1),dark?0xff975e60:0xffffb9a2);
        }
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),tile,null));
        item.setOnClickListener(view->open.run());
        add(parent,item,8);
    }

    private void favoriteSnow(View heart) {
        if(!winterTheme || !ValueAnimator.areAnimatorsEnabled())return;
        View host=heart.getRootView();
        int[] point=new int[2];
        heart.getLocationInWindow(point);
        int x=point[0]+heart.getWidth()/2, y=point[1]+heart.getHeight()/2;
        for(int i=0;i<6;i++){
            double angle=i*Math.PI/3;
            Drawable flake=icon(R.drawable.ui_snowflake,i%2==0?0xff3784cf:0xff75bfea);
            host.getOverlay().add(flake);
            ValueAnimator burst=ValueAnimator.ofFloat(0,1);
            burst.setDuration(520);
            burst.addUpdateListener(a->{
                float progress=(float)a.getAnimatedValue();
                float radius=dp(10)+dp(26)*progress;
                int cx=x+(int)(radius*Math.cos(angle)),cy=y+(int)(radius*Math.sin(angle));
                int half=dp(6);
                flake.setBounds(cx-half,cy-half,cx+half,cy+half);
                flake.setAlpha((int)(255*(1-progress*progress)));
            });
            burst.addListener(new android.animation.AnimatorListenerAdapter(){
                @Override public void onAnimationEnd(android.animation.Animator a){host.getOverlay().remove(flake);}
            });
            burst.start();
        }
    }

    private void renderChatDialogs(LinearLayout listing,JSONArray dialogs,boolean admin,Runnable filter){
        listing.removeAllViews();
        if(admin&&dialogs.length()==0)add(listing,text("Диалогов пока нет.",15,MUTED,false),12);
        java.util.List<JSONObject> ordered=new java.util.ArrayList<>();
        for(int i=0;i<dialogs.length();i++){
            JSONObject dialog=dialogs.optJSONObject(i);
            if(dialog!=null)ordered.add(dialog);
        }
        boolean canPin=!admin&&role==Role.ATHLETE;
        if(canPin)ordered.sort((a,b)->Boolean.compare(
            favoriteCoach(value(b.optJSONObject("peer"),"id")),
            favoriteCoach(value(a.optJSONObject("peer"),"id"))));
        Runnable reorder=()->renderChatDialogs(listing,dialogs,admin,filter);
        String lastGroup="";
        for(JSONObject dialog:ordered){
            JSONObject peer=dialog.optJSONObject("peer");
            JSONObject last=dialog.optJSONObject("last");
            String name=admin?value(dialog,"athleteName")+" и "+value(dialog,"coachName"):value(peer,"name");
            String preview=admin?value(dialog,"last"):value(last,"text");
            String peerId=admin?value(dialog,"coachId"):value(peer,"id");
            String athleteId=admin?value(dialog,"athleteId"):"";
            if(!admin&&(peerId.isEmpty()||"support".equals(peerId)))continue;
            if(!admin && chatDrafts.containsKey(peerId)) preview="Черновик · "+chatDrafts.get(peerId);
            String group=canPin&&favoriteCoach(peerId)?"Избранные тренеры":"Недавние";
            if(!admin&&!group.equals(lastGroup)){
                TextView label=text(group,13,MUTED,true);
                label.setTag("group-heading");
                add(listing,label,16);
                lastGroup=group;
            }
            String photo=admin||peer==null||!peer.optBoolean("hasPhoto")?"":"/api/chat/photo?peer="+Uri.encode(peerId);
            long sentAt=last==null?0:last.optLong("time");
            String clock=sentAt<=0?"":Instant.ofEpochMilli(sentAt).atZone(MOSCOW)
                .format(DateTimeFormatter.ofPattern("HH:mm",RUSSIAN));
            addChatRow(listing,name,preview,photo,false,dialog.optInt("unread"),clock,
                ()->openThread(peerId,athleteId,name,this::inbox),canPin?peerId:null,reorder);
        }
        filter.run();
    }

    private void chatShortcut(LinearLayout parent,int glyph,String label,Runnable open){
        LinearLayout action=row();
        action.setGravity(Gravity.CENTER_VERTICAL);
        action.setMinimumHeight(dp(52));
        action.setPadding(dp(14),dp(8),dp(14),dp(8));

        ImageView symbol=new ImageView(this);
        symbol.setImageDrawable(icon(glyph,accentText()));
        symbol.setScaleType(ImageView.ScaleType.CENTER);
        symbol.setBackground(shape(PALE,9));
        action.addView(symbol,new LinearLayout.LayoutParams(dp(34),dp(34)));

        TextView title=text(label,15,INK,true);
        LinearLayout.LayoutParams titleLayout=new LinearLayout.LayoutParams(0,-2,1);
        titleLayout.setMarginStart(dp(11));
        titleLayout.setMarginEnd(dp(8));
        action.addView(title,titleLayout);

        ImageView arrow=new ImageView(this);
        arrow.setImageDrawable(icon(R.drawable.ui_back,MUTED));
        arrow.setRotation(180);
        action.addView(arrow,new LinearLayout.LayoutParams(dp(16),dp(16)));

        android.graphics.drawable.GradientDrawable card=shape(WHITE,12);
        card.setStroke(dp(1),BORDER);
        action.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),card,shape(WHITE,12)));
        action.setContentDescription(label);
        title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        action.setFocusable(true);
        action.setOnClickListener(v->{gentleFeedback(v);open.run();});
        add(parent,action,parent.getChildCount()==0?0:8);
    }

    private final java.util.Map<String,String> chatDrafts=new java.util.HashMap<>();

    private void inbox() {
        page(role == Role.ADMIN ? "Чаты пользователей" : "Чаты", null);
        nav(role==Role.ADMIN?1:2);
        
        boolean admin = role == Role.ADMIN;
        if(!returning){inboxMode=inboxOffset=0;inboxQuery="";}
        EditText query=admin?null:field(body,"",inboxQuery,InputType.TYPE_CLASS_TEXT,0);
        if (query!=null) {
            query.setHint("Поиск в чатах");
            query.setBackground(shape(WHITE,16));
            query.setTextSize(15);
            query.setMinHeight(dp(48));
            query.setCompoundDrawablesRelative(icon(R.drawable.ui_search,MUTED),null,null,null);
            query.setCompoundDrawablePadding(dp(8));
            query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        }
        LinearLayout notificationPrompt=column();
        if (!admin) {
            add(body,notificationPrompt,0);
            actionBanner(notificationPrompt,BannerTone.ACCOUNT,8,"Уведомления","Не пропускайте сообщения","Настроить",this::openChatNotificationSettings);
            boolean stacked=getResources().getConfiguration().screenWidthDp<340||getResources().getConfiguration().fontScale>1.2f;
            LinearLayout actions=stacked?column():row();
            add(body,actions,12);
            for(int i=0;i<2;i++){
                boolean support=i==1;
                TextView link=text(support?"Поддержка":role==Role.ATHLETE?"Мои тренировки":"Расписание",16,INK,true);
                link.setGravity(Gravity.CENTER);
                link.setPadding(dp(12),dp(10),dp(10),dp(10));
                link.setMinHeight(dp(54));
                link.setCompoundDrawablesRelative(icon(support?R.drawable.ui_headset:R.drawable.ui_clipboard_list,
                    dark?0xff96c9ff:0xff2467a2),null,null,null);
                link.setCompoundDrawablePadding(dp(6));
                int tint=support?(dark?0xff323050:0xffede8ff):(dark?0xff193954:0xffdcefff);
                link.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),shape(tint,18),null));
                link.setFocusable(true);
                link.setOnClickListener(v->{
                    if(support)openThread("support","","Поддержка",this::inbox);
                    else openTrainingSchedule(false,this::inbox);
                });
                LinearLayout.LayoutParams slot=stacked?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-1,1);
                if(support){
                    if(stacked)slot.topMargin=dp(8);
                    else slot.setMarginStart(dp(10));
                }
                actions.addView(link,slot);
            }
        }
        LinearLayout filters=row();
        int[] selectedFilter={inboxMode};
        if(!admin){
            scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{if(v==scroll)inboxOffset=y;});
            currentRoute=()->{
                int mode=inboxMode,y=scroll.getScrollY();
                String search=inboxQuery;
                return ()->{inboxMode=mode;inboxQuery=search;inboxOffset=y;inbox();};
            };
        }
        android.widget.FrameLayout bar=new android.widget.FrameLayout(this);
        View indicator=new View(this);
        if(!admin){
            View baseline=new View(this);
            baseline.setBackgroundColor(BORDER);
            bar.addView(baseline,new android.widget.FrameLayout.LayoutParams(-1,dp(1),Gravity.BOTTOM));
            indicator.setBackground(shape(accentText(),2));
            bar.addView(indicator,new android.widget.FrameLayout.LayoutParams(dp(42),dp(3),Gravity.BOTTOM|Gravity.LEFT));
            filters.setGravity(Gravity.CENTER);
            filters.setPaddingRelative(dp(4),0,dp(4),0);
            bar.addView(filters,new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
            add(body,bar,0);
        }
        LinearLayout listing = column();
        add(body, listing, 0);
        TextView noMatch=text("Ничего не найдено",15,MUTED,false);
        noMatch.setGravity(Gravity.CENTER);
        noMatch.setVisibility(View.GONE);
        add(body,noMatch,16);
        Runnable filter=()->{
            if(query==null) return;
            String search=input(query);
            inboxQuery=search;
            int mode=inboxMode=selectedFilter[0];
            for(int i=0;i<filters.getChildCount();i++){
                TextView chip=(TextView)filters.getChildAt(i);
                chip.setSelected(i==mode);
                chip.setTextColor(i==mode?accentText():MUTED);
            }
            int visible=0;
            for(int i=0;i<listing.getChildCount();i++) {
                View child=listing.getChildAt(i);
                if("group-heading".equals(child.getTag())){
                    child.setVisibility(search.isEmpty()&&mode==0?View.VISIBLE:View.GONE);
                    continue;
                }
                boolean show=(mode==0||(mode==1?child.isActivated():child.isSelected()))
                    &&(search.isEmpty() || matches(String.valueOf(child.getTag()),search));
                child.setVisibility(show?View.VISIBLE:View.GONE);
                if(show) visible++;
            }
            noMatch.setText(!search.isEmpty()?"Ничего не найдено":mode==0?"Здесь появятся ваши диалоги":mode==1?"Все сообщения прочитаны":"Нажмите на сердце рядом с тренером, чтобы добавить его в избранное");
            noMatch.setVisibility(visible==0?View.VISIBLE:View.GONE);
        };
        if(!admin){
            String[] labels=role==Role.ATHLETE?new String[]{"Все","Новые","Избранные"}:new String[]{"Все","Непрочитанные"};
            for(int i=0;i<labels.length;i++){
                int at=i;
                TextView chip=text(labels[i],15,INK,true);
                chip.setMaxLines(1);
                chip.setAutoSizeTextTypeUniformWithConfiguration(11,Math.round(15*getResources().getConfiguration().fontScale),1,android.util.TypedValue.COMPLEX_UNIT_DIP);
                chip.setPadding(0,0,0,dp(2));
                chip.setIncludeFontPadding(false);
                chip.setBackground(new RippleDrawable(ColorStateList.valueOf(pressColor()),null,shape(WHITE,12)));
                chip.setGravity(Gravity.CENTER);
                chip.setMinHeight(dp(48));
                chip.setFocusable(true);
                if(i==1)chip.setContentDescription("Непрочитанные диалоги");
                chip.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                    if(at!=selectedFilter[0])return;
                    indicator.animate().cancel();
                    indicator.setTranslationX((l+r-dp(42))/2f);
                });
                chip.setOnClickListener(v->{
                    if(selectedFilter[0]==at)return;
                    gentleFeedback(v);
                    selectedFilter[0]=at;
                    filter.run();
                    indicator.animate().cancel();
                    indicator.animate().translationX((v.getLeft()+v.getRight()-dp(42))/2f)
                        .setDuration(245).setInterpolator(MOTION).start();
                    View target=noMatch.getVisibility()==View.VISIBLE?noMatch:listing;
                    target.animate().cancel();
                    target.setTranslationY(dp(6));
                    target.setAlpha(.45f);
                    target.animate().alpha(1).translationY(0).setDuration(225).setInterpolator(MOTION).start();
                });
                // Balance the short first label against the wider final label.
                float weight=labels.length==3 ? (i==0?.86f:i==1?.96f:1.18f) : 1f;
                filters.addView(chip,new LinearLayout.LayoutParams(0,dp(48),weight));
            }
            filter.run();
            noMatch.setVisibility(View.GONE);
        }
        if(query!=null) query.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence t,int start,int count,int after){}
            public void onTextChanged(CharSequence t,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable t){filter.run();}
        });
        TextView loadError=text("",14,MUTED,false);
        Button retry=button("Повторить загрузку",false,()->{
            if (refreshVisible!=null) refreshVisible.run();
        });
        add(body,loadError,8);
        add(body,retry,6);
        loadError.setVisibility(View.GONE);
        retry.setVisibility(View.GONE);
        SvoyApi current = api;
        boolean[] busy = {false}, queued = {false};
        String[] snapshot = {null};
        refreshVisible = () -> {
            if (!admin) notificationPrompt.setVisibility(ChatNotificationJob.chatAlertsEnabled(this)
                ?View.GONE:View.VISIBLE);
            if (busy[0]) {
                queued[0] = true;
                return;
            }
            queued[0] = false;
            busy[0] = true;
            request(() -> {
                Object data = current.json(admin ? "/api/moderation" : "/api/chats", null);
                return admin ? list((JSONObject) data, "dialogs") : (JSONArray) data;
            }, dialogs -> {
                busy[0] = false;
                if (queued[0] && refreshVisible != null) refreshVisible.run();
                loadError.setVisibility(View.GONE);
                retry.setVisibility(View.GONE);
                String next = dialogs.toString();
                if (next.equals(snapshot[0])) return;
                int restoreY=snapshot[0]==null?inboxOffset:0;
                snapshot[0] = next;
                message("");
                renderChatDialogs(listing,dialogs,admin,filter);
                if(restoreY>0)listing.post(()->{if(listing.isAttachedToWindow())scroll.scrollTo(0,restoreY);});
            }, error -> {
                busy[0] = false;
                if (queued[0] && refreshVisible != null) refreshVisible.run();
                loadError.setText("Чаты: "+error);
                loadError.setVisibility(View.VISIBLE);
                retry.setVisibility(View.VISIBLE);
            });
        };
        refreshVisible.run();
    }

    private static final int PICK_CHAT_IMAGE=5791;
    private Result<Uri> pickedChatImage;
    private int pickedOnScreen;

    private static final int CHAT_LOCATION=5792, SAVE_CHAT_FILE=5793;
    private Runnable pendingChatPermission;
    private ChatFix chatFix;
    private byte[] savingDocument;
    private android.app.Dialog documentReader;
    private int saveOnScreen;

    private static final class DraftAttachment {
        final String key,label;
        final Object payload;
        final Bitmap thumbnail;

        DraftAttachment(String key,Object payload,String label,Bitmap thumbnail){
            this.key=key;this.payload=payload;this.label=label;this.thumbnail=thumbnail;
        }
    }

    private Button attachmentOption(String label,int image,Runnable action){
        Button option=button(label,false,action);
        option.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        option.setCompoundDrawablesRelative(icon(image,accentText()),null,null,null);
        option.setCompoundDrawablePadding(dp(12));
        return option;
    }

    private void attachmentMenu(boolean admin,boolean support,Runnable photo,Runnable document,Runnable location){
        android.app.Dialog dialog=new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        ScrollView viewport=pageScroll();
        LinearLayout panel=column();
        panel.setBackground(surface(WHITE,24));
        panel.setPadding(dp(18),dp(18),dp(18),dp(16));
        viewport.addView(panel);
        add(panel,text("Прикрепить",20,INK,true),0);
        add(panel,attachmentOption("Фото",R.drawable.ui_chat_image,()->{dialog.dismiss();photo.run();}),12);
        if(!admin){
            add(panel,attachmentOption("Файл · PDF или TXT",R.drawable.ui_clipboard_list,()->{dialog.dismiss();document.run();}),8);
            add(panel,text("До 5 МБ. TXT читается в чате. PDF до 12 страниц отправится как копия без ссылок и форм.",14,MUTED,false),6);
        }
        if(!admin&&!support){
            add(panel,attachmentOption("Моя геопозиция",R.drawable.ui_place_pin,()->{dialog.dismiss();location.run();}),14);
            add(panel,text("Одна точка с пешим маршрутом в 2ГИС. Ваши перемещения не передаются.",14,MUTED,false),6);
        }
        add(panel,button("Отмена",false,dialog::dismiss),12);
        dialog.setContentView(viewport);
        presentFilterSheet(dialog,viewport);
    }

    private void chooseChatMedia(boolean file,Result<Uri> receive){
        pickedOnScreen=screen;
        pickedChatImage=receive;
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        if(file)picker.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/pdf","text/plain"});
        else picker.setType("image/*");
        try{startActivityForResult(picker,PICK_CHAT_IMAGE);}
        catch(android.content.ActivityNotFoundException e){pickedChatImage=null;message("Не удалось открыть выбор файлов");}
    }

    private boolean chatLocationAllowed(){
        return checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)==android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void pickChatLocation(Result<DraftAttachment> receive){
        int origin=screen;
        Runnable start=()->{
            if(origin!=screen||isFinishing()||isDestroyed())return;
            if(!chatLocationAllowed()){message("Разрешите доступ к геопозиции, чтобы поделиться точкой.");return;}
            if(chatFix!=null)chatFix.stop();
            chatFix=new ChatFix(receive);
            chatFix.start();
        };
        if(chatLocationAllowed())start.run();
        else{
            pendingChatPermission=start;
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION,
                android.Manifest.permission.ACCESS_FINE_LOCATION},CHAT_LOCATION);
        }
    }

    private final class ChatFix implements android.location.LocationListener {
        final android.location.LocationManager manager=getSystemService(android.location.LocationManager.class);
        final int origin=screen;
        final Result<DraftAttachment> receive;
        final android.app.Dialog dialog=new android.app.Dialog(CoachActivity.this);
        final Runnable timeout=()->{
            if(chatFix!=this)return;
            stop();
            if(origin==screen)message("Нет точной позиции. Проверьте GPS и попробуйте ещё раз.");
        };
        ChatFix(Result<DraftAttachment> receive){this.receive=receive;}
        void start(){
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            LinearLayout panel=column();
            panel.setBackground(surface(WHITE,24));
            panel.setPadding(dp(18),dp(18),dp(18),dp(16));
            add(panel,text("Определяем геопозицию…",18,INK,true),0);
            add(panel,text("Перед отправкой вы сможете проверить точку.",15,MUTED,false),8);
            add(panel,button("Отмена",false,this::stop),12);
            dialog.setContentView(panel);
            dialog.setOnDismissListener(d->stop());
            presentFilterSheet(dialog,panel);
            boolean active=false;
            if(manager!=null)for(String provider:new String[]{"gps","network"}){
                try{
                    if(manager.isProviderEnabled(provider)){
                        manager.requestLocationUpdates(provider,0L,0f,this,Looper.getMainLooper());
                        active=true;
                    }
                }catch(SecurityException|IllegalArgumentException ignored){}
            }
            if(active)ui.postDelayed(timeout,20000);
            else{stop();message("Включите геолокацию на телефоне и попробуйте ещё раз.");}
        }
        void stop(){
            if(chatFix!=this)return;
            chatFix=null;
            ui.removeCallbacks(timeout);
            if(manager!=null)try{manager.removeUpdates(this);}catch(SecurityException ignored){}
            if(dialog.isShowing())dialog.dismiss();
        }
        @Override public void onLocationChanged(android.location.Location pos){
            if(chatFix!=this||origin!=screen||!dialog.isShowing())return;
            long age=android.os.SystemClock.elapsedRealtimeNanos()-pos.getElapsedRealtimeNanos();
            if(age<0||age>30000000000L||!pos.hasAccuracy()||!(pos.getAccuracy()>0&&pos.getAccuracy()<=2000))return;
            stop();
            JSONObject point=obj("lat",Math.round(pos.getLatitude()*1e6)/1e6,"lon",Math.round(pos.getLongitude()*1e6)/1e6,"accuracy",(int)Math.ceil(pos.getAccuracy()));
            receive.accept(new DraftAttachment("location",point,"Геопозиция",null));
        }
        @Override public void onProviderDisabled(String provider){}
        @Override public void onProviderEnabled(String provider){}
        @Override public void onStatusChanged(String provider,int status,Bundle extras){}
    }

    static String walkingURL(JSONObject point){
        return String.format(Locale.US,"https://2gis.ru/directions/tab/pedestrian/points/|%.6f,%.6f",point.optDouble("lon"),point.optDouble("lat"));
    }

    private void openChatMap(JSONObject point,boolean walk){
        double lat=point.optDouble("lat"),lon=point.optDouble("lon");
        if(!(Math.abs(lat)<=90&&Math.abs(lon)<=180)){message("Неверные координаты");return;}
        String address=walk?walkingURL(point):twoGisPoint(lat,lon);
        Intent route=new Intent(Intent.ACTION_VIEW,Uri.parse(address)).setPackage("ru.dublgis.dgismobile");
        try{startActivity(route);}
        catch(android.content.ActivityNotFoundException|SecurityException e){openExternalMap(address.replace("|","%7C"));}
    }

    private boolean externalDocument(Uri uri){
        String provider=uri.getAuthority();
        return "content".equals(uri.getScheme())&&provider!=null&&!provider.contains("@")&&!provider.startsWith(getPackageName()+".");
    }

    // Files are fetched through the authenticated chat endpoint. Only plain text
    // and bitmap pages leave the decoder. Never open a sender-supplied URL.
    private void openChatDocument(JSONObject file,View trigger){
        SvoyApi client=api;
        trigger.setEnabled(false);
        android.app.Dialog reader=new android.app.Dialog(this,dark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout panel=column();
        panel.setBackgroundColor(PAPER);
        LinearLayout header=row();
        header.setBackgroundColor(WHITE);
        header.setPadding(dp(6),dp(6),dp(8),dp(6));
        android.widget.ImageButton close=photoCloseButton("Закрыть документ");
        close.setOnClickListener(v->reader.dismiss());
        header.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        TextView title=text(value(file,"name"),16,INK,true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        title.setPadding(dp(6),0,dp(6),0);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        android.widget.ImageButton save=new android.widget.ImageButton(this);
        save.setImageDrawable(icon(R.drawable.ui_download,accentText()));
        save.setBackground(shape(PALE,16));
        save.setContentDescription("Сохранить файл");
        save.setTooltipText("Сохранить файл");
        save.setVisibility(View.INVISIBLE);
        header.addView(save,new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(panel,header,0);
        android.widget.FrameLayout viewport=new android.widget.FrameLayout(this);
        panel.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
        android.widget.ProgressBar spinner=new android.widget.ProgressBar(this);
        spinner.setContentDescription("Открываем файл");
        viewport.addView(spinner,new android.widget.FrameLayout.LayoutParams(dp(44),dp(44),Gravity.CENTER));
        reader.setContentView(panel);
        documentReader=reader;
        reader.setOnDismissListener(d->{
            trigger.setEnabled(true);
            if(documentReader==reader)documentReader=null;
        });
        reader.show();
        requestOn(photoWorkers,()->ChatDocument.preview(getApplicationContext(),client,file),document->{
            if(!reader.isShowing())return;
            viewport.removeAllViews();
            save.setOnClickListener(v->saveChatDocument(file,document.source));
            save.setVisibility(View.VISIBLE);
            final int count=document.count();
            int[] page={0},generation={0};
            LinearLayout actions=row();
            actions.setBackgroundColor(WHITE);
            actions.setPadding(dp(10),dp(8),dp(10),dp(8));
            Button prev=button("Назад",false,()->{}),next=button("Далее",true,()->{});
            TextView progress=text("",14,INK,true);
            progress.setGravity(Gravity.CENTER);
            progress.setPadding(dp(8),0,dp(8),0);
            actions.addView(prev,new LinearLayout.LayoutParams(0,-2,1));
            actions.addView(progress,new LinearLayout.LayoutParams(-2,-2));
            actions.addView(next,new LinearLayout.LayoutParams(0,-2,1));
            if(count>1)add(panel,actions,0);
            ZoomPicture picture=new ZoomPicture(this);
            ScrollView scroll=pageScroll();
            TextView plain=new TextView(this);
            if(document.pages==null){
                plain.setAutoLinkMask(0);plain.setLinksClickable(false);
                plain.setTextColor(INK);plain.setTextSize(17);
                plain.setLineSpacing(dp(3),1f);
                plain.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
                plain.setPadding(dp(18),dp(16),dp(18),dp(16));
                scroll.setBackgroundColor(WHITE);
                scroll.addView(plain);
                viewport.addView(scroll);
            }else{
                viewport.addView(picture);
                viewport.addView(spinner);
            }
            Runnable show=()->{
                int index=page[0];
                progress.setText((index+1)+" / "+count);
                prev.setEnabled(index>0);next.setEnabled(index+1<count);
                if(document.pages==null){
                    plain.setText(document.textPage(index),TextView.BufferType.NORMAL);
                    scroll.scrollTo(0,0);
                }else{
                    int ticket=++generation[0];
                    spinner.setVisibility(View.VISIBLE);
                    picture.setVisibility(View.INVISIBLE);
                    requestOn(photoWorkers,()->document.bitmap(index),bitmap->{
                        if(!reader.isShowing()||ticket!=generation[0]){bitmap.recycle();return;}
                        spinner.setVisibility(View.GONE);
                        picture.setVisibility(View.VISIBLE);
                        picture.setContentDescription("Страница "+(index+1)+" из "+count);
                        picture.display(bitmap);
                    },error->{
                        if(reader.isShowing()&&ticket==generation[0]){reader.dismiss();message("Не удалось открыть страницу PDF.");}
                    });
                }
            };
            prev.setOnClickListener(v->{if(page[0]>0){page[0]--;show.run();}});
            next.setOnClickListener(v->{if(page[0]+1<count){page[0]++;show.run();}});
            show.run();
        },error->{
            if(!reader.isShowing())return;
            viewport.removeAllViews();
            LinearLayout retry=column();
            retry.setPadding(dp(20),dp(12),dp(20),dp(12));
            TextView explanation=text("Не удалось открыть файл. Проверьте подключение или попросите отправить файл заново.",16,INK,false);
            explanation.setGravity(Gravity.CENTER);
            add(retry,explanation,0);
            add(retry,button("Повторить",true,()->{reader.dismiss();openChatDocument(file,trigger);}),14);
            viewport.addView(retry,new android.widget.FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
        });
    }

    private void saveChatDocument(JSONObject file,byte[] source){
        String name=value(file,"name");
        if(!value(file,"id").matches("[a-f0-9-]{36}")||!(ChatDocument.pdf(file)||name.toLowerCase(Locale.ROOT).endsWith(".txt")))return;
        savingDocument=source;
        saveOnScreen=screen;
        Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(ChatDocument.pdf(file)?"application/pdf":"text/plain").putExtra(Intent.EXTRA_TITLE,name);
        try{startActivityForResult(picker,SAVE_CHAT_FILE);}
        catch(android.content.ActivityNotFoundException e){savingDocument=null;message("Нет приложения для сохранения документов");}
    }

    private void writeChatDocument(byte[] data,Uri uri){
        if(!externalDocument(uri)){message("Выберите другую папку.");return;}
        message("Сохраняем документ…");
        request(()->{
            try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new java.io.IOException();
                out.write(data);
            }
            return true;
        },done->{message("");android.widget.Toast.makeText(this,"Файл сохранён",android.widget.Toast.LENGTH_SHORT).show();},
        err->message("Не удалось сохранить файл. Проверьте подключение и доступ к папке."));
    }

    private android.widget.ImageButton photoCloseButton(String label){
        android.widget.ImageButton key=new android.widget.ImageButton(this);
        key.setContentDescription(label);
        key.setTooltipText(label);
        key.setImageResource(R.drawable.ui_dismiss_photo);
        key.setScaleType(ImageView.ScaleType.CENTER);
        GradientDrawable disk=shape(0xe41b2a40,16);
        disk.setStroke(dp(2),Color.WHITE);
        key.setBackground(new android.graphics.drawable.InsetDrawable(disk,dp(9)));
        pressMotion(key,.91f);
        return key;
    }

    private void showChatPicture(Bitmap image){
        android.app.Dialog viewer=new android.app.Dialog(this,android.R.style.Theme_Material_NoActionBar);
        android.widget.FrameLayout box=new android.widget.FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);
        ZoomPicture picture=new ZoomPicture(this);
        picture.display(image);
        picture.setContentDescription("Фотография");
        box.addView(picture,new android.widget.FrameLayout.LayoutParams(-1,-1));
        android.widget.ImageButton close=photoCloseButton("Закрыть фотографию");
        close.setOnClickListener(v->viewer.dismiss());
        box.addView(close,new android.widget.FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.END));
        viewer.setContentView(box);
        viewer.show();
    }

    private void photoBubble(LinearLayout bubble,String key){
        String path="/api/chat/attachment?id="+Uri.encode(key);
        SvoyApi client=api;
        ImageView thumbnail=new ImageView(this){
            boolean started;
            @Override protected void onDraw(android.graphics.Canvas canvas){
                super.onDraw(canvas);
                if(started||!isShown())return;
                started=true;
                requestOn(photoWorkers,()->{
                    byte[] bytes=client.image(path);
                    BitmapFactory.Options opts=new BitmapFactory.Options();
                    opts.inJustDecodeBounds=true;
                    BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
                    opts.inSampleSize=1;opts.inJustDecodeBounds=false;
                    while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>480)opts.inSampleSize*=2;
                    return BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
                },image->{if(isAttachedToWindow()&&image!=null){setScaleType(ImageView.ScaleType.CENTER_CROP);setImageBitmap(image);}},err->setContentDescription("Нажмите, чтобы повторить загрузку"));
            }
        };
        thumbnail.setBackground(shape(PALE,12));
        thumbnail.setClipToOutline(true);
        thumbnail.setImageDrawable(icon(R.drawable.ui_chat_image,accentText()));
        thumbnail.setScaleType(ImageView.ScaleType.CENTER);
        thumbnail.setContentDescription("Открыть фотографию");
        thumbnail.setOnClickListener(v->{
            v.setEnabled(false);
            requestOn(photoWorkers,()->{
                byte[] bytes=client.image(path);
                return BitmapFactory.decodeByteArray(bytes,0,bytes.length);
            },image->{v.setEnabled(true);if(image!=null)showChatPicture(image);else message("Не удалось открыть фото");},
            error->{v.setEnabled(true);message(error);});
        });
        bubble.addView(thumbnail,new LinearLayout.LayoutParams(dp(215),dp(156)));
    }

    private void openThread(String peer, String athlete, String title, Runnable previous) {
        page(title, previous);
        removeNotice(messageNotice);messageNotice=null;
        openPeer=peer;
        if(winterTheme){
            snowLayer.setVisibility(View.GONE);
        }
        boolean admin = role == Role.ADMIN;
        boolean support = peer.equals("support");
        String query = "?peer=" + Uri.encode(peer) + (admin ? "&athlete=" + Uri.encode(athlete) : "");
        String readPath = admin ? "/api/moderation/conversation" + query : support ? "/api/support" : "/api/chat" + query;
        String sendPath = admin ? "/api/moderation/chat/send" : support ? "/api/support" : "/api/chat/send";
        SvoyApi current = api;
        String own = value(state.optJSONObject("user"), "id");
        JSONObject[] contact = {null};
        if (!admin) {
            LinearLayout header=(LinearLayout)root.getChildAt(0);
            while(header.getChildCount()>1)header.removeViewAt(header.getChildCount()-1);
            LinearLayout person=contactRow(title,"",support?"":"/api/chat/photo?peer="+Uri.encode(peer),support);
            header.addView(person,new LinearLayout.LayoutParams(0,-2,1));
            if (!support) person.setOnClickListener(view->{
                if (contact[0]!=null) contactDialog(peer,contact[0]);
                else android.widget.Toast.makeText(this,"Профиль загружается…",android.widget.Toast.LENGTH_SHORT).show();
            });
        }
        Button[] bookingAction={null};
        if(role==Role.ATHLETE&&!support){
            JSONArray options=list(state,"coaches");
            for(int j=0;j<options.length();j++){
                JSONObject profile=options.optJSONObject(j);
                if(peer.equals(value(profile,"id"))){
                    bookingAction[0]=button("Запись",false,()->selectTime(profile,previous));
                    bookingAction[0].setTooltipText("Записаться на тренировку");
                    bookingAction[0].setContentDescription("Записаться на тренировку");
                    bookingAction[0].setCompoundDrawablesRelative(icon(R.drawable.ui_calendar_days,accentText()),null,null,null);
                    bookingAction[0].setGravity(Gravity.CENTER);
                    bookingAction[0].setPadding(dp(6),0,dp(6),0);
                    bookingAction[0].setEnabled(false);
                    ((LinearLayout)root.getChildAt(0)).addView(bookingAction[0],new LinearLayout.LayoutParams(-2,dp(48)));
                    break;
                }
            }
        }
        String[] lastBubble={null};
        LinearLayout conversation = column();
        add(body, conversation, 0);
        add(conversation, text("Загружаем сообщения…", 15, MUTED, false), 0);

        LinearLayout inputBox=column();
        inputBox.setBackground(surface(WHITE,26));
        inputBox.setElevation(dp(3));
        inputBox.setPadding(dp(5),dp(5),dp(5),dp(5));
        footer.setBackgroundColor(Color.TRANSPARENT);
        status.setBackground(surface(WHITE,14));
        status.setPadding(dp(12),dp(6),dp(12),dp(6));
        LinearLayout composer = row();
        composer.setGravity(Gravity.BOTTOM);
        EditText draft = new EditText(this);
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        draft.setTextSize(16);
        draft.setMinLines(1);
        draft.setMaxLines(4);
        draft.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
        draft.setPadding(dp(10),dp(10),dp(6),dp(10));
        draft.setMinHeight(dp(48));
        draft.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        draft.setBackground(null);
        String prompt=support?"Ваш вопрос…":"Сообщение…";
        draft.setHint(prompt);
        draft.setTextColor(INK);
        draft.setHintTextColor(MUTED);
        draft.setHorizontallyScrolling(false);
        DraftAttachment[] attachment={null},lastAttempt={null};
        boolean[] preparing={false};
        android.widget.FrameLayout preview=new android.widget.FrameLayout(this);
        preview.setVisibility(View.GONE);
        ImageView thumb=new ImageView(this);
        thumb.setContentDescription("Посмотреть прикреплённое фото");
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackground(shape(PALE,16));
        thumb.setClipToOutline(true);
        thumb.setOnClickListener(v->{if(attachment[0]!=null)showChatPicture(attachment[0].thumbnail);});
        int side=dp(getResources().getConfiguration().screenHeightDp<480?64:100);
        android.widget.FrameLayout.LayoutParams photoSize=new android.widget.FrameLayout.LayoutParams(side,side,Gravity.BOTTOM|Gravity.START);
        photoSize.setMarginStart(dp(6));
        preview.addView(thumb,photoSize);
        android.widget.ImageButton remove=photoCloseButton("Удалить прикреплённое фото");
        preview.addView(remove,new android.widget.FrameLayout.LayoutParams(dp(48),dp(48),Gravity.TOP|Gravity.END));
        inputBox.addView(preview,new LinearLayout.LayoutParams(side+dp(26),side+dp(18)));
        LinearLayout details=row();
        details.setGravity(Gravity.CENTER_VERTICAL);
        details.setVisibility(View.GONE);
        details.setBackground(shape(PALE,18));
        details.setPadding(dp(12),dp(6),0,dp(6));
        TextView summary=text("",15,INK,true);
        summary.setCompoundDrawablePadding(dp(10));
        details.addView(summary,new LinearLayout.LayoutParams(0,-2,1));
        android.widget.ImageButton clear=photoCloseButton("Удалить вложение");
        details.addView(clear,new LinearLayout.LayoutParams(dp(48),dp(48)));
        add(inputBox,details,0);
        android.widget.ImageButton attach=new android.widget.ImageButton(this);
        attach.setContentDescription("Прикрепить");
        attach.setTooltipText("Прикрепить");
        attach.setImageDrawable(icon(R.drawable.ui_paperclip,accentText()));
        attach.setScaleType(ImageView.ScaleType.CENTER);
        attach.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000),shape(PALE,24),null));
        pressMotion(attach,.92f);
        attach.setEnabled(false);
        composer.addView(attach,new LinearLayout.LayoutParams(dp(48),dp(48)));
        composer.addView(draft, new LinearLayout.LayoutParams(0, -2, 1));
        boolean[] sending = {false}, allowed = {false}, jumpToEnd = {false};
        String[] sentText = {null}, clientId = {null};
        android.widget.ImageButton[] send = new android.widget.ImageButton[1];
        Runnable updateSend=()->{
            boolean ready=allowed[0]&&!sending[0]&&!preparing[0];
            attach.setEnabled(ready);
            attach.setAlpha(ready?1f:.46f);
            draft.setHint(!allowed[0]?"Отправка недоступна":attachment[0]!=null?"Подпись…":prompt);
            remove.setEnabled(ready);clear.setEnabled(ready);
            boolean enabled=ready&&(!input(draft).isEmpty()||attachment[0]!=null);
            if(enabled && !send[0].isEnabled() && send[0].isLaidOut())UiMotion.accent(send[0],0);
            send[0].setEnabled(enabled);
        };
        if(!admin && !own.isEmpty()){
            draft.setText(chatDrafts.get(peer));
            draft.setSelection(draft.length());
        }
        draft.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){
                updateSend.run();
                if(admin || own.isEmpty())return;
                if(input(draft).isEmpty())chatDrafts.remove(peer);
                else chatDrafts.put(peer,s.toString());
            }
        });
        Runnable clearAttachment=()->{
            attachment[0]=null;
            thumb.setImageDrawable(null);preview.setVisibility(View.GONE);
            details.setVisibility(View.GONE);summary.setText("");summary.setOnClickListener(null);
        };
        View.OnClickListener discard=v->{
            clearAttachment.run();lastAttempt[0]=null;updateSend.run();
            message("");draft.requestFocus();
        };
        remove.setOnClickListener(discard);clear.setOnClickListener(discard);
        Result<DraftAttachment> stage=item->{
            preparing[0]=false;clearAttachment.run();
            attachment[0]=item;
            if(item.thumbnail!=null){
                thumb.setImageBitmap(item.thumbnail);
                preview.setVisibility(View.VISIBLE);
                UiMotion.enter(preview,0,dp(6),180);
            }else{
                boolean geo=item.key.equals("location");
                summary.setCompoundDrawablesRelative(icon(geo?R.drawable.ui_place_pin:R.drawable.ui_clipboard_list,accentText()),null,null,null);
                if(geo){
                    JSONObject point=(JSONObject)item.payload;
                    summary.setText("Моя точка · ±"+point.optInt("accuracy")+" м\nПроверить в 2ГИС");
                    summary.setOnClickListener(v->openChatMap(point,false));
                }else summary.setText(item.label);
                details.setVisibility(View.VISIBLE);
                UiMotion.enter(details,0,dp(6),180);
            }
            message("");updateSend.run();
        };
        Result<Boolean> choose=file->chooseChatMedia(file,uri->{
            if(!externalDocument(uri)){message("Выберите другой источник файла.");return;}
            preparing[0]=true;updateSend.run();message(file?"Готовим файл…":"Готовим фото…");
            requestOn(photoWorkers,()->{
                if(file){
                    JSONObject document=ChatDocument.read(this,uri);
                    return new DraftAttachment("document",document,value(document,"name"),null);
                }
                ChatPhoto photo=ChatPhoto.read(getContentResolver(),uri);
                return new DraftAttachment("imageWebp",photo.encoded,"Фотография",photo.thumbnail);
            },stage,err->{preparing[0]=false;updateSend.run();message(file?err:"Выберите фото до 5 МБ.");});
        });
        attach.setOnClickListener(v->attachmentMenu(admin,support,()->choose.accept(false),()->choose.accept(true),()->pickChatLocation(stage)));
        Runnable sendMessage = () -> {
            String content = input(draft);
            if (sending[0] || preparing[0] || !allowed[0] || (content.isEmpty()&&attachment[0]==null)) return;
            if (!content.equals(sentText[0])||lastAttempt[0]!=attachment[0]) {
                lastAttempt[0]=attachment[0];
                sentText[0] = content;
                clientId[0] = UUID.randomUUID().toString();
            }
            sending[0] = true;
            updateSend.run();
            message("Отправляем…");
            JSONObject payload = obj("peer", peer, "athlete", athlete, "text", content.isEmpty()?attachment[0].label:content, "id", clientId[0]);
            if(attachment[0]!=null)try{payload.put(attachment[0].key,attachment[0].payload);}catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
            String submitted=chatDrafts.get(peer);
            request(() -> {
                Object response=current.json(sendPath,payload);
                if(!admin && submitted!=null)ui.post(()->{
                    if(chatDrafts.get(peer)==submitted)chatDrafts.remove(peer);
                });
                return response;
            }, result -> {
                sending[0] = false;
                lastAttempt[0]=null;clearAttachment.run();
                updateSend.run();
                message("");
                gentleFeedback(send[0]);
                if (input(draft).equals(content)) draft.setText("");
                sentText[0] = null;
                clientId[0] = null;
                jumpToEnd[0] = true;
                if (refreshVisible != null) refreshVisible.run();
            }, error -> {
                sending[0] = false;
                updateSend.run();
                message(error);
            });
        };
        send[0] = new android.widget.ImageButton(this);
        pressMotion(send[0],.92f);
        send[0].setImageDrawable(icon(R.drawable.ui_send,dark?PAPER:Color.WHITE));
        send[0].setScaleType(ImageView.ScaleType.CENTER);
        send[0].setPadding(0,0,0,0);
        send[0].setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff),shape(accentText(),24),null));
        send[0].setBackgroundTintList(new ColorStateList(
            new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},
            new int[]{dark?0xff79899a:0xffa4b4c6,accentText()}));
        send[0].setOnClickListener(view->sendMessage.run());
        send[0].setContentDescription("Отправить сообщение");
        send[0].setEnabled(false);
        LinearLayout.LayoutParams sendSize = new LinearLayout.LayoutParams(dp(48), dp(48));
        if(support){
            send[0].setContentDescription("Отправить вопрос в поддержку");
        }
        sendSize.leftMargin = dp(8);
        sendSize.gravity=Gravity.BOTTOM;
        composer.addView(send[0], sendSize);
        add(inputBox,composer,0);
        add(footer,inputBox,4);
        draft.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION);

        android.app.Dialog[] trainingQr = {null};
        String[] trainingQrId = {""};
        String[] snapshot = {null}, read = {""}, noticed = {""}, latestIncoming={""};
        Runnable[] qrRefresh={null};
        String[] unreadBoundary={""};
        boolean[] busy = {false}, queued = {false};
        refreshVisible = () -> {
            if (busy[0]) {
                queued[0] = true;
                return;
            }
            queued[0] = false;
            busy[0] = true;
            request(() -> (JSONObject) current.json(readPath, null), dialog -> {
                busy[0] = false;
                if (queued[0] && refreshVisible != null) refreshVisible.run();
                contact[0] = dialog;
                allowed[0] = admin ? dialog.optBoolean("canReply") : dialog.optBoolean("canSend", true);
                updateSend.run();
                if(bookingAction[0]!=null)bookingAction[0].setEnabled(allowed[0]);
                draft.setEnabled(allowed[0]);
                JSONArray messages = list(dialog, "messages");
                JSONArray visits=list(dialog,admin?"trainingVisits":"visits");
                if(qrRefresh[0]!=null)conversation.removeCallbacks(qrRefresh[0]);
                long nextQr=Long.MAX_VALUE;
                for(int i=0;i<visits.length();i++){
                    JSONObject visit=visits.optJSONObject(i);
                    if(visit==null || !visitQrPending(visit))continue;
                    long at=visitQrAvailableAt(visit);
                    if(at>System.currentTimeMillis())nextQr=Math.min(nextQr,at);
                }
                if(nextQr!=Long.MAX_VALUE){
                    int activeScreen=screen;
                    qrRefresh[0]=()->{
                        if(screen==activeScreen && conversation.isAttachedToWindow() && foreground && entryVerified && refreshVisible!=null && internetAvailable())refreshVisible.run();
                    };
                    conversation.postDelayed(qrRefresh[0],Math.min(24*60*60*1000L,Math.max(1000L,nextQr-System.currentTimeMillis()+500)));
                }
                if(trainingQr[0]!=null && trainingQr[0].isShowing()){
                    boolean stillAvailable=false;
                    for(int i=0;i<visits.length();i++){
                        JSONObject visit=visits.optJSONObject(i);
                        if(visit!=null && trainingQrId[0].equals(value(visit,"id")) && visitHasQr(visit)){
                            stillAvailable=true;
                            break;
                        }
                    }
                    if(!stillAvailable)trainingQr[0].dismiss();
                }
                String next = messages.toString()+visits.toString();
                String incoming="";
                if (!admin) {
                    for (int i=messages.length()-1;i>=0;i--) {
                        JSONObject item=messages.optJSONObject(i);
                        if (item==null||own.equals(value(item,"sender"))) continue;
                        incoming=value(item,"id");
                        if (incoming.isEmpty()) incoming=value(item,"time")+"|"+value(item,"text");
                        break;
                    }
                    if (snapshot[0]!=null&&!incoming.isEmpty()&&!incoming.equals(latestIncoming[0])
                        &&foreground&&preference("chatSound",true)) playMessageSound();
                    latestIncoming[0]=incoming;
                }
                boolean atEnd = jumpToEnd[0] || snapshot[0] == null
                    || body.getHeight() - scroll.getHeight() - scroll.getScrollY() <= dp(72);
                jumpToEnd[0] = false;
                if (!next.equals(snapshot[0])) {
                    snapshot[0] = next;
                    conversation.removeAllViews();
                    if (messages.length()==0 && visits.length()==0 && allowed[0]){
                        LinearLayout intro=column();
                        intro.setBackground(surface(WHITE,20));
                        intro.setPadding(dp(18),dp(16),dp(18),dp(16));
                        add(intro,text(support?"Чем помочь?":"Начните разговор",18,INK,true),0);
                        String help=support?"Опишите, что произошло. Можно приложить скриншот до 5 МБ.":
                            role==Role.ATHLETE?"Расскажите тренеру о своей цели и спросите, когда можно прийти на занятие.":
                            "Уточните цель тренировки и предложите удобное время.";
                        add(intro,text(help,15,MUTED,false),5);
                        add(conversation,intro,10);
                    }
                    String day = "";
                    for (int i = Math.max(0, messages.length() - 150); i < messages.length(); i++) {
                        JSONObject item = messages.optJSONObject(i);
                        if (item == null) continue;
                        String group = date(item.optLong("time"), "d MMMM");
                        if (!group.isEmpty() && !group.equals(day)) {
                            day = group;
                            TextView date = text(day, 13, MUTED, true);
                            date.setGravity(Gravity.CENTER);
                            date.setBackground(shape(WHITE,16));
                            date.setPadding(dp(14),dp(6),dp(14),dp(6));
                            LinearLayout.LayoutParams pill=new LinearLayout.LayoutParams(-2,-2);
                            pill.gravity=Gravity.CENTER_HORIZONTAL;
                            pill.topMargin=dp(12);
                            conversation.addView(date,pill);
                        }
                        boolean outgoing = admin ? item.optBoolean("admin") || "admin".equals(value(item, "sender"))
                            : own.equals(value(item, "sender"));
                        String messageId=value(item,"id");
                        if (!admin && !support && !outgoing && !messageId.isEmpty() && unreadBoundary[0].isEmpty()
                            && item.optLong("readAt",0)==0) unreadBoundary[0]=messageId;
                        if (!messageId.isEmpty() && messageId.equals(unreadBoundary[0])) {
                            TextView marker=text("Новые сообщения",13,MUTED,true);
                            marker.setGravity(Gravity.CENTER);
                            marker.setPadding(0,dp(6),0,dp(6));
                            add(conversation,marker,8);
                        }
                        JSONObject peerContact=dialog.optJSONObject("peer");
                        boolean canShowPhoto=peerContact!=null&&peerContact.optBoolean("hasPhoto");
                        bubble(conversation,item,outgoing,admin,title,canShowPhoto?"/api/chat/photo?peer="+Uri.encode(peer):"",support,peer,
                            ()->openThread(peer,athlete,title,previous));
                        if(i==messages.length()-1){
                            String key=messageId.isEmpty()?value(item,"time")+"|"+value(item,"text"):messageId;
                            if(lastBubble[0]!=null && !key.equals(lastBubble[0]) && atEnd && conversation.getChildCount()>0)
                                UiMotion.enter(conversation.getChildAt(conversation.getChildCount()-1),outgoing?dp(7):-dp(7),dp(8),245);
                            lastBubble[0]=key;
                        }
                    }
                    for(int j=0;j<visits.length();j++){
                        JSONObject visit=visits.optJSONObject(j);
                        if(visit==null)continue;
                        LinearLayout tile=card(conversation);
                        if(support)add(tile,text("Тренировка с тренером",17,INK,true),0);
                        String coachName=value(visit,"coachName");
                        if(coachName.isEmpty()&&!support&&!admin)
                            coachName=role==Role.ATHLETE?title:value(state.optJSONObject("ownCoach"),"name");
                        if(!coachName.isEmpty())add(tile,text(coachName,16,INK,true),support?4:0);
                        add(tile,text(trainingDate(value(visit,"time")),14,MUTED,false),support?4:0);
                        if(support){
                            String phone=value(visit,"coachPhone");
                            if(phone.isEmpty())add(tile,text("Номер тренера пока недоступен",14,MUTED,false),6);
                            else add(tile,button(phone,false,()->{
                                try{startActivity(new Intent(Intent.ACTION_DIAL,Uri.fromParts("tel",phone,null)));}
                                catch(android.content.ActivityNotFoundException e){message("На устройстве нет приложения для звонков.");}
                            }),6);
                            if(visit.optBoolean("checked")){
                                add(tile,text(visit.optBoolean("finished")?"QR-код отсканирован":"QR-код отсканирован. Приятной тренировки!",14,MUTED,false),8);
                            }else if(visitQrPending(visit))add(tile,text("QR-код появится за 5 минут до тренировки",14,MUTED,false),6);
                            else if(!visit.has("qr"))add(tile,text("Время тренировки прошло",14,MUTED,false),6);
                        }
                        if(!support&&!admin&&role==Role.ATHLETE&&!visit.optBoolean("finished"))
                            add(tile,button("Контакт тренера",false,()->openBookingContact(value(visit,"id"),peer,value(catalogCoach(peer),"name"),"",currentDestination(this::inbox))),8);
                        if(admin&&visit.optBoolean("checked")) add(tile,text("QR-код отсканирован",14,MUTED,false),8);
                        if(!admin&&visit.optBoolean("checked")) lessonControls(tile,value(visit,"id"),visit,coachName,()->{if(refreshVisible!=null)refreshVisible.run();});
                        if(role==Role.ATHLETE&&visit.optBoolean("finished")&&visit.has("group")){
                            JSONObject coach=catalogCoach(peer);
                            if(coach!=null)add(tile,button("Записаться снова",false,()->{
                                if(visit.optBoolean("group")&&!coach.optBoolean("groupTraining")){
                                    message("Тренер больше не предлагает групповые занятия.");
                                    return;
                                }
                                selectTime(coach,visit.optBoolean("group"),visit.optInt("durationMinutes",120),previous);
                            }),8);
                        }
                        if(!support&&visitQrPending(visit))add(tile,text("QR-код появится за 5 минут до тренировки",14,MUTED,false),6);
                        if((admin||role==Role.ATHLETE)&&visitHasQr(visit)){
                            ImageView image=new ImageView(this);
                            Bitmap qr=decodeTrainingQr(value(visit,"qr"));
                            image.setImageBitmap(qr);
                            image.setOnClickListener(v->{
                                trainingQrId[0]=value(visit,"id");
                                trainingQr[0]=showTrainingQr(qr);
                            });
                            image.setContentDescription("QR-код посещения");
                            tile.addView(image,new LinearLayout.LayoutParams(-1,dp(210)));
                            add(tile,text(admin?"Открыть QR-код тренировки":"Покажите код тренеру",14,MUTED,false),6);
                        }else if(role==Role.COACH&&!visit.optBoolean("checked")&&!visitQrPending(visit)) add(tile,button("Сканировать QR-код",true,()->{
                            scanVisit(value(visit,"id"));
                        }),8);
                    }
                }
                if (!atEnd) return;
                scroll.post(() -> scroll.scrollTo(0, body.getHeight()));
                if (support) {
                    JSONArray unread = list(dialog, "unreadNoticeIds");
                    String ids = unread.toString();
                    if (unread.length() > 0 && !ids.equals(noticed[0])) {
                        noticed[0] = ids;
                        request(() -> current.json("/api/notifications/read", obj("ids", unread)),
                            ignored -> {}, error -> noticed[0] = "");
                    }
                } else if (!admin) {
                    for (int i = messages.length() - 1; i >= 0; i--) {
                        JSONObject item = messages.optJSONObject(i);
                        if (item == null || own.equals(value(item, "sender")) || !value(item, "readAt").isEmpty()) continue;
                        String id = value(item, "id");
                        if (!id.isEmpty() && !id.equals(read[0])) {
                            read[0] = id;
                            request(() -> current.json("/api/chat/read", obj("peer", peer, "through", id)),
                                ignored -> refreshUnread(), error -> read[0] = "");
                        }
                        break;
                    }
                }
            }, error -> {
                busy[0] = false;
                if (queued[0] && refreshVisible != null) refreshVisible.run();
                if (!sending[0]) message(error);
            });
        };
        refreshVisible.run();
    }

    private void contactDialog(String peer, JSONObject chat) {
        JSONObject user=chat.optJSONObject("peer");
        if(user==null)return;
        String full=value(user,"fullName");
        String name=full.isEmpty()?value(user,"name"):full;
        android.app.Dialog dialog=new android.app.Dialog(this,dark
            ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout layout=column();
        decorateScene(layout);
        layout.setPadding(dp(14),dp(10),dp(14),dp(12));
        LinearLayout header=row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button("‹  В чат",false,dialog::dismiss),new LinearLayout.LayoutParams(-2,-2));
        TextView title=text("Профиль",18,INK,true);
        title.setGravity(Gravity.END);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        add(layout,header,0);
        ScrollView scrollProfile=new ScrollView(this);
        LinearLayout content=column();
        content.setPadding(0,dp(8),0,dp(14));
        scrollProfile.addView(content);
        layout.addView(scrollProfile,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout info=card(content);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        String photo=user.optBoolean("hasPhoto")?"/api/chat/photo?peer="+Uri.encode(peer):"";
        View portrait=avatar(name,photo,false,112);
        portrait.setContentDescription(photo.isEmpty()?"Инициалы":"Фото собеседника");
        info.addView(portrait,new LinearLayout.LayoutParams(dp(112),portraitHeight(112)));
        TextView heading=text(name,22,INK,true);
        heading.setGravity(Gravity.CENTER);add(info,heading,12);
        String number=value(user,"profileNumber");
        TextView subtitle=text((role==Role.ATHLETE?"Тренер":"Спортсмен")+(number.isEmpty()?"":"  ·  ID "+number),15,accentText(),true);
        subtitle.setGravity(Gravity.CENTER);add(info,subtitle,5);
        try{
            TextView since=text("На платформе с "+date(Instant.parse(value(user,"createdAt")).toEpochMilli(),"d MMMM yyyy"),14,MUTED,false);
            since.setGravity(Gravity.CENTER);
            add(info,since,6);
        }catch(java.time.format.DateTimeParseException ignored){}
        if(role==Role.ATHLETE){
            JSONArray coaches=list(state,"coaches");
            for(int i=0;i<coaches.length();i++){
                JSONObject coach=coaches.optJSONObject(i);
                if(coach==null||!peer.equals(value(coach,"id")))continue;
                LinearLayout details=card(content);
                sectionHeading(details,"Анкета тренера",R.drawable.ui_profile);
                resumeDetails(details,coach);
                break;
            }
        }
        if(role==Role.COACH){
            LinearLayout details=card(content);
            sectionHeading(details,"Совместные тренировки",R.drawable.ui_calendar_days);
            JSONArray bookings=list(state,"bookings");
            int pending=0,attended=0;
            long next=Long.MAX_VALUE;
            String upcoming="";
            for(int i=0;i<bookings.length();i++){
                JSONObject b=bookings.optJSONObject(i);
                if(b==null||!peer.equals(value(b,"athleteId"))||!value(b,"coachId").equals(value(state.optJSONObject("user"),"id")))continue;
                if("pending".equals(value(b,"status")))pending++;
                if(!"confirmed".equals(value(b,"status")))continue;
                if(b.optLong("checkedAt")>0){attended++;continue;}
                try{
                    long start=Instant.parse(value(b,"time")).toEpochMilli();
                    if(start>System.currentTimeMillis()&&start<next){next=start;upcoming=trainingDate(value(b,"time"));}
                }catch(java.time.format.DateTimeParseException ignored){}
            }
            detail(details,"Цель тренировок",value(user,"goal"));
            detail(details,"Уровень подготовки",value(user,"preparation"));
            detail(details,"Ближайшая",upcoming.isEmpty()?"Нет запланированных занятий":upcoming);
            detail(details,"На согласовании",String.valueOf(pending));
            detail(details,"Посещения по QR-коду",String.valueOf(attended));
        }
        boolean blocked=chat.optBoolean("blockedByYou");
        TextView error=text("",14,ERROR,false);
        error.setVisibility(View.GONE);add(layout,error,4);
        Button block=button(blocked?"Разблокировать":"Заблокировать",false,()->{});
        if(!blocked)block.setTextColor(unreadColor());
        block.setOnClickListener(v->themedDialog().setTitle(blocked?"Разблокировать пользователя?":"Заблокировать пользователя?")
            .setMessage(name).setNegativeButton("Отмена",null)
            .setPositiveButton(block.getText(),(d,w)->{
                block.setEnabled(false);
                SvoyApi client=api;
                request(()->client.json("/api/chat/block",obj("peer",peer,"blocked",!blocked)),result->{
                    dialog.dismiss();
                    if(refreshVisible!=null)refreshVisible.run();
                },why->{block.setEnabled(true);error.setText(why);error.setVisibility(View.VISIBLE);});
            }).show());
        add(layout,block,8);
        if(chat.optBoolean("canReport")){
            Button report=button("Пожаловаться",false,()->reportContact(peer,name,dialog));
            report.setTextColor(unreadColor());
            add(layout,report,8);
        }
        dialog.setContentView(layout);
        dialog.getWindow().setWindowAnimations(R.style.SvoyPanelMotion);
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
    }

    private void reportContact(String peer,String name,android.app.Dialog profile){
        LinearLayout form=column();
        form.setPadding(dp(20),dp(14),dp(20),dp(18));
        form.setBackgroundColor(PAPER);
        add(form,text(name,16,INK,true),0);
        EditText reason=field(form,"Причина жалобы","",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        reason.setMinLines(3);
        reason.setMaxLines(6);
        reason.setGravity(Gravity.TOP|Gravity.START);
        reason.setHint("Опишите, что произошло");
        reason.setHintTextColor(MUTED);
        reason.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1400)});
        add(form,text("Жалобу получит поддержка. Собеседник её не увидит.",14,MUTED,false),8);
        ScrollView viewport=new ScrollView(this);
        viewport.addView(form);
        AlertDialog report=themedDialog().setTitle("Жалоба").setView(viewport)
            .setNegativeButton("Отмена",null).create();
        Button send=button("Отправить жалобу",true,()->{});
        add(form,send,12);
        send.setOnClickListener(v->{
            String reasonText=input(reason).trim();
            if(reasonText.isEmpty()){reason.setError("Укажите причину жалобы");reason.requestFocus();return;}
            send.setEnabled(false);
            SvoyApi client=api;
            request(()->client.json("/api/support",obj("subjectId",peer,"text","Жалоба: "+reasonText)),result->{
                report.dismiss();profile.dismiss();
                android.widget.Toast.makeText(this,"Жалоба отправлена в поддержку",android.widget.Toast.LENGTH_LONG).show();
            },why->{send.setEnabled(true);reason.setError(why);});
        });
        report.show();
        report.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private TextView messageTime(JSONObject item,boolean outgoing,int color,int readColor) {
        String time = date(item.optLong("time"), "HH:mm");
        TextView meta = text(time, 12, color, false);
        meta.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (outgoing && !time.isEmpty()) {
            boolean read=item.optLong("readAt",0)>0;
            Drawable receipt=getDrawable(read?R.drawable.ui_message_read:R.drawable.ui_message_sent).mutate();
            receipt.setTint(read?readColor:color);
            receipt.setBounds(0,0,dp(18),dp(14));
            meta.setCompoundDrawablePadding(dp(5));
            meta.setCompoundDrawablesRelative(null,null,receipt,null);
            meta.setContentDescription(time+(read?", прочитано":", отправлено, ещё не прочитано"));
        }
        return meta;
    }

    private void documentBubble(LinearLayout bubble, JSONObject file, TextView inlineTime) {
        String name=value(file,"name");
        String size=ChatDocument.size(file.optLong("size"));
        int secondary=dark?0xffafcce3:0xff446783;
        bubble.setMinimumWidth(dp(282));
        bubble.setPadding(dp(10),dp(9),dp(13),dp(9));
        LinearLayout content=row();
        content.setMinimumHeight(dp(48));
        boolean pdf=ChatDocument.pdf(file);
        TextView glyph=text(pdf?"PDF":"TXT",12,Color.WHITE,true);
        glyph.setGravity(Gravity.CENTER);
        glyph.setBackground(shape(pdf?0xff1677b8:0xff13745e,24));
        glyph.setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        glyph.setMaxLines(1);
        content.addView(glyph,new LinearLayout.LayoutParams(dp(46),dp(46)));

        LinearLayout info=column();
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1);
        params.setMarginStart(dp(11));
        content.addView(info,params);
        TextView title=text(name,16,INK,true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        title.setIncludeFontPadding(false);
        add(info,title,0);
        LinearLayout details=row();
        TextView fileSize=text(size+" · Открыть",13,secondary,false);
        fileSize.setIncludeFontPadding(false);
        details.addView(fileSize,new LinearLayout.LayoutParams(0,-2,1));
        if(inlineTime!=null){
            LinearLayout.LayoutParams end=new LinearLayout.LayoutParams(-2,-2);
            end.setMarginStart(dp(6));
            details.addView(inlineTime,end);
        }
        add(info,details,4);
        add(bubble,content,bubble.getChildCount()==0?0:5);
        content.setContentDescription("Открыть "+name);
        content.setTooltipText("Открыть файл");
        content.setOnClickListener(v->openChatDocument(file,v));
    }

    private void bubble(LinearLayout list,JSONObject item,boolean outgoing,boolean admin,String contact,String photo,boolean support,String peer,Runnable backToThread) {
        LinearLayout bubble = column();
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        boolean highlighted=outgoing&&!admin&&!support&&item.optJSONObject("training")==null&&item.optJSONObject("location")==null&&item.optJSONObject("file")==null;
        int messageInk=highlighted?(dark?PAPER:Color.WHITE):INK;
        JSONObject file=item.optJSONObject("file");
        boolean document=file!=null&&(ChatDocument.pdf(file)||value(file,"name").toLowerCase(Locale.ROOT).endsWith(".txt"));
        int fill=highlighted?accentText():outgoing?PALE:WHITE;
        if(document&&outgoing)fill=dark?0xff203d55:0xffe0f2ff;
        int timeColor=document?(dark?0xffaccbe3:0xff4a708b):highlighted?messageInk:MUTED;
        int readColor=document?(dark?0xff72ceff:0xff1477af):highlighted?messageInk:accentText();
        TextView meta=messageTime(item,outgoing,timeColor,readColor);
        GradientDrawable messageShape=shape(fill,18);
        float round=dp(18),tail=dp(5);
        messageShape.setCornerRadii(new float[]{round,round,round,round,outgoing?tail:round,outgoing?tail:round,
            outgoing?round:tail,outgoing?round:tail});
        if(winterTheme&&highlighted){
            messageShape.setColors(new int[]{0xff254977,0xff152e53});
            messageShape.setOrientation(GradientDrawable.Orientation.TL_BR);
        }
        bubble.setBackground(messageShape);
        if(winterTheme)bubble.setElevation(dp(1));
        boolean staff = "admin".equals(value(item, "sender")) || "support".equals(value(item, "sender"));
        if (staff || admin) add(bubble, text(staff ? "Поддержка" : value(item, "name"), 12, accentText(), true), 0);
        JSONObject training=item.optJSONObject("training");
        if(training==null){
            boolean hasPicture=item.optString("photoId","").matches("[a-f0-9-]{36}");
            if(hasPicture)photoBubble(bubble,value(item,"photoId"));
            JSONObject point=item.optJSONObject("location");
            String fallback=hasPicture?"Фотография":"";
            if(file!=null){
                fallback=value(file,"name");
                if(document){
                    String note=value(item,"text");
                    android.content.res.Configuration config=getResources().getConfiguration();
                    boolean compact=(note.isEmpty()||note.equals(fallback))&&config.fontScale<=1.2f&&config.screenWidthDp>=345;
                    documentBubble(bubble,file,compact?meta:null);
                }
            }else if(point!=null){
                fallback="Геопозиция";
                TextView location=text("Геопозиция",17,messageInk,true);
                location.setCompoundDrawablesRelative(icon(R.drawable.ui_place_pin,messageInk),null,null,null);
                location.setCompoundDrawablePadding(dp(6));
                add(bubble,location,0);
                add(bubble,text("Точность ±"+point.optInt("accuracy")+" м · 2ГИС",13,messageInk,false),4);
                add(bubble,button("Идти сюда",true,()->openChatMap(point,true)),10);
                add(bubble,button("На карте",false,()->openChatMap(point,false)),6);
            }
            String caption=value(item,"text");
            if(!caption.isEmpty()&&!caption.equals(fallback)){
                TextView messageBody=text(caption,16,messageInk,false);
                messageBody.setLineSpacing(dp(2),1f);
                add(bubble,messageBody,fallback.isEmpty()?0:6);
            }
        }else{
            JSONObject booking=admin||support?null:bookingForMessage(item,peer);
            JSONObject coach=booking==null?catalogCoach(peer):bookingCoach(booking);
            JSONObject chosen=booking==null?training:booking;
            String when=trainingDate(value(chosen,"time"));
            String price=value(chosen,"price");
            String location=value(booking==null?training:coach,"place");
            if(location.isEmpty())location=value(coach,"place");
            String place=location;
            String title=booking==null?"Тренировка":booking.optBoolean("group")?"Групповая тренировка":"Личная тренировка";
            String sport=booking==null?value(training,"sport"):sessionSport(booking);
            if(sport.isEmpty())sport=value(coach,"sport");
            if(!sport.isEmpty())title=sport;
            int minutes=chosen.optInt("durationMinutes",0);
            if(minutes>0)title+=" · "+minutes+" мин";
            TextView eventTitle=text(title,16,INK,true);
            eventTitle.setCompoundDrawablesRelative(icon(R.drawable.ui_calendar_days,accentText()),null,null,null);
            eventTitle.setCompoundDrawablePadding(dp(7));
            add(bubble,eventTitle,0);
            String coachName=value(training,"coachName");
            if(coachName.isEmpty())coachName=value(coach,"name");
            if(coachName.isEmpty()&&!support&&!admin)
                coachName=role==Role.ATHLETE?contact:value(state.optJSONObject("ownCoach"),"name");
            if((admin||support)&&!coachName.isEmpty())add(bubble,text(coachName,14,INK,false),3);
            add(bubble,text(when,14,accentText(),true),4);
            if(!place.isEmpty()||!price.isEmpty())add(bubble,text(String.join(" · ",java.util.stream.Stream.of(
                place,price.isEmpty()?"":price+" ₽").filter(part->!part.isEmpty()).toArray(String[]::new)),14,INK,false),3);
            LinearLayout actions=row();
            String bookingId=booking==null?value(item,"id"):value(booking,"id");
            boolean hasDetails=!admin&&!support&&!bookingId.isEmpty()&&(booking!=null||!price.isEmpty());
            if(hasDetails){
                bubble.setOnClickListener(v->openBookingFromChat(bookingId,backToThread));
                TextView details=text("Открыть заявку  ›",14,accentText(),true);
                details.setMinHeight(dp(44));
                details.setGravity(Gravity.CENTER_VERTICAL);
                add(bubble,details,2);
            }
            if(!place.isEmpty()&&!hasDetails){
                LinearLayout.LayoutParams mapSize=new LinearLayout.LayoutParams(0,-2,1);
                if(hasDetails)mapSize.setMarginStart(dp(5));
                actions.addView(button("Карта",false,()->bookingMap(coach,place)),mapSize);
            }
            if(actions.getChildCount()>0)add(bubble,actions,6);
        }
        if (meta.getParent()==null) add(bubble, meta, 3);

        LinearLayout line = row();
        if (!outgoing&&!admin) {
            line.setGravity(Gravity.BOTTOM);
            LinearLayout.LayoutParams portrait=new LinearLayout.LayoutParams(dp(28),support||staff?dp(28):portraitHeight(28));
            portrait.rightMargin=dp(7);
            line.addView(avatar(contact,photo,support||staff,28),portrait);
        }
        View reserve = new View(this);
        if (outgoing) line.addView(reserve, new LinearLayout.LayoutParams(0, 1, 0.18f));
        android.widget.FrameLayout lane=new android.widget.FrameLayout(this);
        lane.setClipChildren(false);
        lane.addView(bubble,new android.widget.FrameLayout.LayoutParams(training==null?-2:-1,-2,outgoing?Gravity.END:Gravity.START));
        line.addView(lane,new LinearLayout.LayoutParams(0,-2,.82f));
        if (!outgoing) line.addView(reserve, new LinearLayout.LayoutParams(0, 1, 0.18f));
        add(list, line, 7);
    }

    private void users(String filter, int number) {
        page("Пользователи", null);
        nav(0);
        LinearLayout panel = card(body);
        add(panel, button("Новости Москвы", false, this::manageMoscowNews), 0);
        EditText query = field(panel, "Имя или ID", filter, InputType.TYPE_CLASS_TEXT);
        add(panel, button("Найти", true, () -> users(input(query), 1)), 8);
        SvoyApi current = api;
        request(() -> (JSONObject) current.json("/api/moderation?view=users&page=" + number
            + "&q=" + Uri.encode(filter), null), result -> {
            JSONArray users = list(result, "users");
            for (int i = 0; i < users.length(); i++) {
                JSONObject user = users.optJSONObject(i);
                if (user == null) continue;
                LinearLayout tile = card(body);
                add(tile, text("#" + value(user, "profileNumber") + "  " + value(user, "name"), 17, INK, true), 0);
                if (user.optBoolean("banned")) add(tile, text("Заблокирован", 14, ERROR, true), 4);
                add(tile, button("Открыть анкету", false, () -> adminUser(user, () -> users(filter, number))), 8);
            }
            if (users.length() == 0) add(body, text("Пользователи не найдены.", 15, MUTED, false), 10);
            if (number > 1) add(body, button("Предыдущая страница", false, () -> users(filter, number - 1)), 8);
            if (number < result.optInt("pages")) add(body, button("Следующая страница", false, () -> users(filter, number + 1)), 8);
        });
        logoutButton(body);
        add(body, button("Сменить раздел", false, this::welcome), 8);
    }

    private void adminUser(JSONObject user, Runnable previous) {
        page(value(user, "name"), previous);
        LinearLayout panel = card(body);
        detail(panel, "ID", value(user, "profileNumber"));
        detail(panel, "Тип профиля", "coach".equals(value(user, "role")) ? "Тренер" : "Спортсмен");
        JSONObject resume = user.optJSONObject("profile");
        if (resume != null) resumeDetails(panel, resume);
        detail(panel, "Цель тренировок", value(user, "goal"));
        detail(panel, "Метро", value(user, "metro"));
        JSONObject review = user.optJSONObject("review");
        String current = value(review, "status");
        if (!current.isEmpty()) detail(panel, "Статус анкеты", reviewLabel(current));
        if (review != null && (current.equals("pending") || current.equals("approved"))) {
            EditText comment = field(panel, "Что нужно исправить", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            submit(panel, "Вернуть на доработку", false, "/api/moderation/review", () -> obj(
                "id", value(user, "id"), "version", review.optInt("version"), "decision", "changes", "text", input(comment)),
                result -> previous.run());
            if (current.equals("pending")) {
                CheckBox documentsChecked = new CheckBox(this);
                documentsChecked.setText("Документы просмотрены и читаемы");
                documentsChecked.setTextColor(INK);
                if (resume != null && resume.optBoolean("hasCertificate")) add(panel, documentsChecked, 8);
                submit(panel, "Одобрить анкету", true, "/api/moderation/review",
                    () -> obj("id", value(user, "id"), "version", review.optInt("version"),
                        "decision", "approved", "documentsChecked", documentsChecked.isChecked()),
                    result -> previous.run());
            }
        }
        LinearLayout identity = card(body);
        add(identity, text("Данные профиля", 19, INK, true), 0);
        EditText lastName = field(identity, "Фамилия", value(user, "lastName"), InputType.TYPE_CLASS_TEXT);
        EditText firstName = field(identity, "Имя", value(user, "firstName"), InputType.TYPE_CLASS_TEXT);
        EditText patronymic = field(identity, "Отчество", value(user, "patronymic"), InputType.TYPE_CLASS_TEXT);
        EditText birthDate = "athlete".equals(value(user, "role"))
            ? field(identity, "Дата рождения (ГГГГ-ММ-ДД)", value(user, "birthDate"), InputType.TYPE_CLASS_DATETIME)
            : null;
        submit(identity, "Сохранить данные", true, "/api/moderation/profile-details",
            () -> obj("id", value(user, "id"), "firstName", input(firstName), "lastName", input(lastName),
                "patronymic", input(patronymic), "birthDate", birthDate == null ? "" : input(birthDate)),
            result -> previous.run());
        boolean banned = user.optBoolean("banned");
        String action = banned ? "Разблокировать" : "Заблокировать";
        add(panel, button(action, false, () -> themedDialog().setTitle(action + " аккаунт?")
            .setNegativeButton("Отмена", null).setPositiveButton(action, (dialog, which) -> {
                SvoyApi client = api;
                request(() -> client.json("/api/moderation/account", obj("id", value(user, "id"), "banned", !banned)),
                    result -> previous.run());
            }).show()), 12);
    }

    private void tickets() {
        page("Обращения", null);
        nav(2);
        SvoyApi current = api;
        request(() -> (JSONObject) current.json("/api/moderation", null), data -> {
            JSONArray tickets = list(data, "tickets");
            for (int i = 0; i < tickets.length(); i++) {
                JSONObject ticket = tickets.optJSONObject(i);
                if (ticket == null) continue;
                LinearLayout tile = card(body);
                add(tile, text(value(ticket, "name"), 17, INK, true), 0);
                add(tile, text(value(ticket, "text"), 15, MUTED, false), 5);
                add(tile, button("Ответить", false, () -> ticket(ticket)), 8);
            }
            if (tickets.length() == 0) add(body, text("Открытых обращений пока нет.", 15, MUTED, false), 8);
        });
    }

    private void ticket(JSONObject ticket) {
        page("Обращение", this::tickets);
        LinearLayout form = card(body);
        add(form, text(value(ticket, "name"), 18, INK, true), 0);
        add(form, text(value(ticket, "text"), 15, INK, false), 8);
        detail(form, "ID пользователя в жалобе", value(ticket, "subjectNumber"));
        EditText response = field(form, "Ответ", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        submit(form, "Отправить ответ", true, "/api/moderation/respond",
            () -> obj("id", value(ticket, "id"), "text", input(response)), result -> tickets());
    }
}
