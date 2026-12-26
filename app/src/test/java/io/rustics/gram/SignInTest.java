package io.rustics.gram;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class SignInTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject submitted;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("qrLogin") || command.equals("register") || command.equals("cancelLogin")
                    || command.equals("auth")) {
                submitted=obj(fields);
                try {submitted.put("cmd",command);}catch(org.json.JSONException e){throw new AssertionError(e);}
            }else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
    }

    @After public void stop(){ controller.pause().stop().destroy(); }

    @Test public void qrExcludesOtherProfilesAfterRestartAndForgetsLoggedOutUsers() throws Exception {
        android.content.SharedPreferences prefs=host.getSharedPreferences("test-logins",0);
        javax.crypto.SecretKey key=javax.crypto.KeyGenerator.getInstance("AES").generateKey();
        Vault first=new Vault(host,prefs,key);
        first.rememberIdentity(1,obj("event","me","id",456123789L));
        first.rememberIdentity(2,obj("event","me","id",5300000000L));
        first.rememberIdentity(1,obj("event","auth","stage","Closed"));
        assertFalse(prefs.getAll().toString().contains("456123789"));
        Vault second=new Vault(host,prefs,key);
        assertEquals("[456123789,5300000000]",second.otherUsers(3).toString());
        assertEquals("[5300000000]",second.otherUsers(1).toString());
        second.rememberIdentity(2,obj("event","auth","stage","LoggingOut"));
        assertEquals("[456123789]",new Vault(host,prefs,key).otherUsers(3).toString());
        second.rememberIdentity(1,obj("event","auth","stage","WaitPhoneNumber"));
        assertEquals(0,new Vault(host,prefs,key).otherUsers(3).length());
    }

    @Test public void qrRequiresKnownIdentityBeforeIncludingAPreExistingDatabase() throws Exception {
        android.content.SharedPreferences prefs=host.getSharedPreferences("test-upgrade",0);
        javax.crypto.SecretKey key=javax.crypto.KeyGenerator.getInstance("AES").generateKey();
        Vault vault=new Vault(host,prefs,key);
        prefs.edit().putString("db.2","existing").apply();
        assertThrows(IllegalStateException.class,()->vault.otherUsers(3));
        vault.rememberIdentity(2,obj("event","auth","stage","WaitPhoneNumber"));
        assertEquals(0,vault.otherUsers(3).length());
        vault.rememberIdentity(2,obj("event","auth","stage","Ready"));
        assertThrows(IllegalStateException.class,()->vault.otherUsers(3));
        vault.rememberIdentity(2,obj("event","me","id",88));
        assertEquals("[88]",vault.otherUsers(3).toString());
    }

    private static View find(View view,String match){
        if(match.equals(view.getContentDescription()))return view;
        if(view instanceof TextView && (match.contentEquals(((TextView)view).getText())
                || match.equals(((TextView)view).getHint())))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),match);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private View find(String match){return find(host.getWindow().getDecorView(),match);}
    private JSONObject code(int revision,String first){
        JSONArray rows=new JSONArray();
        for(int i=0;i<21;i++)rows.put(i==0?first:"010101010101010101010");
        return obj("event","auth","stage","WaitOtherDeviceConfirmation","revision",revision,"qr",rows);
    }

    @Test @Config(sdk=23) public void phoneCanRequestASecureQrAndReplaceItWithoutKeepingOldActions(){
        host.onEvent(obj("event","auth","stage","WaitPhoneNumber","revision",1));
        View request=find("Войти по QR-коду");
        assertNotNull(request);
        request.performClick();
        assertEquals("qrLogin",host.submitted.optString("cmd"));
        assertEquals(1,host.submitted.optLong("revision"));
        host.onEvent(code(2,"111111110011111111111"));
        assertTrue((host.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        View old=find("QR-код для входа в Telegram");
        assertNotNull(old);
        assertFalse(old.isSaveEnabled());
        host.onEvent(code(3,"100000000000000000001"));
        assertNotSame(old,find("QR-код для входа в Telegram"));
        host.submitted=null;
        request.performClick();
        assertNull(host.submitted);
        host.onEvent(obj("event","auth","stage","WaitPassword","revision",4));
        assertNull(find("QR-код для входа в Telegram"));
        assertNotNull(find("Облачный пароль"));
    }

    @Test public void registrationRequiresCurrentTermsAgeAndNameAndDefaultsToQuiet(){
        host.onEvent(obj("event","auth","stage","WaitRegistration","revision",6,
                "terms","Первый вариант","minAge",16,"showPopup",true));
        AlertDialog old=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(old);
        host.onEvent(obj("event","auth","stage","WaitRegistration","revision",7,
                "terms","Условия Telegram","minAge",16,"showPopup",true));
        assertFalse(old.isShowing());
        AlertDialog now=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(now.isShowing());
        assertTrue((now.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        now.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        ((EditText)find("Имя")).setText("  Катя  ");
        View submit=find("Создать аккаунт");
        submit.performClick();
        assertNull(host.submitted);
        find("Прочитать условия Telegram").performClick();
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNotNull(find("Условия приняты"));
        submit.performClick();
        assertNull(host.submitted);
        ((CheckBox)find("Мне уже исполнилось 16")).setChecked(true);
        submit.performClick();
        assertEquals("register",host.submitted.optString("cmd"));
        assertTrue(host.submitted.optBoolean("silent"));
        assertTrue(host.submitted.optBoolean("accepted"));
        assertEquals("Катя",host.submitted.optString("first"));
        assertEquals(7,host.submitted.optLong("revision"));
        host.submitted=null;
        host.onEvent(obj("event","auth","stage","WaitPassword","revision",8));
        submit.performClick();
        assertNull(host.submitted);
    }

    @Test public void staleQrCancellationAndStalePhoneConfirmationAreInert(){
        host.onEvent(obj("event","auth","stage","WaitPhoneNumber","revision",1));
        ((EditText)find("+7 900 000 00 00")).setText("+79991234567");
        find("Получить код").performClick();
        AlertDialog phone=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue((phone.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        host.onEvent(code(2,"111111110011111111111"));
        phone.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.submitted);
        find("Отменить вход").performClick();
        AlertDialog cancel=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(cancel.isShowing());
        int epoch=host.client.epoch();
        try {
            ReflectionHelpers.setField(host.client,"epoch",epoch+1);
            cancel.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNull(host.submitted);
        } finally { ReflectionHelpers.setField(host.client,"epoch",epoch); }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void qrKeepsAWhiteQuietZoneAndSharpSquareModulesOnNarrowScreens(){
        host.onEvent(code(2,"101111110011111111111"));
        View qr=find("QR-код для входа в Telegram");
        qr.layout(0,0,205,232);
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(205,232,android.graphics.Bitmap.Config.ARGB_8888);
        qr.draw(new android.graphics.Canvas(image));
        int unit=205/29, left=(205-21*unit)/2, top=(232-21*unit)/2;
        for(int p=0;p<205;p++)assertEquals(android.graphics.Color.WHITE,image.getPixel(p,top-1));
        for(int p=0;p<232;p++)assertEquals(android.graphics.Color.WHITE,image.getPixel(left-1,p));
        assertEquals(android.graphics.Color.BLACK,image.getPixel(left,top));
        assertEquals(android.graphics.Color.BLACK,image.getPixel(left+unit-1,top+unit-1));
        assertEquals(android.graphics.Color.WHITE,image.getPixel(left+unit,top));
    }

    @Test public void webTermsFallbackHasNoPreselectedConsent(){
        host.onEvent(obj("event","auth","stage","WaitRegistration","revision",5,"webTerms",true));
        assertNotNull(find("Условия на telegram.org"));
        ((EditText)find("Имя")).setText("Ира");
        find("Создать аккаунт").performClick();
        assertNull(host.submitted);
        CheckBox agree=(CheckBox)find("Я принимаю условия Telegram");
        assertFalse(agree.isChecked());
        agree.performClick();
        find("Создать аккаунт").performClick();
        assertEquals("register",host.submitted.optString("cmd"));
    }

    @Test public void missingTermsOrMalformedCodeCannotAuthorizeTheUser(){
        host.onEvent(obj("event","auth","stage","WaitRegistration","revision",5));
        assertNull(find("Создать аккаунт"));
        host.onEvent(obj("event","auth","stage","WaitOtherDeviceConfirmation","revision",6,"qr",new JSONArray().put("1")));
        assertNull(find("QR-код для входа в Telegram"));
        find("Отменить вход").performClick();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNull(host.submitted);
        TextView warning=confirm.findViewById(android.R.id.message);
        assertTrue(warning.getText().toString().contains("новая сессия"));
        confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("cancelLogin",host.submitted.optString("cmd"));
        assertTrue(host.submitted.optBoolean("confirmed"));
    }
}
