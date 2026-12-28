package ru.svoytemp.coach;

import android.annotation.TargetApi;
import android.content.Context;
import android.health.connect.*;
import android.health.connect.datatypes.*;
import android.os.OutcomeReceiver;
import java.time.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/** Local aggregated totals only. No raw records, storage or network access. */
@TargetApi(34)
final class HealthTotals {
    static void read(Context context, LocalDate today, boolean energy, Consumer<Long[]> result) {
        if(energy) query(context,today,ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL,
            e->Math.round(e.getInCalories()/1000d),result);
        else query(context,today,StepsRecord.STEPS_COUNT_TOTAL,Long::longValue,result);
    }

    static void hourly(Context context,LocalDate day,Consumer<Long[]> result){
        HealthConnectManager manager=context.getSystemService(HealthConnectManager.class);
        if(manager==null){result.accept(null);return;}
        ZoneId zone=ZoneId.systemDefault();
        Instant start=day.atStartOfDay(zone).toInstant();
        Instant end=Instant.now();
        if(!end.isAfter(start)){result.accept(null);return;}
        TimeInstantRangeFilter range=new TimeInstantRangeFilter.Builder()
            .setStartTime(start).setEndTime(end).build();
        AggregateRecordsRequest<Long> request=new AggregateRecordsRequest.Builder<Long>(range)
            .addAggregationType(StepsRecord.STEPS_COUNT_TOTAL).build();
        try{
            manager.aggregateGroupByDuration(request,Duration.ofHours(1),context.getMainExecutor(),
                new OutcomeReceiver<List<AggregateRecordsGroupedByDurationResponse<Long>>,HealthConnectException>(){
                    public void onResult(List<AggregateRecordsGroupedByDurationResponse<Long>> buckets){
                        Long[] values=new Long[24];
                        for(AggregateRecordsGroupedByDurationResponse<Long> bucket:buckets){
                            ZonedDateTime local=bucket.getStartTime().atZone(zone);
                            if(!local.toLocalDate().equals(day))continue;
                            Long count=bucket.get(StepsRecord.STEPS_COUNT_TOTAL);
                            int hour=local.getHour();
                            if(count!=null)values[hour]=(values[hour]==null?0:values[hour])+count;
                        }
                        result.accept(values);
                    }
                    public void onError(HealthConnectException error){result.accept(null);}
                });
        }catch(SecurityException|IllegalStateException|UnsupportedOperationException error){result.accept(null);}
    }

    private static <T> void query(Context context,LocalDate today,AggregationType<T> type,
                                  ToLongFunction<T> convert,Consumer<Long[]> result){
        LocalDate first=today.minusDays(6);
        LocalTimeRangeFilter period=new LocalTimeRangeFilter.Builder()
            .setStartTime(first.atStartOfDay()).setEndTime(LocalDateTime.now()).build();
        AggregateRecordsRequest<T> request=new AggregateRecordsRequest.Builder<T>(period)
            .addAggregationType(type).build();
        HealthConnectManager manager=context.getSystemService(HealthConnectManager.class);
        if(manager==null){result.accept(null);return;}
        try{
            manager.aggregateGroupByPeriod(request,Period.ofDays(1),context.getMainExecutor(),
                new OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<T>>,HealthConnectException>(){
                    public void onResult(List<AggregateRecordsGroupedByPeriodResponse<T>> days){
                        Long[] values=new Long[7];
                        for(AggregateRecordsGroupedByPeriodResponse<T> day:days){
                            int i=(int)(day.getStartTime().toLocalDate().toEpochDay()-first.toEpochDay());
                            T value=day.get(type);
                            if(i>=0 && i<7 && value!=null)values[i]=convert.applyAsLong(value);
                        }
                        result.accept(values);
                    }
                    public void onError(HealthConnectException error){result.accept(null);}
                });
        }catch(SecurityException|IllegalStateException|UnsupportedOperationException error){result.accept(null);}
    }
}
