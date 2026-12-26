package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.widget.CheckBox;
import android.widget.TextView;
import java.util.ArrayList;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class MediaCacheTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject last;
        String action;
        int clears;
        @Override void cmd(String command,Object... fields){
            if(command.startsWith("cache")){
                action=command;
                last=obj(fields);
                if(command.equals("cacheClear"))clears++;
            }else super.cmd(command,fields);
        }
    }

    public static class LargeHost extends Host {
        @Override protected void attachBaseContext(android.content.Context base){
            android.content.res.Configuration config=new android.content.res.Configuration(base.getResources().getConfiguration());
            config.fontScale=2f;
            super.attachBaseContext(base.createConfigurationContext(config));
        }
    }

    private ActivityController<? extends Host> controller;
    private Host host;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Тест"));
    }
    @After public void stop(){controller.pause().stop().destroy();}

    private AlertDialog latest(){return ShadowAlertDialog.getLatestAlertDialog();}

    private void assertActionsFit(AlertDialog dialog){
        ShadowLooper.idleMainLooper();
        View root=dialog.getWindow().getDecorView();
        root.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(568,View.MeasureSpec.EXACTLY));
        root.layout(0,0,320,568);
        for(int action:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}){
            TextView button=dialog.getButton(action);
            int[] location=new int[2];
            button.getLocationInWindow(location);
            assertTrue(button.getText()+" outside "+root.getHeight()+" at "+location[1]+"+"+button.getHeight(),
                    button.getHeight()>0 && location[1]+button.getHeight()<=root.getHeight());
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void cancelAndConfirmStayReachableAtDoubleFontScale(){
        controller.pause().stop().destroy();
        controller=Robolectric.buildActivity(LargeHost.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Тест"));
        AlertDialog panel=open();
        stats(host.last.optLong("token"),7);
        label(panel,"Фото").performClick();
        label(panel,"Очистить").performClick();
        assertActionsFit(latest());
        latest().dismiss();
        ((View)label(panel,"Мобильная сеть").getParent()).performClick();
        assertActionsFit(latest());
    }

    private TextView label(AlertDialog dialog,String prefix){
        ArrayList<View> found=new ArrayList<>();
        dialog.getWindow().getDecorView().findViewsWithText(found,prefix,View.FIND_VIEWS_WITH_TEXT);
        for(View view:found)if(view instanceof TextView text && text.getText().toString().startsWith(prefix))return text;
        throw new AssertionError("Нет строки "+prefix);
    }

    private AlertDialog open(){
        new AppSettings(host).show(true);
        assertTrue(((View)label(latest(),"Данные и память").getParent()).performClick());
        assertEquals("cacheOpen",host.action);
        return latest();
    }

    private void stats(long token,long snapshot){
        host.onEvent(obj("event","cache","token",token,"snapshot",snapshot,"total",3145728,"size",0,"age",0,
                "items",obj("photo",obj("count",2,"bytes",2097152),"other",obj("count",1,"bytes",1048576))));
    }

    @Test public void limitsWaitForConfirmationAndRetryOnlyRefreshesThePanel(){
        AlertDialog dialog=open();
        long token=host.last.optLong("token");
        stats(token,7);
        assertTrue(((View)label(dialog,"Лимит кэша").getParent()).performClick());
        AlertDialog picker=latest();
        Shadow.<ShadowAlertDialog>extract(picker).clickOnItem(1);
        ShadowLooper.idleMainLooper();
        assertEquals("cacheLimit",host.action);
        assertEquals("size",host.last.optString("field"));
        assertEquals(262144,host.last.optLong("value"));
        assertEquals(7,host.last.optLong("snapshot"));
        label(dialog,"Сохраняем");
        stats(token,7);
        label(dialog,"Сохраняем");
        host.onEvent(obj("event","cacheError","token",token,"text","Лимит не изменён"));
        label(dialog,"Лимит не изменён");
        label(dialog,"Повторить").performClick();
        assertEquals("cacheOpen",host.action);
        long fresh=host.last.optLong("token");
        assertNotEquals(token,fresh);
        stats(token,9);
        label(dialog,"Считаем");
        stats(fresh,10);
        ((View)label(dialog,"Срок хранения").getParent()).performClick();
        Shadow.<ShadowAlertDialog>extract(latest()).clickOnItem(3);
        ShadowLooper.idleMainLooper();
        assertEquals("age",host.last.optString("field"));
        assertEquals(604800,host.last.optLong("value"));
        assertEquals(0,host.clears);
    }

    @Test public void loggingOutInvalidatesPendingConfirmationAndHidesSettingsEntry(){
        AlertDialog dialog=open();
        long token=host.last.optLong("token");
        stats(token,6);
        label(dialog,"Фото").performClick();
        label(dialog,"Очистить").performClick();
        AlertDialog confirmation=latest();
        host.onEvent(obj("event","auth","stage","LoggingOut"));
        assertFalse(dialog.isShowing());
        assertFalse(confirmation.isShowing());
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("cacheClose",host.action);
        assertEquals(0,host.clears);
        new AppSettings(host).show(false);
        ArrayList<View> found=new ArrayList<>();
        latest().getWindow().getDecorView().findViewsWithText(found,"Данные и память",View.FIND_VIEWS_WITH_TEXT);
        assertTrue(found.isEmpty());
    }

    @Test public void showsUsageAndConfirmsOnlySelectedTypes(){
        AlertDialog dialog=open();
        long token=host.last.optLong("token");
        assertTrue(token>0);
        stats(token+1,3);
        label(dialog,"Считаем");
        stats(token,4);
        label(dialog,"3 МиБ");
        assertFalse(label(dialog,"Прочее") instanceof CheckBox);
        TextView clear=label(dialog,"Очистить");
        assertFalse(clear.isEnabled());
        CheckBox photo=(CheckBox)label(dialog,"Фото");
        assertFalse(photo.isChecked());
        photo.performClick();
        assertTrue(clear.isEnabled());
        assertTrue(clear.getText().toString().contains("2 МиБ"));
        clear.performClick();
        AlertDialog confirm=latest();
        assertNotSame(dialog,confirm);
        assertTrue(label(confirm,"Аккаунт").getText().toString().contains("Фото"));
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,host.clears);
        clear.performClick();
        latest().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.clears);
        assertEquals(token,host.last.optLong("token"));
        assertEquals(4,host.last.optLong("snapshot"));
        assertEquals("[\"photo\"]",host.last.optJSONArray("types").toString());
        assertTrue(host.last.optBoolean("confirmed"));
        host.onEvent(obj("event","cache","token",token,"snapshot",5,"total",0,"items",obj()));
        label(dialog,"0 Б");
        label(dialog,"Wi-Fi");
        label(dialog,"Мобильная сеть");
    }

    @Test public void lateAccountInfoUpdatesProfilesWithoutDroppingCacheSelection(){
        host.onEvent(obj("event","auth","stage","WaitPhoneNumber"));
        host.onEvent(obj("event","auth","stage","Ready"));
        AlertDialog dialog=open();
        stats(host.last.optLong("token"),7);
        label(dialog,"Ждём данные аккаунта");
        CheckBox photo=(CheckBox)label(dialog,"Фото");
        photo.performClick();
        host.onEvent(obj("event","me","id",456,"name","Тест"));
        label(dialog,"Выключено");
        assertTrue(((CheckBox)label(dialog,"Фото")).isChecked());
        ((View)label(dialog,"Wi-Fi").getParent()).performClick();
        CheckBox profile=(CheckBox)label(latest(),"Фото");
        profile.performClick();
        latest().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        label(dialog,"Фото · до 5 МиБ");
        assertTrue(photo.isChecked());
    }

    @Test public void selectedFileCountsAndCombinedSizeAreClearBeforeDeletion(){
        AlertDialog dialog=open();
        long token=host.last.optLong("token");
        host.onEvent(obj("event","cache","token",token,"snapshot",1,"total",3145728,"items",
                obj("photo",obj("count",21,"bytes",2097152),"voice",obj("count",11,"bytes",1048576))));
        CheckBox photos=(CheckBox)label(dialog,"Фото");
        assertTrue(photos.getText().toString().contains("21 файл"));
        photos.performClick();
        CheckBox voice=(CheckBox)label(dialog,"Голосовые");
        assertTrue(voice.getText().toString().contains("11 файлов"));
        voice.performClick();
        label(dialog,"Очистить").performClick();
        assertTrue(label(latest(),"Аккаунт").getText().toString().contains("3 МиБ"));
        assertEquals(0,host.clears);
    }
}
