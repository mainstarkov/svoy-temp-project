package ru.svoytemp.coach;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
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
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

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
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CoachActivity extends Activity {
    private static final int PAPER = 0xfff4f7fc;
    private static final int INK = 0xff142441;
    private static final int MUTED = 0xff52647f;
    private static final int BLUE = 0xff1856cb;
    private static final int PALE = 0xffe6efff;
    private static final int WHITE = Color.WHITE;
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

    private final ExecutorService io = Executors.newFixedThreadPool(3);
    private final ExecutorService stream = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Role role;
    private SvoyApi api;
    private JSONObject state = new JSONObject(), account;
    private LinearLayout root, body, footer;
    private ScrollView scroll;
    private TextView status;
    private Runnable back;
    private Runnable refreshVisible;
    private int screen;
    private boolean foreground;
    private volatile HttpURLConnection events;
    private volatile int eventGeneration;
    private boolean streamLive;
    private Result<String> photoResult;
    private Result<JSONArray> certificateResult;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (refreshVisible != null) refreshVisible.run();
            if (foreground) ui.postDelayed(this, streamLive ? 30000 : role == Role.ADMIN ? 6000 : 4000);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(PAPER);
        getWindow().setNavigationBarColor(PAPER);
        if (!googleReturn(getIntent())) welcome();
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        watchChat();
        ui.postDelayed(ticker, 4000);
    }

    @Override protected void onStop() {
        foreground = false;
        ui.removeCallbacks(ticker);
        stopEvents();
        super.onStop();
    }

    @Override protected void onDestroy() {
        screen++;
        stopEvents();
        io.shutdownNow();
        stream.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (back == null) super.onBackPressed();
        else back.run();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void add(LinearLayout parent, View view, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(view, params);
    }

    private Button button(String title, boolean primary, Runnable click) {
        Button view = new Button(this);
        view.setText(title);
        view.setTextSize(15);
        view.setTextColor(primary ? WHITE : BLUE);
        view.setAllCaps(false);
        view.setMinHeight(dp(48));
        view.setMinimumWidth(0);
        view.setPadding(dp(10), dp(8), dp(10), dp(8));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x447497cf),
            shape(primary ? BLUE : PALE, 14), null));
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout panel = column();
        panel.setBackground(shape(WHITE, 18));
        panel.setPadding(dp(16), dp(15), dp(16), dp(15));
        add(parent, panel, 10);
        return panel;
    }

    private void message(String value) {
        status.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(value);
    }

    private void page(String title, Runnable previous) {
        screen++;
        refreshVisible = null;
        back = previous;
        root = column();
        root.setBackgroundColor(PAPER);
        root.setFocusableInTouchMode(true);

        LinearLayout header = row();
        header.setBackgroundColor(WHITE);
        header.setPadding(dp(14), dp(8), dp(14), dp(8));
        if (previous != null) {
            Button up = button("‹", false, previous);
            up.setContentDescription("Назад");
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(48), -2);
            params.rightMargin = dp(12);
            header.addView(up, params);
        }
        TextView heading = text(title, 23, INK, true);
        heading.setMaxLines(2);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        body = column();
        body.setPadding(dp(16), dp(12), dp(16), dp(20));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        footer = column();
        footer.setBackgroundColor(WHITE);
        footer.setPadding(dp(12), dp(8), dp(12), dp(8));
        status = text("", 14, ERROR, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(footer, status, 0);
        status.setVisibility(View.GONE);
        root.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        setContentView(root);
    }

    private void nav(int selected) {
        LinearLayout bar = row();
        String[] labels = role == Role.ADMIN
            ? new String[]{"Пользователи", "Чаты", "Обращения"}
            : new String[]{"Главная", "Чаты", "Профиль"};
        Runnable[] actions = role == Role.ADMIN
            ? new Runnable[]{() -> users("", 1), this::inbox, this::tickets}
            : new Runnable[]{this::home, this::inbox, this::profile};
        for (int i = 0; i < labels.length; i++) {
            Button item = button(labels[i], i == selected, actions[i]);
            item.setTextSize(13);
            item.setSelected(i == selected);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) params.leftMargin = dp(5);
            bar.addView(item, params);
        }
        add(footer, bar, 0);
    }

    private EditText field(LinearLayout parent, String label, String initial, int type) {
        EditText input = new EditText(this);
        input.setSingleLine((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        input.setInputType(type);
        input.setTextColor(INK);
        input.setHintTextColor(MUTED);
        input.setTextSize(16);
        input.setText(initial);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setMinHeight(dp(48));
        input.setBackground(shape(PAPER, 12));
        if (!label.isEmpty()) {
            input.setId(View.generateViewId());
            TextView title = text(label, 14, INK, true);
            title.setLabelFor(input.getId());
            add(parent, title, 12);
        }
        add(parent, input, 5);
        return input;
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
        int visible = screen;
        io.execute(() -> {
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

    private void submit(LinearLayout parent, String label, boolean primary, String path,
                        JsonAction payload, Result<JSONObject> success) {
        Button[] reference = new Button[1];
        reference[0] = button(label, primary, () -> {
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
    }

    private void welcome() {
        stopEvents();
        role = null;
        state = new JSONObject();
        account = null;
        page("Свой темп", null);
        LinearLayout intro = column();
        intro.setPadding(dp(18), dp(14), dp(18), dp(14));
        intro.setBackground(shape(INK, 22));
        ImageView mark = new ImageView(this);
        mark.setImageResource(ru.svoytemp.coach.R.drawable.svoy_launcher);
        intro.addView(mark, new LinearLayout.LayoutParams(dp(38), dp(38)));
        add(intro, text("Тренируйтесь\nв своём темпе", 26, WHITE, true), 8);
        add(intro, text("Выберите раздел, чтобы продолжить.", 16, 0xffd5e2ff, false), 8);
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
        role = option;
        api = new SvoyApi(option.origin);
        page("Вход", this::welcome);
        add(body, text("Проверяем сессию…", 16, MUTED, false), 10);
        activate();
    }

    private void activate() {
        SvoyApi current = api;
        Role active = role;
        request(() -> {
            JSONObject session = (JSONObject) current.json("/api/auth/session", null);
            JSONObject identity = session.optJSONObject("account");
            if (identity == null) return new JSONObject[]{null, null};
            JSONObject snapshot = (JSONObject) current.json("/api/state", null);
            if (active != Role.ADMIN && snapshot.optJSONObject("user") == null) {
                current.json("/auth/profiles", obj("role", active.apiRole));
                snapshot = (JSONObject) current.json("/api/state", null);
            }
            return new JSONObject[]{identity, snapshot};
        }, result -> {
            if (result[0] == null) {
                auth(false);
                return;
            }
            account = result[0];
            state = result[1];
            if (role == Role.ADMIN && !state.optBoolean("isAdmin")) {
                auth(false);
                message("У этого аккаунта нет доступа к админке.");
                return;
            }
            watchChat();
            home();
        }, error -> {
            auth(false);
            message(error);
        });
    }

    private void auth(boolean register) {
        page(register ? "Регистрация" : "Вход", this::welcome);
        LinearLayout form = card(body);
        add(form, text(role.label, 19, INK, true), 0);
        EditText first = register ? field(form, "Имя", "", InputType.TYPE_CLASS_TEXT) : null;
        EditText last = register ? field(form, "Фамилия", "", InputType.TYPE_CLASS_TEXT) : null;
        EditText user = register ? field(form, "Юзернейм латиницей", "", InputType.TYPE_CLASS_TEXT) : null;
        EditText email = field(form, "Электронная почта", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        CheckBox terms = new CheckBox(this);
        if (register) {
            terms.setText("Принимаю условия использования");
            terms.setTextColor(INK);
            add(form, terms, 12);
            add(form, button("Условия на сайте", false, () ->
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(role.origin + "/auth/start?mode=register")))), 4);
        }
        submit(footer, "Продолжить", true, "/api/auth/captcha/create", () -> {
            if (register && !terms.isChecked()) {
                message("Подтвердите согласие с условиями использования.");
                return null;
            }
            JSONObject data = obj("email", input(email), "intent", register ? "register" : "login");
            if (register) data = obj("email", input(email), "intent", "register", "profile",
                obj("firstName", input(first), "lastName", input(last), "username", input(user)));
            return data;
        }, challenge -> captcha(input(email), challenge, register));
        if (role != Role.ADMIN) {
            add(body, button(register ? "Уже есть аккаунт" : "Создать аккаунт", false, () -> auth(!register)), 12);
            add(body, button("Войти через Google", false, this::startGoogle), 8);
        }
    }

    private void captcha(String email, JSONObject challenge, boolean register) {
        page("Проверка", () -> auth(register));
        LinearLayout form = card(body);
        add(form, text("Введите шесть цифр с картинки.", 17, INK, true), 0);
        ImageView image = new ImageView(this);
        image.setContentDescription("Проверочный код");
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        form.addView(image, new LinearLayout.LayoutParams(-1, dp(88)));
        SvoyApi current = api;
        request(() -> {
            byte[] data = current.image(value(challenge, "imageUrl"));
            return BitmapFactory.decodeByteArray(data, 0, data.length);
        }, image::setImageBitmap);
        EditText code = field(form, "Цифры с картинки", "", InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        submit(footer, "Получить код на почту", true, "/api/auth/captcha/verify",
            () -> obj("challengeId", value(challenge, "challengeId"), "email", email, "code", input(code)),
            result -> mailCode(result.optJSONObject("mailChallenge"), register));
    }

    private void mailCode(JSONObject challenge, boolean register) {
        if (challenge == null) { message("Сервер не вернул данные для подтверждения."); return; }
        page("Код из письма", () -> auth(register));
        LinearLayout form = card(body);
        add(form, text("Письмо отправлено на " + value(challenge, "email"), 16, INK, true), 0);
        EditText code = field(form, "Шесть цифр", "", InputType.TYPE_CLASS_NUMBER);
        code.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        submit(footer, "Подтвердить", true, "/api/auth/email/verify",
            () -> obj("challengeId", value(challenge, "challengeId"), "code", input(code)),
            result -> activate());
        submit(form, "Отправить код ещё раз", false, "/api/auth/email/resend",
            () -> obj("challengeId", value(challenge, "challengeId")),
            result -> mailCode(result.optJSONObject("mailChallenge"), register));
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
            Uri uri = Uri.parse(role.origin + "/api/auth/android/start").buildUpon()
                .appendQueryParameter("challenge", challenge).appendQueryParameter("app", "unified").build();
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            message("Не удалось открыть вход через Google.");
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        googleReturn(intent);
    }

    private boolean googleReturn(Intent intent) {
        Uri uri = intent == null ? null : intent.getData();
        if (uri == null || !"svoytemp-app".equals(uri.getScheme()) || !"oauth-return".equals(uri.getHost())) return false;
        String code = uri.getQueryParameter("code");
        SharedPreferences flow = googleFlow();
        String verifier = flow.getString("verifier", "");
        String stored = flow.getString("role", "");
        if (code == null || !code.matches("[a-f0-9]{64}") || !verifier.matches("[A-Za-z0-9_-]{43}")
            || flow.getLong("expires", 0) < System.currentTimeMillis()
            || !(stored.equals("ATHLETE") || stored.equals("COACH"))) return false;
        stopEvents();
        role = Role.valueOf(stored);
        api = new SvoyApi(role.origin);
        page("Вход через Google", this::welcome);
        SvoyApi current = api;
        request(() -> { current.completeGoogle(code, verifier); return true; }, result -> {
            flow.edit().clear().apply();
            activate();
        });
        return true;
    }

    private void updateState(Runnable after) {
        SvoyApi current = api;
        request(() -> (JSONObject) current.json("/api/state", null), snapshot -> {
            state = snapshot;
            after.run();
        });
    }

    private void home() {
        if (role == Role.ADMIN) {
            users("", 1);
            return;
        }
        page("Главная", null);
        nav(0);
        if (role == Role.ATHLETE) {
            LinearLayout panel = card(body);
            add(panel, text("Тренер рядом", 24, INK, true), 0);
            add(panel, text("Выберите спорт и станцию метро, чтобы найти тренера.", 15, MUTED, false), 6);
            add(panel, button("Найти тренера", true, this::catalog), 12);
        } else {
            JSONObject resume = state.optJSONObject("ownCoach");
            LinearLayout panel = card(body);
            add(panel, text("Моя анкета", 22, INK, true), 0);
            if (resume != null) {
                add(panel, text(value(resume, "name"), 18, INK, true), 8);
                resumeDetails(panel, resume);
            } else {
                add(panel, text("Заполните анкету, чтобы спортсмены могли найти вас.", 15, MUTED, false), 8);
            }
            String review = value(state.optJSONObject("review"), "status");
            if (!review.isEmpty()) add(panel, text(reviewLabel(review), 14, BLUE, true), 8);
            add(panel, button(resume == null ? "Заполнить анкету" : "Редактировать анкету", false, this::editProfile), 12);
            JSONObject stats = state.optJSONObject("coachStats");
            if (stats != null) {
                LinearLayout metrics = card(body);
                add(metrics, text("Статистика", 20, INK, true), 0);
                detail(metrics, "Посетители анкеты за 7 дней", value(stats, "viewers"));
                detail(metrics, "Предстоящие тренировки", value(stats, "upcoming"));
                detail(metrics, "Прошедшие тренировки", value(stats, "past"));
            }
        }
        bookings(body);
    }

    private void detail(LinearLayout panel, String label, String content) {
        if (content.isEmpty()) return;
        add(panel, text(label, 13, MUTED, false), 10);
        add(panel, text(content, 16, INK, false), 2);
    }

    private static String reviewLabel(String value) {
        switch (value) {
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

    private void bookings(LinearLayout parent) {
        LinearLayout panel = card(parent);
        add(panel, text("Тренировки", 20, INK, true), 0);
        JSONArray items = list(state, "bookings");
        if (items.length() == 0) add(panel, text("Запланированных тренировок пока нет.", 14, MUTED, false), 8);
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String name = role == Role.COACH ? value(item, "athleteName") : value(item.optJSONObject("coach"), "name");
            String info = trainingDate(value(item, "time")) + " · " + value(item, "price") + " ₽";
            add(panel, button(name.isEmpty() ? info : name + "\n" + info, false, () -> booking(item)), 8);
        }
    }

    private void booking(JSONObject item) {
        page("Тренировка", this::home);
        LinearLayout panel = card(body);
        detail(panel, "Дата", trainingDate(value(item, "time")));
        detail(panel, "Стоимость", value(item, "price") + " ₽");
        String status = value(item, "status");
        detail(panel, "Статус", status.equals("confirmed") ? "Подтверждена"
            : status.equals("pending") ? "На согласовании" : "Отменена");
        if (status.equals("pending") || status.equals("confirmed")) {
            if (status.equals("pending")) {
                JSONArray agreed = list(item, "agreed");
                boolean signed = false;
                for (int i = 0; i < agreed.length(); i++) {
                    if (agreed.optString(i).equals(value(state.optJSONObject("user"), "id"))) signed = true;
                }
                if (!signed) bookingAction(panel, item, "Подтвердить", "accept");
            }
            bookingAction(panel, item, "Отменить", "cancel");
        }
    }

    private void bookingAction(LinearLayout panel, JSONObject item, String label, String action) {
        submit(panel, label, action.equals("accept"), "/api/respond",
            () -> obj("id", value(item, "id"), "action", action, "version", item.optInt("version")),
            result -> updateState(this::home));
    }

    private void catalog() {
        page("Поиск тренера", this::home);
        LinearLayout filters = card(body);
        EditText sport = field(filters, "Вид спорта", "", InputType.TYPE_CLASS_TEXT);
        EditText metro = field(filters, "Станция метро", "", InputType.TYPE_CLASS_TEXT);
        LinearLayout results = column();
        Runnable filter = () -> renderCatalog(results, input(sport), input(metro));
        add(filters, button("Показать тренеров", true, filter), 10);
        add(body, results, 2);
        filter.run();
        updateState(filter);
    }

    private void renderCatalog(LinearLayout results, String sport, String metro) {
        results.removeAllViews();
        JSONArray coaches = list(state, "coaches");
        int shown = 0;
        for (int i = 0; i < coaches.length(); i++) {
            JSONObject coach = coaches.optJSONObject(i);
            if (coach == null || !matches(value(coach, "sport"), sport) || !matches(value(coach, "place"), metro)) continue;
            shown++;
            LinearLayout tile = card(results);
            add(tile, text(value(coach, "name"), 18, INK, true), 0);
            add(tile, text(value(coach, "sport") + " · м. " + value(coach, "place"), 14, MUTED, false), 4);
            add(tile, button("Анкета · " + value(coach, "price") + " ₽", false, () -> trainer(coach)), 10);
        }
        if (shown == 0) add(results, text("Подходящих тренеров пока нет.", 15, MUTED, false), 12);
    }

    private static boolean matches(String content, String sought) {
        return content.toLowerCase(Locale.ROOT).replace('ё', 'е')
            .contains(sought.toLowerCase(Locale.ROOT).replace('ё', 'е'));
    }

    private void resumeDetails(LinearLayout panel, JSONObject coach) {
        detail(panel, "Спорт", value(coach, "sport"));
        detail(panel, "Метро", value(coach, "place"));
        if (!value(coach, "price").isEmpty()) detail(panel, "За 60 минут", value(coach, "price") + " ₽");
        detail(panel, "Специализация", value(coach, "specialty"));
        detail(panel, "Навыки", value(coach, "skills"));
        detail(panel, "Опыт", value(coach, "experience"));
        detail(panel, "Стаж, лет", value(coach, "years"));
        detail(panel, "Места работы и обучение", value(coach, "workHistory"));
        detail(panel, "Грамоты и сертификаты", value(coach, "certificates"));
        int count = Math.min(3, coach.optInt("certificatePhotoCount", coach.optBoolean("hasCertificate") ? 1 : 0));
        for (int i = 0; i < count; i++) {
            int index = i;
            add(panel, button("Открыть документ " + (index + 1), false, () -> openCertificate(coach, index)), 6);
        }
        JSONArray point = coach.optJSONArray("trainingPoint");
        if (point != null && point.length() == 2) {
            add(panel, button("Место занятий в 2ГИС", false, () -> {
                Uri map = Uri.parse("https://2gis.ru/moscow/search/").buildUpon()
                    .appendPath(point.optDouble(0) + "," + point.optDouble(1))
                    .appendQueryParameter("m", point.optDouble(1) + "," + point.optDouble(0) + "/16").build();
                startActivity(new Intent(Intent.ACTION_VIEW, map));
            }), 10);
        }
    }

    private void openCertificate(JSONObject coach, int index) {
        SvoyApi current = api;
        String path = "/certificate/" + Uri.encode(value(coach, "id")) + "/" + index;
        request(() -> {
            byte[] data = current.image(path);
            Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (image == null) throw new IllegalArgumentException("Invalid certificate");
            return image;
        }, image -> {
            ImageView photo = new ImageView(this);
            photo.setAdjustViewBounds(true);
            photo.setMaxHeight(dp(460));
            photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            photo.setImageBitmap(image);
            new AlertDialog.Builder(this).setTitle("Документ " + (index + 1)).setView(photo)
                .setPositiveButton("Закрыть", null).show();
        });
    }

    private void trainer(JSONObject coach) {
        page("Анкета тренера", this::catalog);
        LinearLayout panel = card(body);
        add(panel, text(value(coach, "name"), 22, INK, true), 0);
        resumeDetails(panel, coach);
        String id = value(coach, "id");
        if (id.equals(value(state.optJSONObject("account"), "ownCoachId")) || !value(coach, "samplePhoto").isEmpty()) return;
        add(panel, button("Написать", false, () -> openThread(id, "", value(coach, "name"), this::catalog)), 12);
        add(panel, button("Предложить тренировку", true, () -> selectTime(coach)), 8);
    }

    private void selectTime(JSONObject coach) {
        ZoneId zone = ZoneId.of("Europe/Moscow");
        ZonedDateTime tomorrow = ZonedDateTime.now(zone).plusDays(1);
        DatePickerDialog picker = new DatePickerDialog(this, (view, year, month, day) -> {
            LocalDate chosen = LocalDate.of(year, month + 1, day);
            TimePickerDialog time = new TimePickerDialog(this, (clock, hour, minute) -> {
                String iso = chosen.atTime(hour, minute).atZone(zone).toInstant().toString();
                new AlertDialog.Builder(this).setTitle("Предложить время?")
                    .setMessage(trainingDate(iso)).setNegativeButton("Назад", null)
                    .setPositiveButton("Отправить", (dialog, which) -> {
                        SvoyApi current = api;
                        request(() -> (JSONObject) current.json("/api/bookings",
                            obj("coachId", value(coach, "id"), "time", iso)), result -> {
                            String peer = value(result, "chatPeerId");
                            if (peer.isEmpty()) updateState(this::home);
                            else openThread(peer, "", value(coach, "name"), this::inbox);
                        });
                    }).show();
            }, 17, 0, true);
            time.setTitle("Время по Москве");
            time.show();
        }, tomorrow.getYear(), tomorrow.getMonthValue() - 1, tomorrow.getDayOfMonth());
        picker.getDatePicker().setMinDate(System.currentTimeMillis());
        picker.show();
    }

    private void profile() {
        page("Профиль", null);
        nav(2);
        JSONObject user = state.optJSONObject("user");
        JSONObject resume = state.optJSONObject("ownCoach");
        LinearLayout identity = card(body);
        String name = resume == null ? value(user, "name") : value(resume, "name");
        add(identity, text(name.isEmpty() ? role.label : name, 23, INK, true), 0);
        detail(identity, "ID профиля", value(user, "profileNumber"));
        detail(identity, "Электронная почта", value(account, "email"));
        detail(identity, "Имя", value(resume == null ? user : resume, "firstName"));
        detail(identity, "Фамилия", value(resume == null ? user : resume, "lastName"));
        detail(identity, "Отчество", value(resume == null ? user : resume, "patronymic"));
        if (resume != null) resumeDetails(identity, resume);
        add(identity, button("Редактировать", false, this::editProfile), 12);
        add(body, button("Сменить раздел", false, this::welcome), 12);
        logoutButton(body);
    }

    private void logoutButton(LinearLayout parent) {
        submit(parent, "Выйти из аккаунта", false, "/api/logout", JSONObject::new, result -> {
            stopEvents();
            account = null;
            state = new JSONObject();
            auth(false);
        });
    }

    private void editProfile() {
        page("Редактировать профиль", this::profile);
        showProfileForm(state.optJSONObject("ownCoach"), state.optJSONObject("user"));
    }

    private void showProfileForm(JSONObject resume, JSONObject person) {
        LinearLayout form = card(body);
        boolean trainer = role == Role.COACH;
        JSONObject names = resume == null ? person : resume;
        EditText last = field(form, "Фамилия", value(names, "lastName"), InputType.TYPE_CLASS_TEXT);
        EditText first = field(form, "Имя", value(names, "firstName"), InputType.TYPE_CLASS_TEXT);
        EditText middle = field(form, "Отчество", value(names, "patronymic"), InputType.TYPE_CLASS_TEXT);
        if (!trainer) {
            EditText goal = field(form, "Цель тренировок", value(person, "goal"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            EditText metro = field(form, "Удобное метро", value(person, "preferredMetro"), InputType.TYPE_CLASS_TEXT);
            submit(form, "Сохранить профиль", true, "/api/athlete", () -> obj("firstName", input(first),
                "lastName", input(last), "patronymic", input(middle), "goal", input(goal),
                "preferredMetro", input(metro)), result -> updateState(this::profile));
            return;
        }

        EditText sport = field(form, "Вид спорта", value(resume, "sport"), InputType.TYPE_CLASS_TEXT);
        String[] station = {value(resume, "place"), value(resume, "stationLine")};
        Button metro = button(station[0].isEmpty() ? "Выбрать станцию метро" : "м. " + station[0], false,
            () -> chooseMetro(station, form));
        metro.setTag("metro");
        add(form, metro, 10);
        EditText price = field(form, "Цена за 60 минут, ₽", value(resume, "price"), InputType.TYPE_CLASS_NUMBER);
        EditText travel = field(form, "Радиус выезда, км", value(resume, "travel"), InputType.TYPE_CLASS_NUMBER);
        EditText years = field(form, "Стаж, лет", value(resume, "years"), InputType.TYPE_CLASS_NUMBER);
        int multi = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        EditText specialty = field(form, "Специализация", value(resume, "specialty"), multi);
        EditText skills = field(form, "Что вы умеете", value(resume, "skills"), multi);
        EditText experience = field(form, "Опыт", value(resume, "experience"), multi);
        EditText work = field(form, "Места работы и обучение", value(resume, "workHistory"), multi);
        EditText certificates = field(form, "Грамоты и сертификаты", value(resume, "certificates"), multi);
        JSONArray point = resume == null ? null : resume.optJSONArray("trainingPoint");
        int coordinateType = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED;
        EditText latitude = field(form, "Широта места занятий", point == null ? "" : point.optString(0), coordinateType);
        EditText longitude = field(form, "Долгота места занятий", point == null ? "" : point.optString(1), coordinateType);
        JSONArray[] documents = {null};
        TextView documentStatus = text("До трёх новых фото заменят текущие.", 14, MUTED, false);
        add(form, documentStatus, 8);
        add(form, button("Выбрать фото грамот", false, () -> {
            certificateResult = data -> { documents[0] = data; documentStatus.setText("Выбрано фото: " + data.length()); };
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(picker, CERTIFICATE_REQUEST);
        }), 8);
        String[] photo = {null};
        TextView photoStatus = text(resume != null && resume.optBoolean("hasPhoto") ? "Фотография добавлена" : "Добавьте фотографию лица", 14, MUTED, false);
        add(form, photoStatus, 12);
        add(form, button("Выбрать фотографию", false, () -> {
            photoResult = data -> { photo[0] = data; photoStatus.setText("Фотография выбрана"); };
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(picker, PHOTO_REQUEST);
        }), 8);
        submit(form, "Отправить на проверку", true, "/api/coach", () -> {
            String lat = input(latitude), lon = input(longitude);
            if (lat.isEmpty() != lon.isEmpty()) {
                message("Укажите обе координаты места занятий.");
                return null;
            }
            Object location = JSONObject.NULL;
            if (!lat.isEmpty()) {
                try {
                    double y = Double.parseDouble(lat), x = Double.parseDouble(lon);
                    if (!(y >= -90 && y <= 90 && x >= -180 && x <= 180)) throw new NumberFormatException();
                    location = new JSONArray(java.util.Arrays.asList(y, x));
                } catch (NumberFormatException invalid) {
                    message("Проверьте широту и долготу.");
                    return null;
                }
            }
            try {
                JSONObject data = obj("firstName", input(first), "lastName", input(last),
                    "patronymic", input(middle).isEmpty() ? "-" : input(middle), "sport", input(sport),
                    "place", station[0], "stationLine", station[1], "price", Integer.parseInt(input(price)),
                    "travel", Integer.parseInt(input(travel)), "years", Integer.parseInt(input(years)),
                    "specialty", input(specialty), "skills", input(skills), "experience", input(experience),
                    "workHistory", input(work), "certificates", input(certificates));
                if (photo[0] != null) data.put("photo", photo[0]);
                data.put("trainingPoint", location);
                if (documents[0] != null) data.put("certificatePhotos", documents[0]);
                return data;
            } catch (Exception invalid) {
                message("Укажите цену, радиус и стаж целыми числами.");
                return null;
            }
        }, result -> updateState(this::profile));
    }

    private void chooseMetro(String[] selection, LinearLayout form) {
        SvoyApi current = api;
        request(() -> (JSONArray) current.json("/metro.json", null), stations -> {
            LinearLayout filter = column();
            filter.setPadding(dp(16), 0, dp(16), 0);
            EditText query = field(filter, "Поиск станции", "", InputType.TYPE_CLASS_TEXT);
            LinearLayout results = column();
            ScrollView choices = new ScrollView(this);
            choices.addView(results);
            filter.addView(choices, new LinearLayout.LayoutParams(-1, dp(220)));
            AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Метро Москвы").setView(filter)
                .setNegativeButton("Закрыть", null).create();
            Runnable render = () -> {
                results.removeAllViews();
                int shown = 0;
                for (int i = 0; i < stations.length() && shown < 25; i++) {
                    JSONArray station = stations.optJSONArray(i);
                    if (station == null || !matches(station.optString(0), input(query))) continue;
                    shown++;
                    Button item = button(station.optString(0) + " · " + station.optString(3), false, () -> {
                        selection[0] = station.optString(0);
                        selection[1] = station.optString(3);
                        ((Button) form.findViewWithTag("metro")).setText("м. " + selection[0]);
                        dialog.dismiss();
                    });
                    add(results, item, 5);
                }
                if (shown == 0) add(results, text("Станции не найдены.", 14, MUTED, false), 8);
            };
            query.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) { render.run(); }
                public void afterTextChanged(android.text.Editable s) {}
            });
            render.run();
            dialog.show();
        });
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent intent) {
        super.onActivityResult(requestCode, resultCode, intent);
        if (requestCode == CERTIFICATE_REQUEST) {
            Result<JSONArray> destination = certificateResult;
            certificateResult = null;
            if (resultCode != RESULT_OK || intent == null || destination == null) return;
            android.content.ClipData clip = intent.getClipData();
            int count = clip == null ? 1 : clip.getItemCount();
            if (count > 3) { message("Выберите не больше трёх фото."); return; }
            request(() -> {
                JSONArray photos = new JSONArray();
                for (int i = 0; i < count; i++) {
                    Uri uri = clip == null ? intent.getData() : clip.getItemAt(i).getUri();
                    photos.put(encodeSelectedPhoto(uri));
                }
                return photos;
            }, destination, error -> message("Не удалось открыть выбранные фотографии."));
            return;
        }
        if (requestCode != PHOTO_REQUEST) return;
        Result<String> destination = photoResult;
        photoResult = null;
        Uri uri = intent == null ? null : intent.getData();
        if (resultCode != RESULT_OK || uri == null || destination == null) return;
        request(() -> encodeSelectedPhoto(uri), destination, error -> message("Не удалось открыть фотографию."));
    }

    private String encodeSelectedPhoto(Uri uri) throws Exception {
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        try (InputStream source = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(source, null, size);
        }
        if (size.outWidth <= 0 || size.outHeight <= 0) throw new IllegalArgumentException("Invalid image");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(size.outWidth, size.outHeight) / options.inSampleSize > 900) options.inSampleSize *= 2;
        try (InputStream source = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            Bitmap image = BitmapFactory.decodeStream(source, null, options);
            if (image == null) throw new IllegalArgumentException("Invalid image");
            image.compress(Bitmap.CompressFormat.JPEG, 82, bytes);
            image.recycle();
            return java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
        }
    }

    private void stopEvents() {
        eventGeneration++;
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
        int generation = eventGeneration;
        SvoyApi current = api;
        stream.execute(() -> {
            HttpURLConnection connection = null;
            try {
                if (generation != eventGeneration) return;
                connection = current.events();
                events = connection;
                SvoyApi.listen(connection, () -> ui.post(() -> {
                    if (generation != eventGeneration) return;
                    streamLive = true;
                    if (refreshVisible != null) refreshVisible.run();
                }));
            } catch (Exception ignored) {
                // The foreground timer keeps the visible inbox current during reconnects.
            } finally {
                if (connection != null) connection.disconnect();
                if (events == connection) events = null;
                ui.post(() -> {
                    if (generation != eventGeneration || !foreground) return;
                    streamLive = false;
                    ui.postDelayed(() -> { if (generation == eventGeneration) watchChat(); }, 12000);
                });
            }
        });
    }

    private void inbox() {
        page(role == Role.ADMIN ? "Чаты пользователей" : "Чаты", null);
        nav(1);
        boolean admin = role == Role.ADMIN;
        if (!admin) {
            LinearLayout pinned = card(body);
            add(pinned, text("Поддержка", 18, INK, true), 0);
            add(pinned, button("Открыть чат поддержки", false,
                () -> openThread("support", "", "Поддержка", this::inbox)), 8);
        }
        LinearLayout listing = column();
        add(body, listing, 0);
        SvoyApi current = api;
        boolean[] busy = {false}, queued = {false};
        String[] snapshot = {null};
        refreshVisible = () -> {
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
                String next = dialogs.toString();
                if (next.equals(snapshot[0])) return;
                snapshot[0] = next;
                message("");
                listing.removeAllViews();
                if (dialogs.length() == 0) add(listing, text("Диалогов пока нет.", 15, MUTED, false), 12);
                for (int i = 0; i < dialogs.length(); i++) {
                    JSONObject dialog = dialogs.optJSONObject(i);
                    if (dialog == null) continue;
                    JSONObject peer = dialog.optJSONObject("peer");
                    JSONObject last = dialog.optJSONObject("last");
                    String name = admin ? value(dialog, "athleteName") + " и " + value(dialog, "coachName") : value(peer, "name");
                    String preview = admin ? value(dialog, "last") : value(last, "text");
                    String peerId = admin ? value(dialog, "coachId") : value(peer, "id");
                    String athleteId = admin ? value(dialog, "athleteId") : "";
                    int unread = dialog.optInt("unread");
                    LinearLayout tile = card(listing);
                    add(tile, text(name + (unread > 0 ? " · " + unread + " новых" : ""), 17, INK, true), 0);
                    TextView excerpt = text(preview, 14, MUTED, false);
                    excerpt.setMaxLines(2);
                    excerpt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    add(tile, excerpt, 4);
                    add(tile, button("Открыть чат", false, () -> openThread(peerId, athleteId, name, this::inbox)), 8);
                }
            }, error -> {
                busy[0] = false;
                if (queued[0] && refreshVisible != null) refreshVisible.run();
                message(error);
            });
        };
        refreshVisible.run();
    }

    private void openThread(String peer, String athlete, String title, Runnable previous) {
        page(title, previous);
        boolean admin = role == Role.ADMIN;
        boolean support = peer.equals("support");
        String query = "?peer=" + Uri.encode(peer) + (admin ? "&athlete=" + Uri.encode(athlete) : "");
        String readPath = admin ? "/api/moderation/conversation" + query : support ? "/api/support" : "/api/chat" + query;
        String sendPath = admin ? "/api/moderation/chat/send" : support ? "/api/support" : "/api/chat/send";
        SvoyApi current = api;
        String own = value(state.optJSONObject("user"), "id");
        JSONObject[] contact = {null};
        if (!admin && !support) {
            add(body, button("О собеседнике", false, () -> {
                if (contact[0] != null) contactDialog(peer, contact[0]);
            }), 0);
        }
        LinearLayout conversation = column();
        add(body, conversation, 0);
        add(conversation, text("Загружаем сообщения…", 15, MUTED, false), 0);

        LinearLayout composer = row();
        composer.setGravity(Gravity.BOTTOM);
        EditText draft = new EditText(this);
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        draft.setTextSize(16);
        draft.setMinLines(1);
        draft.setMaxLines(4);
        draft.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
        draft.setPadding(dp(12), dp(10), dp(12), dp(10));
        draft.setMinHeight(dp(48));
        draft.setBackground(shape(PAPER, 14));
        draft.setHint("Сообщение");
        draft.setTextColor(INK);
        draft.setHintTextColor(MUTED);
        draft.setHorizontallyScrolling(false);
        composer.addView(draft, new LinearLayout.LayoutParams(0, -2, 1));
        boolean[] sending = {false}, allowed = {false}, jumpToEnd = {false};
        String[] sentText = {null}, clientId = {null};
        Button[] send = new Button[1];
        Runnable sendMessage = () -> {
            String content = input(draft);
            if (sending[0] || !allowed[0] || content.isEmpty()) return;
            if (!content.equals(sentText[0])) {
                sentText[0] = content;
                clientId[0] = UUID.randomUUID().toString();
            }
            sending[0] = true;
            send[0].setEnabled(false);
            message("Отправляем…");
            JSONObject payload = obj("peer", peer, "athlete", athlete, "text", content, "id", clientId[0]);
            request(() -> current.json(sendPath, payload), result -> {
                sending[0] = false;
                send[0].setEnabled(allowed[0]);
                message("");
                if (input(draft).equals(content)) draft.setText("");
                sentText[0] = null;
                clientId[0] = null;
                jumpToEnd[0] = true;
                if (refreshVisible != null) refreshVisible.run();
            }, error -> {
                sending[0] = false;
                send[0].setEnabled(allowed[0]);
                message(error);
            });
        };
        send[0] = button("↑", true, sendMessage);
        send[0].setContentDescription("Отправить сообщение");
        send[0].setEnabled(false);
        LinearLayout.LayoutParams sendSize = new LinearLayout.LayoutParams(dp(54), -2);
        sendSize.leftMargin = dp(8);
        composer.addView(send[0], sendSize);
        add(footer, composer, 0);
        draft.setOnKeyListener((view, keyCode, event) -> {
            if (keyCode != KeyEvent.KEYCODE_ENTER || event.isShiftPressed()) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) sendMessage.run();
            return true;
        });

        String[] snapshot = {null}, read = {""}, noticed = {""};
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
                send[0].setEnabled(allowed[0] && !sending[0]);
                draft.setEnabled(allowed[0]);
                draft.setHint(allowed[0] ? "Сообщение" : "Отправка недоступна");
                JSONArray messages = list(dialog, "messages");
                String next = messages.toString();
                boolean atEnd = jumpToEnd[0] || snapshot[0] == null
                    || body.getHeight() - scroll.getHeight() - scroll.getScrollY() <= dp(72);
                jumpToEnd[0] = false;
                if (!next.equals(snapshot[0])) {
                    snapshot[0] = next;
                    conversation.removeAllViews();
                    if (messages.length() == 0) add(conversation, text("Напишите первое сообщение.", 15, MUTED, false), 10);
                    String day = "";
                    for (int i = Math.max(0, messages.length() - 150); i < messages.length(); i++) {
                        JSONObject item = messages.optJSONObject(i);
                        if (item == null) continue;
                        String group = date(item.optLong("time"), "d MMMM");
                        if (!group.isEmpty() && !group.equals(day)) {
                            day = group;
                            TextView date = text(day, 13, MUTED, true);
                            date.setGravity(Gravity.CENTER);
                            add(conversation, date, 12);
                        }
                        boolean outgoing = admin ? item.optBoolean("admin") || "admin".equals(value(item, "sender"))
                            : own.equals(value(item, "sender"));
                        bubble(conversation, item, outgoing, admin);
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
                                ignored -> {}, error -> read[0] = "");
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
        JSONObject user = chat.optJSONObject("peer");
        if (user == null) return;
        LinearLayout profile = column();
        profile.setPadding(dp(18), 0, dp(18), dp(12));
        if (user.optBoolean("hasPhoto")) {
            ImageView photo = new ImageView(this);
            photo.setContentDescription("Фото собеседника");
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            photo.setBackground(shape(PALE, 38));
            photo.setClipToOutline(true);
            profile.addView(photo, new LinearLayout.LayoutParams(dp(76), dp(76)));
            SvoyApi current = api;
            request(() -> {
                byte[] bytes = current.image("/api/chat/photo?peer=" + Uri.encode(peer));
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            }, photo::setImageBitmap, error -> {});
        }
        detail(profile, "ID профиля", value(user, "profileNumber"));
        try {
            Instant created = Instant.parse(value(user, "createdAt"));
            detail(profile, "Дата регистрации", date(created.toEpochMilli(), "d MMMM yyyy"));
        } catch (Exception ignored) {
            // Some older profiles have no registration date.
        }
        ScrollView details = new ScrollView(this);
        details.addView(profile);
        String name = value(user, "fullName");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(name.isEmpty() ? "Собеседник" : name)
            .setView(details).setNegativeButton("Закрыть", null).create();
        boolean blocked = chat.optBoolean("blockedByYou");
        submit(profile, blocked ? "Разблокировать" : "Заблокировать", false, "/api/chat/block",
            () -> obj("peer", peer, "blocked", !blocked), result -> {
                dialog.dismiss();
                if (refreshVisible != null) refreshVisible.run();
            });
        if (chat.optBoolean("canReport")) {
            EditText reason = field(profile, "Причина жалобы", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            submit(profile, "Пожаловаться", false, "/api/support", () -> {
                if (!input(reason).isEmpty()) return obj("subjectId", peer, "text", "Жалоба: " + input(reason));
                message("Укажите причину жалобы.");
                return null;
            }, result -> {
                dialog.dismiss();
                message("Жалоба отправлена в поддержку.");
            });
        }
        dialog.show();
    }

    private void bubble(LinearLayout list, JSONObject item, boolean outgoing, boolean admin) {
        LinearLayout bubble = column();
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        bubble.setBackground(shape(outgoing ? PALE : WHITE, 15));
        boolean staff = "admin".equals(value(item, "sender")) || "support".equals(value(item, "sender"));
        if (staff || admin) add(bubble, text(staff ? "Поддержка" : value(item, "name"), 12, BLUE, true), 0);
        TextView content = text(value(item, "text"), 16, INK, false);
        add(bubble, content, 0);
        JSONObject training = item.optJSONObject("training");
        if (training != null) {
            add(bubble, text(trainingDate(value(training, "time")) + " · " + value(training, "price") + " ₽", 14, BLUE, true), 5);
        }
        String time = date(item.optLong("time"), "HH:mm");
        if (outgoing && !time.isEmpty()) time += value(item, "readAt").isEmpty() ? "  ✓" : "  ✓✓";
        TextView meta = text(time, 12, MUTED, false);
        meta.setGravity(Gravity.END);
        add(bubble, meta, 3);

        LinearLayout line = row();
        View reserve = new View(this);
        if (outgoing) line.addView(reserve, new LinearLayout.LayoutParams(0, 1, 0.18f));
        line.addView(bubble, new LinearLayout.LayoutParams(0, -2, 0.82f));
        if (!outgoing) line.addView(reserve, new LinearLayout.LayoutParams(0, 1, 0.18f));
        add(list, line, 7);
    }

    private void users(String filter, int number) {
        page("Пользователи", null);
        nav(0);
        LinearLayout panel = card(body);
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
            if (current.equals("pending")) submit(panel, "Одобрить анкету", true, "/api/moderation/review",
                () -> obj("id", value(user, "id"), "version", review.optInt("version"), "decision", "approved"),
                result -> previous.run());
        }
        boolean banned = user.optBoolean("banned");
        String action = banned ? "Разблокировать" : "Заблокировать";
        add(panel, button(action, false, () -> new AlertDialog.Builder(this).setTitle(action + " аккаунт?")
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
