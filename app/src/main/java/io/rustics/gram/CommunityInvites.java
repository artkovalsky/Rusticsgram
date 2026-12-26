package io.rustics.gram;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Build;
import android.os.PersistableBundle;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class CommunityInvites {
    private final Community community;
    private JSONObject selected;
    private String selectedLabel;
    private int selectedNumber;
    private JSONObject join;
    private Boolean decision;
    private long page;

    CommunityInvites(Community community){this.community=community;}

    private String safeName(JSONObject link){
        String name=link.optString("name","").trim();
        String lower=name.toLowerCase(Locale.ROOT);
        if(lower.contains("://") || lower.contains("t.me/") || lower.contains("telegram.me/"))return "";
        return name;
    }

    private String label(JSONObject link){
        if(link.optBoolean("primary"))return "Основная ссылка";
        String name=safeName(link);
        if(name.isEmpty())return "Ссылка без названия";
        return name;
    }

    private void links(JSONObject event){
        selected=null;
        page=event.optLong("page");
        community.page("Приглашения");
        community.action("Создать ссылку",()->form(null));
        community.action("Заявки на вступление",()->community.send("requests"));
        JSONArray items=event.optJSONArray("items");
        Map<String,Integer> counts=new HashMap<>();
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject link=items.optJSONObject(i);
            if(link!=null){String title=label(link);Integer count=counts.get(title);counts.put(title,count==null?1:count+1);}
        }
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject link=items.optJSONObject(i);
            int number=i+1;
            String title=link==null?"":label(link);
            Integer count=counts.get(title);
            String display=count!=null && count>1?title+" · №"+number:title;
            if(link!=null)community.action(display,()->{
                selectedLabel=display;
                selectedNumber=number;
                detail(link);
            });
        }
        if(event.optBoolean("more") && items!=null && items.length()>0){
            long last=items.optJSONObject(items.length()-1).optLong("id");
            community.action("Ещё ссылки",()->community.send("inviteNext","id",last));
        }
        community.action("Обновить ссылки",()->community.send("links"));
        community.action("К управлению",community::home);
    }

    private void form(JSONObject link){
        community.page(link==null?"Новая ссылка":"Изменить ссылку");
        EditText name=community.ui.field("Название ссылки",InputType.TYPE_CLASS_TEXT,32);
        EditText limit=community.ui.field("Лимит участников",InputType.TYPE_CLASS_NUMBER,5);
        name.setText(link==null?"":safeName(link));
        limit.setText(link==null?"0":String.valueOf(link.optInt("limit")));
        community.body.addView(name,FILL,WRAP);
        community.note("Лимит участников (0 — без ограничения)");
        community.body.addView(limit,FILL,WRAP);
        community.note("Срок действия");
        RadioGroup expiry=new RadioGroup(community.host);
        int[] seconds=link==null?new int[]{0,86400,604800,2592000}:new int[]{-1,0,86400,604800,2592000};
        String[] labels=link==null?new String[]{"Без срока","1 день","1 неделя","1 месяц"}:
            new String[]{"Сохранить текущий срок","Без срока","1 день","1 неделя","1 месяц"};
        for(int i=0;i<labels.length;i++){
            RadioButton radio=community.option(expiry,labels[i]);
            radio.setTag(seconds[i]);
            if(i==(link==null?2:0))radio.setChecked(true);
        }
        community.body.addView(expiry,FILL,WRAP);
        CheckBox approval=new CheckBox(community.host);
        approval.setText("Требовать одобрения вступления");
        approval.setTextColor(community.ui.ink);
        approval.setMinHeight(community.ui.dp(48));
        community.body.addView(approval,FILL,WRAP);
        approval.setOnCheckedChangeListener((button,checked)->limit.setEnabled(!checked));
        if(link!=null)approval.setChecked(link.optBoolean("approval"));
        community.body.addView(community.button(link==null?"Создать":"Сохранить",true,()->{
            int amount=0;
            if(!approval.isChecked()){
                try{amount=Integer.parseInt(limit.getText().toString().trim());}
                catch(NumberFormatException e){limit.setError("Введите число от 0 до 99999");return;}
            }
            if(amount<0 || amount>99999){limit.setError("Введите число от 0 до 99999");return;}
            int duration=(Integer)expiry.findViewById(expiry.getCheckedRadioButtonId()).getTag();
            if(link==null)community.send("inviteCreate","page",page,"name",name.getText().toString().trim(),
                "seconds",duration,"limit",approval.isChecked()?0:amount,"approval",approval.isChecked());
            else community.send("inviteEdit","id",link.optLong("id"),"name",name.getText().toString().trim(),
                "seconds",duration,"limit",approval.isChecked()?0:amount,"approval",approval.isChecked());
        }),FILL,WRAP);
        community.action("Отмена",()->{if(link==null)community.send("links");else detail(link);});
    }

    private void detail(JSONObject link){
        selected=link;
        community.page(selectedLabel);
        status(link);
        community.action("Скопировать",()->community.send("inviteCopy","id",link.optLong("id")));
        if(link.optBoolean("editable"))community.action("Изменить",()->form(link));
        if(link.optBoolean("revocable"))community.action("Отозвать",()->community.send("inviteRevoke","id",link.optLong("id")));
        community.action("К списку",()->community.send("links"));
    }

    private void status(JSONObject link){
        community.note("Приглашение №"+selectedNumber);
        long date=link.optLong("date"),expires=link.optLong("expires");
        if(date>0 && date<=Integer.MAX_VALUE)
            community.note("Создано · "+DateFormat.getDateTimeInstance().format(new Date(date*1000)));
        community.note("Вступили · "+link.optInt("count"));
        community.note(link.optInt("limit")>0?"Лимит · "+link.optInt("limit"):"Без лимита");
        community.note(expires>0 && expires<=Integer.MAX_VALUE?
            "Действует до · "+DateFormat.getDateTimeInstance().format(new Date(expires*1000)):"Без срока");
        if(link.optBoolean("approval"))community.note("Требуется одобрение");
        if(link.optBoolean("special"))community.note("Платная ссылка");
    }

    private void confirmRevoke(JSONObject event){
        if(selected==null || selected.optLong("id")!=event.optLong("id") || event.optLong("ticket")<=0)return;
        JSONObject link=selected;
        long id=link.optLong("id"),ticket=event.optLong("ticket");
        community.page("Отозвать приглашение?");
        community.note(selectedLabel);
        status(link);
        community.note(link.optBoolean("primary")?
            "Основная ссылка перестанет работать. Telegram создаст новую основную ссылку.":
            "Эта ссылка перестанет работать.");
        community.action("Подтвердить отзыв",()->community.send("inviteConfirmRevoke","id",id,"ticket",ticket));
        community.action("Отмена",()->detail(link));
    }

    private String joinLabel(JSONObject request){
        String name=request.optString("name","").trim();
        String lower=name.toLowerCase(Locale.ROOT);
        if(name.isEmpty() || lower.contains("://") || lower.contains("t.me/") || lower.contains("telegram.me/"))
            name="Пользователь";
        return name+" · "+request.optLong("user");
    }

    private void requests(JSONObject event){
        selected=null;
        join=null;
        decision=null;
        community.page("Заявки на вступление");
        JSONArray items=event.optJSONArray("items");
        if(items==null || items.length()==0)community.note("Новых заявок нет.");
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject request=items.optJSONObject(i);
            if(request!=null)community.action(joinLabel(request),()->requestDetail(request));
        }
        if(event.optBoolean("more") && items!=null && items.length()>0){
            long last=items.optJSONObject(items.length()-1).optLong("id");
            community.action("Ещё заявки",()->community.send("inviteRequestsNext","id",last));
        }
        community.action("Обновить заявки",()->community.send("requests"));
        community.action("К ссылкам",()->community.send("links"));
    }

    private void requestDetail(JSONObject request){
        join=request;
        decision=null;
        community.page("Заявка на вступление");
        community.note(joinLabel(request));
        long date=request.optLong("date");
        if(date>0 && date<=Integer.MAX_VALUE)
            community.note(DateFormat.getDateTimeInstance().format(new Date(date*1000)));
        String bio=request.optString("bio","").trim();
        String lower=bio.toLowerCase(Locale.ROOT);
        if(!bio.isEmpty() && !lower.contains("://") && !lower.contains("t.me/") && !lower.contains("telegram.me/"))
            community.note(bio);
        community.action("Одобрить",()->{decision=true;community.send("inviteApprove","id",request.optLong("id"));});
        community.action("Отклонить",()->{decision=false;community.send("inviteDecline","id",request.optLong("id"));});
        community.action("К заявкам",()->community.send("requests"));
    }

    private void confirmRequest(JSONObject event){
        if(join==null || decision==null || join.optLong("id")!=event.optLong("id") ||
            decision.booleanValue()!=event.optBoolean("approve") || event.optLong("ticket")<=0)return;
        JSONObject request=join;
        boolean approve=decision;
        long id=request.optLong("id"),ticket=event.optLong("ticket");
        community.page(approve?"Одобрить заявку?":"Отклонить заявку?");
        community.note(joinLabel(request));
        community.action(approve?"Подтвердить одобрение":"Подтвердить отклонение",()->
            community.send("inviteConfirmRequest","id",id,"ticket",ticket,"approve",approve));
        community.action("Отмена",()->requestDetail(request));
    }

    private void copy(JSONObject event){
        if(selected==null || selected.optLong("id")!=event.optLong("id"))return;
        String url=event.optString("url","");
        if(!url.matches("https://(t\\.me/\\+|t\\.me/joinchat/|telegram\\.me/joinchat/)[A-Za-z0-9_-]{1,128}")){
            community.note("Не удалось скопировать ссылку.");
            return;
        }
        ClipboardManager clipboard=community.host.getSystemService(ClipboardManager.class);
        if(clipboard==null){community.note("Буфер обмена недоступен.");return;}
        ClipData clip=ClipData.newPlainText("Приглашение",url);
        if(Build.VERSION.SDK_INT>=24){
            PersistableBundle extras=new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        community.note("Ссылка скопирована.");
    }

    void event(JSONObject event){
        switch(event.optString("kind")){
            case "links":links(event);break;
            case "inviteCopy":copy(event);break;
            case "inviteCreated":community.send("links");break;
            case "inviteEdited":community.send("links");break;
            case "inviteRevokeConfirm":confirmRevoke(event);break;
            case "inviteRevoked":community.send("links");break;
            case "requests":requests(event);break;
            case "inviteRequestConfirm":confirmRequest(event);break;
            case "inviteRequestDone":community.send("requests");break;
        }
    }
}
