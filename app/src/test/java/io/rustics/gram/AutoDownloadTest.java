package io.rustics.gram;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.view.View;
import android.widget.CompoundButton;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowConnectivityManager;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
public class AutoDownloadTest {
    public static class Host extends MainActivity {
        final ArrayList<JSONObject> commands=new ArrayList<>();
        @Override void connect() {}
        @Override void cmd(String command,Object... fields) {
            if(command.equals("autoDownload")) commands.add(Native.obj(fields));
        }
        JSONObject last() { return commands.get(commands.size()-1); }
    }

    static class Download extends AutoDownload {
        String network="wifi";
        Download(Host host) { super(host); }
        @Override String activeNetwork() { return network; }
    }

    private ActivityController<Host> controller;
    private Host host;
    private Download download;
    private int originalSlot, originalEpoch;

    @Before public void setup() {
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        originalSlot=host.client.slot();
        originalEpoch=host.client.epoch();
        ReflectionHelpers.setField(host.client,"slot",1);
        ReflectionHelpers.setField(host.client,"epoch",10);
        for(int slot=1;slot<=3;slot++) AutoDownload.clear(host,slot);
        download=new Download(host);
        download.start();
    }

    @After public void teardown() {
        if(download!=null) download.stop();
        if(host!=null){
            for(int slot=1;slot<=3;slot++) AutoDownload.clear(host,slot);
            ReflectionHelpers.setField(host.client,"slot",originalSlot);
            ReflectionHelpers.setField(host.client,"epoch",originalEpoch);
        }
        if(controller!=null) controller.pause().stop().destroy();
    }

    private CompoundButton choice(AlertDialog dialog,String label) {
        ArrayList<View> found=new ArrayList<>();
        dialog.getWindow().getDecorView().findViewsWithText(found,label,View.FIND_VIEWS_WITH_TEXT);
        for(View v:found) if(v instanceof CompoundButton && label.contentEquals(((CompoundButton)v).getText()))
            return (CompoundButton)v;
        throw new AssertionError("Missing choice "+label);
    }

