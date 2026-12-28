package ru.svoytemp.coach;
public class WidgetTest extends android.app.Instrumentation {
    boolean dashboard,catalog;
    boolean authFlow,sports,basic,flow;
    boolean release,metro,map,city,pin,homeMap,phoneMap; public void onCreate(android.os.Bundle args){dashboard=args!=null&&"yes".equals(args.getString("dashboard"));catalog=args!=null&&"yes".equals(args.getString("catalog"));authFlow=args!=null&&"yes".equals(args.getString("authFlow"));sports=args!=null&&"yes".equals(args.getString("sports"));basic=args!=null&&"yes".equals(args.getString("basic"));flow=args!=null&&"yes".equals(args.getString("flow"));phoneMap=args!=null&&"yes".equals(args.getString("phoneMap"));homeMap=args!=null&&"yes".equals(args.getString("homeMap"));pin=args!=null&&"yes".equals(args.getString("pin"));city=args!=null&&"yes".equals(args.getString("city"));map=args!=null&&"yes".equals(args.getString("map"));metro=args!=null&&"yes".equals(args.getString("metro"));release=args!=null&&args.getBoolean("release");start();}
    public void onStart(){if(catalog)testCatalog();else if(dashboard)testDashboard();else if(authFlow)testAuthFlow();else if(sports)testSports();else if(basic)testBasic();else if(flow||homeMap||phoneMap)testHomeMap();else if(pin)testPicker();else if(city)CoachMapTest.run(this,map);else if(metro)MetroPickerTest.run(this,map);else if(release)testRelease();else{testWidget();testPicker();}finish(-1,new android.os.Bundle());}
    void capture(String name){
        android.graphics.Bitmap image=getUiAutomation().takeScreenshot();
        try(java.io.OutputStream out=getTargetContext().openFileOutput(name+".png",0)){
            image.compress(android.graphics.Bitmap.CompressFormat.PNG,95,out);
        }catch(Exception e){throw new AssertionError(e);}
        finally{image.recycle();}
    }

