package io.rustics.gram;

import android.app.AlertDialog;
import android.widget.ListView;
import android.widget.EditText;
import android.view.View;
import android.view.ViewGroup;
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
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class StickerCatalogTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject catalog, sticker;
        final java.util.List<String> sequence=new java.util.ArrayList<>();
        int requests;
        @Override void cmd(String command,Object... fields){
            if(command.equals("stickerCatalog")){catalog=obj(fields);requests++;}
            else if(command.equals("sticker")){sticker=obj(fields);sequence.add(command);}
            else if(command.equals("latest"))sequence.add(command);
            else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private Conversation room;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        history(3);
    }

    private void history(int generation){
        host.onEvent(obj("event","history","generation",generation,"chat",
            obj("id",77,"title","Диалог","user",77,"write",true),"items",new JSONArray()));
        room=ReflectionHelpers.getField(host,"conversation");
    }

    @After public void stop(){controller.pause().stop().destroy();}

    private static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static void choose(String label){
        ListView list=dialog().getListView();
        assertNotNull(list);
        for(int i=0;i<list.getCount();i++){
            if(label.contentEquals(String.valueOf(list.getItemAtPosition(i)))){
                View row=list.getAdapter().getView(i,null,list);
                assertTrue(list.performItemClick(row,i,list.getItemIdAtPosition(i)));
                ShadowLooper.idleMainLooper();
                return;
            }
        }
        fail("Missing item: "+label);
    }

    @Test public void attachmentCatalogOpensInstalledRegularSets(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        assertEquals("installed",host.catalog.optString("action"));
        assertEquals("regular",host.catalog.optString("kind"));
        assertEquals(77,host.catalog.optLong("chat"));
        assertEquals(3,host.catalog.optLong("generation"));
    }

    private void event(String action,boolean ok,Object... fields){
        Object[] args=new Object[18+fields.length];
        args[0]="event";args[1]="stickerCatalog";args[2]="action";args[3]=action;
        args[4]="ok";args[5]=ok;args[6]="token";args[7]=host.catalog.optLong("token");
        args[8]="kind";args[9]=host.catalog.optString("kind");args[10]="chat";args[11]=77;
        args[12]="generation";args[13]=3;args[14]="topic";args[15]=0;
        args[16]="unused";args[17]=false;
        System.arraycopy(fields,0,args,18,fields.length);
        host.onEvent(obj(args));
    }

    private static void press(int button){
        dialog().getButton(button).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test public void previewAndRemovalRequireExplicitConfirmation(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        event("installed",true,"items",new JSONArray().put(obj("id","123","title","Cats","installed",true)));
        choose("Cats");
        assertEquals("preview",host.catalog.optString("action"));
        assertEquals("123",host.catalog.optString("set"));
        event("preview",true,"set",obj("id","123","title","Cats","installed",true),
            "items",new JSONArray().put(obj("file",51,"emoji","🐈")));
        int before=host.requests;
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(before,host.requests);
        assertEquals("Удалить",dialog().getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals("change",host.catalog.optString("action"));
        assertTrue(host.catalog.optBoolean("confirmed"));
        assertFalse(host.catalog.optBoolean("install"));
    }

    @Test public void stickerPreviewDoesNotSendUntilTheUserChoosesSend(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        event("installed",true,"items",new JSONArray().put(obj("id","123","title","Cats","installed",true)));
        choose("Cats");
        event("preview",true,"set",obj("id","123","title","Cats","installed",true),
            "items",new JSONArray().put(obj("file",51,"width",512,"height",512,"emoji","🐈")));
        choose("🐈 · 1");
        assertNull(host.sticker);
        assertEquals("asset",host.catalog.optString("action"));
        assertEquals(51,host.catalog.optInt("file"));
        event("asset",true,"path","");
        press(AlertDialog.BUTTON_POSITIVE);
        assertNotNull(host.sticker);
        assertEquals(51,host.sticker.optInt("file"));
    }

    @Test public void stickerUsesTheOpenHistoryGenerationBeforeJumpingToLatest(){
        ReflectionHelpers.setField(room,"detached",true);
        room.selectCatalogItem(obj("file",51,"width",512,"height",512,"emoji","🐈"),false);
        assertEquals(java.util.Collections.singletonList("sticker"),host.sequence);
        assertTrue(host.sticker.optBoolean("latest"));
        assertEquals(3L,host.sticker.optLong("generation"));
    }

    @Test public void stoppingTheActivityClosesAnUnfinishedCatalog(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        AlertDialog loading=dialog();
        assertTrue(loading.isShowing());
        controller.pause().stop();
        assertFalse(loading.isShowing());
        controller.start().resume();
    }

    @Test public void aResponseForAnotherTopicCannotReplaceTheCatalog(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        host.onEvent(obj("event","stickerCatalog","action","installed","ok",true,
            "token",host.catalog.optLong("token"),"kind","regular","chat",77,
            "generation",3,"topic",999,"items",
            new JSONArray().put(obj("id","123","title","Cats","installed",true))));
        assertNull(dialog().getListView());
    }

    private static EditText input(View view){
        if(view instanceof EditText)return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText found=input(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void searchRejectsAnOlderListAndShowsTheCurrentResults(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        long old=host.catalog.optLong("token");
        event("installed",true,"items",new JSONArray().put(obj("id","123","title","Cats")));
        press(AlertDialog.BUTTON_POSITIVE);
        EditText query=input(dialog().getWindow().getDecorView());
        assertNotNull(query);
        query.setText("dogs");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals("search",host.catalog.optString("action"));
        assertEquals("dogs",host.catalog.optString("query"));
        host.onEvent(obj("event","stickerCatalog","action","installed","ok",true,
            "token",old,"kind","regular","chat",77,"generation",3,"topic",0,
            "items",new JSONArray().put(obj("id","123","title","Cats"))));
        assertNull(dialog().getListView());
        event("search",true,"items",new JSONArray().put(obj("id","456","title","Dogs")));
        choose("Dogs");
        assertEquals("456",host.catalog.optString("set"));
    }

    @Test public void customEmojiUsesTheDraftAndKeepsItsIdentifier(){
        View picker=CommunityTest.find(host.getWindow().getDecorView(),"Выбрать эмодзи");
        assertNotNull(picker);
        picker.performClick();
        choose("Наборы кастомных emoji");
        assertEquals("emoji",host.catalog.optString("kind"));
        event("installed",true,"items",new JSONArray().put(obj("id","123","title","Cats")));
        choose("Cats");
        event("preview",true,"set",obj("id","123","title","Cats","installed",true),
            "items",new JSONArray().put(obj("file",51,"emoji","🐈","customId","987")));
        choose("🐈 · 1");
        press(AlertDialog.BUTTON_POSITIVE);
        EditText draft=ReflectionHelpers.getField(room,"draft");
        assertEquals("🐈",draft.getText().toString());
        assertEquals(1,draft.getText().getSpans(0,draft.length(),RichText.EmojiImage.class).length);
    }

    @Test public void installingATrendingSetRequiresConfirmationAndUpdatesThePreview(){
        host.attachments.offer(room);
        choose("Каталог стикеров");
        event("installed",true,"items",new JSONArray());
        press(AlertDialog.BUTTON_NEUTRAL);
        assertEquals("trending",host.catalog.optString("action"));
        event("trending",true,"total",1,"items",
            new JSONArray().put(obj("id","123","title","Cats","installed",false)));
        choose("Cats");
        event("preview",true,"set",obj("id","123","title","Cats","installed",false),"items",new JSONArray());
        int before=host.requests;
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(before,host.requests);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals("change",host.catalog.optString("action"));
        assertTrue(host.catalog.optBoolean("install"));
        event("change",true,"set",obj("id","123","installed",true));
        assertEquals("Удалить набор",dialog().getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
    }
}
