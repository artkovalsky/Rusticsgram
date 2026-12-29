package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class CourierTest {
    public static class Host extends MainActivity {
        @Override void connect(){}
        @Override void cmd(String name,Object... fields){}
    }

    private SharedPreferences prefs;
    private ActivityController<Host> screen;
    private MainActivity host;
    private AlertDialog about;
    private float scale;

    @Before public void setup(){
        prefs=AppSettings.preferences(RuntimeEnvironment.getApplication());
        scale=Settings.Global.getFloat(RuntimeEnvironment.getApplication().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        prefs.edit().remove(CourierView.SETTING).remove("accessibility.reduceMotion")
                .remove(ResourcePolicy.MODE).remove("security.deviceLock").commit();
    }

    private void launch(){
        if(screen!=null)screen.pause().stop().destroy();
        screen=Robolectric.buildActivity(Host.class).setup();
        host=screen.get();
    }

    @After public void close(){
        prefs.edit().remove(CourierView.SETTING).remove("accessibility.reduceMotion")
                .remove(ResourcePolicy.MODE).remove("security.deviceLock").commit();
        if(screen!=null)screen.pause().stop().destroy();
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE,scale);
    }

    private View find(View view,int label){
        if(label==0 && view instanceof CourierView)return view;
        if(label!=0 && view instanceof TextView && Texts.get(label).contentEquals(((TextView)view).getText()))
            return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private View decor(){return host.getWindow().getDecorView();}
    private void choose(AlertDialog dialog,int label){
        View item=find(dialog.getWindow().getDecorView(),label);
        assertNotNull(item);
        while(!item.isClickable())item=(View)item.getParent();
        item.performClick();
    }
    private AlertDialog preview(){
        new AppSettings(host).show(false);
        choose(ShadowAlertDialog.getLatestAlertDialog(),R.string.ui_about);
        about=ShadowAlertDialog.getLatestAlertDialog();
        choose(about,R.string.courier_title);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(dialog.getWindow().getDecorView(),0));
        return dialog;
    }

    @Test @Config(sdk={23,34}) public void onlyExplicitOptInReplacesTheStartupMascot(){
        launch();
        assertNull(find(decor(),0));
        assertTrue(((ViewGroup)find(decor(),R.string.ui_opening_rusticsgram).getParent()).getChildAt(0) instanceof ImageView);
        AlertDialog first=preview();
        first.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertFalse(prefs.getBoolean(CourierView.SETTING,false));
        choose(about,R.string.courier_title);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(prefs.getBoolean(CourierView.SETTING,false));
        launch();
        assertNotNull(find(decor(),0));
        host.onEvent(obj("event","auth","stage","LoggingOut","revision",5));
        assertNull(find(decor(),0));
        AlertDialog current=preview();
        assertEquals(Texts.get(R.string.courier_restore),current.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        current.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        launch();
        assertNull(find(decor(),0));
    }

    @Test public void lockAndRecreationDoNotShowTheEasterEgg(){
        prefs.edit().putBoolean(CourierView.SETTING,true).commit();
        launch();
        assertNotNull(find(decor(),0));
        screen.recreate();
        host=screen.get();
        assertNull(find(decor(),0));
        prefs.edit().putBoolean("security.deviceLock",true).commit();
        launch();
        assertNull(find(decor(),0));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void shortWindowStillFitsTheSpinnerAndCaption(){
        prefs.edit().putBoolean(CourierView.SETTING,true).commit();
        launch();
        View courier=find(decor(),0);
        View caption=find(decor(),R.string.ui_opening_rusticsgram);
        ViewGroup page=(ViewGroup)caption.getParent();
        for(int[] bounds:new int[][]{{400,180},{180,320},{1280,720}}){
            int width=bounds[0],height=bounds[1];
            page.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
            page.layout(0,0,width,height);
            assertTrue(courier.getTop()>=0);
            assertTrue(courier.getHeight()>0);
            assertTrue(courier.getBottom()<=caption.getTop());
            assertTrue(caption.getHeight()>0 && caption.getBottom()<=height);
            assertEquals(width,courier.getLeft()+courier.getRight(),1);
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void actualFramesMoveTheEyeAndLetterOnlyAndEndOnTheStaticIllustration(){
        launch();
        CourierView courier=new CourierView(host);
        assertNull(ReflectionHelpers.getField(courier,"art"));
        Bitmap start=frame(courier,0),middle=frame(courier,450),end=frame(courier,CourierView.DURATION);
        assertFalse(start.sameAs(end));
        assertFalse(middle.sameAs(end));
        assertTrue(frame(courier,CourierView.DURATION+500).sameAs(end));
        assertEquals(start.getPixel(110,184),middle.getPixel(110,184));
        assertNotEquals(0,end.getPixel(110,184)>>>24);
        assertFalse(Bitmap.createBitmap(start,89,72,18,14).sameAs(Bitmap.createBitmap(end,89,72,18,14)));
        assertFalse(Bitmap.createBitmap(middle,35,48,48,44).sameAs(Bitmap.createBitmap(end,35,48,48,44)));
    }

    private Bitmap frame(CourierView courier,long ms){
        Bitmap image=Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888);
        courier.layout(0,0,256,256);
        courier.drawFrame(new Canvas(image),ms);
        return image;
    }

    private CourierView visibleCourier(){
        launch();
        screen.visible().windowFocusChanged(true);
        ShadowLooper.idleMainLooper();
        CourierView view=(CourierView)find(decor(),0);
        assertNotNull(view);
        // As in the sticker tests, Robolectric can leave an attached window invisible.
        Object info=ReflectionHelpers.getField(view,"mAttachInfo");
        ReflectionHelpers.setField(info,"mWindowVisibility",View.VISIBLE);
        assertTrue(view.isShown());
        assertEquals(View.VISIBLE,view.getWindowVisibility());
        return view;
    }

    @Test public void systemAndResourceLimitsStopPlaybackUntilAnExplicitReplay(){
        prefs.edit().putBoolean(CourierView.SETTING,true).commit();
        CourierView view=visibleCourier();
        ShadowPowerManager power=Shadow.extract(host.getSystemService(PowerManager.class));
        try{
            assertFalse(MotionSettings.disabled(host));
            view.replay();
            assertEquals(Boolean.TRUE,ReflectionHelpers.getField(view,"playing"));
            Settings.Global.putFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,0f);
            ShadowLooper.idleMainLooper();
            assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
            Settings.Global.putFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1f);
            ShadowLooper.idleMainLooper();
            assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
            view.replay();
            assertEquals(Boolean.TRUE,ReflectionHelpers.getField(view,"playing"));
            power.setIsPowerSaveMode(true);
            host.sendBroadcast(new Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
            ShadowLooper.idleMainLooper();
            assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
            power.setIsPowerSaveMode(false);
            host.sendBroadcast(new Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
            ShadowLooper.idleMainLooper();
            view.replay();
            assertEquals(Boolean.TRUE,ReflectionHelpers.getField(view,"playing"));
            prefs.edit().putString(ResourcePolicy.MODE,"ultra").commit();
            assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
            view.replay();
            assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
            prefs.edit().putString(ResourcePolicy.MODE,"auto").commit();
            host.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            assertTrue(ResourcePolicy.lightweight());
            view.replay();
            assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
        }finally{
            power.setIsPowerSaveMode(false);
        }
    }

    @Test public void reducedMotionAndLeavingTheScreenStopPlayback(){
        prefs.edit().putBoolean(CourierView.SETTING,true).putBoolean("accessibility.reduceMotion",true).commit();
        CourierView view=visibleCourier();
        assertTrue(MotionSettings.disabled(host));
        view.replay();
        assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
        prefs.edit().putBoolean("accessibility.reduceMotion",false).commit();
        assertFalse(MotionSettings.disabled(host));
        view.replay();
        assertEquals(Boolean.TRUE,ReflectionHelpers.getField(view,"playing"));
        ReflectionHelpers.setField(view,"started",SystemClock.uptimeMillis()-CourierView.DURATION);
        Canvas canvas=new Canvas(Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888));
        view.onDraw(canvas);
        view.onDraw(canvas);
        assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
        view.replay();
        assertEquals(Boolean.TRUE,ReflectionHelpers.getField(view,"playing"));
        prefs.edit().putBoolean("accessibility.reduceMotion",true).commit();
        assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
        prefs.edit().putBoolean("accessibility.reduceMotion",false).commit();
        view.replay();
        assertEquals(Boolean.TRUE,ReflectionHelpers.getField(view,"playing"));
        host.onEvent(obj("event","auth","stage","WaitPhoneNumber","revision",4));
        assertFalse(view.isAttachedToWindow());
        assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"playing"));
    }
}
