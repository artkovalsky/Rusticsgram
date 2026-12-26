package io.rustics.gram;

import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Synthetic, offline UI walk through community administration and invitations. */
final class CommunityProbe {
    private static final String TAG="RusticsBench";
    private static final long CHAT=-9401;
    private static boolean observing;
    private static JSONObject lastCommand;
    private static String lastName;

    private CommunityProbe(){}

    /** Call from BenchmarkActivity.cmd to retain commands while this probe is running. */
    static void observe(String name,Object... fields){
        if(!observing)return;
        lastName=name;
        lastCommand=obj(fields);
    }

    static void run(BenchmarkActivity host){
        Community panel=null;
        observing=true;
        try{
            host.onEvent(obj("event","auth","stage","Ready"));
            panel=new Community(host,CHAT);
            checkCommand("open");
            long session=lastCommand.optLong("session");
            if(session<=0)throw new IllegalStateException("missing synthetic session");

            panel.event(event(session,"home","title","Тестовая группа","invite",true,
                    "restrict",true,"promote",true));
            click(panel.body,"Участники");
            checkCommand("members");
            panel.event(event(session,"members","grantable",new JSONArray()
                    .put("can_pin_messages").put("can_delete_messages"),"items",new JSONArray().put(obj(
                    "id",917,"name","Тестовый участник","role","chatMemberStatusMember",
                    "promote",true,"restrict",true))));
            click(panel.body,"Тестовый участник · Участник");
            click(panel.body,"Назначить администратором");
            View pin=find(panel.body,"Закрепление сообщений");
            if(!(pin instanceof CheckBox))throw new IllegalStateException("missing pin permission checkbox");
            ((CheckBox)pin).setChecked(true);
            click(panel.body,"Продолжить");
            click(panel.body,"Назначить");
            checkCommand("promote");
            if(lastCommand.optLong("id")!=917 || !lastCommand.optJSONArray("rights").toString()
                    .equals("[\"can_pin_messages\"]"))
                throw new IllegalStateException("promotion command mismatch");
            panel.event(event(session,"done","text","Права сохранены."));

            click(panel.body,"К управлению");
            checkCommand("open");
            panel.event(event(session,"home","title","Тестовая группа","invite",true,
                    "restrict",true,"promote",true));
            click(panel.body,"Приглашения");
            checkCommand("links");
            JSONArray links=new JSONArray().put(obj("id",941,"name","Тестовая ссылка","primary",false,
                    "special",false,"editable",false,"revocable",true,"expires",0,"limit",0,
                    "approval",false,"count",2));
            panel.event(event(session,"links","page",1,"more",false,"items",links));
            click(panel.body,"Тестовая ссылка");
            click(panel.body,"Отозвать");
            checkCommand("inviteRevoke");
            panel.event(event(session,"inviteRevokeConfirm","id",941,"ticket",73));
            click(panel.body,"Подтвердить отзыв");
            checkCommand("inviteConfirmRevoke");
            if(lastCommand.optLong("id")!=941 || lastCommand.optLong("ticket")!=73)
                throw new IllegalStateException("revocation confirmation mismatch");
            panel.event(event(session,"inviteRevoked"));
            checkCommand("links");
            panel.event(event(session,"links","page",2,"more",false,"items",new JSONArray()));

            click(panel.body,"Заявки на вступление");
            checkCommand("requests");
            panel.event(event(session,"requests","more",false,"items",new JSONArray().put(obj(
                    "id",951,"user",918,"name","Заявитель","date",1,"bio","Синтетическая заявка"))));
            click(panel.body,"Заявитель · 918");
            click(panel.body,"Одобрить");
            checkCommand("inviteApprove");
            panel.event(event(session,"inviteRequestConfirm","id",951,"ticket",84,"approve",true));
            click(panel.body,"Подтвердить одобрение");
            checkCommand("inviteConfirmRequest");
            if(lastCommand.optLong("id")!=951 || lastCommand.optLong("ticket")!=84 ||
                    !lastCommand.optBoolean("approve"))
                throw new IllegalStateException("request confirmation mismatch");
            panel.event(event(session,"inviteRequestDone"));
            checkCommand("requests");
            panel.event(event(session,"requests","more",false,"items",new JSONArray()));
            Log.i(TAG,"communityProbe DONE chat="+CHAT+" session="+session+
                    " checks=promote,inviteRevoke,inviteConfirmRevoke,inviteApprove,inviteConfirmRequest");
        }catch(Throwable failure){
            Log.e(TAG,"communityProbe FAIL "+failure.getMessage(),failure);
            if(panel!=null)panel.close();
        }finally{
            observing=false;
            lastCommand=null;
            lastName=null;
        }
    }

    private static JSONObject event(long session,String kind,Object... fields){
        Object[] values=new Object[8+fields.length];
        values[0]="event";values[1]="community";values[2]="session";values[3]=session;
        values[4]="chat";values[5]=CHAT;
        values[6]="kind";values[7]=kind;
        System.arraycopy(fields,0,values,8,fields.length);
        return obj(values);
    }

    private static void checkCommand(String action){
        if(!"community".equals(lastName) || lastCommand==null || !action.equals(lastCommand.optString("action")))
            throw new IllegalStateException("expected community action "+action);
    }

    private static void click(ViewGroup root,String label){
        View target=find(root,label);
        if(target==null)throw new IllegalStateException("missing UI control: "+label);
        target.performClick();
    }

    private static View find(View view,String label){
        if(view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(label.contentEquals(String.valueOf(view.getContentDescription())))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }
}
