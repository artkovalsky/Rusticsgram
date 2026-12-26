package io.rustics.gram;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class Community {
    private static long nextSession;
    private final long session=++nextSession;
    final MainActivity host;
    final Ui ui;
    private final int slot,epoch;
    final long chat;
    private final CommunityInvites invites;
    private final CommunityMembers members;
    private final AlertDialog dialog;
    private final ScrollView scroll;
    final LinearLayout body;
    private final TextView context,status;
    private boolean busy, closed;
    private int revision;

    Community(MainActivity host,long chat){
        this.host=host;
        this.chat=chat;
        ui=host.ui;
        invites=new CommunityInvites(this);
        members=new CommunityMembers(this);
        slot=host.client.slot();
        epoch=host.client.epoch();
        scroll=new ScrollView(host);
        LinearLayout content=ui.col();
        ui.pad(content,host.getResources().getConfiguration().screenWidthDp<360?12:20,16);
        content.setBackgroundColor(ui.surface);
        context=ui.text("",14,ui.accent,true);
        context.setVisibility(View.GONE);
        ui.pad(context,12,8);
        context.setBackground(ui.rounded(ui.tint,12));
        content.addView(context,FILL,WRAP);
        body=ui.col();
        status=ui.text("",15,ui.muted,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        ui.pad(status,0,8);
        content.addView(status,FILL,WRAP);
        content.addView(body,FILL,WRAP);
        content.addView(ui.button("Закрыть",false,this::close),FILL,WRAP);
        scroll.addView(content);
        dialog=new AlertDialog.Builder(host).setView(scroll).create();
        dialog.setOnDismissListener(d->close());
        dialog.show();
        if(chat==0)createForm();
        else send("open");
    }

    boolean active(){
        return !closed && dialog.isShowing() && host.connectionScope(slot,epoch);
    }

    void close(){
        if(closed)return;
        closed=true;
        if(host.client.currentConnection(slot,epoch))
            host.cmd("community","action","close","chat",chat,"session",session);
        dialog.dismiss();
    }

    Button button(String text,boolean primary,Runnable click){
        int page=revision;
        Button b=ui.button(text,primary,()->{
            if(page==revision && active() && !busy)click.run();
        });
        b.setSingleLine(false);
        b.setHorizontallyScrolling(false);
        if(!primary){
            ui.pad(b,4,8);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        }
        return b;
    }

    private void title(String text){
        TextView heading=ui.text(text,21,ui.ink,true);
        ui.pad(heading,0,8);
        body.addView(heading,FILL,WRAP);
    }

    void page(String heading){
        revision++;
        body.removeAllViews();
        status.setVisibility(View.GONE);
        scroll.scrollTo(0,0);
        title(heading);
    }

    void action(String label,Runnable click){
        body.addView(button(label,false,click),FILL,WRAP);
    }

    void home(){send("open");}

    void note(String text){
        TextView t=ui.text(text,15,ui.muted,false);
        ui.pad(t,0,6);
        body.addView(t,FILL,WRAP);
    }

    private void home(JSONObject event){
        context.setText((event.optBoolean("channel")?"Канал · ":"Группа · ")+event.optString("title"));
        context.setVisibility(View.VISIBLE);
        page("Управление");
        action("Участники",()->send("members"));
        action("Администраторы",()->send("members","filter","admins"));
        if(event.optBoolean("restrict") && !event.optBoolean("basic"))
            action("Блокировки",()->send("members","filter","banned"));
        if(event.optBoolean("invite")){
            action("Добавить участника",()->send("contacts"));
            action("Приглашения",()->send("links"));
        }
    }

    RadioButton option(RadioGroup group,String name){
        RadioButton radio=new RadioButton(host);
        radio.setId(View.generateViewId());
        radio.setText(name);
        radio.setTextColor(ui.ink);
        radio.setMinHeight(ui.dp(48));
        group.addView(radio,FILL,WRAP);
        return radio;
    }

    private void createForm(){
        title("Новая группа или канал");
        RadioGroup type=new RadioGroup(host);
        RadioButton group=option(type,"Группа");
        RadioButton channel=option(type,"Канал");
        group.setChecked(true);
        body.addView(type,FILL,WRAP);
        TextView purpose=ui.text("",14,ui.muted,false);
        body.addView(purpose,FILL,WRAP);
        ui.gap(body,16);
        EditText name=ui.field("Название",InputType.TYPE_CLASS_TEXT,128);
        EditText about=ui.field("Описание",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE,255);
        about.setSingleLine(false);
        about.setMaxLines(5);
        body.addView(name,FILL,WRAP);
        ui.gap(body,8);
        body.addView(about,FILL,WRAP);
        ui.gap(body,16);
        Button create=button("Создать группу",true,()->{
            String value=name.getText().toString().trim();
            if(value.isEmpty()){
                name.setError("Введите название");
                name.requestFocus();
                return;
            }
            send("create","title",value,"description",about.getText().toString().trim(),"channel",channel.isChecked());
        });
        Runnable update=()->{
            boolean broadcast=channel.isChecked();
            create.setText(broadcast?"Создать канал":"Создать группу");
            purpose.setText(broadcast?"Публиковать записи смогут администраторы. Подписчиков можно пригласить из профиля канала.":
                    "Участники смогут общаться друг с другом. Пригласите их из профиля группы.");
        };
        type.setOnCheckedChangeListener((g,id)->update.run());
        update.run();
        body.addView(create,FILL,WRAP);
    }

    void send(String action,Object... fields){
        if(!active() || busy)return;
        busy=true;
        status.setVisibility(View.VISIBLE);
        status.setTextColor(ui.muted);
        status.setText("Выполняем запрос…");
        Object[] args=new Object[6+fields.length];
        args[0]="action";args[1]=action;
        args[2]="chat";args[3]=chat;
        args[4]="session";args[5]=session;
        System.arraycopy(fields,0,args,6,fields.length);
        host.cmd("community",args);
    }

    void event(JSONObject event){
        if(!active() || event.optLong("chat",Long.MIN_VALUE)!=chat ||
                event.optLong("session")!=session)return;
        if("rightsChanged".equals(event.optString("kind"))){
            busy=false;
            page("Ваши права изменились");
            action("Проверить права",this::home);
            return;
        }
        if(!busy)return;
        busy=false;
        status.setVisibility(View.GONE);
        String kind=event.optString("kind");
        if(kind.equals("links") || kind.equals("requests") || kind.startsWith("invite")){
            invites.event(event);
            return;
        }
        switch(event.optString("kind")){
            case "home":home(event);break;
            case "members":members.show(event);break;
            case "contacts":members.contacts(event);break;
            case "done":
                page(event.optString("text"));
                action("К управлению",this::home);
                break;
            case "denied":
                page("Управление недоступно");
                note("Для управления нужны права администратора.");
                break;
            case "created":
                long id=event.optLong("id");
                if(chat==0 && id!=0){
                    close();
                    host.cmd("open","id",id);
                }
                break;
            case "error":
                status.setVisibility(View.VISIBLE);
                status.setTextColor(ui.warning);
                status.setText(event.optString("text"));
                if(body.getChildCount()==0)action("Повторить",this::home);
                scroll.scrollTo(0,0);
                break;
        }
    }
}
