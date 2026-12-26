package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class NarrowReplyTest {
    private static View findDescription(View view,String description){
        if(description.contentEquals(String.valueOf(view.getContentDescription())))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=findDescription(group.getChildAt(i),description);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void replyingKeepsCancelVisibleAndDoesNotExposeSpoilers(){
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        host.onEvent(obj("event","history","generation",3,"chat",
                obj("id",77,"user",77,"title","Чат","write",true),"items",
                new JSONArray().put(obj("id",12,"text","секрет","spoiler",true))));
        View root=host.getWindow().getDecorView();
        View listView=findDescription(root,"Отменить ответ");
        assertNotNull(listView);
        Conversation room=org.robolectric.util.ReflectionHelpers.getField(host,"conversation");
        ListView list=org.robolectric.util.ReflectionHelpers.getField(room,"list");
        View row=list.getAdapter().getView(1,null,list);
        assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,1,12));
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        ListView choices=menu.getListView();
        int index=-1;
        for(int i=0;i<choices.getCount();i++)if("Ответить".equals(choices.getItemAtPosition(i)))index=i;
        assertTrue(index>=0);
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(index);
        TextView reply=(TextView)listView;
        assertEquals(View.VISIBLE,reply.getVisibility());
        assertTrue(reply.getText().toString().startsWith("×"));
        assertFalse(reply.getText().toString().contains("секрет"));
        assertTrue(reply.getMaxLines()>1);
        assertTrue(reply.performClick());
        assertEquals(View.GONE,reply.getVisibility());
    }
}
