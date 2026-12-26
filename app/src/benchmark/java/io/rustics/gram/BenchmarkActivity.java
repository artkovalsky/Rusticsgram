package io.rustics.gram;

import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.ListView;
import org.json.*;
import java.util.ArrayList;
import java.util.Collections;
import static io.rustics.gram.Native.obj;

/** Isolated package with no Internet permission. Never reads the app's account data. */
public final class BenchmarkActivity extends MainActivity {
    private static final String TAG="RusticsBench";
    private final ArrayList<Long> frames=new ArrayList<>();
    private boolean sampling;
    private Window.OnFrameMetricsAvailableListener metrics;
    private boolean began;
    @Override void connect() { /* No production transport in the benchmark process. */ }
    @Override boolean connectionScope(int slot,int epoch){
        // The community fixture has no running TDLib connection.
        if(getIntent().getBooleanExtra("communityProbe",false))
            return !isFinishing() && client!=null && client.slot()==slot && client.epoch()==epoch;
        return super.connectionScope(slot,epoch);
    }
    @Override void cmd(String command,Object... fields){
        // Never post UI commands to a live account from a synthetic history.
        CommunityProbe.observe(command,fields);
        if(getIntent().getBooleanExtra("actionsProbe",false))Log.i(TAG,"actionsProbe request="+command);
        if(getIntent().getBooleanExtra("layoutProbe",false) || getIntent().getBooleanExtra("cacheProbe",false))
            LayoutProbe.command(this,command,obj(fields));
    }