    private void save(AlertDialog dialog) {
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test public void onlyKnownSafeNetworksAreEligible() {
        assertEquals("wifi",AutoDownload.classify(true,true,true,false,false,true,false,false));
        assertEquals("mobile",AutoDownload.classify(true,true,true,false,false,false,true,true));
        assertEquals("mobile",AutoDownload.classify(true,true,true,false,false,false,true,false));
        assertEquals("off",AutoDownload.classify(true,true,true,false,false,true,false,true));
        assertEquals("off",AutoDownload.classify(false,true,true,false,false,true,false,false));
        assertEquals("off",AutoDownload.classify(true,false,true,false,false,true,false,false));
        assertEquals("off",AutoDownload.classify(true,true,false,false,false,true,false,false));
        assertEquals("off",AutoDownload.classify(true,true,true,true,false,true,false,false));
        assertEquals("off",AutoDownload.classify(true,true,true,false,true,false,true,true));
        assertEquals("off",AutoDownload.classify(true,true,true,false,false,false,false,false));
        assertEquals("off",AutoDownload.classify(true,true,true,false,false,true,true,false));
    }

    @Test public void defaultOffAndRefreshAlwaysResendsForCurrentAccount() {
        download.account(42);
        assertEquals("Выключено",download.summary(true));
        assertEquals("off",host.last().optString("network"));
        int count=host.commands.size();
        download.refresh();
        assertEquals(count+1,host.commands.size());
        download.account(0);
        assertEquals("off",host.last().optString("network"));
        download.edit(true,()->fail("No account must not save"));
        assertFalse(download.summary(true).equals("Выключено"));
    }

    @Test public void savesIndependentProfilesAndRespectsMobileEvenWhenUnmetered() {
        download.account(42);
        int[] changed={0};
        download.edit(true,()->changed[0]++);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        choice(dialog,"Фото").performClick();
        choice(dialog,"Видео и GIF").performClick();
        choice(dialog,"10 МиБ").performClick();
        save(dialog);
        assertEquals(1,changed[0]);
        JSONObject command=host.last();
        assertEquals("wifi",command.optString("network"));
        assertEquals(10485760,command.optInt("maxBytes"));
        JSONArray types=command.optJSONArray("types");
        assertNotNull(types);
        assertEquals(2,types.length());
        assertEquals("photo",types.optString(0));
        assertEquals("video",types.optString(1));
        download.network="mobile";
        download.refresh();
        assertEquals("off",host.last().optString("network"));
        download.edit(false,()->changed[0]++);
        dialog=ShadowAlertDialog.getLatestAlertDialog();
        choice(dialog,"Аудио и голосовые").performClick();
        choice(dialog,"1 МиБ").performClick();
        save(dialog);
        assertEquals(2,changed[0]);
        assertEquals("mobile",host.last().optString("network"));
        assertEquals(1048576,host.last().optInt("maxBytes"));
        assertEquals("audio",host.last().optJSONArray("types").optString(0));
        download.network="off";
        download.refresh();
        assertEquals("off",host.last().optString("network"));
        download.network="wifi";
        download.refresh();
        assertEquals("wifi",host.last().optString("network"));
        assertEquals(10485760,host.last().optInt("maxBytes"));
    }

    @Test public void slotReuseAndLogoutCannotInheritPreferences() {
        download.account(42);
        download.edit(true,()->{});
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        choice(dialog,"Фото").performClick();
        save(dialog);
        assertEquals("wifi",host.last().optString("network"));
        download.account(0);
        ReflectionHelpers.setField(host.client,"slot",2);
        ReflectionHelpers.setField(host.client,"epoch",11);
        download.account(42);
        assertEquals("Выключено",download.summary(true));
        download.account(0);
        ReflectionHelpers.setField(host.client,"slot",1);
        ReflectionHelpers.setField(host.client,"epoch",12);
        download.account(99);
        assertEquals("Выключено",download.summary(true));
        download.account(0);
        download.account(42);
        assertEquals("Выключено",download.summary(true));
        AutoDownload.clear(host,1);
        download.account(0);
        download.account(42);
        assertEquals("Выключено",download.summary(true));
    }

    @Test public void editorCannotSaveIntoAnotherSessionAndStopClosesIt() {
        download.account(42);
        int[] changed={0};
        download.edit(true,()->changed[0]++);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        choice(dialog,"Фото").performClick();
        ReflectionHelpers.setField(host.client,"epoch",11);
        save(dialog);
        assertEquals(0,changed[0]);
        download.account(0);
        download.account(42);
        assertEquals("Выключено",download.summary(true));
        download.edit(false,()->changed[0]++);
        dialog=ShadowAlertDialog.getLatestAlertDialog();
        download.stop();
        assertFalse(dialog.isShowing());
        assertEquals("off",host.last().optString("network"));
        assertEquals(0,changed[0]);
    }

    private NetworkCapabilities capabilities(int transport,boolean metered,boolean validated) throws Exception {
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        caps.getClass().getMethod("addTransportType",int.class).invoke(caps,transport);
        for(int cap:new int[]{NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_NOT_VPN}) {
            caps.getClass().getMethod("addCapability",int.class).invoke(caps,cap);
        }
        if(validated) caps.getClass().getMethod("addCapability",int.class)
                .invoke(caps,NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        else caps.getClass().getMethod("removeCapability",int.class)
                .invoke(caps,NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        if(!metered) caps.getClass().getMethod("addCapability",int.class)
                .invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        else caps.getClass().getMethod("removeCapability",int.class)
                .invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        if(Build.VERSION.SDK_INT>=28) caps.getClass().getMethod("addCapability",int.class)
                .invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING);
        return caps;
    }

    @Test @Config(sdk={23,34},qualifiers="w360dp-h720dp-mdpi")
    public void platformCallbacksTrackLossRoamingAndMobileAndUnregister() throws Exception {
        download.stop();
        ConnectivityManager manager=(ConnectivityManager)host.getSystemService(Context.CONNECTIVITY_SERVICE);
        ShadowConnectivityManager shadow=Shadow.extract(manager);
        NetworkInfo wifi=ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,true);
        shadow.setActiveNetworkInfo(wifi);
        Network wifiNet=manager.getActiveNetwork();
        assertNotNull(wifiNet);
        NetworkCapabilities wifiCaps=capabilities(NetworkCapabilities.TRANSPORT_WIFI,false,true);
        shadow.setNetworkCapabilities(wifiNet,wifiCaps);
        AutoDownload live=new AutoDownload(host);
        try {
            live.start();
            NetworkInfo observedInfo=manager.getNetworkInfo(wifiNet);
            NetworkCapabilities observedCaps=manager.getNetworkCapabilities(wifiNet);
            assertEquals("Network info="+observedInfo+" capabilities="+observedCaps,"wifi",live.activeNetwork());
            ConnectivityManager.NetworkCallback callback=ReflectionHelpers.getField(live,"callback");
            assertNotNull(callback);
            assertTrue(shadow.getNetworkCallbacks().contains(callback));
            live.account(42);
            live.edit(true,()->{});
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            choice(dialog,"Фото").performClick();
            save(dialog);
            assertEquals("wifi",host.last().optString("network"));
            int count=host.commands.size();
            callback.onCapabilitiesChanged(wifiNet,wifiCaps);
            ShadowLooper.idleMainLooper();
            assertEquals(count,host.commands.size());

            NetworkInfo roaming=ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                    ConnectivityManager.TYPE_WIFI,0,true,true);
            ReflectionHelpers.setField(roaming,"mIsRoaming",true);
            assertTrue(roaming.isRoaming());
            shadow.setActiveNetworkInfo(roaming);
            callback.onCapabilitiesChanged(wifiNet,wifiCaps);
            ShadowLooper.idleMainLooper();
            assertEquals("off",host.last().optString("network"));
            shadow.setActiveNetworkInfo(wifi);
            shadow.setNetworkCapabilities(wifiNet,capabilities(NetworkCapabilities.TRANSPORT_WIFI,false,false));
            callback.onCapabilitiesChanged(wifiNet,wifiCaps);
            ShadowLooper.idleMainLooper();
            assertEquals("off",host.last().optString("network"));
            shadow.setNetworkCapabilities(wifiNet,wifiCaps);
            callback.onAvailable(wifiNet);
            ShadowLooper.idleMainLooper();
            assertEquals("wifi",host.last().optString("network"));

            live.edit(false,()->{});
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            choice(dialog,"Аудио и голосовые").performClick();
            save(dialog);
            shadow.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                    ConnectivityManager.TYPE_MOBILE,0,true,true));
            Network mobileNet=manager.getActiveNetwork();
            NetworkCapabilities mobileCaps=capabilities(NetworkCapabilities.TRANSPORT_CELLULAR,false,true);
            shadow.setNetworkCapabilities(mobileNet,mobileCaps);
            if(Build.VERSION.SDK_INT==23) {
                host.sendBroadcast(new Intent(ConnectivityManager.CONNECTIVITY_ACTION));
            } else callback.onAvailable(mobileNet);
            ShadowLooper.idleMainLooper();
            assertEquals("mobile",host.last().optString("network"));
            assertEquals("audio",host.last().optJSONArray("types").optString(0));
            live.stop();
            assertFalse(shadow.getNetworkCallbacks().contains(callback));
            count=host.commands.size();
            callback.onAvailable(mobileNet);
            if(Build.VERSION.SDK_INT==23)
                host.sendBroadcast(new Intent(ConnectivityManager.CONNECTIVITY_ACTION));
            ShadowLooper.idleMainLooper();
            assertEquals(count,host.commands.size());
            assertEquals("off",host.last().optString("network"));
        } finally { live.stop(); }
    }
}
