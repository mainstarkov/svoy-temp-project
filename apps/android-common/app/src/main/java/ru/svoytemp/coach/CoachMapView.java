package ru.svoytemp.coach;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Base64;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.function.Consumer;

final class CoachMapView extends WebView {
    private static final String HOST = "appassets.androidplatform.net";
    private static final String PAGE = "https://" + HOST + "/coach-map/index.html";
    private final Runnable timeout;
    private boolean failed;
    private boolean detached;
    private boolean initializing, initialized;
    private Integer pendingRadius;

    CoachMapView(Context context, JSONArray points, boolean dark, Consumer<String> selection,
                 Runnable loadPortraits, Runnable fallback) {
        this(context,points,dark,selection,loadPortraits,fallback,null,null);
    }

    CoachMapView(Context context, JSONArray points, boolean dark, Consumer<String> selection,
                 Runnable loadPortraits, Runnable fallback, JSONObject picker,
                 Consumer<Uri> pointSelected) {
        super(context);
        timeout = () -> {
            if(detached || failed)return;
            failed=true;
            fallback.run();
        };
        getSettings().setJavaScriptEnabled(true);
        getSettings().setAllowFileAccess(false);
        getSettings().setAllowContentAccess(false);
        setContentDescription(picker==null?"Интерактивная карта тренеров":"Выбор места занятия на карте");
        setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!HOST.equals(uri.getHost())) return null;
                String name = uri.getLastPathSegment();
                if (name == null) return null;
                String mime;
                switch (name) {
                    case "winter_cap.png": mime = "image/png"; break;
                    case "index.html": mime = "text/html"; break;
                    case "map-source.js":
                    case "maplibre-gl.js": mime = "application/javascript"; break;
                    case "maplibre-gl.css": mime = "text/css"; break;
                    default: return null;
                }
                try {
                    return new WebResourceResponse(mime, "UTF-8", context.getAssets().open("coach-map/" + name));
                } catch (IOException error) {
                    return null;
                }
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (!PAGE.equals(url) || detached || failed || initializing) return;
                initializing = true;
                evaluateJavascript("setupMap(" + points + "," + dark + "," + picker + ")", result -> {
                    if (detached || failed) return;
                    initialized = true;
                    if (pendingRadius != null) radius(pendingRadius);
                    loadPortraits.run();
                });
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (request.hasGesture() && "https".equals(uri.getScheme())
                    && ("dev.2gis.ru".equals(uri.getHost()) || "2gis.ru".equals(uri.getHost())
                    || "law.2gis.ru".equals(uri.getHost()))) {
                    try { context.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, uri)); }
                    catch (android.content.ActivityNotFoundException ignored) {}
                }
                if (request.isForMainFrame() && "svoymap".equals(uri.getScheme()) && !detached) {
                    String action = uri.getHost();
                    if ("ready".equals(action)) {
                        removeCallbacks(timeout);

                    } else if ("failed".equals(action)) {
                        removeCallbacks(timeout);
                        post(timeout);
                    } else if ("point".equals(action) && pointSelected!=null) {
                        pointSelected.accept(uri);
                    } else if ("coach".equals(action)) {
                        selection.accept(uri.getLastPathSegment());
                    }
                }
                return true;
            }
        });
        loadUrl(PAGE);
        postDelayed(timeout, 30000);
    }

    void radius(int km) {
        if (detached || failed) return;
        pendingRadius = km;
        if (initialized) evaluateJavascript("if(window.setRadius)window.setRadius("+km+")",null);
    }

    void setPortrait(int index, Bitmap bitmap) {
        if (detached) return;
        float scale = Math.min(1, 64f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
        Bitmap resized = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
            Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        resized.compress(Bitmap.CompressFormat.JPEG, 82, data);
        String uri = "data:image/jpeg;base64," + Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP);
        evaluateJavascript("setPortrait(" + index + "," + JSONObject.quote(uri) + ")", null);
    }

    @Override protected void onDetachedFromWindow() {
        detached = true;
        removeCallbacks(timeout);
        stopLoading();
        super.onDetachedFromWindow();
        destroy();
    }

    @Override public boolean onTouchEvent(android.view.MotionEvent event) {
        if (getParent() != null) {
            int action = event.getActionMasked();
            getParent().requestDisallowInterceptTouchEvent(action != android.view.MotionEvent.ACTION_UP
                && action != android.view.MotionEvent.ACTION_CANCEL);
        }
        return super.onTouchEvent(event);
    }
}
