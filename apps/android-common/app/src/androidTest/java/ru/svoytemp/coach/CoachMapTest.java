package ru.svoytemp.coach;

import android.app.Instrumentation;
import android.content.Intent;
import android.net.Uri;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;

final class CoachMapTest {
    static void run(Instrumentation test,boolean online) {
        Uri link=Uri.parse(CoachActivity.twoGisPoint(55.7558,37.6176));
        if(!"2gis.ru".equals(link.getHost()) || !"55.7558,37.6176".equals(link.getLastPathSegment())
            || !"37.6176,55.7558/16".equals(link.getQueryParameter("m"))) throw new AssertionError(link);
        CoachActivity activity=(CoachActivity)test.startActivitySync(new Intent(test.getTargetContext(),
            CoachActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            JSONArray points=new JSONArray("[{\"point\":[37.6176,55.7558],\"name\":\"Тренер\",\"initials\":\"АТ\",\"exact\":true},"
                +"{\"point\":[37.81,55.76],\"name\":\"Тренер 2\",\"initials\":\"БВ\",\"exact\":false}]");
            for(boolean dark:(online?new boolean[]{false}:new boolean[]{false,true})){
                CountDownLatch ready=new CountDownLatch(1),selected=new CountDownLatch(1);
                CountDownLatch unavailable=new CountDownLatch(1);
                CoachMapView[] ref=new CoachMapView[1];
                test.runOnMainSync(()->{
                    ref[0]=new CoachMapView(activity,points,dark,
                        index->{if("0".equals(index))selected.countDown();},ready::countDown,
                        unavailable::countDown);
                    if(!online){
                        ref[0].setNetworkAvailable(false);
                        ref[0].getSettings().setBlockNetworkLoads(true);
                    }
                    activity.setContentView(ref[0]);
                });
                if(!online){
                    if(!unavailable.await(23,TimeUnit.SECONDS))throw new AssertionError("Missing connection error");
                    continue;
                }
                if(!ready.await(23,TimeUnit.SECONDS))throw new AssertionError("Map did not load");
                test.runOnMainSync(()->ref[0].evaluateJavascript(
                    "if (!!document.querySelector('.maplibregl-ctrl-attrib a[href*=\"2gis.ru\"]') === "+online+
                    " && document.querySelectorAll('.pin').length===2) document.querySelector('.pin').click()",null));
                if(!selected.await(3,TimeUnit.SECONDS))throw new AssertionError("Pin not selected");
                android.os.SystemClock.sleep(4500);
            }
        } catch(Exception e) {throw new AssertionError(e);}
        finally {test.runOnMainSync(activity::finish);}
    }
}
