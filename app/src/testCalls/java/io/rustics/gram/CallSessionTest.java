package io.rustics.gram;

import android.Manifest;
import android.app.Application;
import android.app.AlertDialog;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import java.util.ArrayList;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class CallSessionTest {
    public static class Host extends ScreenTest.OfflineActivity {
        @Override void connect(){
            ReflectionHelpers.setField(client,"started",true);
            client.attach(this);
            onEvent(obj("event","auth","stage","Ready"));
        }
    }

    private static final class Peer implements CallMedia {
        Events events;
        int opens,starts,stops,signals;
        boolean noFront,noVideo,cannotStop;
        final ArrayList<Boolean> devices=new ArrayList<>();
        final ArrayList<String> pictures=new ArrayList<>();
        @Override public void prepare(Context app){}
        @Override public JSONObject protocol(){return obj("@type","callProtocol");}
        @Override public void open(long id,Events listener){opens++;events=listener;}
        @Override public void start(JSONObject state,boolean outgoing,boolean receiveVideo){
            starts++;devices.add(true);
        }
        @Override public void video(boolean receive,Lens lens){
            pictures.add(receive+"/"+lens);
            if((noFront && lens==Lens.FRONT) || (noVideo && receive) || (cannotStop && lens==Lens.OFF))
                throw new IllegalStateException();
        }
        @Override public void audio(boolean enabled){devices.add(enabled);}
        @Override public void signal(byte[] data){signals++;}
        @Override public void stop(){stops++;}
    }

    private final Peer peer=new Peer();
    private final ArrayList<JSONObject> sent=new ArrayList<>();
    private final ArrayList<String> errors=new ArrayList<>();
    private Calls owner,previous;
    private Native client;
    private ActivityController<Host> screen;
    private AudioManager manager;
    private ShadowAudioManager audio;

    @Before public void setup(){
        Application app=RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        client=Native.get(app);
        previous=ReflectionHelpers.getField(client,"callSession");
        owner=new Calls(app,new Calls.Sink(){
            public void send(JSONObject message){sent.add(message);}
            public void error(String text){errors.add(text);}
        },peer);
        ReflectionHelpers.setField(client,"callSession",owner);
        manager=app.getSystemService(AudioManager.class);
        audio=Shadow.extract(manager);
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        screen=Robolectric.buildActivity(Host.class).setup();
    }

    @After public void close(){
        owner.stop();
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        screen.pause().stop().destroy();
        ReflectionHelpers.setField(client,"callSession",previous);
    }

    private JSONObject last(){return sent.get(sent.size()-1);}
    private JSONObject state(int id,boolean outgoing,String state){
        return obj("@type","updateCall","call",obj("id",id,"user_id",42,"is_outgoing",outgoing,
                "state",obj("@type",state)));
    }
    private void deliver(JSONObject value){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,obj("event","call","value",value)),
                from(int.class,client.epoch()));
    }
    private void outgoing(int id){
        owner.dial(42);
        assertEquals("createCall",last().optString("@type"));
        deliver(obj("@type","callId","id",id,"@extra",last().optString("@extra")));
        deliver(state(id,true,"callStateReady"));
        peer.events.connected();
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
    }
    private AudioManager.OnAudioFocusChangeListener listener(){
        return audio.getLastAudioFocusRequest().listener;
    }

    @Test public void actualScreenRecreationKeepsAudioAndSignalsAndRejectsRetiredControls(){
        outgoing(31);
        Host old=screen.get();
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        screen.recreate();
        assertNotSame(old,screen.get());
        assertSame(owner,screen.get().calls);
        assertSame(screen.get(),ReflectionHelpers.getField(owner,"activity"));
        assertTrue(owner.active());
        assertEquals(1,peer.opens);
        assertEquals(1,peer.starts);
        assertEquals(0,peer.stops);
        assertFalse(stale.isShowing());
        stale.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
        assertEquals(1,sent.size());
        screen.pause().stop();
        assertNull(ReflectionHelpers.getField(owner,"activity"));
        deliver(obj("@type","updateNewCallSignalingData","call_id",31,"data","AQI="));
        assertEquals(1,peer.signals);
        peer.events.signaling(new byte[]{1,2});
        ShadowLooper.idleMainLooper();
        assertEquals("sendCallSignalingData",last().optString("@type"));
        assertEquals(31,last().optInt("call_id"));
        screen.restart().start().resume();
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(current.isShowing());
        current.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertFalse(owner.active());
        assertEquals(1,peer.stops);
        assertEquals(3,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(31,last().optInt("call_id"));
        assertTrue(errors.isEmpty());
    }

    @Test @Config(sdk={23,34}) public void transientFocusLossDetachesBothStreamsAndPermanentLossEndsOnce(){
        int before=manager.getMode();
        outgoing(32);
        assertEquals(AudioManager.MODE_IN_COMMUNICATION,manager.getMode());
        AudioManager.OnAudioFocusChangeListener focus=listener();
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        assertEquals(Arrays.asList(true,false),peer.devices);
        assertTrue(owner.active());
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals(Arrays.asList(true,false,true),peer.devices);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        assertFalse(owner.active());
        assertEquals(before,manager.getMode());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(1,peer.stops);
        assertEquals(2,sent.size());
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals(3,peer.devices.size());
        assertNull(ReflectionHelpers.getStaticField(CallService.class,"owner"));
    }

    @Test @Config(sdk={23,34}) public void microphoneRevokedInBackgroundEndsConnectedCallWithoutAFocusEvent(){
        int mode=manager.getMode();
        outgoing(81);
        AudioManager.OnAudioFocusChangeListener focus=listener();
        screen.pause().stop();
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            screen.restart().start().resume();
            assertFalse(owner.active());
            assertEquals(1,peer.stops);
            assertEquals(mode,manager.getMode());
            assertNull(ReflectionHelpers.getStaticField(CallService.class,"owner"));
            assertEquals("discardCall",last().optString("@type"));
            assertEquals(81,last().optInt("call_id"));
            assertEquals(Arrays.asList(Texts.get(R.string.ui_microphone_permission_not_granted)),errors);
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
            deliver(state(81,true,"callStateReady"));
            screen.pause().resume();
            assertEquals(2,sent.size());
            assertEquals(1,peer.starts);
            assertEquals(1,peer.stops);
            assertEquals(1,errors.size());
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void microphoneRevokedBeforeDialResponseStillDiscardsOnlyThatCall(){
        owner.dial(42);
        String pending=last().optString("@extra");
        screen.pause();
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            screen.resume();
            assertFalse(owner.active());
            assertEquals(1,sent.size());
            assertEquals(0,peer.starts);
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
        outgoing(83);
        deliver(obj("@type","callId","id",82,"@extra",pending));
        deliver(obj("@type","callId","id",82,"@extra",pending));
        assertTrue(owner.active());
        assertEquals(3,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(82,last().optInt("call_id"));
        assertEquals(1,peer.starts);
    }

    @Test public void unansweredOfferSurvivesResumeWithoutMicrophonePermission(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            deliver(state(84,false,"callStatePending"));
            screen.pause().resume();
            assertTrue(owner.active());
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            assertTrue(sent.isEmpty());
            assertTrue(errors.isEmpty());
            assertEquals(0,peer.starts);
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("acceptCall",last().optString("@type"));
        deliver(state(84,false,"callStateReady"));
        assertEquals(1,peer.starts);
        screen.pause();
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            screen.resume();
            assertFalse(owner.active());
            assertEquals(1,peer.stops);
            assertEquals("discardCall",last().optString("@type"));
            assertEquals(84,last().optInt("call_id"));
            assertEquals(2,sent.size());
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void focusDeniedNeverCreatesACallOrLeavesAService(){
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        owner.dial(42);
        assertFalse(owner.active());
        assertTrue(sent.isEmpty());
        assertFalse(errors.isEmpty());
        assertNull(ReflectionHelpers.getStaticField(CallService.class,"owner"));
    }

    @Test public void asynchronousFailureOrMediaCallbackCannotEndTheNextSession(){
        outgoing(33);
        AudioManager.OnAudioFocusChangeListener old=listener();
        CallMedia.Events events=peer.events;
        events.signaling(new byte[]{1,3});
        ShadowLooper.idleMainLooper();
        String extra=last().optString("@extra");
        owner.stop();
        outgoing(34);
        int requestCount=sent.size();
        old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        events.failed();
        events.signaling(new byte[]{4});
        deliver(obj("@type","error","@extra",extra,"code",500));
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
        assertEquals(requestCount,sent.size());
        assertEquals(1,peer.stops);
        assertTrue(errors.isEmpty());
    }

    @Test public void onlyTheAcknowledgedCallCanUseEarlyUpdatesDuringRedial(){
        outgoing(31);
        owner.stop();
        owner.dial(42);
        String pending=last().optString("@extra");
        deliver(state(31,true,"callStateDiscarded"));
        assertTrue(owner.active());
        deliver(state(31,true,"callStateReady"));
        deliver(obj("@type","updateNewCallSignalingData","call_id",31,"data","AQI="));
        deliver(obj("@type","updateNewCallSignalingData","call_id",39,"data","AgM="));
        deliver(state(39,true,"callStateReady"));
        assertEquals(1,peer.starts);
        assertEquals(0,peer.signals);
        deliver(obj("@type","callId","id",39,"@extra",pending));
        assertEquals(2,peer.starts);
        assertEquals(1,peer.signals);
        assertTrue(owner.active());
        assertTrue(errors.isEmpty());
    }

    @Test public void cancelledDialReceivesItsIdAfterRecreationAndHangsUpOnlyOnce(){
        owner.dial(42);
        String tag=last().optString("@extra");
        owner.stop();
        screen.recreate();
        deliver(obj("@type","callId","id",41,"@extra",tag));
        deliver(obj("@type","callId","id",41,"@extra",tag));
        assertEquals(2,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(41,last().optInt("call_id"));
        assertFalse(owner.active());
    }

    @Test public void incomingAcceptanceAndBackgroundTerminationNeverRedial(){
        deliver(state(45,false,"callStatePending"));
        assertTrue(sent.isEmpty());
        AlertDialog offer=ShadowAlertDialog.getLatestAlertDialog();
        offer.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("acceptCall",last().optString("@type"));
        screen.recreate();
        screen.pause().stop();
        deliver(state(45,false,"callStateReady"));
        assertEquals(1,peer.starts);
        deliver(state(45,false,"callStateDiscarded"));
        assertFalse(owner.active());
        assertEquals(1,peer.stops);
        screen.restart().start().resume();
        assertEquals(1,sent.size());
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
    }

    private void room(long chat,long user,int generation,boolean bot){
        screen.get().onEvent(obj("event","history","generation",generation,"chat",
                obj("id",chat,"user",user,"title","Чат","write",true,"bot",bot),"items",new org.json.JSONArray()));
    }

    private JSONObject video(int id,boolean outgoing,String state)throws Exception{
        JSONObject update=state(id,outgoing,state);
        update.getJSONObject("call").put("is_video",true);
        return update;
    }

    private void chooseVideo(){
        room(77,42,3,false);
        ArrayList<android.view.View> matches=new ArrayList<>();
        screen.get().getWindow().getDecorView().findViewsWithText(matches,Texts.get(R.string.ui_call_3),
                android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertFalse(matches.isEmpty());
        matches.get(0).performClick();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(choices.getButton(AlertDialog.BUTTON_NEUTRAL).isShown());
        choices.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test public void videoChoiceAndCancelledCreateKeepTheExactVideoFlagDuringRedial()throws Exception{
        chooseVideo();
        assertEquals("createCall",last().optString("@type"));
        assertTrue(last().optBoolean("is_video"));
        String videoTag=last().optString("@extra");
        owner.stop();
        owner.dial(42);
        assertFalse(last().optBoolean("is_video",true));
        String audioTag=last().optString("@extra");
        deliver(obj("@type","callId","id",88,"@extra",videoTag));
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(88,last().optInt("call_id"));
        assertTrue(last().optBoolean("is_video"));
        deliver(obj("@type","callId","id",89,"@extra",audioTag));
        deliver(state(89,true,"callStateReady"));
        assertTrue(owner.active());
        owner.stop();
        assertFalse(last().optBoolean("is_video",true));
    }

    @Test public void incomingVideoRequiresAcceptanceAndKeepsVideoIdentityWhenReopened()throws Exception{
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.CAMERA);
        AppSettings.preferences(screen.get()).edit().putBoolean("alerts",true).apply();
        deliver(video(49,false,"callStatePending"));
        assertTrue(owner.active());
        assertTrue(sent.isEmpty());
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        screen.pause().stop();
        assertFalse(stale.isShowing());
        screen.restart().start().resume();
        ShadowLooper.idleMainLooper();
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(stale,current);
        current.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("acceptCall",last().optString("@type"));
        assertEquals(49,last().optInt("call_id"));
        deliver(video(49,false,"callStateReady"));
        assertEquals(1,peer.starts);
        assertNull(Shadow.<ShadowActivity>extract(screen.get()).getLastRequestedPermission());
        owner.stop();
        assertTrue(last().optBoolean("is_video"));
    }

    private void connectVideo(int id)throws Exception{
        chooseVideo();
        deliver(obj("@type","callId","id",id,"@extra",last().optString("@extra")));
        deliver(video(id,true,"callStateReady"));
        peer.events.connected();
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
    }
    private android.view.View videoButton(String text){
        android.view.View control=findControl(text);
        assertTrue(text,control.isEnabled());
        return control;
    }

    private android.view.View findControl(String text){
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(current.isShowing());
        ArrayList<android.view.View> matches=new ArrayList<>();
        current.getWindow().getDecorView().findViewsWithText(matches,text,android.view.View.FIND_VIEWS_WITH_TEXT);
        for(android.view.View v:matches)if(v instanceof android.widget.Button
                && text.contentEquals(((android.widget.TextView)v).getText()))return v;
        fail("Missing video control: "+text);
        return null;
    }
    private String picture(){return peer.pictures.get(peer.pictures.size()-1);}

    private void visibleActions(int width,int height)throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(55);
        videoButton("Включить заднюю камеру").performClick();
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        View decor=current.getWindow().getDecorView();
        for(int pass=0;pass<2;pass++){
            decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
            decor.layout(0,0,width,height);
            ShadowLooper.idleMainLooper();
        }
        for(String text:new String[]{"Завершить","Вывод звука","Выключить камеру"}){
            View button=videoButton(text);
            assertTrue(text+" has no touch target",button.getHeight()>=48 && button.getWidth()>=48);
            Rect area=new Rect();
            assertTrue(text,button.getGlobalVisibleRect(area));
            assertEquals(text,button.getHeight(),area.height());
            assertEquals(text,button.getWidth(),area.width());
            int[] place=new int[2];
            button.getLocationInWindow(place);
            assertTrue(text+" below "+height+": "+place[1]+"+"+button.getHeight(),
                    place[1]>=0 && place[1]+button.getHeight()<=height-16);
        }
    }

    @Test @Config(qualifiers="w280dp-h460dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void narrowVideoCallKeepsEndAndCameraControlsInView()throws Exception{
        visibleActions(280,460);
    }

    @Test @Config(qualifiers="w600dp-h300dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void landscapeVideoCallKeepsEndAndCameraControlsInView()throws Exception{
        visibleActions(600,300);
    }

    @Test public void videoControlsRequireTheCurrentPeerToBeConnected()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        chooseVideo();
        deliver(obj("@type","callId","id",56,"@extra",last().optString("@extra")));
        deliver(video(56,true,"callStateReady"));
        android.view.View front=findControl("Включить переднюю камеру");
        assertFalse(front.isEnabled());
        front.performClick();
        findControl("Включить заднюю камеру").performClick();
        assertEquals("true/OFF",picture());
        peer.events.connected();
        ShadowLooper.idleMainLooper();
        videoButton("Включить переднюю камеру").performClick();
        assertEquals("true/FRONT",picture());
    }

    @Test public void missingCameraReturnsToReceiveOnlyAndRevocationStopsCapture()throws Exception{
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.grantPermissions(Manifest.permission.CAMERA);
        connectVideo(57);
        peer.noFront=true;
        videoButton("Включить переднюю камеру").performClick();
        assertTrue(owner.active());
        assertEquals("true/OFF",picture());
        assertEquals(1,errors.size());
        videoButton("Включить заднюю камеру").performClick();
        assertEquals("true/BACK",picture());
        android.view.View switchCamera=videoButton("Переключить на переднюю камеру");
        app.denyPermissions(Manifest.permission.CAMERA);
        switchCamera.performClick();
        assertEquals("true/OFF",picture());
        assertTrue(owner.active());
    }

    @Test public void failedVideoOutputFallsBackToAudioUntilResume()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        peer.noVideo=true;
        connectVideo(58);
        assertEquals("false/OFF",picture());
        assertEquals(1,errors.size());
        assertFalse(findControl("Включить переднюю камеру").isEnabled());
        peer.noVideo=false;
        screen.pause().resume();
        ShadowLooper.idleMainLooper();
        assertEquals("true/OFF",picture());
        assertTrue(owner.active());
    }

    @Test public void failureToDisableLiveCameraClosesTransport()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(59);
        videoButton("Включить переднюю камеру").performClick();
        peer.cannotStop=true;
        screen.pause();
        assertFalse(owner.active());
        assertEquals(1,peer.stops);
        assertEquals("discardCall",last().optString("@type"));
        assertTrue(last().optBoolean("is_video"));
        screen.resume();
    }

    private void remoteFrame(){
        peer.events.frame(new byte[]{80,80,80,80,(byte)128,(byte)128},2,2,0);
    }

    private void awaitRemotePicture()throws Exception{
        for(int i=0;i<200;i++){
            ShadowLooper.idleMainLooper();
            if(!visibleLabel("Ожидание видео собеседника"))return;
            Thread.sleep(5);
        }
        fail("No camera picture");
    }

    @Test public void delayedVideoCannotRestoreTheRemotePictureAfterAnOffSignal()throws Exception{
        connectVideo(98);
        assertTrue(visibleLabel("Ожидание видео собеседника"));
        remoteFrame();
        awaitRemotePicture();
        peer.events.remoteCamera(false);
        ShadowLooper.idleMainLooper();
        assertTrue(visibleLabel("Ожидание видео собеседника"));
        remoteFrame();
        for(int i=0;i<30;i++){
            Thread.sleep(5);
            ShadowLooper.idleMainLooper();
            assertTrue("A late frame was displayed",visibleLabel("Ожидание видео собеседника"));
        }
        peer.events.remoteCamera(true);
        remoteFrame();
        awaitRemotePicture();
        peer.events.remoteCamera(false);
        remoteFrame();
        peer.events.remoteCamera(true);
        remoteFrame();
        ShadowLooper.idleMainLooper();
        awaitRemotePicture();
    }

    private void captureFrame(){
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofMillis(1));
        captureAt(android.os.SystemClock.uptimeMillis());
    }

    private void captureAt(long timestamp){
        peer.events.captured(new byte[]{80,80,80,80,(byte)128,(byte)128},2,2,0,timestamp);
        ShadowLooper.idleMainLooper();
    }

    private boolean visibleLabel(String label){
        ArrayList<View> matches=new ArrayList<>();
        ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView()
                .findViewsWithText(matches,label,View.FIND_VIEWS_WITH_TEXT);
        for(View match:matches)if(match.isShown() && match instanceof android.widget.TextView
                && label.contentEquals(((android.widget.TextView)match).getText()))return true;
        return false;
    }

    @Test public void cameraIsOnlyReportedLiveAfterItsFirstFrameAndStopsIfOpeningFails()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(87);
        videoButton("Включить переднюю камеру").performClick();
        assertTrue(visibleLabel("Запуск передней камеры…"));
        assertFalse(visibleLabel("Передняя камера включена"));
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(10));
        assertEquals("true/OFF",picture());
        assertTrue(visibleLabel("Ваша камера выключена"));
        assertTrue(owner.active());
        assertEquals(1,errors.size());
        captureFrame();
        assertFalse(visibleLabel("Передняя камера включена"));
        videoButton("Включить заднюю камеру").performClick();
        captureFrame();
        assertTrue(visibleLabel("Задняя камера включена"));
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(4));
        captureFrame();
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(4));
        assertTrue(visibleLabel("Задняя камера включена"));
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(6));
        assertEquals("true/OFF",picture());
        assertTrue(owner.active());
    }

    @Test public void brokenFramesNeverCountAsCameraStartAndBackPreviewClearsOnSwitch()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(67);
        videoButton("Включить заднюю камеру").performClick();
        ArrayList<View> previews=new ArrayList<>();
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofMillis(1));
        peer.events.captured(new byte[1],640,480,0,android.os.SystemClock.uptimeMillis());
        ShadowLooper.idleMainLooper();
        assertTrue(visibleLabel("Запуск задней камеры…"));
        captureFrame();
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        do{
            Thread.sleep(5);
            ShadowLooper.idleMainLooper();
            previews.clear();
            ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView().findViewsWithText(previews,
                    Texts.get(R.string.video_call_preview),View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        }while((previews.isEmpty() || !previews.get(0).isShown()) && System.nanoTime()<deadline);
        assertEquals(1,previews.size());
        View preview=previews.get(0);
        assertTrue(preview.isShown());
        videoButton("Переключить на переднюю камеру").performClick();
        assertFalse(preview.isShown());
        assertTrue(visibleLabel("Запуск передней камеры…"));
        videoButton("Выключить камеру").performClick();
        captureFrame();
        assertFalse(preview.isShown());
    }

    @Test public void delayedCaptureCannotConfirmADifferentLensOrExtendItsDeadline()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(97);
        videoButton("Включить переднюю камеру").performClick();
        captureFrame();
        assertTrue(visibleLabel("Передняя камера включена"));
        long first=android.os.SystemClock.uptimeMillis();
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofMillis(20));
        videoButton("Переключить на заднюю камеру").performClick();
        long switched=android.os.SystemClock.uptimeMillis();
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(6));
        captureAt(first);
        captureAt(switched);
        assertTrue(visibleLabel("Запуск задней камеры…"));
        assertFalse(visibleLabel("Задняя камера включена"));
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(3));
        assertEquals("true/OFF",picture());
        videoButton("Включить заднюю камеру").performClick();
        captureAt(first);
        assertFalse(visibleLabel("Задняя камера включена"));
        captureFrame();
        assertTrue(visibleLabel("Задняя камера включена"));
    }

    @Test public void cameraTimeoutAndFramesCannotLeakAcrossPauseOrRedial()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(88);
        CallMedia.Events previous=peer.events;
        videoButton("Включить переднюю камеру").performClick();
        captureFrame();
        assertTrue(visibleLabel("Передняя камера включена"));
        screen.pause().resume();
        ShadowLooper.idleMainLooper();
        captureFrame();
        assertTrue(visibleLabel("Ваша камера выключена"));
        owner.stop();
        connectVideo(89);
        videoButton("Включить заднюю камеру").performClick();
        previous.captured(new byte[]{70,70,70,70,(byte)128,(byte)128},2,2,0,android.os.SystemClock.uptimeMillis());
        ShadowLooper.idleMainLooper();
        assertFalse(visibleLabel("Задняя камера включена"));
        captureFrame();
        assertTrue(visibleLabel("Задняя камера включена"));
        videoButton("Выключить камеру").performClick();
        ShadowLooper.shadowMainLooper().idleFor(java.time.Duration.ofSeconds(12));
        assertTrue(errors.toString(),errors.isEmpty());
        assertTrue(owner.active());
    }

    @Test public void cameraNeedsBothAndroidAccessAndAnExplicitTapAndNeverRestartsOnResume()throws Exception{
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.CAMERA);
        connectVideo(68);
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue((current.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        ShadowActivity activity=Shadow.extract(screen.get());
        assertNull(activity.getLastRequestedPermission());
        videoButton("Разрешить камеру").performClick();
        ShadowActivity.PermissionsRequest asked=activity.getLastRequestedPermission();
        assertArrayEquals(new String[]{Manifest.permission.CAMERA},asked.requestedPermissions);
        screen.pause();
        app.grantPermissions(Manifest.permission.CAMERA);
        screen.get().onRequestPermissionsResult(asked.requestCode,asked.requestedPermissions,new int[]{0});
        screen.resume();
        ShadowLooper.idleMainLooper();
        assertEquals("true/OFF",picture());
        videoButton("Включить переднюю камеру").performClick();
        assertEquals("true/FRONT",picture());
        videoButton("Переключить на заднюю камеру").performClick();
        assertEquals("true/BACK",picture());
        android.view.View retired=videoButton("Выключить камеру");
        screen.pause();
        assertEquals("false/OFF",picture());
        screen.stop().restart().start().resume();
        ShadowLooper.idleMainLooper();
        assertEquals("true/OFF",picture());
        retired.performClick();
        assertEquals("true/OFF",picture());
        assertTrue(owner.active());
        assertEquals(1,peer.starts);
    }

    @Test public void permanentOrTemporaryFocusLossMustNeverRestartVideoCapture()throws Exception{
        Shadow.<ShadowApplication>extract(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.CAMERA);
        connectVideo(69);
        videoButton("Включить заднюю камеру").performClick();
        assertEquals("true/BACK",picture());
        AudioManager.OnAudioFocusChangeListener callback=listener();
        callback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        assertEquals("false/OFF",picture());
        assertFalse(peer.devices.get(peer.devices.size()-1));
        callback.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals("true/OFF",picture());
        videoButton("Включить переднюю камеру").performClick();
        assertEquals("true/FRONT",picture());
        callback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        assertFalse(owner.active());
        assertEquals(1,peer.stops);
        assertTrue(last().optBoolean("is_video"));
    }

    @Test public void deniedCameraAndLatePermissionLeaveTheMicrophoneAndNextCallAlone()throws Exception{
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.CAMERA);
        connectVideo(70);
        videoButton("Разрешить камеру").performClick();
        ShadowActivity activity=Shadow.extract(screen.get());
        ShadowActivity.PermissionsRequest asked=activity.getLastRequestedPermission();
        screen.get().onRequestPermissionsResult(asked.requestCode,asked.requestedPermissions,new int[]{-1});
        assertTrue(owner.active());
        assertEquals("true/OFF",picture());
        assertFalse(errors.isEmpty());
        videoButton("Разрешить камеру").performClick();
        ShadowActivity.PermissionsRequest repeated=activity.getLastRequestedPermission();
        owner.stop();
        outgoing(71);
        int operations=peer.pictures.size();
        app.grantPermissions(Manifest.permission.CAMERA);
        screen.get().onRequestPermissionsResult(repeated.requestCode,repeated.requestedPermissions,new int[]{0});
        assertEquals(operations,peer.pictures.size());
        assertTrue(owner.active());
        assertEquals(1,peer.stops);
    }

    private int microphoneRequest(){
        ShadowActivity screenShadow=Shadow.extract(screen.get());
        ShadowActivity.PermissionsRequest permission=screenShadow.getLastRequestedPermission();
        assertArrayEquals(new String[]{Manifest.permission.RECORD_AUDIO},permission.requestedPermissions);
        return permission.requestCode;
    }

    @Test public void microphoneConsentCannotMoveToAnotherChatOrOverrideABotUpdate(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        for(int change=0;change<3;change++){
            room(77,42,3,false);
            app.denyPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().microphone(42);
            int request=microphoneRequest();
            if(change==0)room(55,43,4,false);
            if(change==1)room(77,42,3,true);
            if(change==2)room(77,42,4,false);
            app.grantPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().onRequestPermissionsResult(request,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertTrue("Unexpected call after change "+change,sent.isEmpty());
            assertFalse(owner.active());
        }
    }

    @Test public void lateMicrophoneResultCannotAnswerAnotherCall(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            deliver(state(51,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            int first=microphoneRequest();
            assertTrue(sent.toString(),sent.isEmpty());
            deliver(state(51,false,"callStateDiscarded"));
            screen.pause().stop().destroy();
            screen=Robolectric.buildActivity(Host.class).setup();
            deliver(state(52,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            int second=microphoneRequest();
            assertTrue(sent.toString(),sent.isEmpty());
            assertNotEquals(first,second);
            app.grantPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().onRequestPermissionsResult(first,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertTrue(sent.toString(),sent.isEmpty());
            screen.get().onRequestPermissionsResult(second,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertEquals("acceptCall",last().optString("@type"));
            assertEquals(52,last().optInt("call_id"));
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void overlappingAndroidPermissionPromptLeavesTheSecondOfferOpen(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            deliver(state(53,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            int previous=microphoneRequest();
            deliver(state(53,false,"callStateDiscarded"));
            deliver(state(54,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertTrue(sent.toString(),sent.isEmpty());
            app.grantPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().onRequestPermissionsResult(previous,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertTrue(sent.toString(),sent.isEmpty());
            AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(current.isShowing());
            current.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals("acceptCall",last().optString("@type"));
            assertEquals(54,last().optInt("call_id"));
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void restoredIncomingOfferRequiresFreshConsentAfterRotation(){
        deliver(state(78,false,"callStatePending"));
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        screen.recreate();
        assertTrue(owner.active());
        assertTrue(sent.isEmpty());
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(stale,current);
        assertTrue(current.isShowing());
        stale.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(sent.isEmpty());
        current.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(78,last().optInt("call_id"));
    }

    @Test @Config(sdk=23) public void chooseSpeakerFromCurrentDialogAndRestoreAfterEnd(){
        manager.setSpeakerphoneOn(false);
        outgoing(88);
        AlertDialog call=ShadowAlertDialog.getLatestAlertDialog();
        call.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        AlertDialog routes=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Громкая связь",routes.getListView().getItemAtPosition(1));
        Shadow.<ShadowAlertDialog>extract(routes).clickOnItem(1);
        ShadowLooper.idleMainLooper();
        assertTrue(manager.isSpeakerphoneOn());
        assertTrue(call.isShowing());
        owner.stop();
        assertFalse(manager.isSpeakerphoneOn());
        assertTrue(errors.isEmpty());
    }

    @Test @Config(shadows=CallRoutesTest.DeviceShadow.class)
    public void routePickerFollowsConnectionAndRemovalWhileOpen() throws Exception {
        AudioDeviceInfo speaker=CallRoutesTest.device(7,AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        AudioDeviceInfo headset=CallRoutesTest.device(9,AudioDeviceInfo.TYPE_USB_HEADSET);
        audio.setAvailableCommunicationDevices(Arrays.asList(speaker));
        outgoing(99);
        AlertDialog call=ShadowAlertDialog.getLatestAlertDialog();
        call.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(2,picker.getListView().getCount());
        audio.setAvailableCommunicationDevices(Arrays.asList(headset,speaker));
        audio.addOutputDevice(headset,true);
        ShadowLooper.idleMainLooper();
        assertTrue(picker.isShowing());
        CallAudio session=ReflectionHelpers.getField(owner,"audio");
        assertEquals("route model after insert",3,session.routes.options().size());
        assertEquals("adapter after insert",3,picker.getListView().getAdapter().getCount());
        assertEquals(3,picker.getListView().getCount());
        assertEquals("USB-гарнитура",picker.getListView().getItemAtPosition(1));
        audio.setAvailableCommunicationDevices(Arrays.asList(speaker));
        audio.removeOutputDevice(headset,true);
        ShadowLooper.idleMainLooper();
        assertEquals(2,picker.getListView().getCount());
        assertEquals("Громкая связь",picker.getListView().getItemAtPosition(1));
        picker.getListView().performItemClick(null,1,1);
        ShadowLooper.idleMainLooper();
        assertSame(speaker,manager.getCommunicationDevice());
        assertFalse(picker.isShowing());
        assertTrue(errors.isEmpty());
    }

    @Test public void anInterruptionBeforeConnectionCannotStartTheMicrophone(){
        owner.dial(42);
        deliver(obj("@type","callId","id",91,"@extra",last().optString("@extra")));
        AudioManager.OnAudioFocusChangeListener focus=listener();
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        deliver(state(91,true,"callStateReady"));
        assertEquals(0,peer.starts);
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
            assertFalse(owner.active());
            assertEquals(0,peer.starts);
            assertEquals("discardCall",last().optString("@type"));
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void earlyConnectionWaitsForFocusAndRestoresSignalsOnlyOnce(){
        owner.dial(42);
        deliver(obj("@type","callId","id",93,"@extra",last().optString("@extra")));
        AudioManager.OnAudioFocusChangeListener focus=listener();
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        deliver(state(93,true,"callStateReady"));
        deliver(obj("@type","updateNewCallSignalingData","call_id",93,"data","AQI="));
        assertEquals(0,peer.starts);
        assertEquals(0,peer.signals);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals(1,peer.starts);
        assertEquals(1,peer.signals);
        assertEquals(Arrays.asList(true),peer.devices);
    }

    @Test public void aLateDiscardErrorMustNotStopANewCall(){
        owner.dial(42);
        String previous=last().optString("@extra");
        owner.stop();
        outgoing(92);
        deliver(obj("@type","callId","id",89,"@extra",previous));
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(89,last().optInt("call_id"));
        deliver(obj("@type","error","code",400,"@extra",last().optString("@extra")));
        assertTrue(owner.active());
        assertTrue(errors.isEmpty());
    }

    @Test public void signOutStopsMediaAndIgnoresLaterFocusOrTransportEvents(){
        outgoing(46);
        CallMedia.Events listener=peer.events;
        owner.resetAccount();
        assertFalse(owner.active());
        int count=sent.size();
        listener.signaling(new byte[]{1});
        listener.connected();
        ShadowLooper.idleMainLooper();
        assertEquals(count,sent.size());
        assertEquals(1,peer.stops);
    }
}
