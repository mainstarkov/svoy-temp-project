package ru.svoytemp.coach;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

final class CoachReportChart extends View {
    private final JSONArray days;
    private final int viewsColor, trainingColor, ink, muted;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int first, selected;
    private float startX,startY;
    private Runnable selectionListener;

    CoachReportChart(Context context,JSONArray days,int viewsColor,int trainingColor,int ink,int muted) {
        super(context);
        this.days=days;
        this.viewsColor=viewsColor;
        this.trainingColor=trainingColor;
        this.ink=ink;
        this.muted=muted;
        first=Math.max(0,days.length()-7);
        setClickable(true);
        select(days.length()-1);
    }

    String rangeLabel() {
        return visibleDays()==1?date(first):date(first)+" — "+date(first+visibleDays()-1);
    }

    void setSelectionListener(java.util.function.Consumer<String> listener,boolean totalViews) {
        String viewsLabel=totalViews?"Просмотры":"Зрители";
        selectionListener=()->listener.accept(date(selected)+" · "+viewsLabel+": "+count(selected,"views")
            +"  ·  Занятия: "+count(selected,"trainings"));
        select(selected);
    }

    int dayCount() { return days.length(); }

    java.time.LocalDate selectedDate() { return reportDate(selected); }

    java.time.LocalDate reportDate(int index) {
        return java.time.LocalDate.parse(days.optJSONObject(index).optString("day"));
    }

    void showDate(java.time.LocalDate date) {
        for (int index=0;index<days.length();index++) {
            if (!reportDate(index).equals(date)) continue;
            int weekday=date.getDayOfWeek().getValue()-1;
            first=Math.max(0,Math.min(Math.max(0,days.length()-7),index-weekday));
            select(index);
            return;
        }
    }

    private int visibleDays() { return Math.min(7,days.length()-first); }

    private int count(int index,String key) {
        JSONObject item=days.optJSONObject(index);
        return item==null?0:item.optInt(key);
    }

    private String date(int index) {
        JSONObject item=days.optJSONObject(index);
        String day=item==null?"":item.optString("day");
        return day.length()==10?day.substring(8)+"."+day.substring(5,7):day;
    }

    private void select(int index) {
        selected=index;
        setContentDescription(date(index)+" · открытий анкеты: "+count(index,"views")
            +" · занятий: "+count(index,"trainings"));
        if (selectionListener!=null) selectionListener.run();
        invalidate();
    }

    private float dp(float value) { return value*getResources().getDisplayMetrics().density; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int length=visibleDays();
        float step=getWidth()/(float)length;
        float top=dp(21), bottom=getHeight()-dp(24);
        float bar=Math.min(dp(14),step*.29f);
        int max=1;
        for (int i=first;i<first+length;i++) {
            max=Math.max(max,Math.max(count(i,"views"),count(i,"trainings")));
        }

        paint.setColor(viewsColor);
        paint.setAlpha(28);
        float highlight=(selected-first)*step;
        canvas.drawRoundRect(highlight+dp(2),top-dp(7),highlight+step-dp(2),
            getHeight()-dp(3),dp(8),dp(8),paint);
        paint.setColor(muted);
        paint.setAlpha(90);
        canvas.drawLine(0,bottom,getWidth(),bottom,paint);
        paint.setAlpha(255);

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(dp(10));
        for (int offset=0;offset<length;offset++) {
            int day=first+offset;
            float center=(offset+.5f)*step;
            drawBar(canvas,center-dp(1)-bar,bar,bottom,top,max,count(day,"views"),viewsColor,day==selected);
            drawBar(canvas,center+dp(1),bar,bottom,top,max,count(day,"trainings"),trainingColor,day==selected);
            paint.setColor(day==selected?ink:muted);
            canvas.drawText(date(day),center,bottom+dp(16),paint);
        }
    }

    private void drawBar(Canvas canvas,float x,float width,float bottom,float top,int max,int count,int color,boolean active) {
        float height=Math.max(dp(2),(bottom-top)*count/max);
        paint.setColor(color);
        paint.setAlpha(active?255:190);
        canvas.drawRoundRect(x,bottom-height,x+width,bottom,dp(3),dp(3),paint);
        paint.setColor(ink);
        if (count>0 || active) canvas.drawText(String.valueOf(count),x+width/2,bottom-height-dp(4),paint);
    }

    private void selectAt(float x) {
        int offset=(int)(x*visibleDays()/Math.max(1,getWidth()));
        int index=first+Math.max(0,Math.min(visibleDays()-1,offset));
        if (index!=selected) select(index);
    }

    @Override public boolean onHoverEvent(MotionEvent event) {
        if (event.getActionMasked()==MotionEvent.ACTION_HOVER_ENTER
            || event.getActionMasked()==MotionEvent.ACTION_HOVER_MOVE) selectAt(event.getX());
        return super.onHoverEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX=event.getX();
                startY=event.getY();
                selectAt(startX);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(event.getX()-startX)>Math.abs(event.getY()-startY)) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                selectAt(event.getX());
                return true;
            case MotionEvent.ACTION_UP:
                selectAt(event.getX());
                performClick();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override public boolean performClick() { return super.performClick(); }
}
