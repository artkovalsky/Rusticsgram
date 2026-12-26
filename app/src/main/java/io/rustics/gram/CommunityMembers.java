package io.rustics.gram;

import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class CommunityMembers {
    private final Community panel;

    CommunityMembers(Community panel){this.panel=panel;}

    private static String role(JSONObject user){
        switch(user.optString("role")){
            case "chatMemberStatusCreator":return "Владелец";
            case "chatMemberStatusAdministrator":return "Администратор";
            case "chatMemberStatusBanned":return "Заблокирован";
            case "chatMemberStatusRestricted":return "Ограничен";
            default:return "Участник";
        }
    }

    private static String name(JSONObject user){
        String name=user.optString("name").trim();
        return name.isEmpty()?"Пользователь "+user.optLong("id"):name;
    }

    private static String identity(JSONObject user){
        return name(user)+" · ID "+user.optLong("id");
    }

    void contacts(JSONObject result){
        panel.page("Добавить участника");
        EditText query=panel.ui.field("Контакт или @имя",InputType.TYPE_CLASS_TEXT,128);
        query.setText(result.optString("query"));
        panel.body.addView(query,FILL,WRAP);
        panel.action("Найти",()->panel.send("contacts","query",query.getText().toString().trim()));
        panel.note("Поиск по контактам Telegram. Для поиска по всему Telegram введите @имя.");
        JSONArray contacts=result.optJSONArray("items");
        if(contacts==null || contacts.length()==0)panel.note("Никого не найдено.");
        else{
            if(contacts.length()==50)panel.note("Показана часть списка. Уточните имя для поиска.");
            for(int i=0;i<contacts.length();i++){
                JSONObject user=contacts.optJSONObject(i);
                if(user==null)continue;
                panel.action(identity(user),()->{
                    panel.page("Добавить участника?");
                    panel.note(identity(user));
                    panel.body.addView(panel.button("Добавить",true,
                            ()->panel.send("add","id",user.optLong("id"))),FILL,WRAP);
                    panel.action("Отмена",()->contacts(result));
                    panel.action("К управлению",panel::home);
                });
            }
        }
        panel.action("К управлению",panel::home);
    }

    void show(JSONObject result){
        String filter=result.optString("filter");
        panel.page("admins".equals(filter)?"Права в чате":"banned".equals(filter)?"Блокировки":"Участники");
        EditText query=panel.ui.field("Имя или ник",InputType.TYPE_CLASS_TEXT,128);
        query.setText(result.optString("query"));
        panel.body.addView(query,FILL,WRAP);
        panel.action("Найти",()->panel.send("members","filter",filter,"query",query.getText().toString().trim()));
        int offset=result.optInt("offset");
        int size=result.optInt("pageSize",50);
        if(offset>0 || result.optBoolean("more"))panel.note("Страница "+(1+offset/size));
        if(offset>=size)panel.action("Предыдущая страница",()->
                panel.send("members","filter",filter,"query",result.optString("query"),"offset",offset-size));
        JSONArray users=result.optJSONArray("items");
        if(users==null || users.length()==0)panel.note("Участников не найдено.");
        else{
            if(!result.optBoolean("more") && result.optInt("total")>offset+users.length())
                panel.note("Показана часть списка. Уточните имя для поиска.");
            for(int i=0;i<users.length();i++){
                JSONObject user=users.optJSONObject(i);
                if(user==null)continue;
                String label=name(user)+" · "+role(user)+(user.optBoolean("self")?" (вы)":"");
                panel.action(label,()->member(result,user));
            }
        }
        if(result.optBoolean("more"))panel.action("Следующая страница",()->
                panel.send("members","filter",filter,"query",result.optString("query"),"offset",offset+size));
        panel.action("К управлению",panel::home);
    }

    private void member(JSONObject result,JSONObject user){
        panel.page(identity(user));
        panel.note(role(user));
        if(user.optBoolean("promote")){
            boolean admin="chatMemberStatusAdministrator".equals(user.optString("role"));
            if(!admin || !result.optBoolean("basic"))
                panel.action(admin?"Изменить права":"Назначить администратором",()->rights(result,user,admin));
            if(admin)panel.action("Снять полномочия",()->confirm(result,user,"demote",
                    "Снять полномочия?","Участник потеряет все права администратора.","Снять полномочия"));
        }
        if(user.optBoolean("restrict")){
            if("chatMemberStatusBanned".equals(user.optString("role"))){
                panel.action("Разблокировать",()->confirm(result,user,"unban",
                        "Разблокировать участника?","Он сможет снова вступить в чат.","Разблокировать"));
            }else{
                panel.action("Исключить",()->confirm(result,user,"remove","Исключить участника?",
                        "Участник покинет чат. В дальнейшем его можно будет пригласить снова.","Исключить"));
                if(!result.optBoolean("basic"))
                    panel.action("Заблокировать",()->confirm(result,user,"ban","Заблокировать участника?",
                            "Он потеряет доступ к чату до разблокировки. Telegram может удалить его сообщения.",
                            "Подтвердить блокировку"));
            }
        }
        panel.action("К списку",()->show(result));
    }

    private void confirm(JSONObject result,JSONObject user,String change,String heading,String message,String label){
        panel.page(heading);
        panel.note(identity(user));
        panel.note(message);
        panel.body.addView(panel.button(label,true,()->panel.send(change,"id",user.optLong("id"))),FILL,WRAP);
        panel.action("Отмена",()->member(result,user));
    }

    private static String permission(String key){
        switch(key){
            case "can_change_info":return "Изменение профиля чата";
            case "can_post_messages":return "Публикация сообщений";
            case "can_edit_messages":return "Правка сообщений";
            case "can_delete_messages":return "Удаление сообщений";
            case "can_invite_users":return "Приглашение участников";
            case "can_restrict_members":return "Блокировка участников";
            case "can_pin_messages":return "Закрепление сообщений";
            case "can_manage_topics":return "Управление темами";
            case "can_promote_members":return "Назначение администраторов";
            case "can_manage_video_chats":return "Управление видеочатами";
            case "can_post_stories":return "Публикация историй";
            case "can_edit_stories":return "Правка историй";
            case "can_delete_stories":return "Удаление историй";
            case "can_manage_direct_messages":return "Ответы на сообщения каналу";
            case "can_manage_tags":return "Изменение меток участников";
            case "can_send_welcome_messages":return "Приветственные сообщения";
            case "is_anonymous":return "Анонимность в группе";
            default:return "";
        }
    }

    private void rights(JSONObject result,JSONObject user,boolean admin){
        panel.page("Права в чате");
        panel.note(identity(user));
        boolean basic=result.optBoolean("basic");
        panel.note(basic?"В обычной группе у всех администраторов одинаковые права.":
                "Администратор получит доступ к журналу действий. Выберите дополнительные права.");
        ArrayList<CheckBox> boxes=new ArrayList<>();
        JSONArray allowed=result.optJSONArray("grantable");
        JSONObject previous=user.optJSONObject("rights");
        if(allowed==null)return;
        for(int i=0;i<allowed.length();i++){
            String key=allowed.optString(i);
            String label=permission(key);
            if(label.isEmpty())continue;
            CheckBox box=new CheckBox(panel.host);
            box.setText(label);
            box.setTextSize(16);
            box.setMinHeight(panel.ui.dp(48));
            box.setTextColor(panel.ui.ink);
            box.setTag(key);
            box.setChecked(basic || previous!=null && previous.optBoolean(key));
            box.setEnabled(!basic);
            boxes.add(box);
            panel.body.addView(box,FILL,WRAP);
        }
        panel.action("Продолжить",()->{
            JSONArray selected=new JSONArray();
            StringBuilder summary=new StringBuilder();
            for(CheckBox box:boxes){
                if(!box.isChecked())continue;
                selected.put(box.getTag());
                summary.append("• ").append(box.getText()).append('\n');
            }
            if(selected.length()==0)selected.put("can_manage_chat");
            panel.page(admin?"Сохранить права?":"Выдать права?");
            panel.note(identity(user));
            if(!basic)panel.note("Администратор видит журнал действий и скрытых участников, может обходить медленный режим и плату за сообщения.");
            if(summary.length()>0)panel.note(summary.toString().trim());
            panel.body.addView(panel.button(admin?"Сохранить":"Назначить",true,
                    ()->panel.send("promote","id",user.optLong("id"),"rights",selected)),FILL,WRAP);
            panel.action("Отмена",()->member(result,user));
        });
        panel.action("Отмена",()->member(result,user));
    }
}
