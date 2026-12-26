package io.rustics.gram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.LinkedBlockingQueue;

/** One ordered TDLib receive loop per process. Shared by the activity and delivery service. */
final class Native {
    static native String step(String command, int timeoutMs);
    private static native void wake();
    interface Listener {
        void onEvent(JSONObject event);
        default boolean audioBusy(){return false;}
        default boolean retryUpload(JSONObject event, File file) { return false; }
    }
    private static Native instance;
    static Native get(Context context) {
        if (instance == null) instance = new Native(context.getApplicationContext());
        return instance;
    }
    static JSONObject obj(Object... pairs) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
            return o;
        } catch (JSONException ex) { throw new IllegalArgumentException(ex); }
    }

    final SharedPreferences prefs;
    private final Context app;
    private final Alerts alerts;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedBlockingQueue<JSONObject> queue = new LinkedBlockingQueue<>();
    private volatile boolean loaded;
    private Listener listener;
    private WeakReference<Calls> backgroundCall = new WeakReference<>(null);
    private JSONObject auth, screen, connection, profile;
    // Keep the result while the Activity is stopped. Never retain the message text here.
    private JSONObject deferredSent, deferredSelection;
    private int epoch;
    private int slot;
    private boolean started, switching;

    private Native(Context context) {
        app = context;
        alerts = new Alerts(app);
        prefs = app.getSharedPreferences("private", Context.MODE_PRIVATE);
        slot = prefs.getInt("slot", 1);
        Thread thread = new Thread(this::run, "rustics-td");
        thread.start();
    }

    int slot() { return slot; }
    int epoch() { return epoch; }
    boolean currentConnection(int requestedSlot,int requestedEpoch) {
        return started && !switching && slot==requestedSlot && epoch==requestedEpoch;
    }
    void playerChanged(){if(listener!=null)listener.onEvent(obj("event","player"));}
    boolean audioBusy(){
        Calls calls=backgroundCall.get();
        return Calls.ringing() || (listener!=null && listener.audioBusy()) || (calls!=null && calls.active());
    }
    boolean alertsEnabled(){return prefs.getBoolean("alerts",false);}
    void ensureRunning(){if(!started && !switching)start();}
    void notice(String message){
        if(listener!=null)listener.onEvent(obj("event","notice","text",message));
    }
    private final Runnable idle=this::suspendNetwork;
    private void suspendNetwork(){
        if(listener!=null || switching || !started || !Push.active(app) || Delivery.direct(app))return;
        Calls calls=backgroundCall.get();
        if((calls!=null && calls.active()) || Calls.ringing()){
            main.postDelayed(idle,15000);
            return;
        }
        submit(obj("cmd","idle"));
    }
    private void idleLater(long delay){
        main.removeCallbacks(idle);
        if(listener==null && Push.active(app) && !Delivery.direct(app))
            main.postDelayed(idle,delay);
    }
    void pushWake(){
        ensureRunning();
        submit(obj("cmd","wake"));
        idleLater(15000);
    }
    void delivery(String provider){
        main.removeCallbacks(idle);
        if(provider==null || provider.isEmpty())Delivery.stop(app);
        if(provider!=null && !provider.isEmpty() && provider.equals(prefs.getString("push.app","")) && Push.active(app)){
            notice("Доставка уже настроена");
            return;
        }
        if(Push.EMBEDDED.equals(provider) && Push.legacy(app) && Push.active(app) && !Delivery.direct(app)){
            // Keep delivery alive while moving from the old provider to a new endpoint.
            prefs.edit().putBoolean("direct",true).apply();
            if(!Delivery.start(app)){
                Delivery.stop(app);
                notice("Старый способ доставки активен. Не удалось запустить временное подключение");
                return;
            }
        }
        Push.disconnect(app);
        enableAlerts(provider!=null);
        if(provider==null){Calls.clearIncoming(app);return;}
        if(provider.isEmpty()){
            prefs.edit().putBoolean("direct",true).apply();
            if(!Delivery.start(app)){
                Delivery.stop(app);
                if(listener!=null)listener.onEvent(obj("event","error","text","Не удалось включить службу уведомлений"));
            }
        }else Push.connect(app,provider);
    }
    void enableAlerts(boolean enabled){
        prefs.edit().putBoolean("alerts",enabled).apply();
        if(!enabled)alerts.clear();
        submit(obj("cmd","alerts","enabled",enabled));
    }
    void attach(Listener target) {
        main.removeCallbacks(idle);
        backgroundCall.clear();
        alerts.clear();
        listener = target;
        if (!started) {
            start();
            Push.refresh(app);
        } else {
            if (auth != null) target.onEvent(auth);
            if (profile != null) target.onEvent(profile);
            if (connection != null) target.onEvent(connection);
            if (screen != null) target.onEvent(screen);
            if (deferredSent != null) {
                target.onEvent(deferredSent);
                deferredSent = null;
            }
            if (deferredSelection != null) {
                target.onEvent(deferredSelection);
                deferredSelection = null;
            }
            submit(obj("cmd","foreground","active",true));
        }
    }

    void detach(Listener target) {
        detach(target,null);
    }
    void detach(Listener target, Calls calls) {
        if (listener != target) return;
        backgroundCall = new WeakReference<>(calls);
        listener = null;
        if (started) submit(obj("cmd","foreground","active",false));
        idleLater(7000);
    }

    private void start() {
        started = true;
        epoch++;
        deferredSent = deferredSelection = null;
        prefs.edit().putInt("slot",slot).apply();
        submit(obj("cmd","begin","slot",slot,"epoch",epoch,"background",listener==null));
    }

    void change(int selected, boolean logout) {
        if (switching) return;
        MusicService.stopAll();
        Push.disconnect(app);
        Portrait.reset();
        EmojiThumb.reset();
        StickerThumb.reset();
        Calls.clearIncoming(app);
        if(logout)delivery(null);
        alerts.clear();
        slot = selected;
        deferredSelection = null;
        screen = auth = connection = profile = null;
        if (started) {
            switching = true;
            submit(obj("cmd", logout ? "logout" : "close"));
        } else start();
    }

    void submit(JSONObject o) {
        queue.add(o);
        if (loaded) wake();
    }

    private void deliver(JSONObject e, int generation) {
        if (generation != epoch) return;
        String type = e.optString("event");
        if(type.equals("musicFile") || type.equals("musicStopped") || type.equals("musicRemoved")
                || type.equals("musicCaption")){
            if(!switching)MusicService.event(e,epoch);
            return;
        }
        if(type.equals("stickerThumb")){ if(!switching)StickerThumb.deliver(e); return; }
        if(type.equals("emojiThumb")){
            if(!switching)EmojiThumb.deliver(e);
            return;
        }
        if(type.equals("avatar")){
            if(!switching)Portrait.deliver(e);
            return;
        }
        if(type.equals("push")){
            if(!switching && !prefs.getBoolean("push.unavailable",false) && !Push.token(app).isEmpty() && Push.token(app).equals(e.optString("token"))
                    && prefs.getString("push.revision","").equals(e.optString("revision",""))){
                if(e.optBoolean("ok")){
                    boolean changed=!Push.active(app);
                    prefs.edit().putBoolean("push.registered",true).apply();
                    if(Delivery.direct(app))Delivery.stop(app);
                    if(changed)Push.status(app,Push.web(app)?"microG / Google Play подключены":"UnifiedPush подключён");
                    idleLater(15000);
                }else if(!Push.active(app))Push.status(app,"Telegram отклонил регистрацию");
            }
            return;
        }
        if(type.equals("alert")){
            if(!switching && listener==null && alertsEnabled())alerts.update(e);
            return;
        }
        Calls calls = backgroundCall.get();
        if (type.equals("failure") || (type.equals("auth") && !"Ready".equals(e.optString("stage")))) {
            MusicService.stopAll();
            deferredSelection = null;
            Portrait.reset();
            EmojiThumb.reset();
            StickerThumb.reset();
            if (calls != null) calls.stop();
            alerts.clear();
            backgroundCall.clear();
        }
        if (type.equals("auth") && e.optString("stage").equals("Closed")) {
            switching = started = false;
            screen = auth = connection = profile = null;
            if (listener != null || Delivery.direct(app)) start();
            return;
        }
        if (type.equals("failure")) {
            switching = started = false;
            screen = auth = connection = profile = null;
        }
        if (switching) {
            if (!type.equals("error")) return;
            switching = false;
            submit(obj("cmd","close"));
        }
        if (type.equals("auth")) {
            auth = e;
            if("Ready".equals(e.optString("stage"))){
                Push.registerEndpoint(app);
                idleLater(15000);
            }
            if("WaitPhoneNumber".equals(e.optString("stage")) || "LoggingOut".equals(e.optString("stage"))){
                AutoDownload.clear(app,slot);
                Delivery.stop(app);
                Calls.clearIncoming(app);
            }
            if (!"Ready".equals(e.optString("stage"))) screen = profile = null;
        }
        if (type.equals("me")) {
            profile=e;
        }
        if (type.equals("connection")) {
            connection=e;
            if("preview".equals(BuildConfig.BUILD_TYPE) && Push.active(app)){
                String state=e.optString("state");
                if("connectionStateWaitingForNetwork".equals(state) && listener==null)
                    android.util.Log.i("RusticsDelivery","TDLib waiting for network in background");
                if("connectionStateReady".equals(state) && listener!=null)
                    android.util.Log.i("RusticsDelivery","TDLib online in foreground");
            }
        }
        if (type.equals("chats") || type.equals("history") || type.equals("forum")) screen = e;
        if (listener != null) listener.onEvent(e);
        else if(type.equals("musicQueue")){
            MusicService.stopAll();
            submit(obj("cmd","musicStop","session",e.optLong("session")));
        }
        else if (type.equals("sent")) deferredSent=e;
        else if (type.equals("selectionResult") && e.optBoolean("receipt") && e.isNull("text"))
            deferredSelection=e;
        else if (type.equals("call")) {
            JSONObject update=e.optJSONObject("value");
            if(calls!=null && (calls.active() || update.optString("@extra").startsWith("rustics-call-")))calls.update(update);
            else if(alertsEnabled())Calls.backgroundUpdate(app,update);
            if(audioBusy())MusicService.pauseForOtherAudio();
            idleLater(15000);
        }
    }

    private void returnUpload(JSONObject e, int generation, int account) {
        File file=new File(e.optString("path"));
        if(!UploadFile.reclaim(app,file,account)){
            main.post(()->deliver(obj("event","error","text","Не удалось восстановить вложение"),generation));
            return;
        }
        main.post(()->{
            if(generation==epoch && !switching && listener!=null && listener.retryUpload(e,file))return;
            Media.DECODER.execute(()->UploadFile.discardDraft(app,file));
        });
    }

    private void run() {
        boolean active = false, coldStart = true;
        int generation = 0, account = 0;
        Vault vault = null;
        for (;;) {
            try {
                JSONObject input = active ? queue.poll() : queue.take();
                if (input != null && "begin".equals(input.optString("cmd"))) {
                    generation = input.getInt("epoch");
                    if (!loaded) {
                        System.loadLibrary("tdjson");
                        System.loadLibrary("rustics");
                        loaded = true;
                    }
                    account=input.getInt("slot");
                    boolean background=input.optBoolean("background");
                    vault = new Vault(app, prefs);
                    input = vault.account(account);
                    input.put("background",background);
                    input.put("alerts",alertsEnabled());
                    input.put("pending",UploadFile.recover(app,account,coldStart));
                    coldStart=false;
                    active = true;
                }
                if(input!=null && "album".equals(input.optString("cmd"))){
                    JSONArray items=input.optJSONArray("items");
                    int origin=input.optInt("epoch",-1);
                    if(!active || origin!=generation || !UploadFile.markAlbum(app,items,account)){
                        UploadFile.discardAlbum(app,items);
                        main.post(()->deliver(obj("event","error","text","Не удалось подготовить альбом к отправке"),origin));
                        continue;
                    }
                }else if(input!=null && input.opt("file") instanceof String){
                    File file=new File(input.optString("file"));
                    if(!active || !UploadFile.mark(app,file,account)){
                        UploadFile.discardDraft(app,file);
                        int current=generation;
                        main.post(()->deliver(obj("event","error","text","Не удалось подготовить файл к отправке"),current));
                        continue;
                    }
                }
                if (!active) continue;
                if(input!=null && "qrLogin".equals(input.optString("cmd"))){
                    try{input.put("other",vault.otherUsers(account));}
                    catch(Exception unavailable){
                        final int current=generation;
                        main.post(()->deliver(obj("event","error","text",
                                "Для входа по QR-коду сначала откройте остальные профили и дождитесь их загрузки. Также можно войти по номеру."),current));
                        continue;
                    }
                }
                String response = step(input == null ? null : input.toString(), input == null ? 30000 : 0);
                if (response == null) continue;
                JSONArray events = new JSONArray(response);
                final int current = generation;
                for (int i = 0; i < events.length(); i++) {
                    JSONObject e = events.getJSONObject(i);
                    if("me".equals(e.optString("event")) || "auth".equals(e.optString("event"))){
                        try{vault.rememberIdentity(account,e);}
                        catch(Exception unavailable){prefs.edit().remove("qr.user."+account).apply();}
                    }
                    if ("auth".equals(e.optString("event")) && "Closed".equals(e.optString("stage"))) active = false;
                    if ("cleanup".equals(e.optString("event"))) UploadFile.cleanup(app,new File(e.optString("path")));
                    else if ("retryUpload".equals(e.optString("event"))) returnUpload(e,current,account);
                    else main.post(() -> deliver(e,current));
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception | LinkageError failure) {
                active = false;
                final int failed = generation;
                String error = failure instanceof LinkageError ? "Не загрузились библиотеки для этого процессора"
                        : "Не удалось открыть хранилище или запустить клиент";
                main.post(() -> deliver(obj("event","failure","text",error),failed));
            }
        }
    }
}
