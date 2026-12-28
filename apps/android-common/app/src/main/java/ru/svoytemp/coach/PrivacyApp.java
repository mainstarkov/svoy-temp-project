package ru.svoytemp.coach;

import android.app.Application;
import android.content.SharedPreferences;
import android.provider.Settings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

public final class PrivacyApp extends Application {
    static final String VERSION="2026-12-21.1";
    static volatile String token;
    @Override public void onCreate(){
        super.onCreate();
        if(android.os.Process.myUid()!=getApplicationInfo().uid)return;
        restoreConsent();
    }
    void restoreConsent(){
        if(token!=null || !getSystemService(android.os.UserManager.class).isUserUnlocked())return;
        if(VERSION.equals(prefs().getString("accepted",null)))prepareToken();
    }
    private SharedPreferences prefs(){return getSharedPreferences("svoy_privacy",MODE_PRIVATE);}
    void reset(){
        prefs().edit().remove("accepted").apply();
        token=null;
    }
    void accept(){
        prefs().edit().putString("accepted",VERSION).apply();
        prepareToken();
    }
    private void prepareToken(){
        String scoped=Settings.Secure.getString(getContentResolver(),Settings.Secure.ANDROID_ID);
        if(scoped==null||scoped.isEmpty()||"9774d56d682e549c".equals(scoped)){
            scoped=prefs().getString("installation",null);
            if(scoped==null){
                scoped=UUID.randomUUID().toString();
                prefs().edit().putString("installation",scoped).apply();
            }
        }
        try{
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(("svoytemp:v1:"+scoped).getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder();
            for(byte b:digest)result.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
            token=result.toString();
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
