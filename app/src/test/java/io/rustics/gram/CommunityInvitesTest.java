package io.rustics.gram;

import android.content.ClipboardManager;
import android.widget.EditText;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static io.rustics.gram.Native.obj;
import static io.rustics.gram.CommunityTest.control;
import static io.rustics.gram.CommunityTest.dialog;
import static io.rustics.gram.CommunityTest.find;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class CommunityInvitesTest {
    private CommunityTest fixture;
    private CommunityTest.Host host;
    private long session;

    @Before public void start(){
        fixture=new CommunityTest();
        fixture.start();
        host=fixture.host;
        session=fixture.management(true,false,false);
        control("Приглашения").performClick();
        assertEquals("links",host.command.optString("action"));
    }

    @After public void stop(){fixture.stop();}

    private void event(String kind,Object... fields){
        Object[] args=new Object[8+fields.length];
        args[0]="event";args[1]="community";args[2]="session";args[3]=session;
        args[4]="chat";args[5]=-41;args[6]="kind";args[7]=kind;
        System.arraycopy(fields,0,args,8,fields.length);
        host.onEvent(obj(args));
    }

    private void links(){
        event("links","page",40,"more",false,"items",new JSONArray().put(obj("id",41,
            "name","","primary",true,"special",false,"editable",false,"revocable",true,
            "expires",0,"limit",0,"approval",false,"count",3)));
    }

    @Test public void copiesOnlyAfterAnExplicitActionWithoutShowingTheLink(){
        links();
        control("Основная ссылка").performClick();
        control("Скопировать").performClick();
        assertEquals("inviteCopy",host.command.optString("action"));
        assertEquals(41,host.command.optLong("id"));
        assertFalse(host.command.toString().contains("https://"));
        event("inviteCopy","id",41,"url","https://t.me/+fixture");
        ClipboardManager clipboard=host.getSystemService(ClipboardManager.class);
        assertEquals("https://t.me/+fixture",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        assertTrue(clipboard.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
        assertNull(find(dialog().getWindow().getDecorView(),"https://t.me/+fixture"));
    }

    @Test public void createsALinkWithTheChosenLimitAndExpiry(){
        links();
        control("Создать ссылку").performClick();
        ((EditText)control("Название ссылки")).setText("Клуб");
        ((EditText)control("Лимит участников")).setText("25");
        control("Создать").performClick();
        assertEquals("inviteCreate",host.command.optString("action"));
        assertEquals(40,host.command.optLong("page"));
        assertEquals("Клуб",host.command.optString("name"));
        assertEquals(25,host.command.optInt("limit"));
        assertEquals(604800,host.command.optInt("seconds"));
        assertFalse(host.command.optBoolean("approval"));
        event("inviteCreated");
        assertEquals("links",host.command.optString("action"));
    }

    @Test public void editsAnOrdinaryLinkWithoutChangingItsExpiryByDefault(){
        event("links","page",40,"more",false,"items",new JSONArray().put(obj("id",43,
            "name","Клуб","primary",false,"special",false,"editable",true,"revocable",true,
            "expires",1800000000,"limit",12,"approval",false,"count",3)));
        control("Клуб").performClick();
        control("Изменить").performClick();
        ((EditText)control("Название ссылки")).setText("Новый");
        control("Сохранить").performClick();
        assertEquals("inviteEdit",host.command.optString("action"));
        assertEquals(43,host.command.optLong("id"));
        assertEquals("Новый",host.command.optString("name"));
        assertEquals(-1,host.command.optInt("seconds"));
        assertEquals(12,host.command.optInt("limit"));
        event("inviteEdited");
        assertEquals("links",host.command.optString("action"));
    }

    @Test public void revokesOnlyAfterConfirmingTheSelectedPrimaryLink(){
        links();
        control("Основная ссылка").performClick();
        control("Отозвать").performClick();
        assertEquals("inviteRevoke",host.command.optString("action"));
        assertEquals(41,host.command.optLong("id"));
        event("inviteRevokeConfirm","id",41,"ticket",77);
        control("Подтвердить отзыв").performClick();
        assertEquals("inviteConfirmRevoke",host.command.optString("action"));
        assertEquals(41,host.command.optLong("id"));
        assertEquals(77,host.command.optLong("ticket"));
        event("inviteRevoked");
        assertEquals("links",host.command.optString("action"));
    }

    @Test public void decidesAJoinRequestOnlyAfterExplicitConfirmation(){
        links();
        control("Заявки на вступление").performClick();
        assertEquals("requests",host.command.optString("action"));
        event("requests","more",false,"items",new JSONArray().put(obj("id",51,"user",17,
            "name","Анна","date",100,"bio","Привет")));
        control("Анна · 17").performClick();
        control("Одобрить").performClick();
        assertEquals("inviteApprove",host.command.optString("action"));
        event("inviteRequestConfirm","id",51,"ticket",88,"approve",true);
        control("Подтвердить одобрение").performClick();
        assertEquals("inviteConfirmRequest",host.command.optString("action"));
        assertEquals(51,host.command.optLong("id"));
        assertEquals(88,host.command.optLong("ticket"));
        assertTrue(host.command.optBoolean("approve"));
        event("inviteRequestDone");
        assertEquals("requests",host.command.optString("action"));
    }

    @Test public void paidLinksAreReadOnlyAndShowTheirStatus(){
        event("links","page",40,"more",false,"items",new JSONArray().put(obj("id",44,
            "name","Платный клуб","primary",false,"special",true,"editable",false,"revocable",false,
            "expires",0,"limit",0,"approval",false,"count",3)));
        control("Платный клуб").performClick();
        control("Платная ссылка");
        control("Вступили · 3");
        assertNull(find(dialog().getWindow().getDecorView(),"Изменить"));
        assertNull(find(dialog().getWindow().getDecorView(),"Отозвать"));
    }

    @Test public void identicalNamesRemainDistinctThroughRevocation(){
        event("links","page",40,"more",false,"items",new JSONArray()
            .put(obj("id",61,"name","Клуб","revocable",true,"count",1))
            .put(obj("id",62,"name","Клуб","revocable",true,"count",2)));
        control("Клуб · №1").performClick();
        control("К списку").performClick();
        event("links","page",70,"more",false,"items",new JSONArray()
            .put(obj("id",71,"name","Клуб","revocable",true,"count",1))
            .put(obj("id",72,"name","Клуб","revocable",true,"count",2)));
        control("Клуб · №2").performClick();
        control("Отозвать").performClick();
        event("inviteRevokeConfirm","id",72,"ticket",77);
        control("Приглашение №2");
        control("Вступили · 2");
        control("Подтвердить отзыв").performClick();
        assertEquals(72,host.command.optLong("id"));
    }
}
