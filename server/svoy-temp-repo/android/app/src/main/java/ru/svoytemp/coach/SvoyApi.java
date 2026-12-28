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
        Failure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final String origin;

    SvoyApi(String origin) {
        this.origin = origin;
    }

    Object json(String path, JSONObject body) throws Exception {
        byte[] response = request(path, body == null ? null : body.toString(), "application/json");
        if (response.length == 0) return new JSONObject();
        return new JSONTokener(new String(response, StandardCharsets.UTF_8)).nextValue();
    }

    void completeGoogle(String code, String verifier) throws Exception {
        request("/api/auth/android/complete", "code=" + code + "&verifier=" + verifier,
            "application/x-www-form-urlencoded");
    }

    byte[] image(String path) throws Exception {
        return request(path, null, null);
    }

    private HttpURLConnection open(String path) throws IOException {
        if (!path.startsWith("/api/") && !path.equals("/auth/profiles") && !path.equals("/metro.json")
            && !path.matches("/certificate/[A-Za-z0-9_-]+/[0-2]")) {
            throw new IOException("Недоступный адрес");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(origin + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(12000);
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
        HttpURLConnection connection = open(path);
        try {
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
            try {
                message = new JSONObject(new String(read(connection.getErrorStream()), StandardCharsets.UTF_8))
                    .optString("error", message);
            } catch (Exception ignored) {
                // Some gateways return an HTML error page.
            }
            throw new Failure(status, message);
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
