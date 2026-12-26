package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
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
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class CommunityTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject command,profile;
        int sent;
        long opened;
        @Override void cmd(String name,Object... fields){
            if(name.equals("community")){
                command=obj(fields);
                sent++;
            }else if(name.equals("profile"))profile=obj(fields);
            else if(name.equals("open"))opened=obj(fields).optLong("id");
            else super.cmd(name,fields);
        }
    }

    private ActivityController<Host> controller;
    protected Host host;
    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
    }
    @After public void stop(){controller.pause().stop().destroy();}

    static View find(View view,String label){
        if(label.contentEquals(String.valueOf(view.getContentDescription())) ||
                view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }
    static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    static View control(String label){
        View view=find(dialog().getWindow().getDecorView(),label);
        assertNotNull(label,view);
        return view;
    }
    private void startCreate(){
        find(host.getWindow().getDecorView(),"Аккаунты и настройки").performClick();
        ListView list=dialog().getListView();
        for(int i=0;i<list.getCount();i++){
            if("Новая группа или канал".equals(list.getItemAtPosition(i))){
                Shadow.<ShadowAlertDialog>extract(dialog()).clickOnItem(i);
                return;
            }
        }
        fail("Missing new chat action");
    }

    private void room(long id){
        host.onEvent(obj("event","history","chat",obj("id",id,"title","Клуб","supergroup",41),
            "items",new JSONArray(),"generation",2));
    }

    protected long management(boolean invite,boolean restrict,boolean promote){
        room(-41);
        find(host.getWindow().getDecorView(),"Открыть профиль · Клуб").performClick();
        long token=host.profile.optLong("token");
        assertNull(find(dialog().getWindow().getDecorView(),"Управление"));
        host.onEvent(obj("event","profile","chat",-41,"token",token,"manage",true));
        control("Управление").performClick();
        assertEquals("open",host.command.optString("action"));
        long session=host.command.optLong("session");
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","home","title","Клуб",
            "invite",invite,"restrict",restrict,"promote",promote));
        return session;
    }

    @Test public void profileShowsAvailableToolsAndChangingChatsClosesThem(){
        long session=management(false,false,true);
        assertNull(find(dialog().getWindow().getDecorView(),"Приглашения"));
        control("Участники").performClick();
        assertEquals("members",host.command.optString("action"));
        assertEquals(-41,host.command.optLong("chat"));
        assertEquals(session,host.command.optLong("session"));
        AlertDialog panel=dialog();
        room(-99);
        assertFalse(panel.isShowing());
        host.onEvent(obj("event","community","chat",-41,"session",session,
                "kind","error","text","Поздний ответ"));
        assertFalse(panel.isShowing());
        assertEquals("close",host.command.optString("action"));
    }

    private void members(long session){
        control("Участники").performClick();
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","members",
            "items",new JSONArray().put(obj("id",17,"name","Анна","role","chatMemberStatusMember",
                "promote",true,"restrict",true)),
            "grantable",new JSONArray().put("can_manage_chat").put("can_pin_messages").put("can_delete_messages")));
    }

    @Test public void promotionShowsOnlyAvailableRightsAndNeedsExplicitConfirmation() {
        long session=management(false,true,true);
        members(session);
        control("Анна · Участник").performClick();
        control("Назначить администратором").performClick();
        assertNull(find(dialog().getWindow().getDecorView(),"Публикация сообщений"));
        control("Закрепление сообщений").performClick();
        control("Продолжить").performClick();
        assertEquals("members",host.command.optString("action"));
        assertNotNull(control("Анна · ID 17"));
        View confirm=control("Назначить");
        confirm.performClick();
        confirm.performClick();
        assertEquals(3,host.sent);
        assertEquals("promote",host.command.optString("action"));
        assertEquals(17,host.command.optLong("id"));
        assertEquals("[\"can_pin_messages\"]",host.command.optJSONArray("rights").toString());
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","done",
            "text","Изменения сохранены."));
        confirm.performClick();
        assertEquals(3,host.sent);
        assertNotNull(control("Изменения сохранены."));
    }

    @Test public void blockCanBeCancelledAndCannotCrossAnAccountSwitch(){
        members(management(true,true,false));
        control("Анна · Участник").performClick();
        control("Заблокировать").performClick();
        View stale=control("Подтвердить блокировку");
        control("Отмена").performClick();
        stale.performClick();
        assertEquals(2,host.sent);
        control("Заблокировать").performClick();
        View confirm=control("Подтвердить блокировку");
        org.robolectric.util.ReflectionHelpers.setField(host.client,"switching",true);
        try{
            confirm.performClick();
            assertEquals(2,host.sent);
        }finally{
            org.robolectric.util.ReflectionHelpers.setField(host.client,"switching",false);
        }
        confirm.performClick();
        assertEquals("ban",host.command.optString("action"));
        assertEquals(17,host.command.optLong("id"));
    }

    @Test public void searchForSomeoneAndConfirmTheirIdentityBeforeAdding(){
        long session=management(true,false,false);
        control("Добавить участника").performClick();
        assertEquals("contacts",host.command.optString("action"));
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","contacts","items",new JSONArray()));
        ((EditText)control("Контакт или @имя")).setText("@daisy");
        control("Найти").performClick();
        assertEquals("@daisy",host.command.optString("query"));
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","contacts",
            "query","@daisy","items",new JSONArray().put(obj("id",79,"name","Мария"))));
        control("Мария · ID 79").performClick();
        assertEquals("contacts",host.command.optString("action"));
        control("Добавить").performClick();
        assertEquals(79,host.command.optLong("id"));
        assertEquals("add",host.command.optString("action"));
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","error",
                "text","Можно отправить ссылку-приглашение."));
        assertNotNull(control("Можно отправить ссылку-приглашение."));
        control("К управлению").performClick();
        assertEquals("open",host.command.optString("action"));
    }

    @Test public void revocationDismissesAConfirmationEvenWhileIdle(){
        long session=management(false,true,false);
        members(session);
        control("Анна · Участник").performClick();
        control("Исключить").performClick();
        View confirm=control("Исключить");
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","rightsChanged"));
        confirm.performClick();
        assertEquals(2,host.sent);
        assertNotNull(control("Ваши права изменились"));
        control("Проверить права").performClick();
        assertEquals("open",host.command.optString("action"));
    }

    @Test public void grantSummaryNamesTheGroupAndExplainsBuiltInPrivileges(){
        members(management(true,true,true));
        control("Анна · Участник").performClick();
        control("Назначить администратором").performClick();
        control("Продолжить").performClick();
        assertNotNull(control("Группа · Клуб"));
        assertNotNull(control("Анна · ID 17"));
        assertNotNull(control("Администратор видит журнал действий и скрытых участников, может обходить медленный режим и плату за сообщения."));
        assertEquals(2,host.sent);
    }

    @Test public void pagesKeepTheSubmittedSearchAndNewSearchRestartsAtZero(){
        long session=management(false,true,false);
        control("Участники").performClick();
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","members",
                "query","Ира","offset",0,"more",true,"total",51,
                "items",new JSONArray().put(obj("id",17,"name","Ира","role","chatMemberStatusMember"))));
        ((EditText)control("Имя или ник")).setText("Саша");
        control("Следующая страница").performClick();
        assertEquals(50,host.command.optInt("offset"));
        assertEquals("Ира",host.command.optString("query"));
        host.onEvent(obj("event","community","session",session,"chat",-41,"kind","members",
                "query","Ира","offset",50,"more",false,
                "items",new JSONArray().put(obj("id",78,"name","Ира К.","role","chatMemberStatusMember"))));
        assertNotNull(control("Предыдущая страница"));
        ((EditText)control("Имя или ник")).setText("Саша");
        control("Найти").performClick();
        assertEquals(0,host.command.optInt("offset"));
        assertEquals("Саша",host.command.optString("query"));
    }

    @Test @Config(sdk=23)
    public void forumProfileCanManageButAnAlreadyDismissedProfileCannotReopen(){
        host.onEvent(obj("event","forum","chat",-41,"title","Клуб","generation",7,"items",new JSONArray()));
        View title=find(host.getWindow().getDecorView(),"Открыть профиль · Клуб");
        assertNotNull(title);
        title.performClick();
        host.onEvent(obj("event","profile","chat",-41,"token",host.profile.optLong("token"),"manage",true));
        View stale=control("Управление");
        dialog().dismiss();
        stale.performClick();
        assertEquals(0,host.sent);
        title.performClick();
        host.onEvent(obj("event","profile","chat",-41,"token",host.profile.optLong("token"),"manage",true));
        control("Управление").performClick();
        assertEquals("open",host.command.optString("action"));
        assertEquals(-41,host.command.optLong("chat"));
    }

    @Test public void createChannelOnlyOpensTheMatchingResultOnce(){
        startCreate();
        control("Канал").performClick();
        ((EditText)control("Название")).setText("Библиотека");
        ((EditText)control("Описание")).setText("Анонсы встреч");
        View create=control("Создать канал");
        create.performClick();
        create.performClick();
        assertEquals(1,host.sent);
        assertEquals("create",host.command.optString("action"));
        assertTrue(host.command.optBoolean("channel"));
        assertEquals("Библиотека",host.command.optString("title"));
        assertEquals("Анонсы встреч",host.command.optString("description"));
        long session=host.command.optLong("session");
        assertTrue(session>0);
        host.onEvent(obj("event","community","session",session+1,"chat",0,"kind","created","id",-5));
        assertEquals(0,host.opened);
        host.onEvent(obj("event","community","session",session,"chat",0,"kind","created","id",-6));
        assertEquals(-6,host.opened);
        assertFalse(dialog().isShowing());
    }
}
