package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.content.res.Configuration;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.After;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
public class ConnectionDiagnosticsTest {
    private ActivityController<? extends Host> controller;
    private int originalSlot;

    private Host start(){
        return start(Host.class);
    }

    private Host start(Class<? extends Host> type){
        controller=Robolectric.buildActivity(type).setup();
        Host host=controller.get();
        originalSlot=host.client.slot();
        return host;
    }

    @After public void stop(){
        if(controller!=null){
            ReflectionHelpers.setField(controller.get().client,"slot",originalSlot);
            controller.pause().stop().destroy();
        }
    }

    public static class LargeTextHost extends Host {
        @Override protected void attachBaseContext(android.content.Context base){
            Configuration config=new Configuration(base.getResources().getConfiguration());
            config.fontScale=2f;
            super.attachBaseContext(base.createConfigurationContext(config));
        }
    }

    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject lastRequest;
        JSONObject saved;
        int proxyCommands;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("connectionDiagnostics")) lastRequest=obj(fields);
            else if(command.equals("savedProxies"))saved=obj(fields);
            else if(command.equals("proxy") || command.equals("noProxy")) proxyCommands++;
            else if(!command.equals("connectionDiagnosticsClose")) super.cmd(command,fields);
        }
    }

    private static View find(View view,String text) {
        if(text.equals(view.getContentDescription()))return view;
        if(view instanceof TextView && text.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View result=find(group.getChildAt(i),text);
                if(result!=null)return result;
            }
        }
        return null;
    }

    private static String text(View view) {
        StringBuilder result=new StringBuilder();
        if(view instanceof TextView)result.append(((TextView)view).getText());
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)result.append(text(group.getChildAt(i)));
        }
        return result.toString();
    }

    @Test public void checkingEnteredSettingsDoesNotEnableThemAndEditsInvalidateTheResult() {
        Host host=start();
        host.proxy();
        AlertDialog form=ShadowAlertDialog.getLatestAlertDialog();
        View root=form.getWindow().getDecorView();
        EditText server=(EditText)find(root,"Сервер");
        EditText port=(EditText)find(root,"Порт");
        EditText secret=(EditText)find(root,"Секрет");
        server.setText("test.invalid");
        port.setText("443");
        secret.setText("credentials");
        View test=find(root,"Проверить без включения");
        assertNotNull(test);
        test.performClick();
        assertTrue(host.lastRequest.optBoolean("candidate"));
        assertEquals("test.invalid",host.lastRequest.optString("host"));
        assertEquals(0,host.proxyCommands);
        long old=host.lastRequest.optLong("token");
        port.setText("1080");
        host.onEvent(obj("event","connectionDiagnostics","token",old,"phase","done","latencyMs",111));
        assertFalse(text(root).contains("111 мс"));
        test.performClick();
        host.onEvent(obj("event","connectionDiagnostics","token",host.lastRequest.optLong("token"),
                "phase","done","latencyMs",42));
        assertTrue(text(root).contains("42 мс"));
        assertFalse(text(root).contains("Включён прокси"));
        assertEquals(0,host.proxyCommands);
        find(root,"Включить").performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.proxyCommands);
        assertFalse(form.isShowing());
        assertEquals(0,secret.length());
    }

    @Test @Config(sdk=23) public void diagnosticsIsAvailableBeforeLogin() {
        Host host=start();
        View entry=find(host.getWindow().getDecorView(),"Диагностика подключения");
        assertNotNull(entry);
        assertTrue(entry.performClick());
        assertNotNull(host.lastRequest);
        assertTrue(host.lastRequest.optLong("token")>0);
    }

    @Test public void settingsShowSafeResultsAndIgnoreOldRequests() {
        Host host=start();
        host.onEvent(obj("event","auth","stage","Ready"));
        new AppSettings(host).show(true);
        AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
        View entry=find(settings.getWindow().getDecorView(),"Диагностика подключения");
        assertNotNull(entry);
        assertTrue(((View)entry.getParent()).performClick());
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        long old=host.lastRequest.optLong("token");
        find(dialog.getWindow().getDecorView(),"Проверить снова").performClick();
        ShadowLooper.idleMainLooper();
        long current=host.lastRequest.optLong("token");
        assertNotEquals(old,current);
        host.onEvent(obj("event","connectionDiagnostics","token",old,"phase","done",
            "state","connectionStateReady","proxy",false,"latencyMs",111));
        assertFalse(text(dialog.getWindow().getDecorView()).contains("111"));
        host.onEvent(obj("event","connectionDiagnostics","token",current,"phase","done",
            "state","connectionStateReady","proxy",true,"proxyType","mtproto","latencyMs",42,
            "server","private.invalid","secret","private-secret"));
        String message=text(dialog.getWindow().getDecorView());
        assertTrue(message.contains("42 мс"));
        assertTrue(message.contains("MTProto"));
        assertFalse(message.contains("private"));
        host.onEvent(obj("event","history","chat",obj("id",7,"title","Чат"),
            "items",new JSONArray(),"generation",1));
        assertFalse(dialog.isShowing());
        host.onEvent(obj("event","connectionDiagnostics","token",current,"phase","error",
            "reason","private-secret"));
        assertFalse(dialog.isShowing());
    }

    @Test
    @Config(sdk=34, qualifiers="w320dp-h568dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void actionsWrapAndScrollAtLargeFontSizes() {
        Host host=start(LargeTextHost.class);
        host.diagnostics.show();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        for(String label:new String[]{"Настроить прокси","Проверить снова","Закрыть"}){
            View action=find(dialog.getWindow().getDecorView(),label);
            assertTrue(action instanceof Button);
            View ancestor=action;
            while(ancestor!=null && !(ancestor instanceof ScrollView)){
                ancestor=ancestor.getParent() instanceof View ? (View)ancestor.getParent() : null;
            }
            assertNotNull(ancestor);
            assertNotEquals(1,((Button)action).getMaxLines());
            assertFalse(((Button)action).isAllCaps());
            assertTrue(action.getParent() instanceof LinearLayout);
            assertEquals(LinearLayout.VERTICAL,((LinearLayout)action.getParent()).getOrientation());
            if(label.equals("Настроить прокси")){
                int width=View.MeasureSpec.makeMeasureSpec(180,View.MeasureSpec.EXACTLY);
                int height=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);
                action.measure(width,height);
                action.layout(0,0,action.getMeasuredWidth(),action.getMeasuredHeight());
                assertTrue(((Button)action).getTextSize()>22);
                assertTrue(((Button)action).getLineCount()>1);
            }
        }
    }

    private static View dialogRoot(){
        return ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
    }

    private static JSONObject menu(long token,long revision){
        return obj("event","savedProxies","token",token,"revision",revision,
                "items",new JSONArray().put(obj("id",4,"server","example.invalid","port",443,
                        "kind","MTProto","active",false)));
    }

    @Test @Config(sdk=23) public void savedProxyIsCheckedByIdAndItsRemovalNeedsConfirmation() throws Exception {
        Host host=start();
        host.proxy();
        View saved=find(dialogRoot(),"Сохранённые прокси");
        assertNotNull(saved);
        saved.performClick();
        assertEquals("list",host.saved.optString("action"));
        long token=host.saved.optLong("token");
        host.onEvent(menu(token,1));
        View first=find(dialogRoot(),"MTProto · example.invalid:443");
        assertNotNull(first);
        first.performClick();
        find(dialogRoot(),"Проверить").performClick();
        assertEquals("ping",host.saved.optString("action"));
        assertEquals(4,host.saved.optLong("id"));
        assertFalse(host.saved.has("secret"));
        assertEquals(0,host.proxyCommands);
        host.onEvent(menu(token,3).put("id",4).put("ms",125));
        assertTrue(text(dialogRoot()).contains("125 мс"));
        find(dialogRoot(),"MTProto · example.invalid:443").performClick();
        find(dialogRoot(),"Удалить").performClick();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("ping",host.saved.optString("action"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("remove",host.saved.optString("action"));
        assertTrue(host.saved.optBoolean("confirmed"));
    }

    @Test public void proxySaveKeepsTheActiveRouteAndStaleRowsCannotActInAnotherProfile(){
        Host host=start();
        host.proxy();
        View root=dialogRoot();
        ((EditText)find(root,"Сервер")).setText("example.invalid");
        ((EditText)find(root,"Порт")).setText("443");
        EditText secret=(EditText)find(root,"Секрет");
        secret.setText("test");
        View save=find(root,"Сохранить без включения");
        assertNotNull(save);
        save.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,secret.length());
        assertEquals("save",host.saved.optString("action"));
        assertEquals(0,host.proxyCommands);
        long token=host.saved.optLong("token");
        host.onEvent(menu(token+1,1));
        assertNull(find(dialogRoot(),"MTProto · example.invalid:443"));
        host.onEvent(menu(token,2));
        find(dialogRoot(),"MTProto · example.invalid:443").performClick();
        View enable=find(dialogRoot(),"Включить");
        ReflectionHelpers.setField(host.client,"slot",host.client.slot()+1);
        host.saved=null;
        enable.performClick();
        assertNull(host.saved);
    }

    @Test public void oldProxyAndDiagnosticsDialogsCannotActOnAnotherAccount() {
        Host host=start();
        host.proxy();
        AlertDialog oldProxy=ShadowAlertDialog.getLatestAlertDialog();
        ReflectionHelpers.setField(host.client,"slot",host.client.slot()+1);
        find(oldProxy.getWindow().getDecorView(),"Отключить").performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,host.proxyCommands);

        host.diagnostics.show();
        AlertDialog oldDiagnostics=ShadowAlertDialog.getLatestAlertDialog();
        ReflectionHelpers.setField(host.client,"slot",host.client.slot()+1);
        find(oldDiagnostics.getWindow().getDecorView(),"Настроить прокси").performClick();
        ShadowLooper.idleMainLooper();
        assertSame(oldDiagnostics,ShadowAlertDialog.getLatestAlertDialog());
        assertEquals(0,host.proxyCommands);
    }

    @Test public void proxyCannotBeChangedWhileTheSameAccountIsRestarting() {
        Host host=start();
        host.proxy();
        AlertDialog oldProxy=ShadowAlertDialog.getLatestAlertDialog();
        boolean previous=ReflectionHelpers.getField(host.client,"switching");
        ReflectionHelpers.setField(host.client,"switching",true);
        try {
            find(oldProxy.getWindow().getDecorView(),"Включить").performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(0,host.proxyCommands);
        } finally {
            ReflectionHelpers.setField(host.client,"switching",previous);
        }
    }

    @Test public void delayedActionsFromAnOldDiagnosticsWindowCannotCloseANewOne() {
        Host host=start();
        host.diagnostics.show();
        AlertDialog old=ShadowAlertDialog.getLatestAlertDialog();
        View oldConfigure=find(old.getWindow().getDecorView(),"Настроить прокси");
        ReflectionHelpers.setField(host.client,"slot",host.client.slot()+1);
        host.diagnostics.show();
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(old,current);
        oldConfigure.performClick();
        ShadowLooper.idleMainLooper();
        assertSame(current,ShadowAlertDialog.getLatestAlertDialog());
        assertTrue(current.isShowing());
    }
}
