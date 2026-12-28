package ru.svoytemp.coach;

import android.webkit.CookieManager;

import org.json.JSONTokener;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

final class SvoyApi {
    static final class Failure extends IOException {
        final int status;
        final String code;
        Failure(int status, String message, String code) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    private final String origin;

    SvoyApi(String origin) {
        this.origin = origin;
    }

    Object json(String path, JSONObject body) throws Exception {
        byte[] response = request(path, body == null ? null : body.toString(), "application/json",body!=null&&body.has("document"));
        if (response.length == 0) return new JSONObject();
        return new JSONTokener(new String(response, StandardCharsets.UTF_8)).nextValue();
    }

    void saveAthletePhoto(JSONObject body) throws Exception {
        request("/api/athlete/photo", body.toString(), "application/json");
    }

    JSONObject completeGoogle(String code, String verifier) throws Exception {
        byte[] response=request("/api/auth/android/complete", "code=" + code + "&verifier=" + verifier,
            "application/x-www-form-urlencoded");
        return response.length==0?new JSONObject():new JSONObject(new String(response, StandardCharsets.UTF_8));
    }

    byte[] image(String path) throws Exception {
        return request(path, null, null);
    }

    private HttpURLConnection open(String path) throws IOException {
        if (!path.startsWith("/api/") && !path.equals("/auth/profiles") && !path.equals("/metro.json")
            && !path.equals("/app-updates/phone-methods.json")
            && !path.matches("/certificate/[A-Za-z0-9_-]+/[0-9]{1,2}")
            && !path.matches("/photo/[A-Za-z0-9_-]+")) {
            throw new IOException("Недоступный адрес");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(origin + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        if(PrivacyApp.token!=null && (path.startsWith("/api/")||path.startsWith("/auth/")))connection.setRequestProperty("X-Svoy-Device",PrivacyApp.token);
        connection.setRequestProperty("X-Svoy-Android-Client",BuildConfig.COACH_EDITION?"coach":"athlete");
        connection.setConnectTimeout(8000);
        boolean delivery=path.equals("/api/auth/phone/send") || path.equals("/api/account/phone/send");
        connection.setReadTimeout(delivery?32000:12000);
        String cookies = CookieManager.getInstance().getCookie(connection.getURL().toString());
        if (cookies != null) connection.setRequestProperty("Cookie", cookies);
        return connection;
    }

    HttpURLConnection events() throws IOException {
        HttpURLConnection connection = open("/api/chat/events");
        connection.setReadTimeout(35000);
        connection.setRequestProperty("Accept", "text/event-stream");
        return connection;
    }

    static void listen(HttpURLConnection connection, Runnable onUpdate) throws IOException {
        if (connection.getResponseCode() != 200) return;
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                connection.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) {
                if (line.equals("event: chat")) onUpdate.run();
            }
        }
    }

    private byte[] request(String path, String body, String contentType) throws Exception {
        return request(path,body,contentType,false);
    }

    private byte[] request(String path,String body,String contentType,boolean document) throws Exception {
        HttpURLConnection connection = open(path);
        try {
            if(document)connection.setRequestProperty("X-Svoy-Document","1");
            if (document || (path.equals("/api/athlete/photo") && body != null)) {
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(35000);
            }
            if (body != null) {
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Origin", origin);
                connection.setRequestProperty("Content-Type", contentType);
                connection.setDoOutput(true);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (java.io.OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (status >= 200 && status < 300 || status == 303 && path.equals("/api/auth/android/complete")) {
                for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
                    if ("Set-Cookie".equalsIgnoreCase(header.getKey())) {
                        for (String cookie : header.getValue()) {
                            CookieManager.getInstance().setCookie(connection.getURL().toString(), cookie);
                        }
                        CookieManager.getInstance().flush();
                    }
                }
                return status == 303 || status == 204 ? new byte[0] : read(connection.getInputStream());
            }
            String message = "Ошибка сервера (" + status + ")";
            String code = "";
            try {
                JSONObject error = new JSONObject(new String(read(connection.getErrorStream()), StandardCharsets.UTF_8));
                message = error.optString("error", message);
                code = error.optString("code");
            } catch (Exception ignored) {
                // Some gateways return an HTML error page.
            }
            throw new Failure(status, message, code);
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] read(InputStream source) throws IOException {
        if (source == null) return new byte[0];
        try (InputStream input = source; ByteArrayOutputStream result = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (result.size() + count > 12 * 1024 * 1024) throw new IOException("Ответ слишком большой");
                result.write(buffer, 0, count);
            }
            return result.toByteArray();
        }
    }
}
