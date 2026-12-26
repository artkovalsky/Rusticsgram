package io.rustics.gram;

import android.graphics.Rect;
import android.text.Layout;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Exercises production rows and dialogs without changing system settings or a TDLib account. */
final class LayoutProbe {
    private static final String TAG="RusticsBench";

    static void run(BenchmarkActivity host){
        host.onEvent(obj("event","auth","stage","Ready"));
        StringBuilder text=new StringBuilder();
        for(int i=0;i<30;i++)text.append("Длинное сообщение 🦀 ");
        String message=text.append("Последняя строка").toString();
        Ui.Rows rows=host.ui.new Rows(true);
        rows.set(new JSONArray().put(obj("id",1,"text",message)));
        View row=rows.getView(0,null,new ListView(host));
        int width=host.ui.dp(320);
        row.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        row.layout(0,0,width,row.getMeasuredHeight());
        TextView body=find(row,message);
        Layout lines=body==null?null:body.getLayout();
        if(lines==null || body.getWidth()<host.ui.dp(260) || lines.getLineCount()<2
                || lines.getLineEnd(lines.getLineCount()-1)!=message.length()
                || lines.getEllipsisCount(lines.getLineCount()-1)!=0
                || lines.getHeight()>body.getHeight()){
            Log.e(TAG,"layoutProbe FAIL long message");
            return;
        }
        Log.i(TAG,"layoutProbe row="+width+" body="+body.getWidth()+" lines="+lines.getLineCount()+" full=true");
        host.onEvent(history(false));
        host.main.postDelayed(()->{
            TextView button=find(host.getWindow().getDecorView(),"Непрочитанные · 30");
            if(button==null || !button.isShown() || !button.performClick())
                Log.e(TAG,"layoutProbe FAIL unread button");
        },500);
    }

    private static TextView find(View view,String text){
        if(view.getVisibility()!=View.VISIBLE)return null;
        if(view instanceof TextView label && text.contentEquals(label.getText()))return label;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            TextView result=find(group.getChildAt(i),text);
            if(result!=null)return result;
        }
        return null;
    }

    private static JSONObject history(boolean jump){
        JSONArray items=new JSONArray();
        for(int i=101;i<=140;i++)items.put(obj("id",i,"text","Сообщение "+i,"sender","Автор"));
        return obj("event","history","chat",obj("id",77,"title","Тест","unread",30,"readInbox",110),
                "topic",42,"generation",15,"items",items,"page",jump?2:1,"detached",jump,
                "newer",jump,"unreadFocus",jump,"focus",jump?111:0);
    }

    static void cache(BenchmarkActivity host){
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Тест"));
        host.showCache();
    }

    static void command(BenchmarkActivity host,String command,JSONObject args){
        if(command.equals("unread")){
            if(args.optLong("chat")!=77 || args.optLong("generation")!=15 || args.optLong("topic")!=42){
                Log.e(TAG,"layoutProbe FAIL unread scope");
                return;
            }
            host.main.post(()->host.onEvent(history(true)));
            host.main.postDelayed(()->{
                TextView first=find(host.getWindow().getDecorView(),"Сообщение 111");
                if(first!=null && first.getGlobalVisibleRect(new Rect()))
                    Log.i(TAG,"layoutProbe topic=42 firstUnread=111 DONE");
                else Log.e(TAG,"layoutProbe FAIL unread not visible");
            },600);
        }else if(command.equals("cacheOpen")){
            host.main.post(()->host.onEvent(obj("event","cache","token",args.optLong("token"),
                    "snapshot",7,"total",3145728,"size",0,"age",0,"items",obj(
                            "photo",obj("count",2,"bytes",2097152),"video",obj("count",1,"bytes",1048576)))));
        }else if(command.equals("cacheClear")){
            JSONArray types=args.optJSONArray("types");
            boolean ok=args.optLong("snapshot")==7 && args.optBoolean("confirmed") && types!=null
                    && types.length()==1 && "photo".equals(types.optString(0));
            Log.i(TAG,ok?"cacheProbe confirmed photo only DONE":"cacheProbe FAIL unexpected selection");
        }
    }
}
