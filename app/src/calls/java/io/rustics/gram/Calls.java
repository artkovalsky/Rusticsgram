package io.rustics.gram;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import static io.rustics.gram.Native.obj;
import android.media.RingtoneManager;
import android.content.pm.PackageManager;
import android.util.Base64;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import org.json.*;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;

public final class Calls implements CallAudio.Listener {
    public interface Sink {
        void send(JSONObject request);
        default void group(JSONObject request){}
        void error(String text);
    }
    private static final int INCOMING_NOTIFICATION = 942;
    private static final long INCOMING_TIMEOUT = 60000;
    private static JSONObject incomingUpdate;
    private static long incomingDeadline;
    private static int incomingId;

    public static synchronized void backgroundUpdate(Context app, JSONObject update) {
        if (update == null || !"updateCall".equals(update.optString("@type"))) return;
        JSONObject call = update.optJSONObject("call");
        if (call == null) return;
        JSONObject state = call.optJSONObject("state");
        int id = call.optInt("id");
        if (state == null || id == 0) return;
        String type = state.optString("@type");
        if (id == incomingId && !"callStatePending".equals(type)) {
            clearIncoming(app);
            return;
        }
        if (call.optBoolean("is_outgoing")
                || !"callStatePending".equals(type) || call.optLong("user_id") <= 0) return;
        if (incomingId == id || !app.getSharedPreferences("private", Context.MODE_PRIVATE).getBoolean("alerts",false)) return;
        incomingId = id;
        incomingDeadline = SystemClock.elapsedRealtime() + INCOMING_TIMEOUT;
        try { incomingUpdate = new JSONObject(update.toString()); }
        catch (JSONException e) { clearIncoming(app); return; }
        Context context = app.getApplicationContext();
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = AlertChannel.INCOMING.create(NotificationManager.IMPORTANCE_HIGH);
            channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
            manager.createNotificationChannel(channel);
        }
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (open == null) open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent action = PendingIntent.getActivity(context, 942, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, AlertChannel.INCOMING.id) : new Notification.Builder(context);
        boolean hidden = DeviceLock.enabled(context);
        String kind=Texts.get(call.optBoolean("is_video")?R.string.video_call_incoming:R.string.ui_incoming_voice_call);
        builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(hidden ? kind
                        : update.optString("caller", "ID " + call.optLong("user_id")))
                .setContentText(kind)
                .setCategory(Notification.CATEGORY_CALL).setPriority(Notification.PRIORITY_MAX)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion((Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(context, AlertChannel.INCOMING.id) : new Notification.Builder(context))
                        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .setContentTitle("Rusticsgram").setContentText(kind)
                        .setCategory(Notification.CATEGORY_CALL).setContentIntent(action).build())
                .setContentIntent(action).setAutoCancel(true);
        if (!hidden) builder.addAction(android.R.drawable.ic_menu_call, Texts.get(R.string.ui_open_and_accept), action);
        if (Build.VERSION.SDK_INT >= 26) builder.setTimeoutAfter(INCOMING_TIMEOUT);
        else builder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
        try { manager.notify(INCOMING_NOTIFICATION, builder.build()); }
        catch (SecurityException ignored) { }
        long deadline = incomingDeadline;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            synchronized (Calls.class) {
                if (incomingDeadline == deadline && SystemClock.elapsedRealtime() >= deadline) clearIncoming(context);
            }
        }, INCOMING_TIMEOUT);
    }

    public static synchronized void clearIncoming(Context app) {
        incomingUpdate = null;
        incomingId = 0;
        incomingDeadline = 0;
        ((NotificationManager) app.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE))
                .cancel(INCOMING_NOTIFICATION);
    }

    public void resumeIncoming() {
        JSONObject update;
        synchronized (Calls.class) {
            update = incomingUpdate != null && SystemClock.elapsedRealtime() < incomingDeadline
                    ? incomingUpdate : null;
            clearIncoming(app);
        }
        if (update != null && activity != null && !live) update(update);
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Sink sink;
    private final CallMedia media;
    private final LinkedHashMap<String,Boolean> cancelledCreates = new LinkedHashMap<>();
    private final ArrayList<JSONObject> beforeId = new ArrayList<>();
    private final ArrayList<byte[]> signals = new ArrayList<>();
    private JSONObject waitingForAudio;
    private Activity activity;
    private AlertDialog dialog, routesDialog;
    private CallAudio audio;
    private boolean live, started, incoming, accepted, videoCall, resumed;
    private CallVideo picture;
    private int permissionCode=-1;
    private String pending, caller;
    private long userId, session, sequence, connectedAt;
    private int callId;

    public Calls(Context context, Sink sink) {
        this(context,sink,new WebRtcCall());
    }

    Calls(Context context, Sink sink, CallMedia media) {
        app=context.getApplicationContext();
        this.sink=sink;
        this.media=media;
    }

    public boolean prepare() {
        try {
            media.prepare(app);
            return true;
        } catch (Exception | LinkageError unavailable) {
            sink.error(Texts.get(R.string.ui_couldnt_start_webrtc));
            return false;
        }
    }

    static boolean ringing(){return incomingId!=0 && SystemClock.elapsedRealtime()<incomingDeadline;}
    public static boolean available(){return true;}
    private GroupSession group;
    public boolean active(){return live || group!=null;}

    public void openGroup(long owner,long chat,long generation,String title){
        if(!resumed || !visible() || active() || ringing() || !(activity instanceof MainActivity)
                || !((MainActivity)activity).groupCallScreen(owner,chat,generation))return;
        group=new GroupSession((MainActivity)activity,owner,chat,generation,title,sink,
                new GroupRtc(),new GroupSession.Platform(),()->group=null);
        group.open();
    }

    public void groupEvent(JSONObject event){if(group!=null)group.event(event);}
    public boolean groupResult(Activity host,int code,int result,android.content.Intent data){
        return group!=null && group.result(host,code,result,data);
    }
    boolean videoCall(){return videoCall;}
    Class<? extends Activity> activityClass(){return MainActivity.class;}
    void serviceFailed(){fail();}

    public void attach(Activity next) {
        if(activity==next)return;
        dismissWindows();
        resumed=false;
        activity=next;
        if(group!=null)group.attach(next);
        if(!live)return;
        if(incoming && !accepted){
            permissionCode=-1;
            offer();
        }else show();
    }

    public void detach(Activity old) {
        if(activity!=old)return;
        if(group!=null)group.detach(old);
        resumed=false;
        dismissWindows();
        activity=null;
        if(!live || !incoming || accepted || old.isChangingConfigurations())return;
        // Switching away must not decline the offer on the user's other devices.
        backgroundUpdate(app,obj("@type","updateCall","caller",caller,"call",obj(
                "id",callId,"user_id",userId,"is_video",videoCall,"is_outgoing",false,"state",obj("@type","callStatePending"))));
        release();
    }

    public void foreground(Activity host,boolean visible){
        if(host!=activity)return;
        resumed=visible;
        // Returning from Settings need not trigger an audio focus change.
        // An unanswered offer has no audio session and can still ask for permission.
        if(visible && live && audio!=null && !microphoneGranted()){
            stop();
            sink.error(Texts.get(R.string.ui_microphone_permission_not_granted));
            return;
        }
        if(group!=null)group.foreground(host,visible);
        if(picture!=null)refresh();
    }

    public void resetAccount() {
        stop();
        cancelledCreates.clear();
        clearIncoming(app);
    }

    private String prefix(){return "rustics-call-"+session+"-";}
    private void send(JSONObject request) throws JSONException {
        request.put("@extra",prefix()+(++sequence));
        sink.send(request);
    }

    private void init(long id,boolean video) throws Exception {
        long ticket=++session;
        videoCall=video;
        userId=id;
        live=true;
        CallVideo frames=video?new CallVideo(media,sink,this::fail):null;
        picture=frames;
        media.open(id,new CallMedia.Events(){
            public void frame(byte[] data,int width,int height,int rotation){
                if(frames!=null)frames.frame(data,width,height,rotation);
            }
            public void captured(byte[] data,int width,int height,int rotation,long capturedAt){
                if(frames!=null)frames.captured(data,width,height,rotation,capturedAt);
            }
            public void remoteCamera(boolean enabled){if(frames!=null)frames.remoteCamera(enabled);}
            public void signaling(byte[] data){
                main.post(()->{
                    if(!live || session!=ticket || callId==0)return;
                    try{
                        send(obj("@type","sendCallSignalingData","call_id",callId,
                                "data",Base64.encodeToString(data,Base64.NO_WRAP)));
                    }catch(Exception e){fail();}
                });
            }
            public void connected(){
                main.post(()->{
                    if(!live || session!=ticket)return;
                    if(connectedAt==0)connectedAt=SystemClock.elapsedRealtime();
                    refresh();
                });
            }
            public void failed(){main.post(()->{if(live && session==ticket)fail();});}
        });
    }

    private boolean microphoneGranted(){
        return app.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;
    }

    private void startAudio(){
        if(!microphoneGranted())throw new SecurityException();
        audio=new CallAudio(app,this);
        if(!audio.start())throw new IllegalStateException("Audio focus unavailable");
        CallService.start(this,app);
    }

    public void dial(long id) {
        dial(id,false);
    }
    public void dial(long id,boolean video) {
        if(activity==null || active() || id<=0 || !prepare())return;
        try{
            init(id,video);
            startAudio();
            pending=prefix()+(++sequence);
            sink.send(obj("@type","createCall","user_id",id,"protocol",media.protocol(),
                    "is_video",videoCall,"@extra",pending));
            show();
        }catch(Exception | LinkageError failure){fail();}
    }

    private boolean visible(){
        return activity!=null && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void dismissWindows(){
        if(picture!=null)picture.unbind(false);
        if(routesDialog!=null){routesDialog.dismiss();routesDialog=null;}
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }

    private void offer(){
        if(!visible())return;
        dismissWindows();
        dialog=Dialogs.alert(activity).setTitle(caller)
                .setMessage(Texts.get(videoCall?R.string.video_call_accept:R.string.ui_accept_voice_call))
                .setPositiveButton(Texts.get(R.string.ui_accept),(d,w)->{
                    if(d!=dialog || !visible() || !live || !incoming || accepted)return;
                    if(microphoneGranted())
                        answer(true);
                    else{
                        permissionCode=MainActivity.mediaPermissionCode();
                        activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},permissionCode);
                    }
                }).setNegativeButton(Texts.get(R.string.ui_decline),(d,w)->{if(d==dialog)stop();})
                .setOnCancelListener(d->{if(d==dialog)stop();}).show();
        new Ui(activity).fitActions(dialog);
    }

    private void show(){
        if(!visible())return;
        dismissWindows();
        AlertDialog.Builder builder=Dialogs.alert(activity)
                .setTitle(Texts.get(videoCall?R.string.video_call_title:R.string.ui_voice_call))
                .setNeutralButton(Texts.get(R.string.call_audio_output),null)
                .setNegativeButton(Texts.get(R.string.ui_end),(d,w)->{if(d==dialog)stop();})
                .setOnCancelListener(d->{if(d==dialog)stop();});
        if(picture!=null)builder.setView(picture.bind(activity));
        else builder.setMessage(status());
        dialog=builder.create();
        if(picture!=null)dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE
                |android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dialog.show();
        new Ui(activity).fitActions(dialog);
        AlertDialog owner=dialog;
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            if(owner==dialog && visible() && live && audio!=null)chooseRoute();
        });
        refresh();
    }

    private String status(){
        if(audio!=null && !audio.available())return Texts.get(R.string.call_audio_interrupted);
        if(connectedAt!=0)return Texts.get(R.string.ui_call_in_progress);
        return Texts.get(incoming || started?R.string.ui_connecting:R.string.ui_waiting_for_response);
    }

    private void refresh(){
        if(dialog==null || audio==null || !dialog.isShowing())return;
        String label=status();
        int selected=audio.routes.selectedId();
        if(selected!=0)for(CallRoutes.Route route:audio.routes.options()){
            if(route.id==selected)label+="\n"+routeName(route);
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(audio.available());
        if(picture!=null)picture.update(label,started && resumed && visible() && audio.available(),connectedAt!=0);
        else dialog.setMessage(label);
    }

    static String routeName(CallRoutes.Route route){
        if(route.id==0)return Texts.get(R.string.call_audio_auto);
        int label;
        switch(route.type){
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: label=R.string.call_earpiece;break;
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: label=R.string.call_speaker;break;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: label=R.string.call_wired;break;
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET: label=R.string.call_usb;break;
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
            case AudioDeviceInfo.TYPE_BLE_SPEAKER:
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: label=R.string.call_bluetooth;break;
            case AudioDeviceInfo.TYPE_HEARING_AID: label=R.string.call_hearing_aid;break;
            default:label=R.string.call_external;
        }
        return Texts.get(label);
    }

    private void chooseRoute(){
        if(routesDialog!=null)routesDialog.dismiss();
        CallAudio current=audio;
        RouteLabels adapter=new RouteLabels(activity);
        routesDialog=Dialogs.alert(activity).setTitle(Texts.get(R.string.call_audio_output))
                .setSingleChoiceItems(adapter,-1,(d,index)->{
                    if(d!=routesDialog || !visible() || audio!=current || !current.available())return;
                    if(index<0 || index>=adapter.ids.size())return;
                    int id=adapter.ids.get(index);
                    routesDialog=null;
                    d.dismiss();
                    if(!current.routes.select(id))sink.error(Texts.get(R.string.call_route_failed));
                    refresh();
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
        refreshRoutes();
    }

    private static final class RouteLabels extends ArrayAdapter<String> {
        final ArrayList<Integer> ids=new ArrayList<>();
        RouteLabels(Activity host){super(host,android.R.layout.simple_list_item_single_choice);}
    }

    private void refreshRoutes(){
        if(routesDialog==null || !routesDialog.isShowing() || audio==null)return;
        ListView list=routesDialog.getListView();
        RouteLabels adapter=(RouteLabels)list.getAdapter();
        CallAudio current=audio;
        List<CallRoutes.Route> routes=current.routes.options();
        int selected=current.routes.selectedId(),checked=0;
        String[] labels=new String[routes.size()];
        adapter.ids.clear();
        for(int i=0;i<routes.size();i++){
            CallRoutes.Route route=routes.get(i);
            adapter.ids.add(route.id);
            labels[i]=routeName(route);
            if(route.id==selected)checked=i;
        }
        for(int i=0;i<routes.size();i++){
            for(int j=0;j<routes.size();j++)if(i!=j && labels[i].equals(routeName(routes.get(j)))){
                labels[i]+=" · "+routes.get(i).id;
                break;
            }
        }
        adapter.setNotifyOnChange(false);
        adapter.clear();
        adapter.addAll(labels);
        adapter.notifyDataSetChanged();
        list.clearChoices();
        list.setItemChecked(checked,true);
    }

    @Override public void routesChanged(){refresh();refreshRoutes();}

    @Override public void focus(boolean available){
        if(!live)return;
        try{
            if(available && !microphoneGranted())throw new SecurityException();
            if(!available && picture!=null)picture.update(status(),false,false);
            if(!live)return;
            if(started)media.audio(available);
            else if(available && waitingForAudio!=null)connect(waitingForAudio);
            if(!available && routesDialog!=null){routesDialog.dismiss();routesDialog=null;}
            refresh();
        }catch(Exception | LinkageError failure){fail();}
    }

    @Override public void lost(){
        if(!live)return;
        stop();
        sink.error(Texts.get(R.string.call_audio_lost));
    }

    private void connect(JSONObject state) throws Exception {
        if(!audio.available()){waitingForAudio=state;return;}
        waitingForAudio=null;
        if(!microphoneGranted())throw new SecurityException();
        media.start(state,!incoming,videoCall && resumed && visible());
        started=true;
        for(byte[] signal:signals)media.signal(signal);
        signals.clear();
        refresh();
    }

    public void update(JSONObject update){
        if(update==null)return;
        try{
            String type=update.optString("@type");
            String extra=update.optString("@extra");
            Boolean cancelledVideo=cancelledCreates.remove(extra);
            if(cancelledVideo!=null){
                if("callId".equals(type))discard(update.optInt("id"),0,cancelledVideo);
                return;
            }
            if(extra.startsWith("rustics-call-")){
                if(!live || !extra.startsWith(prefix()))return;
                if(extra.equals(pending)){
                    pending=null;
                    if(!"callId".equals(type) || update.optInt("id")==0){fail();return;}
                    callId=update.optInt("id");
                    // A previous call to the same person can end during redial.
                    // Only the tagged createCall response identifies this call.
                    ArrayList<JSONObject> early=new ArrayList<>(beforeId);
                    beforeId.clear();
                    for(JSONObject item:early){
                        if(!live)break;
                        update(item);
                    }
                }else if("error".equals(type))fail();
                return;
            }
            if(group!=null)return;
            if(activity==null && !live){backgroundUpdate(app,update);return;}
            if(pending!=null){
                JSONObject call=update.optJSONObject("call");
                if("updateNewCallSignalingData".equals(type) || ("updateCall".equals(type)
                        && call!=null && call.optBoolean("is_outgoing") && call.optLong("user_id")==userId)){
                    if(beforeId.size()<128)beforeId.add(update);
                    else fail();
                }
                return;
            }
            if("updateNewCallSignalingData".equals(type)){
                if(!live || callId==0 || update.optInt("call_id")!=callId)return;
                byte[] data=Base64.decode(update.getString("data"),Base64.DEFAULT);
                if(started)media.signal(data);
                else if(signals.size()<128)signals.add(data);
                else fail();
                return;
            }
            if(!"updateCall".equals(type))return;
            JSONObject call=update.getJSONObject("call");
            int id=call.getInt("id");
            long uid=call.getLong("user_id");
            boolean out=call.optBoolean("is_outgoing");
            JSONObject state=call.getJSONObject("state");
            String st=state.optString("@type");
            if(id==incomingId && !"callStatePending".equals(st))clearIncoming(app);
            if(!live && visible() && !out && id!=0 && uid>0
                    && "callStatePending".equals(st)){
                if(!prepare())return;
                init(uid,call.optBoolean("is_video"));
                callId=id;
                incoming=true;
                caller=update.optString("caller","ID "+uid);
                offer();
                return;
            }
            if(!live || uid!=userId || incoming==out || id!=callId)return;
            if("callStateDiscarded".equals(st) || "callStateHangingUp".equals(st)){release();return;}
            if("callStateError".equals(st)){fail();return;}
            if("callStateReady".equals(st) && !started){
                if(incoming && !accepted){release();return;}
                connect(state);
            }
        }catch(Exception | LinkageError failure){fail();}
    }

    public void permission(Activity host,int code,boolean granted,boolean interrupted){
        if(group!=null && group.permission(host,code,interrupted))return;
        if(picture!=null && picture.permission(host,code,interrupted))return;
        if(host!=activity || permissionCode<0 || permissionCode!=code)return;
        permissionCode=-1;
        // Android can interrupt a request, for example when another prompt
        // is still on screen. Do not equate that with declining the call.
        if(interrupted)offer();
        else answer(granted);
    }

    private void answer(boolean granted){
        if(!incoming || !live || accepted || callId==0)return;
        if(!visible()){stop();return;}
        if(!granted){stop();sink.error(Texts.get(R.string.ui_microphone_permission_not_granted));return;}
        try{
            startAudio();
            accepted=true;
            send(obj("@type","acceptCall","call_id",callId,"protocol",media.protocol()));
            show();
        }catch(Exception | LinkageError failure){fail();}
    }

    private void fail(){
        int message=videoCall?R.string.video_call_failed:R.string.ui_couldnt_establish_voice_call;
        stop();
        sink.error(Texts.get(message));
    }

    private void release(){
        boolean wasLive=live;
        live=false;
        if(picture!=null){picture.unbind(true);picture=null;}
        if(wasLive)media.stop();
        if(audio!=null){audio.close();audio=null;}
        CallService.finish(this,app);
        dismissWindows();
        callId=0;
        userId=connectedAt=0;
        pending=caller=null;
        incoming=accepted=started=videoCall=false;
        permissionCode=-1;
        waitingForAudio=null;
        beforeId.clear();
        signals.clear();
    }

    public void stop(){
        if(group!=null){group.hangUp();return;}
        int id=callId;
        boolean video=videoCall;
        int seconds=connectedAt==0?0:(int)((SystemClock.elapsedRealtime()-connectedAt)/1000);
        if(pending!=null && id==0){
            if(cancelledCreates.size()>=64)cancelledCreates.remove(cancelledCreates.keySet().iterator().next());
            cancelledCreates.put(pending,video);
        }
        release();
        discard(id,seconds,video);
    }

    private void discard(int id,int seconds,boolean video){
        if(id==0)return;
        sink.send(obj("@type","discardCall","call_id",id,"is_disconnected",false,
                "invite_link","","duration",seconds,"is_video",video,"connection_id","0",
                "@extra","rustics-call-end-"+(++sequence)));
    }
}
