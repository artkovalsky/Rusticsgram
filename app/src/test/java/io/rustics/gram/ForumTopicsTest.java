package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadow.api.Shadow;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class ForumTopicsTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject command;
        int sent;
        String notice;
        @Override void notice(String text){notice=text;}
        @Override void cmd(String name,Object... fields){
            if(name.equals("forumManage")){
                command=obj(fields);
                sent++;
            }else super.cmd(name,fields);
        }
    }

    ActivityController<Host> controller;
    Host host;
    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
    }
    @After public void stop(){controller.pause().stop().destroy();}

    void show(boolean create,boolean busy,JSONArray items){
        host.onEvent(obj("event","forum","chat",77,"generation",4,"title","Клуб",
                "online",true,"canCreate",create,"busy",busy,"items",items));
    }
    static View find(View view,String label){
        if(label.contentEquals(String.valueOf(view.getContentDescription())) ||
                view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View result=find(group.getChildAt(i),label);
                if(result!=null)return result;
            }
        }
        return null;
    }
    View page(String label){
        View view=find(host.getWindow().getDecorView(),label);
        assertNotNull(label,view);
        return view;
    }
    static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    static EditText input(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText result=input(group.getChildAt(i));
                if(result!=null)return result;
            }
        }
        return null;
    }
    static ListView list(View view){
        if(view instanceof ListView)return (ListView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                ListView result=list(group.getChildAt(i));
                if(result!=null)return result;
            }
        }
        return null;
    }
    void menuForFirstTopic(){
        ListView list=list(host.getWindow().getDecorView());
        assertNotNull(list);
        View row=list.getAdapter().getView(0,null,list);
        View menu=find(row,"Управление темой");
        assertNotNull(menu);
        menu.performClick();
    }
    static void choose(String label){
        AlertDialog menu=dialog();
        for(int i=0;i<menu.getListView().getCount();i++){
            if(label.equals(menu.getListView().getItemAtPosition(i))){
                Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(i);
                return;
            }
        }
        fail("Missing "+label);
    }

    @Test public void creatingTopicSendsScopedCommand(){
        show(true,false,new JSONArray());
        page("Новая тема").performClick();
        AlertDialog prompt=dialog();
        assertTrue(prompt.isShowing());
        EditText name=input(prompt.getWindow().getDecorView());
        assertNotNull(name);
        name.setText("  Обсуждение  ");
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertEquals(1,host.sent);
        assertEquals("create",host.command.optString("action"));
        assertEquals("Обсуждение",host.command.optString("title"));
        assertEquals(77,host.command.optLong("chat"));
        assertEquals(4,host.command.optLong("generation"));
    }

    @Test public void topicMenuOffersPermittedActionsAndRenames(){
        show(false,false,new JSONArray().put(obj("id",12,"title","Общее",
                "canEdit",true,"canClose",true,"canPin",false,"canDelete",true)));
        menuForFirstTopic();
        assertEquals(3,dialog().getListView().getCount());
        choose("Редактировать");
        AlertDialog prompt=dialog();
        EditText name=input(prompt.getWindow().getDecorView());
        assertNotNull(name);
        assertEquals("Общее",name.getText().toString());
        name.setText("Новое");
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertEquals("edit",host.command.optString("action"));
        assertEquals(12,host.command.optLong("id"));
        assertEquals("Новое",host.command.optString("title"));
    }

    @Test public void hiddenGeneralCanBeRestoredOnlyWhilePermitted(){
        host.onEvent(obj("event","forum","chat",77,"generation",4,"title","Клуб",
                "online",true,"generalHidden",true,"items",new JSONArray()));
        page("Показать общую тему").performClick();
        assertEquals("hide",host.command.optString("action"));
        assertFalse(host.command.optBoolean("value",true));
        assertEquals(1,host.command.optLong("id"));
        host.onEvent(obj("event","forum","chat",77,"generation",4,"title","Клуб",
                "online",false,"generalHidden",false,"items",new JSONArray()));
        assertEquals(View.GONE,((View)page("Показать общую тему")).getVisibility());
    }

    @Test public void managementResultsAreShownOnlyOnTheirOwnPage(){
        show(true,false,new JSONArray());
        host.notice=null;
        host.onEvent(obj("event","forumManage","chat",88,"generation",4,"kind","error"));
        assertNull(host.notice);
        host.onEvent(obj("event","forumManage","chat",77,"generation",3,"kind","error"));
        assertNull(host.notice);
        host.onEvent(obj("event","forumManage","chat",77,"generation",4,"kind","error"));
        assertNotNull(host.notice);
    }

    @Test public void staleListDoesNotReplaceCurrentPageOrItsPermissions(){
        show(true,false,new JSONArray());
        host.onEvent(obj("event","forum","chat",77,"generation",3,"title","Старая",
                "online",false,"canCreate",false,"items",new JSONArray()));
        View create=page("Новая тема");
        assertEquals(View.VISIBLE,create.getVisibility());
        create.performClick();
        assertTrue(dialog().isShowing());
    }

    @Test public void editingCanChooseASupportedIcon(){
        host.onEvent(obj("event","forum","chat",77,"generation",4,"title","Клуб",
                "online",true,"icons",new JSONArray().put(obj("id","123","emoji","🌟")),
                "items",new JSONArray().put(obj("id",12,"title","Тема","canEdit",true))));
        menuForFirstTopic();
        choose("Редактировать");
        AlertDialog prompt=dialog();
        View picker=find(prompt.getWindow().getDecorView(),"Значок темы");
        assertTrue(picker instanceof Spinner);
        ((Spinner)picker).setSelection(2);
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertTrue(host.command.optBoolean("editIcon"));
        assertEquals("123",host.command.optString("icon"));
    }

    @Test public void largeForumCanReturnToTheFirstWindow(){
        host.onEvent(obj("event","forum","chat",77,"generation",4,"online",true,"window",12,
                "items",new JSONArray().put(obj("id",530,"title","Тема 530","canEdit",true))));
        assertTrue(page("К началу").isEnabled());
        show(true,false,new JSONArray().put(obj("id",1,"title","Общая")));
        assertTrue(page("Обновить").isEnabled());
    }

    @Test public void deletionRequiresConfirmationAndStopsWhenRightsAreRevoked(){
        show(false,false,new JSONArray().put(obj("id",12,"title","Тема","canDelete",true)));
        menuForFirstTopic();
        choose("Удалить тему");
        AlertDialog confirm=dialog();
        assertTrue(confirm.isShowing());
        TextView warning=confirm.findViewById(android.R.id.message);
        assertTrue(warning.getText().toString().contains("11 сообщений"));
        assertTrue(warning.getText().toString().contains("других участников"));
        assertEquals(0,host.sent);
        show(false,false,new JSONArray().put(obj("id",12,"title","Тема","canDelete",false)));
        assertFalse(confirm.isShowing());
        assertEquals(0,host.sent);
        show(false,false,new JSONArray().put(obj("id",12,"title","Тема","canDelete",true)));
        menuForFirstTopic();
        choose("Удалить тему");
        dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.sent);
        assertEquals("delete",host.command.optString("action"));
        assertTrue(host.command.optBoolean("confirmed"));
    }
}
