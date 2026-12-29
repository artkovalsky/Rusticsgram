package io.rustics.gram;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.HashSet;

/** Watch automatic playback preferences only while the UI has animated content. */
final class MotionSettings {
    private static final HashSet<Runnable> listeners=new HashSet<>();
    private static Context app;
    private static boolean blocked;
    private static final SharedPreferences.OnSharedPreferenceChangeListener preference=(prefs,key)->{
        if(key==null || "accessibility.reduceMotion".equals(key))refresh();
    };
    private static final BroadcastReceiver power=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){refresh();}
    };
    private static final ContentObserver scale=new ContentObserver(new Handler(Looper.getMainLooper())){
        @Override public void onChange(boolean self){refresh();}
    };

    static void watch(Context context,Runnable listener){
        if(!listeners.add(listener) || app!=null)return;
        app=context.getApplicationContext();
        AppSettings.preferences(app).registerOnSharedPreferenceChangeListener(preference);
        IntentFilter filter=new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        try{
            if(Build.VERSION.SDK_INT>=33)app.registerReceiver(power,filter,Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(power,filter);
        }catch(SecurityException ignored){}
        try{
            app.getContentResolver().registerContentObserver(Settings.Global.getUriFor(
                    Settings.Global.ANIMATOR_DURATION_SCALE),false,scale);
        }catch(SecurityException ignored){}
        blocked=disabled(app);
    }

    static void unwatch(Runnable listener){
        if(!listeners.remove(listener) || !listeners.isEmpty())return;
        AppSettings.preferences(app).unregisterOnSharedPreferenceChangeListener(preference);
        try{app.unregisterReceiver(power);}catch(IllegalArgumentException ignored){}
        try{app.getContentResolver().unregisterContentObserver(scale);}catch(SecurityException ignored){}
        app=null;
    }

    static boolean disabled(Context context){
        PowerManager manager=context.getSystemService(PowerManager.class);
        return ResourcePolicy.lightweight() || (manager!=null && manager.isPowerSaveMode()) || AppSettings.reduceMotion(context)
                || Settings.Global.getFloat(context.getContentResolver(),
                        Settings.Global.ANIMATOR_DURATION_SCALE,1f)==0f;
    }

    static boolean blocked(){return blocked;}

    static void scrolling(boolean active){
        StickerThumb.scrolling(active);
        ReactionText.scrolling(active);
    }

    static void refresh(){
        if(app==null)return;
        boolean next=disabled(app);
        if(next==blocked)return;
        blocked=next;
        for(Runnable listener:new ArrayList<>(listeners))listener.run();
    }
}
