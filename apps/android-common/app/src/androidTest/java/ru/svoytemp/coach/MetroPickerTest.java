package ru.svoytemp.coach;

import android.app.Instrumentation;
import android.content.Intent;
import org.json.JSONArray;

final class MetroPickerTest {
    static void run(Instrumentation test,boolean map) {
        CoachActivity activity=(CoachActivity)test.startActivitySync(new Intent(test.getTargetContext(),CoachActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        JSONArray data=new JSONArray();
        data.put(new JSONArray().put("Курская").put((Object)55.758564).put((Object)37.659039).put("Арбатско-Покровская"));
        data.put(new JSONArray().put("Курская").put((Object)55.758631).put((Object)37.661059).put("Кольцевая"));
        data.put(new JSONArray().put("Чистые пруды").put((Object)55.76499).put((Object)37.638293).put("Сокольническая"));
        data.put(new JSONArray().put("Китай-город").put((Object)55.75436).put((Object)37.633877).put("Таганско-Краснопресненская"));
        data.put(new JSONArray().put("Динамо").put((Object)55.79).put((Object)37.55).put("Замоскворецкая"));
        data.put(new JSONArray().put("Лубянка").put((Object)55.759).put((Object)37.626).put("Сокольническая"));
        CoachActivity.MetroPicker[] ref=new CoachActivity.MetroPicker[1];
        JSONArray[] saved={null};
        test.runOnMainSync(()->{
            CoachActivity.MetroPicker picker=activity.new MetroPicker(data,new JSONArray(),false,!map,s->saved[0]=s);
            ref[0]=picker;
            picker.show();
            android.location.Location point=new android.location.Location("test");
            point.setLatitude(55.7585);point.setLongitude(37.646);point.setAccuracy(25);
            point.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
            picker.locating=true;picker.onLocationChanged(point);
            if(picker.metres.size()!=5||picker.nearest.size()!=4)throw new AssertionError("incorrect nearest list");
            CoachActivity.MetroPicker.StationRow row=(CoachActivity.MetroPicker.StationRow)picker.adapter.getView(1,null,picker.results);
            android.widget.CheckBox box=row.check;
            box.performClick();
            if(!box.isChecked()||saved[0]!=null||!picker.dialog.isShowing())throw new AssertionError("early exit");
            box.performClick();
            if(box.isChecked()||!picker.picked.isEmpty())throw new AssertionError("uncheck");
            for(int i=1;i<=3;i++)picker.adapter.getView(i,null,picker.results).performClick();
        });
        test.waitForIdleSync();
        if(!map && test instanceof WidgetTest){
            android.os.SystemClock.sleep(900);
            ((WidgetTest)test).capture("metroList");
        }
        if(map){test.runOnMainSync(ref[0]::openScheme);android.os.SystemClock.sleep(17000);}else android.os.SystemClock.sleep(3500);
        test.runOnMainSync(()->{
            CoachActivity.MetroPicker picker=ref[0];
            if(picker.chosen.getChildCount()!=3)throw new AssertionError("tray");
            picker.chosen.getChildAt(2).performClick();
            if(picker.picked.size()!=2)throw new AssertionError("remove");
            picker.adapter.getView(3,null,picker.results).performClick();
            picker.query.setText("Динамо");
            if(picker.adapter.getCount()!=1||picker.adapter.getItem(0)!=data.optJSONArray(4))throw new AssertionError("outside radius");
            picker.query.setText("Китай");
            if(picker.picked.size()!=3)throw new AssertionError("lost stations");
            picker.apply.performClick();
            if(saved[0]==null||saved[0].length()!=3||!saved[0].optJSONObject(0).optString("name").equals("Курская"))throw new AssertionError("wrong order");
            activity.finish();
        });
    }
}