    @Override public void startActivityForResult(android.content.Intent intent,int request){
        if(getIntent().getBooleanExtra("actionsProbe",false)){
            if(intent.hasExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX)
                    || intent.getBooleanExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,false)){
                ActionsProbe.pickAlbum(this,request);
            }else main.post(()->onActivityResult(request,RESULT_CANCELED,null));
            return;
        }
        super.startActivityForResult(intent,request);
    }

    @Override public void onStart(){
        super.onStart();
        if(began || Build.VERSION.SDK_INT<24)return;
        began=true;
        if(getIntent().getBooleanExtra("layoutProbe",false)){
            LayoutProbe.run(this);
            return;
        }
        if(getIntent().getBooleanExtra("cacheProbe",false)){
            LayoutProbe.cache(this);
            return;
        }
        if(getIntent().getBooleanExtra("reactionProbe",false)){
            ReactionProbe.run(this);
            return;
        }
        if(getIntent().getBooleanExtra("communityProbe",false)){
            CommunityProbe.run(this);
            return;
        }
        if(getIntent().getBooleanExtra("actionsProbe",false)){
            ActionsProbe.run(this);
            return;
        }
        if(getIntent().getBooleanExtra("mediaProbe",false)){
            MediaProbe.run(this);
            return;
        }
        if(getIntent().getBooleanExtra("aboutProbe",false)){
            new AppSettings(this).show(false);
            return;
        }
        if(getIntent().getBooleanExtra("videoNote",false)){
            probeVideoNote();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(()->{
            long begin=SystemClock.elapsedRealtime();
            try {
                System.loadLibrary("tdjson");
                System.loadLibrary("rustics");
                // This package has no INTERNET permission. Exercise real key generation and
                // encrypted database initialization using the selected build's API settings.
                Vault vault=new Vault(this,getSharedPreferences("offline-benchmark",MODE_PRIVATE));
                JSONObject params=vault.account(1);
                boolean isolated=!params.getString("key").equals(vault.account(2).getString("key"));
                boolean reuse=params.getString("key").equals(vault.account(1).getString("key"));
                boolean initial=awaitStage(params,"WaitPhoneNumber");
                boolean closed=awaitStage(obj("cmd","close"),"Closed");
                Log.i(TAG,"TDLib waitPhone="+initial+" isolated="+isolated+" reuse="+reuse+" closed="+closed+
                        " roundtripMs="+(SystemClock.elapsedRealtime()-begin));
            }catch(Throwable err){Log.e(TAG,"JNI failure",err);}
            if(Calls.available() && calls.prepare()){
                try {
                    Class<?> api=Class.forName("io.github.pytgcalls.NTgCalls");
                    Object protocol=api.getMethod("getProtocol").invoke(null);
                    Object devices=api.getMethod("getMediaDevices").invoke(null);
                    int mic=((java.util.List<?>)devices.getClass().getField("microphone").get(devices)).size();
                    int spk=((java.util.List<?>)devices.getClass().getField("speaker").get(devices)).size();
                    Log.i(TAG,"NTgCalls protocol="+(protocol!=null)+" micRoutes="+mic+" speakerRoutes="+spk);
                }catch(Throwable err){Log.e(TAG,"NTgCalls failure",err);}
            }
            runOnUiThread(this::inboxBench);
        },"bench-td").start();
    }
    private void probeVideoNote(){
        java.io.File directory=getExternalFilesDir(null);
        java.io.File input=new java.io.File(directory,"video-note-input.mp4");
        java.io.File output=new java.io.File(directory,"video-note-output.mp4");
        if(!input.isFile()){
            Log.i(TAG,"Video note probe waiting for fixture");
            return;
        }
        VideoNoteEncoder.encode(this,input,output,ok->{
            if(!ok){Log.e(TAG,"Video note export failed");return;}
            try{
                UploadFile check=UploadFile.videoNote(output);
                Log.i(TAG,"Video note export "+output.length()+" bytes");
            }catch(Exception error){Log.e(TAG,"Video note output rejected",error);}
        });
    }
    private boolean awaitStage(JSONObject command,String stage) throws JSONException {
        long end=SystemClock.elapsedRealtime()+5000;
        String req=command.toString();
        do {
            String events=Native.step(req,200);
            req=null;
            if(events==null)continue;
            JSONArray batch=new JSONArray(events);
            for(int i=0;i<batch.length();i++){
                JSONObject event=batch.getJSONObject(i);
                if(stage.equals(event.optString("stage")))return true;
                if("error".equals(event.optString("event")))Log.e(TAG,"Offline probe "+event.optString("text"));
            }
        }while(SystemClock.elapsedRealtime()<end);
        return false;
    }
    private static ListView listIn(View v){
        if(v instanceof ListView)return (ListView)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=listIn(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }
    private void inboxBench(){
        if(isDestroyed())return;
        metrics=(w,m,dropped)->{
            if(sampling)frames.add(m.getMetric(FrameMetrics.TOTAL_DURATION));
        };
        getWindow().addOnFrameMetricsAvailableListener(metrics,main);
        JSONArray chats=new JSONArray();
        long date=System.currentTimeMillis()/1000;
        for(int i=0;i<512;i++)chats.put(obj("title","Тестовый чат "+(i+1),"id",i+1,
                "date",date-i*1000,"text","Проверка прокрутки на устройстве","unread",i%6));
        String[] people={"Избранное","Маша Климова","Клуб путешествий","Максим","Городские вести","Аня Соколова","Кофе и книги","Илья Романов","Дизайн на практике","Полина"};
        String[] notes={"Идеи для поездки на выходные","А давай на закате?","Вика: До встречи в субботу!","Голосовое · 12 с","В парке открылся летний кинотеатр","Фотографии с прогулки","Денис: Что читаем в июле?","Скину вечером","Новый выпуск уже в канале","Спасибо!"};
        for(int i=0;i<people.length;i++)try{
            chats.put(i,obj("title",people[i],"id",i+1,"date",date-i*720,
                "text",notes[i],"unread",i==1?2:i==2?7:i==6?14:0,"user",i==2||i==6?0:i+1));
        }catch(JSONException bad){throw new AssertionError(bad);}
        onEvent(obj("event","auth","stage","Ready"));
        onEvent(obj("event","chats","items",chats,"query",""));
        sample("chats512",1,this::messagesBench);
    }
    private void messagesBench(){
        JSONArray rows=new JSONArray();
        for(int i=0;i<96;i++)rows.put(obj("id",i+1,"text",i%3==0?
                "Тест длинного сообщения на несколько строк. Прокрутка с переиспользованием строк.":
                "Тестовое сообщение "+(i+1),"out",i%2==0,"date",System.currentTimeMillis()/1000));
        String[] script={"Как прошла встреча?","Отлично, обсудили маршрут","Завтра пришлю карту","Спасибо!","Привет! Ты на выходных свободен?","Да, а что?","Давай съездим к озеру. Как раз обещают солнце ☀️","Хорошая идея! Возьму камеру и плед.","Тогда я захвачу кофе и что-нибудь к чаю.","Встретимся у метро в 17:30?","А давай на закате?"};
        for(int i=0;i<script.length;i++)try{
            JSONObject message=obj("id",86+i,"text",script[i],"out",i%2==1,"date",System.currentTimeMillis()/1000-60*(11-i)-(i<4?86400:0));
            if(i==9)message.put("entities",new JSONArray().put(obj("offset",script[i].indexOf("17:30"),"length",5,"type",obj("@type","textEntityTypeBold"))));
            rows.put(85+i,message);
        }catch(JSONException bad){throw new AssertionError(bad);}
        onEvent(obj("event","history","chat",obj("id",2,"user",2,"title","Маша Климова","outbox",96,"write",true),
                "items",rows,"generation",1,"ads",new JSONArray()));
        sample("messages96",-1,()->{
            getWindow().removeOnFrameMetricsAvailableListener(metrics);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            Log.i(TAG,"DONE");
        });
    }
    private void sample(String name,int direction,Runnable next){
        if(getIntent().getBooleanExtra("preview",false)){
            main.postDelayed(()->{
                if(isDestroyed())return;
                View content=findViewById(android.R.id.content);
                android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(content.getWidth()/2,content.getHeight()/2,android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas=new android.graphics.Canvas(image);canvas.scale(.5f,.5f);content.draw(canvas);
                try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(getExternalFilesDir(null),name+".png"))){
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG,90,out);
                }catch(java.io.IOException ex){Log.e(TAG,"Preview failed",ex);}
                image.recycle();
                next.run();
            },600);
            return;
        }
        main.postDelayed(()->{
            if(isDestroyed())return;
            ListView list=listIn(findViewById(android.R.id.content));
            int first=list.getFirstVisiblePosition();
            frames.clear();sampling=true;
            list.smoothScrollBy(direction*ui.dp(3600),3000);
            main.postDelayed(()->{
                sampling=false;
                Collections.sort(frames);
                int n=frames.size(), late=0;
                for(long dt:frames)if(dt>16666667)late++;
                Log.i(TAG,name+" start="+first+" end="+list.getFirstVisiblePosition()+" frames="+n+
                    " gt16.67ms="+late+" medianUs="+(n==0?0:frames.get(n/2)/1000)+
                    " p95Us="+(n==0?0:frames.get((n*95-1)/100)/1000));
                if(!isDestroyed())next.run();
            },3200);
        },650);
    }
    @Override public void onDestroy(){
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
