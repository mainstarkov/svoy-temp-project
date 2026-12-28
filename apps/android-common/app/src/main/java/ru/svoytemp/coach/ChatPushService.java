package ru.svoytemp.coach;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

final public class ChatPushService extends FirebaseMessagingService {
    static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("chat_push", MODE_PRIVATE);
    }

    @Override public void onNewToken(String token) {
        settings(this).edit().remove("registeredToken").apply();
        ReleaseAlert.prefs(this).edit().remove("subscriptionBuild").apply();
        ReleaseAlert.subscribe(this);
    }

    @Override public void onMessageReceived(RemoteMessage message) {
        if (message.getData().containsKey("release")) {
            if (!ReleaseAlert.enabled(this) || !ReleaseAlert.EDITION.equals(message.getData().get("release")))return;
            try {
                int version=Integer.parseInt(message.getData().get("version"));
                if (version<=BuildConfig.VERSION_CODE || ReleaseAlert.hidden(this,version))return;
                // Show the alert before any network call. URLs and notes come only from the app origin.
                ReleaseAlert.signal(this,ReleaseAlert.EDITION,version);
                org.json.JSONObject latest=CoachActivity.readAppUpdate(ReleaseAlert.ORIGIN,ReleaseAlert.EDITION);
                if (latest.optInt("versionCode")>=version)ReleaseAlert.receive(this,latest);
            } catch (Exception unavailable) {
                ReleaseJob.schedule(this);
            }
            return;
        }
        String recipient = message.getData().get("recipient");
        if (recipient != null && recipient.equals(settings(this).getString("recipient", ""))) {
            boolean coach = BuildConfig.COACH_EDITION;
            String origin = coach ? "https://coach.svtp.duckdns.org" : "https://svtp.duckdns.org";
            try {
                org.json.JSONArray chats = (org.json.JSONArray) new SvoyApi(origin).json("/api/chats", null);
                if (!recipient.equals(settings(this).getString("recipient", ""))) return;
                int unread = ChatNotificationJob.unreadCount(chats);
                if (unread == 0) ChatNotificationJob.updateBadge(this, coach, 0);
                else ChatNotificationJob.notifyMessage(this, coach, unread);
            } catch (Exception offline) {
                ChatNotificationJob.schedule(this, origin);
            }
        }
    }
}
