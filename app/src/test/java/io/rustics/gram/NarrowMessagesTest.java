package io.rustics.gram;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.widget.ListView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class NarrowMessagesTest {
    public static class LargeTextActivity extends ScreenTest.OfflineActivity {
        @Override protected void attachBaseContext(Context base){
            Configuration config=new Configuration(base.getResources().getConfiguration());
            config.fontScale=2f;
            super.attachBaseContext(base.createConfigurationContext(config));
        }
    }

    private static String longMessage(){
        StringBuilder text=new StringBuilder();
        for(int i=0;i<30;i++)text.append("Длинное сообщение ");
        return text.toString();
    }

    private static TextView findText(View view,String text){
        if(view.getVisibility()!=View.VISIBLE)return null;
        if(view instanceof TextView && text.contentEquals(((TextView)view).getText()))return (TextView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                TextView found=findText(group.getChildAt(i),text);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static <T extends View> T findView(View view,Class<T> type){
        if(type.isInstance(view))return type.cast(view);
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                T found=findView(group.getChildAt(i),type);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static void measure(View view,int width){
        view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        view.layout(0,0,width,view.getMeasuredHeight());
    }

    @Test public void longMessageUsesAvailableWidthWithLargeText() throws Exception {
        Activity activity=Robolectric.buildActivity(LargeTextActivity.class).setup().get();
        assertEquals(2f,activity.getResources().getConfiguration().fontScale,.01f);
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        String message=longMessage();
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text",message)));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        TextView body=findText(row,message);
        assertNotNull(body);
        assertTrue("Long text should use the available width",body.getWidth()>=260);
        assertTrue(body.getLayout().getLineCount()>1);
        assertEquals(body.length(),body.getLayout().getLineEnd(body.getLayout().getLineCount()-1));
    }

    @Test public void replyQuotePreservesAndRevealsItsOwnSpoiler() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        JSONObject entity=new JSONObject().put("offset",3).put("length",5)
                .put("type",new JSONObject().put("@type","textEntityTypeSpoiler"));
        JSONObject quote=new JSONObject().put("text","😀 тайна").put("manual",true)
                .put("entities",new JSONArray().put(entity));
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text","Ответ")
                .put("reply",new JSONObject().put("id",42).put("quote",quote))));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        TextView quoted=findText(row,"😀 тайна");
        assertNotNull(quoted);
        assertEquals("Сообщение со скрытым текстом",quoted.getContentDescription());
        int[] location=new int[2];
        quoted.getLocationOnScreen(location);
        float x=location[0]+quoted.getTotalPaddingLeft()+quoted.getLayout().getPrimaryHorizontal(5);
        float y=location[1]+quoted.getTotalPaddingTop()+quoted.getLayout().getLineBottom(0)/2f;
        MotionEvent tap=MotionEvent.obtain(0,0,MotionEvent.ACTION_UP,x,y,0);
        rows.captureTap(tap);
        tap.recycle();
        assertTrue(rows.tap(row));
        assertNull(quoted.getContentDescription());
    }

    @Test public void forumHeaderKeepsLongTitleReadableOnNarrowScreens() throws Exception {
        ScreenTest.OfflineActivity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        LinearLayout page=new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        ForumTopics topics=new ForumTopics(activity,page,1);
        String title="Очень длинное название форума и его тем";
        topics.render(new JSONObject().put("title",title).put("items",new JSONArray()));
        measure(page,320);
        TextView heading=findText(page,title);
        assertNotNull(heading);
        assertTrue("The forum title should wrap",heading.getLayout().getLineCount()>1);
        assertEquals(0,heading.getLayout().getEllipsisCount(0));
    }

    @Test public void portraitAttachmentKeepsItsAspectRatioOnNarrowScreens() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        rows.set(new JSONArray().put(new JSONObject().put("id",1)
                .put("text","Фото\nПодпись").put("thumb","YWJj")
                .put("thumbWidth",40).put("thumbHeight",100)
                .put("media",new JSONObject().put("kind","photo"))));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        Portrait photo=findView(row,Portrait.class);
        assertNotNull(photo);
        assertEquals(View.VISIBLE,photo.getVisibility());
        assertEquals(.4f,photo.getWidth()/(float)photo.getHeight(),.02f);
        assertTrue(photo.getHeight()<=220);
        assertNotNull(findText(row,"Фото\nПодпись"));
    }

    @Test public void expandableQuoteCanBeReadWithoutHidingSurroundingText() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        String quote="Давайте встретимся на набережной у старой башни. Оттуда удобно идти до парка и можно зайти на выставку.";
        String text="Согласна!\n"+quote+"\nЯ захвачу термос.";
        JSONObject entity=new JSONObject().put("offset","Согласна!\n".length()).put("length",quote.length())
                .put("type",new JSONObject().put("@type","textEntityTypeExpandableBlockQuote"));
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text",text)
                .put("entities",new JSONArray().put(entity))));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        TextView block=findText(row,quote);
        assertNotNull(block);
        assertEquals(3,block.getMaxLines());
        TextView toggle=findText(row,"Показать полностью");
        assertNotNull(toggle);
        assertEquals(View.VISIBLE,toggle.getVisibility());
        assertTrue(toggle.getWidth()>0 && toggle.getHeight()>0);
        TextView tail=findText(row,"Я захвачу термос.");
        assertNotNull(tail);
        assertTrue(toggle.getBottom()<=tail.getTop());
        assertTrue("lines="+block.getLayout().getLineCount()+" width="+block.getWidth()+
                " ellipsis="+block.getLayout().getEllipsisCount(2),block.getLayout().getEllipsisCount(2)>0);
        toggle.performClick();
        assertTrue(block.getMaxLines()>3);
        assertNotNull(findText(row,"Согласна!"));
    }

    @Test public void splittingAQuoteClipsSpoilersWithoutCreatingPartialLinks() throws Exception {
        String text="https://example.org/a/long/path";
        JSONArray entities=new JSONArray();
        for(String type:new String[]{"textEntityTypeUrl","textEntityTypeSpoiler"})
            entities.put(new JSONObject().put("offset",0).put("length",text.length())
                    .put("type",new JSONObject().put("@type",type)));
        JSONObject item=new JSONObject().put("text",text).put("entities",entities);
        JSONArray first=RichText.slice(item,0,21).getJSONArray("entities");
        assertEquals(1,first.length());
        assertEquals("textEntityTypeSpoiler",first.getJSONObject(0).getJSONObject("type").getString("@type"));
        assertEquals(21,first.getJSONObject(0).getInt("length"));
    }

    @Test public void longReplyQuoteCanBeExpanded() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        String quote=longMessage();
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text","Ответ")
                .put("reply",new JSONObject().put("id",42).put("quote",new JSONObject()
                        .put("text",quote).put("manual",true)))));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        TextView block=findText(row,quote);
        assertNotNull(block);
        TextView toggle=findText(row,"Показать полностью");
        assertNotNull(toggle);
        assertEquals(View.VISIBLE,toggle.getVisibility());
        toggle.performClick();
        assertTrue(block.getMaxLines()>3);
    }

    @Test public void recycledRowDoesNotHandleTapsOnItsHiddenReply() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        JSONObject secret=new JSONObject().put("offset",0).put("length",5)
                .put("type",new JSONObject().put("@type","textEntityTypeSpoiler"));
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text","Ответ")
                .put("reply",new JSONObject().put("id",42).put("quote",new JSONObject()
                        .put("text","тайна").put("entities",new JSONArray().put(secret)))))
                .put(new JSONObject().put("id",2).put("text","Обычное сообщение")));
        ListView parent=new ListView(activity);
        View row=rows.getView(0,null,parent);
        measure(row,320);
        TextView oldQuote=findText(row,"тайна");
        assertNotNull(oldQuote);
        int[] location=new int[2];
        oldQuote.getLocationOnScreen(location);
        float x=location[0]+oldQuote.getLayout().getPrimaryHorizontal(2);
        float y=location[1]+oldQuote.getLayout().getLineBottom(0)/2f;
        assertSame(row,rows.getView(1,row,parent));
        measure(row,320);
        MotionEvent tap=MotionEvent.obtain(0,0,MotionEvent.ACTION_UP,x,y,0);
        rows.captureTap(tap);
        tap.recycle();
        assertFalse(rows.tap(row));
        assertNull(oldQuote.getContentDescription());
    }

    @Test public void forwardedHeadingKeepsSenderAndOriginOnSeparateLines() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text","Согласна!")
                .put("sender","Александра Ковалевская").put("forward","Проект городских прогулок по выходным")));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        TextView heading=findText(row,"Александра Ковалевская\nПереслано от Проект городских прогулок по выходным");
        assertNotNull(heading);
        assertTrue(heading.getLayout().getLineCount()>=2);
        assertEquals("Александра Ковалевская\n".length(),heading.getLayout().getLineEnd(0));
    }

    @Test public void inlineKeyboardReflowsAndKeepsOriginalButtonActions() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        Ui.Rows rows=ui.new Rows(true);
        long[] pressed={-1,-1};
        rows.openInline=(id,line,column,button)->{pressed[0]=id;pressed[1]=column;};
        JSONArray line=new JSONArray();
        for(int i=1;i<=8;i++)line.put(new JSONObject().put("text","Кнопка "+i)
                .put("type","inlineKeyboardButtonTypeCallback").put("value","YQ=="));
        rows.set(new JSONArray().put(new JSONObject().put("id",42).put("text","Сообщение")
                .put("inlineKeyboard",new JSONArray().put(line))));
        View row=rows.getView(0,null,new ListView(activity));
        measure(row,320);
        InlineButtons keyboard=findView(row,InlineButtons.class);
        assertNotNull(keyboard);
        measure(row,180);
        assertTrue(keyboard.getWidth()<=160);
        assertTrue(keyboard.getChildCount()>=4);
        TextView last=findText(row,"Кнопка 8");
        assertNotNull(last);
        assertTrue(last.performClick());
        assertArrayEquals(new long[]{42,7},pressed);
        measure(row,600);
        assertEquals(430,keyboard.getWidth());
        assertEquals(1,keyboard.getChildCount());
        JSONObject original=rows.getItem(0);
        rows.set(new JSONArray().put(new JSONObject().put("id",43).put("text","Другое")));
        row=rows.getView(0,row,new ListView(activity));
        measure(row,180);
        rows.set(new JSONArray().put(original));
        row=rows.getView(0,row,new ListView(activity));
        measure(row,180);
        assertTrue("A hidden keyboard may have been resized",keyboard.getChildCount()>=4);
    }

    @Test public void expansionSurvivesHistoryRefreshButDoesNotFollowRecycledRows() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui.Rows rows=new Ui(activity).new Rows(true);
        String text=longMessage();
        JSONObject quote=new JSONObject().put("text",text);
        JSONObject reply=new JSONObject().put("id",77).put("quote",quote);
        JSONObject one=new JSONObject().put("id",1).put("text","Ответ").put("reply",reply);
        JSONObject two=new JSONObject().put("id",2).put("text","Второй ответ").put("reply",reply);
        rows.set(new JSONArray().put(one).put(two));
        ListView list=new ListView(activity);
        View row=rows.getView(0,null,list);
        measure(row,320);
        findText(row,"Показать полностью").performClick();
        measure(row,320);
        assertTrue(findText(row,text).getMaxLines()>3);
        row=rows.getView(1,row,list);
        measure(row,320);
        assertEquals(3,findText(row,text).getMaxLines());
        rows.set(new JSONArray().put(new JSONObject(one.toString()).put("pinned",true)).put(two));
        row=rows.getView(0,row,list);
        measure(row,320);
        assertTrue("An unrelated update must not collapse the quote",findText(row,text).getMaxLines()>3);
        findText(row,"Свернуть").performClick();
        measure(row,320);
        assertEquals(3,findText(row,text).getMaxLines());
    }

    @Test
    @Config(sdk=34,qualifiers="w800dp-h1200dp-night-mdpi")
    public void wideDarkThemeKeepsExistingBubbleAndThumbnailSizes() throws Exception {
        Activity activity=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        Ui ui=new Ui(activity);
        assertTrue(ui.dark);
        Ui.Rows rows=ui.new Rows(true);
        String message=longMessage();
        rows.set(new JSONArray().put(new JSONObject().put("id",1).put("text",message))
                .put(new JSONObject().put("id",2).put("text","Фото").put("thumb","YWJj")
                        .put("thumbWidth",40).put("thumbHeight",100)
                        .put("media",new JSONObject().put("kind","photo"))));
        ListView parent=new ListView(activity);
        View row=rows.getView(0,null,parent);
        measure(row,800);
        TextView body=findText(row,message);
        assertNotNull(body);
        assertEquals(430,body.getMaxWidth());
        assertEquals(ui.ink,body.getCurrentTextColor());
        row=rows.getView(1,row,parent);
        measure(row,800);
        Portrait photo=findView(row,Portrait.class);
        assertNotNull(photo);
        assertEquals(218,photo.getWidth());
        assertEquals(138,photo.getHeight());
    }
}