    private android.view.View find(android.view.View root,String label){
        java.util.ArrayList<android.view.View> hits=new java.util.ArrayList<>();
        root.findViewsWithText(hits,label,android.view.View.FIND_VIEWS_WITH_TEXT);
        for(android.view.View hit:hits)if(hit.isShown())return hit;
        throw new AssertionError(label);
    }
    private android.widget.EditText firstInput(android.view.View view){
        if(view instanceof android.widget.EditText)return (android.widget.EditText)view;
        if(view instanceof android.view.ViewGroup){
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                android.widget.EditText input=firstInput(group.getChildAt(i));
                if(input!=null)return input;
            }
        }
        return null;
    }
    private void testAuthFlow(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        android.view.View root=a.getWindow().getDecorView();
        runOnMainSync(()->{
            try{
                java.lang.reflect.Method entry=CoachActivity.class.getDeclaredMethod(BuildConfig.COACH_EDITION?"coachEntry":"athleteEntry");
                entry.setAccessible(true);
                entry.invoke(a);
                find(root,"Создать аккаунт").performClick();
                find(root,"Уже есть аккаунт? Войти").performClick();
                android.widget.EditText email=firstInput(root);
                email.setText("bad");
                find(root,"Получить код").performClick();
                if(email.getError()==null)throw new AssertionError("Invalid address");
                email.setText("test@example.org");
                find(root,"Создать аккаунт").performClick();
                find(root,"test@example.org");
                java.lang.reflect.Method mail=CoachActivity.class.getDeclaredMethod("mailCode",org.json.JSONObject.class,Runnable.class);
                mail.setAccessible(true);
                mail.invoke(a,new org.json.JSONObject().put("email","test@example.org").put("resendAt",System.currentTimeMillis()+60000),(Runnable)()->{});
                if(find(root,"Повторить через").isEnabled())throw new AssertionError("Early resend");
                android.widget.EditText code=firstInput(root);
                code.setText("12");
                code.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                if(code.getError()==null)throw new AssertionError("Short code");
            }catch(Exception e){throw new AssertionError(e);}
        });
        android.os.SystemClock.sleep(700);
        capture("authFlow");
        runOnMainSync(a::finish);
    }

    private void testSports(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        android.view.View root=a.getWindow().getDecorView();
        runOnMainSync(()->{
            try{
                java.lang.reflect.Field role=CoachActivity.class.getDeclaredField("role");
                role.setAccessible(true);
                role.set(a,java.lang.Enum.valueOf(role.getType().asSubclass(Enum.class),"ATHLETE"));
                java.lang.reflect.Method method=CoachActivity.class.getDeclaredMethod("pickSport");
                method.setAccessible(true);
                method.invoke(a);
            }catch(Exception e){throw new AssertionError(e);}
        });
        android.os.SystemClock.sleep(1200);
        capture("sports");
        runOnMainSync(()->{
            android.widget.ListView list=(android.widget.ListView)find(root,"Бокс").getParent();
            if(list.getCount()<368)throw new AssertionError(list.getCount());
            android.widget.LinearLayout panel=(android.widget.LinearLayout)list.getParent();
            android.widget.EditText query=null;
            for(int i=0;i<panel.getChildCount();i++)if(panel.getChildAt(i) instanceof android.widget.EditText)query=(android.widget.EditText)panel.getChildAt(i);
            query.setText("пинг-понг");
            if(list.getCount()!=1||!"Настольный теннис".equals(list.getItemAtPosition(0)))throw new AssertionError("alias");
            query.setText("мой спорт");
            find(root,"Ничего не найдено").performClick();
        });
        android.os.SystemClock.sleep(800);
        capture("custom");
        runOnMainSync(a::finish);
    }

    private void awaitLabel(android.view.View root,String label){
        long until=android.os.SystemClock.uptimeMillis()+6000;
        boolean[] found={false};
        do {
            runOnMainSync(()->{
                try{find(root,label);found[0]=true;}catch(AssertionError ignored){}
            });
            if(found[0])return;
            android.os.SystemClock.sleep(60);
        }while(android.os.SystemClock.uptimeMillis()<until);
        throw new AssertionError(label);
    }
    private void testBasic(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        android.view.View root=a.getWindow().getDecorView();
        for(String edition:new String[]{"ATHLETE","COACH"}){
            runOnMainSync(()->{
                try{
                    java.lang.reflect.Field role=CoachActivity.class.getDeclaredField("role");
                    role.setAccessible(true);
                    role.set(a,java.lang.Enum.valueOf(role.getType().asSubclass(Enum.class),edition));
                    java.lang.reflect.Field state=CoachActivity.class.getDeclaredField("state");
                    state.setAccessible(true);
                    org.json.JSONObject person=new org.json.JSONObject().put("firstName","Иван").put("lastName","Иванов").put("sport","Бокс").put("preferredMetro","Динамо").put("place","Динамо").put("birthYear",1990);
                    person.put("metroStops",new org.json.JSONArray()
                        .put(new org.json.JSONObject().put("name","Каширская").put("line","Замоскворецкая"))
                        .put(new org.json.JSONObject().put("name","Каширская").put("line","Большая кольцевая линия")));
                    state.set(a,new org.json.JSONObject().put("user",person).put("ownCoach",person));
                    java.lang.reflect.Method method=CoachActivity.class.getDeclaredMethod("basicProfile",boolean.class,boolean.class);
                    method.setAccessible(true);
                    method.invoke(a,true,false);
                }catch(Exception e){throw new AssertionError(e);}
            });
            android.os.SystemClock.sleep(900);
            capture("basic"+edition);
            int i=0;
            for(String label:new String[]{"Далее · Год рождения","Далее · Спорт","Далее · Метро","Проверить данные"}){
                runOnMainSync(()->find(root,label).performClick());
                String expected="Шаг "+(++i+1)+" из 5";
                boolean[] ok={false};
                for(int n=0;n<80&&!ok[0];n++){
                    android.os.SystemClock.sleep(125);
                    runOnMainSync(()->{try{find(root,expected);ok[0]=true;}catch(AssertionError ignored){}});
                }
                if(!ok[0])throw new AssertionError(expected);
                if(i==3){
                    awaitLabel(root,"60%");
                    runOnMainSync(()->{
                        android.view.ViewGroup items=(android.view.ViewGroup)find(root,"Основная").getParent().getParent().getParent();
                        if(items.getChildCount()!=2)throw new AssertionError("Two lines expected");
                        android.view.ViewGroup first=(android.view.ViewGroup)items.getChildAt(0);
                        first.getChildAt(first.getChildCount()-1).performClick();
                        if(items.getChildCount()!=1)throw new AssertionError("Remove only one line");
                        find(root,"Основная");
                        find(root,"Каширская");
                    });
                }
            }
            awaitLabel(root,"80%");
            capture("check"+edition);
            runOnMainSync(()->{find(root,"Сохранить профиль");find(root,"ФИО · Иванов Иван").performClick();find(root,"Имя");});
        }
        runOnMainSync(a::finish);
    }

    private void testDashboard(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        boolean coach=BuildConfig.COACH_EDITION;
        for(String scenario:new String[]{"empty","booked","replies","ready"}){
            runOnMainSync(()->{
                try{
                    java.lang.reflect.Field role=CoachActivity.class.getDeclaredField("role");
                    role.setAccessible(true);
                    role.set(a,Enum.valueOf(role.getType().asSubclass(Enum.class),coach?"COACH":"ATHLETE"));
                    org.json.JSONObject user=new org.json.JSONObject().put("id",coach?"b":"a").put("name","Виктор Иванов");
                    java.lang.reflect.Field account=CoachActivity.class.getDeclaredField("account");
                    account.setAccessible(true);
                    account.set(a,user);
                    org.json.JSONObject state=new org.json.JSONObject().put("user",user);
                    org.json.JSONObject teacher=new org.json.JSONObject().put("id","b").put("name","Анна Соколова").put("sport","Бокс").put("place","Динамо");
                    state.put("coaches",new org.json.JSONArray().put(teacher));
                    if(coach&&!"empty".equals(scenario)){
                        state.put("ownCoach",teacher);
                        state.put("review",new org.json.JSONObject().put("status","approved"));
                    }
                    org.json.JSONArray items=new org.json.JSONArray();
                    org.json.JSONObject booking=new org.json.JSONObject().put("athleteId","a").put("coachId","b")
                        .put("time",java.time.Instant.now().plusSeconds(4000).toString()).put("athleteName","Виктор Иванов")
                        .put("status","confirmed").put("durationMinutes",60).put("sport","Бокс");
                    if("booked".equals(scenario)||"replies".equals(scenario))items.put(booking);
                    if("replies".equals(scenario)){
                        items.put(new org.json.JSONObject(booking.toString()).put("status","pending"));
                        items.put(new org.json.JSONObject(booking.toString()).put("status","pending").put("time",java.time.Instant.EPOCH.toString()));
                    }
                    state.put("bookings",items);
                    java.lang.reflect.Field data=CoachActivity.class.getDeclaredField("state");
                    data.setAccessible(true);
                    data.set(a,state);
                    java.lang.reflect.Method home=CoachActivity.class.getDeclaredMethod("home");
                    home.setAccessible(true); home.invoke(a);
                }catch(Exception e){throw new AssertionError(e);}
            });
            android.os.SystemClock.sleep(650);
            capture("screen-"+scenario);
            runOnMainSync(()->{
                android.view.View root=a.getWindow().getDecorView();
                find(root,"Мои тренировки");
                find(root,"Расписание");
                find(root,"На карте");
                if(coach){
                    String action=scenario.equals("empty")?"Создать анкету":scenario.equals("replies")?"Разобрать заявки":
                        scenario.equals("booked")?"Детали тренировки":"Открыть календарь";
                    if(!find(root,action).isClickable())throw new AssertionError(action);
                    if(scenario.equals("replies")){
                        find(root,"1 заявка");
                        java.util.ArrayList<android.view.View> duplicate=new java.util.ArrayList<>();
                        root.findViewsWithText(duplicate,"Ждут вашего ответа · 1",android.view.View.FIND_VIEWS_WITH_TEXT);
                        if(!duplicate.isEmpty())throw new AssertionError("Duplicate reply prompt");
                    }
                }else{
                    if(!find(root,"Посмотреть тренеров").isClickable())throw new AssertionError("Directory unavailable");
                    if(scenario.equals("replies"))find(root,"Ждут вашего ответа · 1");
                    if(scenario.equals("booked"))find(root,"Анна Соколова");
                }
            });
        }

        runOnMainSync(a::finish);
    }

    private boolean clickLabel(android.view.View target){
        while(!target.isClickable() && target.getParent() instanceof android.view.View)
            target=(android.view.View)target.getParent();
        return target.isClickable() && target.performClick();
    }

    private void testCatalog(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(()->{
            try{
                java.lang.reflect.Field role=CoachActivity.class.getDeclaredField("role");
                role.setAccessible(true);
                role.set(a,Enum.valueOf(role.getType().asSubclass(Enum.class),"ATHLETE"));
                java.lang.reflect.Field account=CoachActivity.class.getDeclaredField("account");
                account.setAccessible(true);
                account.set(a,new org.json.JSONObject().put("id","qa"));
                java.lang.reflect.Field data=CoachActivity.class.getDeclaredField("state");
                data.setAccessible(true);
                data.set(a,new org.json.JSONObject().put("user",new org.json.JSONObject().put("id","qa")));
                java.lang.reflect.Field all=CoachActivity.class.getDeclaredField("showAllTrainers");
                all.setAccessible(true);
                all.setBoolean(a,true);
                java.util.ArrayList<org.json.JSONObject> coaches=new java.util.ArrayList<>();
                coaches.add(new org.json.JSONObject().put("id","one").put("name","Анна Тест").put("sport","Бокс").put("years",7));
                coaches.add(new org.json.JSONObject().put("id","two").put("name","Иван Тест").put("sport","Йога"));
                a.getSharedPreferences("favorite_coaches",0).edit().putBoolean("qa:one",true).apply();
                android.widget.LinearLayout results=new android.widget.LinearLayout(a);
                results.setOrientation(android.widget.LinearLayout.VERTICAL);
                a.setContentView(results);
                java.lang.reflect.Method render=CoachActivity.class.getDeclaredMethod("showCatalogPage",android.widget.LinearLayout.class,int[].class,java.util.List.class);
                render.setAccessible(true);
                int[] page={0};
                render.invoke(a,results,page,coaches);
                java.util.ArrayList<android.view.View> hits=new java.util.ArrayList<>();
                results.findViewsWithText(hits,"Анна Тест",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(hits.size()!=1)throw new AssertionError("Favorite duplicated "+hits.size());
                hits.clear();
                results.findViewsWithText(hits,"Избранные тренеры",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(hits.size()!=1)throw new AssertionError("Favorite section");
                android.view.View remove=findDescription(results,"Убрать из избранного Анна Тест");
                if(remove==null||!remove.performClick())throw new AssertionError("Favorite removal");
                hits.clear();
                results.findViewsWithText(hits,"Избранные тренеры",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(!hits.isEmpty())throw new AssertionError("Empty favorite section");
                hits.clear();
                results.findViewsWithText(hits,"Анна Тест",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(hits.size()!=1)throw new AssertionError("Coach lost after removal");
                hits.clear();
                results.findViewsWithText(hits,"Опыт · 7 лет",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(hits.size()!=1)throw new AssertionError("Experience absent");
            }catch(Exception e){throw new AssertionError(e);}
        });
        runOnMainSync(a::finish);
    }

    private android.view.View findDescription(android.view.View root,String value){
        if(value.contentEquals(root.getContentDescription()==null?"":root.getContentDescription()))return root;
        if(root instanceof android.view.ViewGroup){
            android.view.ViewGroup group=(android.view.ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                android.view.View found=findDescription(group.getChildAt(i),value);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private void testHomeMap(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(()->{
            try {
                java.lang.reflect.Field role=CoachActivity.class.getDeclaredField("role");
                role.setAccessible(true);
                role.set(a,java.lang.Enum.valueOf(role.getType().asSubclass(Enum.class),phoneMap?"COACH":"ATHLETE"));
                if(phoneMap){
                    java.lang.reflect.Field api=CoachActivity.class.getDeclaredField("api");
                    api.setAccessible(true);
                    api.set(a,new SvoyApi("https://coach.svtp.duckdns.org"));
                    java.lang.reflect.Method phone=CoachActivity.class.getDeclaredMethod("coachPhoneNumber",Runnable.class,Runnable.class);
                    phone.setAccessible(true);
                    phone.invoke(a,(Runnable)()->{},null);
                    return;
                }
                if(flow){
                    java.lang.reflect.Field account=CoachActivity.class.getDeclaredField("account");
                    account.setAccessible(true);
                    account.set(a,new org.json.JSONObject());
                }
                java.lang.reflect.Method method=CoachActivity.class.getDeclaredMethod("home");
                method.setAccessible(true);
                method.invoke(a);
            } catch(Exception e){throw new AssertionError(e);}
        });
        if(flow){
            android.os.SystemClock.sleep(1200);
            capture("home");
            runOnMainSync(()->{
                android.view.View root=a.getWindow().getDecorView();
                for(String label:new String[]{"Главная","Активность","Чаты","Профиль","Настройки","Расписание","Заявки на тренировку","По району"}){
                    java.util.ArrayList<android.view.View> hits=new java.util.ArrayList<>();
                    root.findViewsWithText(hits,label,android.view.View.FIND_VIEWS_WITH_TEXT);
                    if(hits.isEmpty())throw new AssertionError(label);
                    if(label.equals("По району")&&!clickLabel(hits.get(0)))throw new AssertionError("search");
                }
            });
            android.os.SystemClock.sleep(900);
            capture("sport");
            runOnMainSync(a::finish);
            return;
        }

        if(phoneMap){
            java.util.concurrent.CountDownLatch checked=new java.util.concurrent.CountDownLatch(1);
            for(int i=0;i<48&&checked.getCount()!=0;i++){
                android.os.SystemClock.sleep(500);
                runOnMainSync(()->{
                    java.util.ArrayList<android.view.View> matches=new java.util.ArrayList<>();
                    a.getWindow().getDecorView().findViewsWithText(matches,"SMS временно недоступны",android.view.View.FIND_VIEWS_WITH_TEXT);
                    if(!matches.isEmpty()&&!matches.get(0).isEnabled())checked.countDown();
                });
            }
            android.os.SystemClock.sleep(1000);
            capture("methods");
        }else android.os.SystemClock.sleep(3500);
        runOnMainSync(()->{
            java.util.ArrayList<android.view.View> matches=new java.util.ArrayList<>();
            if(phoneMap){
                a.getWindow().getDecorView().findViewsWithText(matches,"SMS временно недоступны",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(matches.isEmpty()||matches.get(0).isEnabled())throw new AssertionError("SMS status");
                matches.clear();
            }
            a.getWindow().getDecorView().findViewsWithText(matches,phoneMap?"Карта Москвы · 2ГИС":"На карте",android.view.View.FIND_VIEWS_WITH_TEXT);
            if(matches.isEmpty()||!clickLabel(matches.get(0)))throw new AssertionError("map button");
        });
        java.util.concurrent.CountDownLatch loaded=new java.util.concurrent.CountDownLatch(1);
        for(int i=0;i<40&&loaded.getCount()!=0;i++){
            android.os.SystemClock.sleep(800);
            runOnMainSync(()->{
                CoachMapView map=a.getWindow().getDecorView().findViewWithTag("interactive-coach-map");
                if(map!=null)map.evaluateJavascript("document.getElementById('status')?.hidden===true",v->{if("true".equals(v))loaded.countDown();});
            });
        }
        if(loaded.getCount()!=0){capture("coachMap");throw new AssertionError("Home map unavailable");}
        android.os.SystemClock.sleep(5000);
        if(homeMap){
            capture("coachMap");
            runOnMainSync(()->{
                CoachMapView map=a.getWindow().getDecorView().findViewWithTag("interactive-coach-map");
                map.evaluateJavascript("document.querySelector('.pin.demo img')?.click()",null);
            });
            android.os.SystemClock.sleep(2200);
            capture("coachExample");
        }
        if(phoneMap){
            capture("moscow");
            runOnMainSync(()->{
                CoachMapView map=a.getWindow().getDecorView().findViewWithTag("interactive-coach-map");
                int[] pos=new int[2];
                map.getLocationOnScreen(pos);
                android.util.Log.i("MapQA","Map height "+map.getHeight());
            });
            android.util.DisplayMetrics dm=a.getResources().getDisplayMetrics();
            long now=android.os.SystemClock.uptimeMillis();
            for(int action:new int[]{0,1})sendPointerSync(android.view.MotionEvent.obtain(now,now+action*50,action,dm.widthPixels*.46f,dm.heightPixels*.45f,0));
            android.os.SystemClock.sleep(1900);
            capture("point");
            runOnMainSync(()->{
                java.util.ArrayList<android.view.View> matches=new java.util.ArrayList<>();
                a.getWindow().getDecorView().findViewsWithText(matches,"Открыть точку в 2ГИС",android.view.View.FIND_VIEWS_WITH_TEXT);
                if(matches.isEmpty())throw new AssertionError("map tap");
            });
        }
        runOnMainSync(a::finish);
    }
    private void touch(android.view.View preview,long start,int ms,int action,int x,int y){
        android.view.MotionEvent event=android.view.MotionEvent.obtain(start,start+ms,action,x,y,0);
        preview.dispatchTouchEvent(event);
        event.recycle();
    }

    private void testSectionPulls(CoachActivity a){
        SectionScroll list=new SectionScroll(a);
        android.view.View content=new android.view.View(a);
        content.setMinimumHeight(2400);
        list.addView(content,new android.widget.ScrollView.LayoutParams(-1,2400));
        int[] navigated={-1};
        list.sections(new String[]{"Главная","Активность","Чаты","Профиль","Настройки"},1,i->navigated[0]=i);
        list.measure(android.view.View.MeasureSpec.makeMeasureSpec(780,1073741824),
            android.view.View.MeasureSpec.makeMeasureSpec(1200,1073741824));
        list.layout(0,0,780,1200);
        long t=android.os.SystemClock.uptimeMillis();
        list.scrollTo(0,200);
        touch(list,t,0,0,400,900);
        touch(list,t,50,2,400,780);
        touch(list,t,100,2,400,320);
        touch(list,t,200,1,400,220);
        if(navigated[0]!=-1 || list.getScrollY()<=200)throw new AssertionError("Normal scroll "+list.getScrollY()+" tab "+navigated[0]);
        list.scrollTo(0,1200);
        touch(list,t+300,0,0,400,900);
        touch(list,t+300,100,2,400,800);
        touch(list,t+300,150,1,400,800);
        if(navigated[0]!=-1)throw new AssertionError("Short pull");
        touch(list,t+500,0,0,400,900);
        touch(list,t+500,100,2,400,200);
        touch(list,t+500,180,3,400,200);
        if(navigated[0]!=-1)throw new AssertionError("Cancelled pull");
        touch(list,t+800,0,0,400,900);
        touch(list,t+800,100,2,400,200);
        touch(list,t+800,180,1,400,200);
        if(navigated[0]!=2)throw new AssertionError("Bottom to next");
        list.scrollTo(0,0);
        touch(list,t+1100,0,0,400,200);
        touch(list,t+1100,110,2,400,900);
        touch(list,t+1100,180,1,400,900);
        if(navigated[0]!=0)throw new AssertionError("Top to previous");
    }

    private void testWidgetGestures(CoachActivity a){
        WidgetPreview preview=new WidgetPreview(a,new android.widget.TextView(a));
        android.view.View sample=TempoWidget.preview(a,2,0).apply(a,preview);
        preview.addView(sample);
        preview.bind(sample);
        preview.measure(android.view.View.MeasureSpec.makeMeasureSpec(720,1073741824),
                android.view.View.MeasureSpec.makeMeasureSpec(360,1073741824));
        preview.layout(0,0,720,360);
        android.widget.ViewFlipper pages=sample.findViewById(R.id.tw_pages);
        long t=android.os.SystemClock.uptimeMillis();
        touch(preview,t,0,0,540,160);
        touch(preview,t,80,2,480,160);
        touch(preview,t,140,2,300,160);
        if(android.animation.ValueAnimator.areAnimatorsEnabled() &&
                (pages.getChildAt(0).getTranslationX()>=-100 || pages.getChildAt(1).getTranslationX()<=0))
            throw new AssertionError("Preview should follow the drag before release");
        touch(preview,t,180,1,290,160);
        if(preview.selectedPage()!=1)throw new AssertionError("Forward swipe");
        touch(preview,t+300,0,0,300,160);
        touch(preview,t+300,100,2,520,160);
        touch(preview,t+300,170,3,580,160);
        if(preview.selectedPage()!=1)throw new AssertionError("Cancelled drag");
        touch(preview,t+600,0,0,300,160);
        touch(preview,t+600,100,2,360,160);
        touch(preview,t+600,300,1,360,160);
        if(preview.selectedPage()!=1)throw new AssertionError("Accidental short drag");
        touch(preview,t+1000,0,0,300,160);
        touch(preview,t+1000,15,2,350,160);
        touch(preview,t+1000,32,1,410,160);
        if(preview.selectedPage()!=0)throw new AssertionError("Quick flick");
        preview.move(-1);
        if(preview.selectedPage()!=2)throw new AssertionError("Previous wraps");
        preview.move(1);
        if(pages.getDisplayedChild()!=0)throw new AssertionError("Rapid reversal");
    }

    public void testWidget(){
        android.app.Instrumentation inst=this;
        android.content.Context c=inst.getTargetContext();
        CoachActivity a=(CoachActivity)inst.startActivitySync(new android.content.Intent(c,CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        inst.runOnMainSync(()->{
            testSectionPulls(a);
            testWidgetGestures(a);
            long now=java.time.Instant.parse("2026-12-20T08:00:00Z").toEpochMilli();
            long start=now+27000000L, end=start+3600000L;
            String slots=start+","+end+";"+(start+86400000L)+","+(end+86400000L)+";";
            if(!TempoWidget.next(slots,now).equals("Сегодня 18:30")||
                !TempoWidget.next(slots,start).equals("До 19:30")||
                !TempoWidget.next(slots,end).equals("Завтра 18:30")||
                !TempoWidget.next(slots,end+86400000L).equals("Нет записей"))throw new AssertionError();
            android.content.SharedPreferences prefs=c.getSharedPreferences("coach_overview_widget",0);
            prefs.edit().putString("details","{\""+start+"\":[\"Бег\",60]}").putString("slots",slots).putInt("pending",3).putInt("unread",5).apply();
            if(!TempoWidget.plural(1,"1","2","5").equals("1") ||
               !TempoWidget.plural(12,"1","2","5").equals("5") ||
               !TempoWidget.plural(32,"1","2","5").equals("2"))throw new AssertionError("Count label");
            for(int[] size:new int[][]{{320,160},{160,160},{320,64},{110,110},{220,40},{260,110},{115,44},{144,274},{280,258},{372,94}}){
                int w=size[0], h=size[1];
                android.view.View v=TempoWidget.views(c,w,h,now,false).apply(a,null);
                android.widget.ViewFlipper flipper=v.findViewById(R.id.tw_pages);
                if(flipper.isAutoStart() || flipper.getChildCount()!=3)throw new AssertionError("Manual mode");
                flipper.setInAnimation(null);
                flipper.setOutAnimation(null);
                float scale=c.getResources().getDisplayMetrics().density;
                int px=Math.round(w*scale), py=Math.round(h*scale);
                for(int i=0;i<3;i++){
                    flipper.setDisplayedChild(i);
                    v.measure(android.view.View.MeasureSpec.makeMeasureSpec(px,1073741824),android.view.View.MeasureSpec.makeMeasureSpec(py,1073741824));
                    v.layout(0,0,px,py);
                    android.view.View button=v.findViewById(new int[]{R.id.tw_next0,R.id.tw_next1,R.id.tw_next2}[i]);
                    if(button.getWidth()<=0 || button.getHeight()<=0)throw new AssertionError("Hidden controls");
                    android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(px,py,android.graphics.Bitmap.Config.ARGB_8888);
                    v.draw(new android.graphics.Canvas(image));
                    try(java.io.OutputStream out=c.openFileOutput("card"+w+"x"+h+"-"+i+".png",0)){
                        image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                    }catch(Exception e){throw new AssertionError(e);}
                    if(i==0 && (w==320 || w==160)){
                        try(java.io.OutputStream out=c.openFileOutput("sample"+w+"x"+h+".webp",0)){
                            image.compress(android.graphics.Bitmap.CompressFormat.WEBP,94,out);
                        }catch(Exception e){throw new AssertionError(e);}
                    }
                    image.recycle();
                }
            }
            for(int width:new int[]{300,160,320}){
                android.view.View v=TempoWidget.views(c,width,width==300?64:160,now).apply(a,null);
                android.widget.ViewFlipper flipper=v.findViewById(R.id.tw_pages);
                flipper.setInAnimation(null);
                flipper.setOutAnimation(null);
                flipper.showPrevious();
                if(flipper.getDisplayedChild()!=2)throw new AssertionError();
                flipper.showNext();
                if(flipper.getDisplayedChild()!=0)throw new AssertionError();
                if(width==320)flipper.showPrevious();
                if(width==300)flipper.showNext();
                float scale=c.getResources().getDisplayMetrics().density;
                int w=Math.round(width*scale),h=Math.round((width==300?64:160)*scale);
                v.measure(android.view.View.MeasureSpec.makeMeasureSpec(w,1073741824),android.view.View.MeasureSpec.makeMeasureSpec(h,1073741824));
                v.layout(0,0,w,h);
                android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888);
                v.draw(new android.graphics.Canvas(image));
                for(int id:new int[]{R.id.tw_a,R.id.tw_b,R.id.tw_c})if(!v.findViewById(id).isClickable())throw new AssertionError();
                try(java.io.OutputStream out=c.openFileOutput("widget"+width+".png",0)){
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
                }catch(Exception e){throw new AssertionError(e);}
            }
            prefs.edit().putString("slots","").putInt("pending",2).apply();
            android.view.View empty=TempoWidget.views(c,160,160,now,false).apply(a,null);
            String expected=BuildConfig.COACH_EDITION?"Открыть расписание":"Открыть заявки";
            if(!empty.findViewById(R.id.tw_a).getContentDescription().toString().contains(expected))
                throw new AssertionError("No training: "+expected);
            int original=TempoWidget.interval(c);
            boolean enabled=TempoWidget.rotates(c);
            try{
                for(int delay:new int[]{15,30,60,99}){
                    TempoWidget.setRotation(c,true,delay);
                    android.view.View sample=TempoWidget.views(c,300,64,now).apply(a,null);
                    android.widget.ViewFlipper auto=sample.findViewById(R.id.tw_pages);
                    if(!auto.isAutoStart()||auto.getFlipInterval()!=(delay==99?15:delay)*1000)
                        throw new AssertionError("Timer "+delay);
                }
            }finally{TempoWidget.setRotation(c,enabled,original);}
            android.view.View live=TempoWidget.views(c,300,64,now,true).apply(a,null);
            a.setContentView(live);
            prefs.edit().clear().apply();
            if(TempoWidget.foxSprite(a)==null)throw new AssertionError();
        });
        inst.waitForIdleSync();
        inst.runOnMainSync(()->{
            android.widget.ViewFlipper flipper=a.findViewById(R.id.tw_pages);
            if(!flipper.isAutoStart() || !flipper.isFlipping() || flipper.getFlipInterval()!=TempoWidget.interval(c)*1000)throw new AssertionError("Auto flip");
            a.finish();
        });
    }
    public void testRelease(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(()->{
            try{
                java.lang.reflect.Method method=CoachActivity.class.getDeclaredMethod("showUpdatePrompt",String.class,String.class,int.class,String.class,org.json.JSONArray.class);
                method.setAccessible(true);
                method.invoke(a,"","athlete",165,"1.50.21",new org.json.JSONArray().put("Уведомления о новых сообщениях").put("Новый фон экрана обновления"));
                java.lang.reflect.Field field=CoachActivity.class.getDeclaredField("updatePrompt");
                field.setAccessible(true);
                if(!((android.app.Dialog)field.get(a)).isShowing())throw new AssertionError();
            }catch(Exception e){throw new AssertionError(e);}
        });
        android.os.SystemClock.sleep(1500);
        try(java.io.OutputStream out=a.openFileOutput("release.png",0)){getUiAutomation().takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}catch(Exception e){throw new AssertionError(e);}
        runOnMainSync(a::finish);
    }
    public void testChat(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        android.os.SystemClock.sleep(1200);
        runOnMainSync(()->{
            try{
                Class<?> type=CoachActivity.class;
                java.lang.reflect.Method choose=type.getDeclaredMethod("chooseChatTone");
                choose.setAccessible(true);
                android.app.AlertDialog d=(android.app.AlertDialog)choose.invoke(a);
                android.widget.ListView list=d.getListView();
                java.lang.reflect.Field field=type.getDeclaredField("messageSound");
                field.setAccessible(true);
                for(int i=0;i<3;i++){
                    list.performItemClick(null,i,i);
                    android.media.MediaPlayer player=(android.media.MediaPlayer)field.get(a);
                    if(player==null||player.getDuration()<=0)throw new AssertionError();
                }
                d.getButton(-1).performClick();
            }catch(Exception e){throw new AssertionError(e);}
        });
        waitForIdleSync();
        runOnMainSync(()->{
            try{
                if(a.getPreferences(0).getInt("chatTone",-1)!=2)throw new AssertionError();
                java.lang.reflect.Method inbox=CoachActivity.class.getDeclaredMethod("inbox");
                inbox.setAccessible(true);
                inbox.invoke(a);
            }catch(Exception e){throw new AssertionError(e);}
        });
        android.os.SystemClock.sleep(900);
        runOnMainSync(()->{
            android.view.View v=a.findViewById(android.R.id.content);
            android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(v.getWidth(),v.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
            v.draw(new android.graphics.Canvas(image));
            try(java.io.OutputStream out=a.openFileOutput("inbox.png",0)){
                image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
            }catch(Exception e){throw new AssertionError(e);}
            a.finish();
        });
    }
    public void testPicker(){
        CoachActivity a=(CoachActivity)startActivitySync(new android.content.Intent(getTargetContext(),CoachActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(()->{
            try{
                android.appwidget.AppWidgetManager manager=android.appwidget.AppWidgetManager.getInstance(a);
                for(Class<?> type:CoachOverviewWidget.TYPES){
                    android.content.ComponentName name=new android.content.ComponentName(a,type);
                    if(!manager.getInstalledProviders().stream().anyMatch(x->x.provider.equals(name)))throw new AssertionError(name);
                }
                java.lang.reflect.Method method=CoachActivity.class.getDeclaredMethod("pinTempoWidget");
                method.setAccessible(true);
                method.invoke(a);
                if(pin)return;
                for(String label:new String[]{"4×1","4×2","2×2"}){
                    java.util.ArrayList<android.view.View> matches=new java.util.ArrayList<>();
                    a.getWindow().getDecorView().findViewsWithText(matches,label,android.view.View.FIND_VIEWS_WITH_TEXT);
                    android.widget.Button option=null;
                    for(android.view.View match:matches)
                        if(match instanceof android.widget.Button && label.contentEquals(((android.widget.Button)match).getText()))
                            option=(android.widget.Button)match;
                    if(option==null)throw new AssertionError("Missing "+label);
                    if(!option.isSelected())option.performClick();
                    if(!option.isSelected())throw new AssertionError(label);
                    android.view.View v=(android.view.View)a.findViewById(R.id.tw_pages).getParent();
                    if((v.getLayoutParams().height==v.getLayoutParams().width)!=label.equals("2×2"))throw new AssertionError(label);
                    android.widget.ViewFlipper pages=v.findViewById(R.id.tw_pages);
                    if(label.equals("4×1"))v.findViewById(R.id.tw_next0).performClick();
                    if(pages.getDisplayedChild()!=1)throw new AssertionError("Lost card "+label);
                    if(label.equals("2×2")){
                        v.findViewById(R.id.tw_prev1).performClick();
                        if(pages.getDisplayedChild()!=0)throw new AssertionError("Back");
                    }
                }
                a.finish();
            }catch(Exception e){throw new AssertionError(e);}
        });
        if(pin)android.os.SystemClock.sleep(90000);
    }
}
