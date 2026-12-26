package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.Color;
import android.os.SystemClock;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;

import static io.rustics.gram.Ui.*;

final class Conversation {
    final long id;
    private final MainActivity host;
    private final LinearLayout page;
    private final Ui ui;
    private final Ui.Rows rows;
    private final MessageSelection selection;
    private final TextView title, status, reply;
    private final Button older, newer, unread, latest, mediaOnlyButton;
    private JSONObject mediaOnly;
    private boolean allowPoll, allowPhoto, allowVideo, allowSticker;
    private final ImageButton action;
    private final ImageButton botToggle, formatButton;
    private final BotReplyKeyboard botKeyboard;
    private final ScheduledMessages scheduled;
    private ChatSearch search;
    private SharedMedia sharedMedia;
    private StickerCatalog stickerCatalog;
    private boolean showBotKeyboard=true;
    private ImageButton callButton;
    private final EditText draft;
    private final LinearLayout compose;
    private final ListView list;
    private final long user;
    private final boolean secret;
    private final boolean channel;
    private final HashSet<Long> adViews = new HashSet<>();
    private boolean typing, detached, protectedContent;
    private long typedAt, generation, replyId, token, reactionToken, deleteToken, actionToken;
    private long topic, historyPage, lastUnreadPage=-1;
    private String pending, subtitle, keyHash="";
    private int timer;
    private long editId;
    private CharSequence beforeEdit;
    private final Portrait portrait;
    private final Runnable stopTyping = () -> typing(false);
    private final Runnable endTyping;
    private final Runnable checkVisible = this::visible;
    private static final class CustomEmoji extends RichText.EmojiImage {
        final String fallback;
        CustomEmoji(TextView view,String id,String fallback){super(view,id);this.fallback=fallback;}
        @Override public int getSize(android.graphics.Paint paint,CharSequence text,int start,int end,android.graphics.Paint.FontMetricsInt fm){
            return text.subSequence(start,end).toString().equals(fallback) ? super.getSize(paint,text,start,end,fm) : (int)Math.ceil(paint.measureText(text,start,end));
        }
        @Override public void draw(android.graphics.Canvas canvas,CharSequence text,int start,int end,float x,int top,int y,int bottom,android.graphics.Paint paint){
            if(!text.subSequence(start,end).toString().equals(fallback))canvas.drawText(text,start,end,x,y,paint);
            else super.draw(canvas,text,start,end,x,top,y,bottom,paint);
        }
    }

    Conversation(MainActivity host,LinearLayout page,JSONObject chat) {
        this.host=host;
        this.page=page;
        ui=host.ui;
        id=chat.optLong("id");
        user=chat.optLong("user");
        secret=chat.optInt("secret")!=0;
        channel=chat.optBoolean("channel");
        scheduled=new ScheduledMessages(host,this);
        LinearLayout bar=ui.row();
        ui.pad(bar,4,4);
        bar.addView(ui.icon(R.drawable.ic_back,"Назад",host::back));
        portrait=new Portrait(ui,false);
        portrait.setTextSize(15);
        portrait.bind(chat);
        bar.addView(portrait,ui.dp(39),ui.dp(39));
        LinearLayout heading=ui.col();
        ui.pad(heading,10,0);
        title=ui.text(chat.optString("title"),18,ui.ink,true);
        ui.line(title);
        heading.addView(title);
        status=ui.text("",13,ui.muted,false);
        ui.line(status);
        heading.addView(status);
        endTyping=()->status.setText(subtitle);
        ui.flex(bar,heading);
        heading.setMinimumHeight(ui.dp(48));
        heading.setFocusable(true);
        heading.setContentDescription("Открыть профиль · "+chat.optString("title"));
        heading.setOnClickListener(v->host.profile(chat));
        portrait.setOnClickListener(v->host.profile(chat));
        if(secret)bar.addView(ui.icon(R.drawable.ic_more,"Настройки секретного чата",this::secretMenu));
        if(user>0 && Calls.available()){
            callButton=ui.icon(R.drawable.ic_call,"Голосовой звонок",()->
                new AlertDialog.Builder(host).setTitle("Позвонить?")
                    .setMessage(title.getText()).setNegativeButton("Отмена",null)
                    .setPositiveButton("Позвонить",(dialog,i)->{
                        if(callButton.getVisibility()==View.VISIBLE)host.microphone(user);
                    }).show());
            bar.addView(callButton);
        }
        if(!secret)bar.addView(ui.icon(R.drawable.ic_more,"Действия с чатом",this::chatMenu));
        page.addView(bar,FILL,WRAP);
        list=new ReplySwipeList(ui,new ReplySwipeList.ReplyAction(){
            @Override public boolean available(long mid){return swipeReplyTarget(mid)!=null;}
            @Override public void reply(long mid){
                JSONObject message=swipeReplyTarget(mid);
                if(message!=null)quote(message);
            }
        });
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setStackFromBottom(true);
        if(AppSettings.preferences(host).getBoolean("chat.pattern",true))list.setBackground(ChatPaper.make(ui));
        list.setClipToPadding(false);
        list.setPadding(0,ui.dp(3),0,ui.dp(7));
        older=ui.button("Предыдущие сообщения",false,()->host.cmd("older"));
        older.setVisibility(View.GONE);
        list.addHeaderView(older,null,false);
        newer=ui.button("Читать дальше",false,()->navigate("newer"));
        newer.setVisibility(View.GONE);
        rows=ui.new Rows(true,this::scheduleRead);
        rows.chatId=id;
        LinearLayout footer=ui.col();
        selection=new MessageSelection(host,this,rows,page,bar,footer);
        rows.openInline=(mid,row,column,button)->{
            if(host.showsConversation(this))host.cmd("inlineButton","chat",id,"id",mid,
                    "generation",generation,"row",row,"column",column,"button",button);
        };
        if(!secret)rows.openReactions=this::chooseReaction;
        if(channel)rows.openComments=post->host.comments(id,post);
        list.setAdapter(rows);
        list.setOnTouchListener((v,e)->{rows.captureTap(e);return false;});
        list.setOnItemClickListener((parent,v,pos,key)->{
            JSONObject row=rows.getItem(pos-1);
            if(selection.active()){selection.toggle(row);return;}
            if(row==null || rows.tap(v))return;
            if(!row.optBoolean("ad") && MessageCards.open(host,this,row))return;
            if(!row.optBoolean("ad") && Polls.open(host,this,row))return;
            JSONObject media=row.optJSONObject("media");
            if(!row.optBoolean("ad") && media!=null)
                host.cmd("media","id",row.optLong("id"),"chat",id,"generation",generation,
                    "playlist","audio".equals(media.optString("kind")));
        });
        list.setOnItemLongClickListener((parent,v,pos,key)->{
            JSONObject item=rows.getItem(pos-1);
            if(selection.active()){selection.toggle(item);return true;}
            if(item==null || item.optBoolean("ad") || item.optBoolean("ephemeral"))return false;
            if(item.optBoolean("timed")){host.cmd("deleteChoices","chat",id,"id",item.optLong("id"),"token",++deleteToken);return true;}
            actions(item);
            return true;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){
                if(host.showsConversation(Conversation.this))MotionSettings.scrolling(state!=SCROLL_STATE_IDLE);
                if(state==SCROLL_STATE_IDLE)scheduleRead();
            }
            public void onScroll(AbsListView v,int first,int count,int total){scheduleRead();}
        });
        ui.flex(page,list);
        LinearLayout navigation=ui.row();
        unread=ui.button("К непрочитанным",false,()->navigate("unread"));
        ui.pad(unread,4,8);
        unread.setVisibility(View.GONE);
        latest=ui.button("К новым сообщениям",false,()->{
            if(host.showsConversation(this))host.cmd("latest");
        });
        latest.setMinWidth(ui.dp(48));
        latest.setMinimumWidth(ui.dp(48));
        ui.pad(latest,8,8);
        latest.setVisibility(View.GONE);
        page.addView(footer,FILL,WRAP);
        ui.flex(navigation,unread);
        navigation.addView(latest,WRAP,WRAP);
        navigation.setGravity(Gravity.CENTER);
        footer.addView(navigation,FILL,WRAP);
        reply=ui.text("",14,ui.accent,false);
        reply.setMaxLines(2);
        reply.setEllipsize(TextUtils.TruncateAt.END);
        ui.pad(reply,16,12);
        reply.setContentDescription("Отменить ответ");
        reply.setVisibility(View.GONE);
        reply.setOnClickListener(v->clearReply());
        footer.addView(reply,FILL,WRAP);
        compose=ui.row();
        ui.pad(compose,7,6);
        compose.setBackgroundColor(ui.dark?0xff0e1c25:0xffe3efe9);
        LinearLayout pill=ui.row();
        pill.setBackground(ui.rounded(ui.panel,24));
        pill.addView(ui.icon(R.drawable.ic_attach,"Прикрепить фото или файл",()->{
            if(editId!=0){host.notice("Сначала завершите редактирование");return;}
            host.attachments.offer(this);
        }));
        draft=ui.field("Сообщение",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,4096);
        draft.setSingleLine(false);
        draft.setMaxLines(5);
        draft.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        draft.setBackground(null);
        ui.pad(draft,1,9);
        ui.flex(pill,draft);
        pill.addView(ui.icon(R.drawable.ic_emoji,"Выбрать эмодзи",this::emojiPicker));
        formatButton=ui.icon(R.drawable.ic_aa,"Формат текста",this::format);
        pill.addView(formatButton);
        botToggle=ui.icon(R.drawable.ic_bot_keyboard,"Кнопки бота",this::toggleBotKeyboard);
        botToggle.setVisibility(View.GONE);
        pill.addView(botToggle);
        ui.flex(compose,pill);
        action=ui.icon(R.drawable.ic_mic,"Записать голосовое",()->send(false,null));
        action.setOnLongClickListener(v->sendOptions());
        action.setLongClickable(false);
        action.setColorFilter(Color.WHITE);
        ui.touch(action,0xFF008574,24);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(ui.dp(48),ui.dp(48));
        lp.leftMargin=ui.dp(6);
        compose.addView(action,lp);
        draft.addTextChangedListener(new MainActivity.Watch(){
            @Override public void afterTextChanged(Editable s){
                boolean has=s.length()>0;
                action.setImageResource(has?R.drawable.ic_send2:R.drawable.ic_mic);
                action.setContentDescription(has?"Отправить":"Записать голосовое");
                action.setLongClickable(has && !secret && editId==0);
                typing(has);
            }
        });
        footer.addView(compose,FILL,WRAP);
        mediaOnlyButton=ui.button("Отправить вложение",false,()->host.attachments.offer(this));
        mediaOnlyButton.setVisibility(View.GONE);
        footer.addView(mediaOnlyButton,FILL,WRAP);
        botKeyboard=new BotReplyKeyboard(ui,this::pressBotKey);
        footer.addView(botKeyboard,FILL,WRAP);
        draft.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            public boolean onCreateActionMode(ActionMode m,Menu menu){
                menu.add(0,7101,0,"Формат");return true;
            }
            public boolean onPrepareActionMode(ActionMode m,Menu menu){return false;}
            public boolean onActionItemClicked(ActionMode m,MenuItem item){
                if(item.getItemId()!=7101)return false;
                format();return true;
            }
            public void onDestroyActionMode(ActionMode m){}
        });
    }

    private void chatMenu(){
        String[] actions=user>0?new String[]{"Отложенные сообщения","Начать секретный чат","Поиск в переписке","Общие материалы","Закреплённые сообщения"}
            :new String[]{"Отложенные сообщения","Поиск в переписке","Общие материалы","Закреплённые сообщения"};
        new AlertDialog.Builder(host).setItems(actions,(dialog,index)->{
            if(!host.showsConversation(this))return;
            switch(actions[index]){
                case "Отложенные сообщения":scheduled.open(generation);break;
                case "Поиск в переписке":openChatSearch();break;
                case "Общие материалы":openSharedMedia(false);break;
                case "Закреплённые сообщения":openSharedMedia(true);break;
                case "Начать секретный чат":
                    new AlertDialog.Builder(host).setTitle("Начать секретный чат?")
                        .setMessage("Переписка будет доступна только на устройствах участников, с которых начат чат.")
                        .setNegativeButton("Отмена",null).setPositiveButton("Начать",(d,i)->host.cmd("secret","id",user)).show();
                    break;
            }
        }).show();
    }

    private void secretMenu(){
        int[] seconds={0,10,30,60,3600,86400,604800};
        String[] times={"Выключено","10 секунд","30 секунд","1 минута","1 час","1 день","1 неделя"};
        String now=timer+" с";
        for(int i=0;i<seconds.length;i++)if(seconds[i]==timer)now=times[i];
        new AlertDialog.Builder(host).setTitle("Секретный чат")
            .setItems(new String[]{"Сверить отпечаток ключа","Самоуничтожение · "+now,"Поиск в переписке","Общие материалы"},(d,i)->{
                if(i==0){fingerprint();return;}
                if(i==2){openChatSearch();return;}
                if(i==3){openSharedMedia(false);return;}
                new AlertDialog.Builder(host).setTitle("Самоуничтожение сообщений")
                    .setItems(times,(d2,j)->{
                        if(seconds[j]==timer)return;
                        new AlertDialog.Builder(host).setTitle("Изменить таймер?")
                            .setMessage("Для новых сообщений обоих участников после прочтения — "+times[j]+".")
                            .setNegativeButton("Отмена",null)
                            .setPositiveButton("Изменить",(dd,w)->host.cmd("timer","chat",id,"seconds",seconds[j])).show();
                    }).show();
            }).show();
    }
    private void closeSearchPanels(){
        if(search!=null){search.close();search=null;}
        if(sharedMedia!=null){sharedMedia.close();sharedMedia=null;}
    }
    private void openChatSearch(){
        if(!host.showsConversation(this))return;
        closeSearchPanels();
        search=new ChatSearch(host,this,generation,page,secret); search.open();
    }
    private void openSharedMedia(boolean pinned){
        if(!host.showsConversation(this))return;
        closeSearchPanels();
        sharedMedia=new SharedMedia(host,this,generation,page); sharedMedia.open(pinned);
    }
    private void fingerprint(){
        if(keyHash.isEmpty()){host.notice("Ключ пока недоступен");return;}
        byte[] bytes=android.util.Base64.decode(keyHash,android.util.Base64.DEFAULT);
        StringBuilder text=new StringBuilder("Сравните этот отпечаток с отпечатком у собеседника при личной встрече.\n\n");
        for(int i=0;i<bytes.length;i++){
            text.append(String.format(java.util.Locale.ROOT,"%02X",bytes[i]&255));
            if((i+1)%8==0)text.append('\n');
            else if((i+1)%2==0)text.append(' ');
        }
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Ключ секретного чата")
                .setMessage(text.toString()).setPositiveButton("Закрыть",null).create();
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    AlertDialog showDialog(AlertDialog.Builder builder){
        AlertDialog dialog=builder.create();
        if(secret && dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        return dialog;
    }

    private void actions(JSONObject item){
        long request=++actionToken, gen=generation;
        int epoch=host.client.epoch();
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        if(channel && !item.optBoolean("pending"))labels.add("Комментарии");
        if(!secret && item.optBoolean("canViewReactors"))labels.add("Кто отреагировал");
        if(!secret && !item.optBoolean("pending"))labels.add("Реакция");
        if(!composeHidden() && pending==null)labels.add("Ответить");
        if(!composeHidden() && pending==null && item.optBoolean("editable") && !item.optBoolean("spoiler") && !secret)
            labels.add("Изменить");
        if(!secret && !protectedContent && !item.optBoolean("spoiler"))labels.add("Копировать");
        if(!item.optBoolean("spoiler") && customEmojiIds(item).length()>0)labels.add("Открыть кастомный emoji");
        if(!secret && !protectedContent && !item.optBoolean("pending") && !item.optBoolean("timed") && !item.optBoolean("ephemeral"))labels.add("Переслать");
        if(!secret && !item.optBoolean("pending"))
            labels.add(item.optBoolean("pinned")?"Открепить":"Закрепить");
        if(MessageSelection.selectable(item))labels.add("Выбрать");
        labels.add("Удалить");
        showDialog(new AlertDialog.Builder(host).setItems(labels.toArray(new String[0]),(d,i)->{
            if(!host.showsConversation(this) || request!=actionToken || gen!=generation || epoch!=host.client.epoch())return;
            switch(labels.get(i)){
                case "Выбрать":
                    closeSearchPanels();
                    selection.toggle(rows.getItem(rows.index(item.optLong("id"))));
                    break;
                case "Закрепить":case "Открепить":confirmPin(item,request,gen,epoch);break;
                case "Комментарии":host.comments(id,item.optLong("id"));break;
                case "Реакция":chooseReaction(item.optLong("id"));break;
                case "Кто отреагировал":reactionPeople(item.optLong("id"),"");break;
                case "Ответить":quote(item);break;
                case "Копировать":host.cmd("copy","id",item.optLong("id"),"chat",id);break;
                case "Открыть кастомный emoji":
                    JSONArray ids=customEmojiIds(item);
                    String[] entries=new String[ids.length()];
                    for(int j=0;j<ids.length();j++)entries[j]="Emoji "+(j+1);
                    new AlertDialog.Builder(host).setTitle("Открыть emoji").setItems(entries,(dialog,j)->
                        host.cmd("openCustomEmoji","chat",id,"id",item.optLong("id"),"emoji",ids.optString(j))).show();
                    break;
                case "Переслать":host.cmd("forwardList","id",item.optLong("id"),"chat",id);break;
                case "Удалить":host.cmd("deleteChoices","chat",id,"id",item.optLong("id"),"token",++deleteToken);break;
                case "Изменить":
                    clearReply();
                    editId=item.optLong("id");
                    beforeEdit=new SpannableString(draft.getText());
                    draft.setText(item.optString("text"));restoreCustomEmoji(item);draft.setSelection(draft.length());
                    reply.setText("×  Изменение текста · формат задаётся заново");
                    reply.setVisibility(View.VISIBLE);draft.requestFocus();break;
            }
        }));
    }
    private void confirmPin(JSONObject item,long request,long gen,int epoch){
        boolean pin=!item.optBoolean("pinned");
        long message=item.optLong("id");
        String action=pin?"Закрепить":"Открепить";
        AlertDialog.Builder prompt=new AlertDialog.Builder(host).setTitle(action+" сообщение?")
            .setNegativeButton("Отмена",null);
        CheckBox both=new CheckBox(host);
        if(pin && user>0){
            both.setText("Также закрепить у собеседника");
            prompt.setView(both);
        }else if(pin)prompt.setMessage("Сообщение будет закреплено без уведомления.");
        prompt.setPositiveButton(action,(dialog,which)->{
            if(!host.showsConversation(this) || gen!=generation || request!=actionToken || epoch!=host.client.epoch())return;
            JSONObject row=rows.getItem(rows.index(message));
            if(row==null || row.optBoolean("pinned")==pin)return;
            actionToken++;
            host.cmd("pinMessage","chat",id,"id",message,"generation",gen,"pinned",pin,
                "onlySelf",pin && user>0 && !both.isChecked());
        }).show();
    }

    private JSONArray customEmojiIds(JSONObject item){
        JSONArray out=new JSONArray(), entities=item.optJSONArray("entities");
        if(entities!=null)for(int i=0;i<entities.length();i++){
            JSONObject entity=entities.optJSONObject(i), type=entity==null?null:entity.optJSONObject("type");
            if(type!=null && type.optString("@type").equals("textEntityTypeCustomEmoji"))out.put(type.optString("custom_emoji_id"));
        }
        return out;
    }
    private void restoreCustomEmoji(JSONObject item){
        JSONArray entities=item.optJSONArray("entities");
        if(entities==null)return;
        Editable text=draft.getText();
        for(int i=0;i<entities.length();i++){
            JSONObject entity=entities.optJSONObject(i), type=entity==null?null:entity.optJSONObject("type");
            if(type==null || !type.optString("@type").equals("textEntityTypeCustomEmoji"))continue;
            int start=entity.optInt("offset",-1), length=entity.optInt("length",0);
            if(start<0 || length<=0 || start>text.length() || length>text.length()-start)continue;
            text.setSpan(new CustomEmoji(draft,type.optString("custom_emoji_id"),text.subSequence(start,start+length).toString()),start,start+length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
    private void deleteChoices(JSONObject e){
        long message=e.optLong("message"), gen=e.optLong("generation"), request=e.optLong("token");
        if(request!=deleteToken || gen!=generation || rows.index(message)<0)return;
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        if(e.optBoolean("local"))labels.add("У меня");
        if(e.optBoolean("all"))labels.add("У всех");
        if(labels.isEmpty()){host.notice("Удаление недоступно");return;}
        showDialog(new AlertDialog.Builder(host).setTitle("Удалить сообщение").setItems(labels.toArray(new String[0]),(d,i)->{
            if(request!=deleteToken || gen!=generation || rows.index(message)<0)return;
            boolean revoke=labels.get(i).equals("У всех");
            showDialog(new AlertDialog.Builder(host).setTitle("Удалить сообщение "+(revoke?"у всех":"у меня")+"?")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить",(dialog,which)->{
                    if(request!=deleteToken || gen!=generation || rows.index(message)<0)return;
                    deleteToken++;
                    host.cmd("deleteMessage","chat",id,"id",message,"generation",gen,"revoke",revoke);
                }));
        }).setNegativeButton("Отмена",null));
    }
    private void chooseReaction(long message){
        host.cmd("reactionChoices","chat",id,"id",message,"token",++reactionToken);
    }

    private void reactionPeople(long message,String offset){
        host.cmd("reactionPeople","chat",id,"id",message,"offset",offset,"token",++reactionToken);
    }

    private void showReactionPeople(JSONObject event){
        long message=event.optLong("message");
        if(event.optLong("token")!=reactionToken || event.optLong("generation")!=generation || rows.index(message)<0)return;
        JSONArray people=event.optJSONArray("items");
        if(people==null || people.length()==0){
            host.notice("Нет доступных реакций");
            return;
        }
        ArrayList<JSONObject> types=new ArrayList<>(people.length());
        String[] names=new String[people.length()];
        for(int i=0;i<people.length();i++){
            JSONObject item=people.optJSONObject(i);
            types.add(item.optJSONObject("type"));
            names[i]="  "+item.optString("name");
        }
        String next=event.optString("next");
        AlertDialog.Builder list=new AlertDialog.Builder(host).setTitle("Кто отреагировал")
                .setAdapter(Reactions.rows(host,types,names),null).setNegativeButton("Закрыть",null);
        if(!next.isEmpty())list.setPositiveButton("Ещё",(dialog,choice)->reactionPeople(message,next));
        Reactions.showList(list);
    }

    private void forwardChoices(JSONObject e){
        int epoch=host.client.epoch();
        Recipients.show(host,"Переслать в чат",true,new java.util.LinkedHashSet<>(),new java.util.LinkedHashSet<>(),null,target->{
            if(epoch!=host.client.epoch())return;
            new AlertDialog.Builder(host).setTitle("Переслать сообщение?")
                .setMessage("Получатель: "+target.optString("title"))
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Переслать",(d,w)->{
                    if(epoch==host.client.epoch())host.cmd("forward","chat",id,"id",e.optLong("message"),
                        "generation",e.optLong("generation"),"target",target.optLong("id"));
                }).show();
        });
    }
    private void format(){
        int a=Math.max(0,Math.min(draft.getSelectionStart(),draft.getSelectionEnd()));
        int b=Math.max(a,Math.max(draft.getSelectionStart(),draft.getSelectionEnd()));
        String[] names={"Жирный","Курсив","Подчёркнутый","Зачёркнутый","Спойлер","Код","Блок кода","Ссылка","Цитата"};
        String[] left={"**","__","++","~~","||","`","```\n","[","> "};
        String[] right={"**","__","++","~~","||","`","\n```","](https://)",""};
        if(!host.markdown()){
            new AlertDialog.Builder(host).setTitle("Включить Markdown?").setMessage("Разметка будет применяться к сообщениям и подписям.")
                .setPositiveButton("Включить",(d,i)->{host.client.prefs.edit().putBoolean("markdown",true).apply();format();})
                .setNegativeButton("Отмена",null).show();return;
        }
        new AlertDialog.Builder(host).setTitle("Формат текста")
            .setItems(secret?java.util.Arrays.copyOf(names,8):names,(dialog,i)->{
                Editable text=draft.getText();
                if(text.length()<b)return;
                String prefix=left[i],suffix=right[i];
                if(i==8 && a>0 && text.charAt(a-1)!='\n')prefix="\n"+prefix;
                if(text.length()+prefix.length()+suffix.length()>4096){host.notice("Слишком длинное сообщение");return;}
                text.replace(a,b,prefix+text.subSequence(a,b).toString()+suffix);
                int start=a+prefix.length(),end=b+prefix.length();
                draft.requestFocus();
                if(i==7 && a!=b)draft.setSelection(end+suffix.length()-1);
                else draft.setSelection(start,end);
            }).show();
    }
    private void quote(JSONObject item){
        clearReply();
        replyId=item.optLong("id");
        reply.setText("×  Ответ  ·  "+(item.optBoolean("spoiler")?"Скрытый текст":item.optString("text")));
        reply.setVisibility(View.VISIBLE);
        draft.requestFocus();
    }
    private JSONObject swipeReplyTarget(long id){
        if(pending!=null || !host.canAttach(this))return null;
        JSONObject item=rows.getItem(rows.index(id));
        if(item==null || item.optBoolean("ad") || item.optBoolean("timed")
                || item.optBoolean("ephemeral") || item.optBoolean("pending"))return null;
        return item;
    }
    private boolean composeHidden(){return compose.getVisibility()!=View.VISIBLE;}
    boolean canAttach(){return !selection.active() && (!composeHidden() || mediaOnly!=null);}
    boolean canUpload(String kind){
        if("photo".equals(kind))return allowPhoto;
        return !composeHidden() || (mediaOnly!=null && mediaOnly.optBoolean(kind));
    }
    boolean mediaOnly(){return mediaOnly!=null;}
    boolean cardsExportAllowed(){return !secret && !protectedContent;}
    boolean canSendPoll(){return allowPoll && host.canAttach(this);}
    boolean canAlbumPhoto(){return allowPhoto && host.canAttach(this);}
    boolean canAlbumVideo(){return allowVideo && host.canAttach(this);}
    private boolean allowed(JSONObject chat,String kind,String permission){
        if(channel)return false;
        if(mediaOnly!=null)return mediaOnly.optBoolean(kind);
        if(composeHidden())return false;
        JSONArray denied=chat.optJSONArray("deniedMedia");
        if(denied!=null)for(int i=0;i<denied.length();i++)if(permission.equals(denied.optString(i)))return false;
        return true;
    }
    JSONObject currentItem(long id){return rows.getItem(rows.index(id));}
    void afterExtraSend(){afterUpload(null);}
    String destination(){return title.getText().toString();}
    boolean attachmentOptionsAllowed(){return !secret;}
    long attachmentGeneration(){return generation;}
    boolean canPlayQueue(JSONObject queue){
        return !secret && !protectedContent && id==queue.optLong("chat")
                && generation==queue.optLong("generation");
    }
    long attachmentReply(){return replyId;}
    long catalogTopic(){return topic;}
    void openStickerCatalog(boolean emoji){
        if(!host.canAttach(this))return;
        if(stickerCatalog!=null)stickerCatalog.close();
        stickerCatalog=new StickerCatalog(host,this,emoji);
        stickerCatalog.open();
    }
    boolean canSelectCatalogItem(boolean emoji){
        return host.canAttach(this) && !composeHidden() && (emoji || (allowSticker && editId==0));
    }
    void selectCatalogItem(JSONObject item,boolean emoji){
        if(!canSelectCatalogItem(emoji))return;
        if(emoji){
            String customId=item.optString("customId","");
            if(validCustomId(customId))insertEmoji(emojiFallback(item),customId);
        }else if(item.optInt("file")>0){
            host.cmd("sticker","chat",id,"file",item.optInt("file"),"width",item.optInt("width"),
                "height",item.optInt("height"),"emoji",item.optString("emoji"),"reply",replyId,
                "generation",generation,"topic",topic);
            // Opening the latest page advances the generation used by this send.
            if(detached)host.cmd("latest");
            clearReply();
        }
    }
    boolean sameAttachmentContext(long openedGeneration,long openedReply){
        return generation==openedGeneration && replyId==openedReply && host.canAttach(this);
    }
    void sendFile(UploadFile upload,String caption,boolean silent,Long sendAt){
        host.cmd(upload.width>0?"photo":"file","chat",id,"file",upload.file.getAbsolutePath(),
            "width",upload.width,"height",upload.height,"caption",caption,"reply",replyId,
            "generation",generation,"silent",silent,"sendAt",sendAt);
        afterUpload(sendAt);
    }
    void sendVideoNote(UploadFile upload,boolean silent,Long sendAt){
        host.cmd("videoNote","chat",id,"file",upload.file.getAbsolutePath(),"duration",upload.duration,"length",upload.width,"reply",replyId,
            "generation",generation,"silent",silent,"sendAt",sendAt);
        afterUpload(sendAt);
    }
    private void afterUpload(Long sendAt){
        if(sendAt!=null)return; // Keep the reply until Telegram accepts the schedule.
        // Opening the latest page changes the generation used to validate the upload.
        if(detached)host.cmd("latest");
        clearReply();
    }
    private void clearReply(){
        reply.setVisibility(View.GONE);replyId=0;
        if(editId!=0){
            editId=0;draft.setText(beforeEdit);draft.setSelection(draft.length());beforeEdit=null;
        }
    }
    private void pressBotKey(long message,long revision,int row,int column){
        if(!host.canAttach(this) || botKeyboard.getVisibility()!=View.VISIBLE || pending!=null || editId!=0
                || botKeyboard.message()!=message || botKeyboard.revision()!=revision)return;
        host.cmd("replyKeyboardPress","chat",id,"message",message,"generation",generation,
                "revision",revision,"row",row,"column",column);
    }
    private void toggleBotKeyboard(){
        if(botKeyboard.getVisibility()==View.VISIBLE){
            showBotKeyboard=botKeyboard.persistent();
            draft.requestFocus();
            host.getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(draft,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }else{
            showBotKeyboard=true;
            host.hideKeyboard();
        }
        updateBotKeyboard();
    }
    void imeVisibility(boolean visible){
        if(visible && !botKeyboard.persistent())showBotKeyboard=false;
        updateBotKeyboard();
    }
    private void updateBotKeyboard(){
        boolean available=botKeyboard.message()!=0 && !composeHidden();
        boolean visible=available && showBotKeyboard && !host.imeVisible();
        botKeyboard.setVisibility(visible?View.VISIBLE:View.GONE);
        botToggle.setVisibility(available?View.VISIBLE:View.GONE);
        botToggle.setContentDescription(visible?"Переключиться на клавиатуру Android":"Показать кнопки бота");
        int width=host.getResources().getDisplayMetrics().widthPixels;
        formatButton.setVisibility(available && width<ui.dp(400)?View.GONE:View.VISIBLE);
        String placeholder=visible?botKeyboard.placeholder():"";
        draft.setHint(placeholder.isEmpty()?(width<ui.dp(310)?"Текст":"Сообщение"):placeholder);
    }
    private void typing(boolean active){
        host.main.removeCallbacks(stopTyping);
        long now=SystemClock.elapsedRealtime();
        if(active!=typing || (active && now-typedAt>=4200)){
            host.cmd("typing","active",active);
            typedAt=now;typing=active;
        }
        if(active)host.main.postDelayed(stopTyping,4500);
    }
    boolean clearSelection(){return selection.clear();}
    void pause(){
        if(stickerCatalog!=null){stickerCatalog.close();stickerCatalog=null;}
        selection.reset();
        actionToken++;
        scheduled.close();
        closeSearchPanels();
        deleteToken++;
        host.main.removeCallbacks(checkVisible);
        host.main.removeCallbacks(endTyping);
        typing(false);
    }
    private void insertEmoji(String value,String customId){
        Editable text=draft.getText();
        int a=Math.max(0,Math.min(draft.getSelectionStart(),draft.getSelectionEnd()));
        int b=Math.max(a,Math.max(draft.getSelectionStart(),draft.getSelectionEnd()));
        text.replace(a,b,value);
        if(customId!=null)text.setSpan(new CustomEmoji(draft,customId,value),a,a+value.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        draft.setSelection(a+value.length());draft.requestFocus();
    }
    private void emojiPicker(){
        String[] choices={"😀","😂","🥰","😍","😊","😉","😭","😎","🤔","😮","😢","😡","👍","👎","👏","🙏","❤️","🔥","🎉","✨","Наборы кастомных emoji"};
        new AlertDialog.Builder(host).setTitle("Emoji").setItems(choices,(d,i)->{
            if(i==choices.length-1)openStickerCatalog(true);else insertEmoji(choices[i],null);
        }).show();
    }

    private void showCustomEmoji(JSONArray items){
        BaseAdapter adapter=new BaseAdapter(){
            @Override public int getCount(){return items.length();}
            @Override public JSONObject getItem(int position){return items.optJSONObject(position);}
            @Override public long getItemId(int position){return position;}
            @Override public View getView(int position,View convert,ViewGroup parent){
                TextView row=convert instanceof TextView ? (TextView)convert : ui.text("",24,ui.ink,false);
                ui.pad(row,24,10);
                row.setMinHeight(ui.dp(48));
                JSONObject item=getItem(position);
                String fallback=emojiFallback(item);
                SpannableString visual=new SpannableString(fallback);
                String customId=item.optString("customId","");
                if(validCustomId(customId)){
                    visual.setSpan(new RichText.EmojiImage(row,customId),0,visual.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                row.setText(visual);
                row.setContentDescription("Эмодзи "+fallback+" · "+(position+1));
                return row;
            }
        };
        long openedGeneration=generation;
        new AlertDialog.Builder(host).setTitle("Выберите эмодзи").setAdapter(adapter,(dialog,index)->{
            if(generation!=openedGeneration || !host.canAttach(this))return;
            JSONObject item=items.optJSONObject(index);
            String customId=item.optString("customId","");
            if(validCustomId(customId))insertEmoji(emojiFallback(item),customId);
            else host.notice("Эмодзи недоступен");
        }).show();
    }

    private static String emojiFallback(JSONObject item){
        String text=item.optString("emoji","");
        return text.isEmpty()?"✨":text;
    }

    private static boolean validCustomId(String value){
        return !value.isEmpty() && !value.equals("null") && !value.equals("0");
    }
    private boolean sendOptions(){
        if(!action.isLongClickable() || pending!=null || !host.canAttach(this))return false;
        String text=draft.getText().toString();
        if(text.trim().isEmpty())return false;
        long reply=replyId;
        long openedGeneration=generation;
        SchedulePicker.options(host,()->generation==openedGeneration && sameDraft(text,reply),this::send);
        return true;
    }

    private boolean sameDraft(String text,long reply){
        return !composeHidden() && host.canAttach(this) && pending==null && editId==0 && replyId==reply && text.contentEquals(draft.getText());
    }

    private void send(boolean silent,Long sendAt){
        if(draft.length()==0){if(editId==0)host.microphone(0);else host.notice("Введите текст");return;}
        String text=draft.getText().toString();
        if(text.trim().isEmpty() || pending!=null)return;
        if(detached && editId==0 && sendAt==null)host.cmd("latest");
        pending=text;
        token=SystemClock.elapsedRealtimeNanos();
        action.setEnabled(false);
        JSONArray custom=new JSONArray();
        Editable editable=draft.getText();
        for(CustomEmoji span:editable.getSpans(0,editable.length(),CustomEmoji.class)){
            int start=editable.getSpanStart(span), end=editable.getSpanEnd(span);
            if(start<0 || end<=start || !editable.subSequence(start,end).toString().equals(span.fallback))continue;
            try {custom.put(new JSONObject().put("offset",start).put("length",end-start).put("id",span.id));}
            catch(JSONException ex){throw new AssertionError(ex);}
        }
        if(editId!=0){
            draft.setEnabled(false);reply.setEnabled(false);
            host.cmd("edit","chat",id,"id",editId,"text",text,"customEmoji",custom,"token",token);
        }else host.cmd("text","chat",id,"text",text,"customEmoji",custom,"reply",replyId,"token",token,
            "silent",silent,"sendAt",sendAt);
        typing(false);
    }
    void sendVoice(File file,int seconds,boolean silent,Long sendAt){
        host.cmd("voice","chat",id,"file",file.getAbsolutePath(),"duration",seconds,"reply",replyId,
            "generation",generation,"silent",silent,"sendAt",sendAt);
        afterUpload(sendAt);
    }
    private void navigate(String command){
        if(!host.showsConversation(this) || selection.active())return;
        host.main.removeCallbacks(checkVisible);
        host.cmd(command,"chat",id,"generation",generation,"topic",topic);
    }

    private void updateNavigation(JSONObject event,int count){
        boolean loading=event.optBoolean("loading");
        boolean more=event.optBoolean("newer");
        if(more!=(newer.getVisibility()==View.VISIBLE)){
            newer.setVisibility(more?View.VISIBLE:View.GONE);
            if(more)list.addFooterView(newer,null,false);
            else list.removeFooterView(newer);
        }
        newer.setEnabled(!loading);
        unread.setVisibility(count>0?View.VISIBLE:View.GONE);
        unread.setEnabled(!loading);
        if(count>0){
            unread.setText("Непрочитанные · "+(count>999?"999+":count));
            unread.setContentDescription("К первому непрочитанному сообщению. Осталось "+count);
        }
        latest.setText(count>0?"В конец":"К новым сообщениям");
        latest.setVisibility(detached?View.VISIBLE:View.GONE);
    }

    private void scheduleRead(){
        host.main.removeCallbacks(checkVisible);
        host.main.postDelayed(checkVisible,180);
    }
    private void visible(){
        if(!host.showsConversation(this) || !list.isShown() || !list.hasWindowFocus())return;
        JSONArray ids=new JSONArray();
        for(int p=Math.max(list.getFirstVisiblePosition(),1);p<=list.getLastVisiblePosition();p++){
            JSONObject row=rows.getItem(p-1);
            if(row==null)continue;
            long mid=row.optLong("id");
            if(row.optBoolean("ad")){
                View ad=list.getChildAt(p-list.getFirstVisiblePosition());
                if(ad instanceof Sponsored && ((Sponsored)ad).fullyVisible() && adViews.add(mid))
                    host.cmd("adSeen","id",mid,"chat",id);
            } else if(!row.optBoolean("out") && !row.optBoolean("ephemeral")) ids.put(mid);
        }
        host.cmd("seen","chat",id,"generation",generation,"topic",topic,
                "page",historyPage,"ids",ids);
    }

    void render(JSONObject e){
        JSONObject chat=e.optJSONObject("chat");
        title.setText(chat.optString("title"));
        portrait.bind(chat);
        rows.readOutbox=chat.optLong("outbox");
        protectedContent=chat.optBoolean("protected");
        boolean writable=chat.optBoolean("write");
        if(callButton!=null)callButton.setVisibility(chat.has("bot")&&!chat.optBoolean("bot")?View.VISIBLE:View.GONE);
        if(secret){
            timer=chat.optInt("timer");
            keyHash=e.optString("keyHash","");
            String state=e.optString("secretState");
            boolean ready="secretChatStateReady".equals(state);
            writable&=ready;
            subtitle=ready?"Секретный чат":"secretChatStateClosed".equals(state)?"Чат закрыт":"Ожидание подтверждения";
        }else subtitle=chat.optBoolean("channel")?"Канал":chat.optBoolean("bot")?"Бот":user!=0?"Личная переписка":"Группа";
        if(e.optBoolean("loading") && rows.getCount()==0)subtitle="Загрузка…";
        status.setText(subtitle);
        compose.setVisibility(writable?View.VISIBLE:View.GONE);
        mediaOnly=writable || secret || channel?null:chat.optJSONObject("mediaOnly");
        allowPhoto=allowed(chat,"photo","can_send_photos");
        allowVideo=allowed(chat,"video","can_send_videos");
        allowSticker=allowed(chat,"sticker","can_send_other_messages");
        allowPoll=!secret && allowed(chat,"poll","can_send_polls") && !chat.optBoolean("direct")
            && (user==0 || chat.optBoolean("bot") || chat.optBoolean("saved"));
        mediaOnlyButton.setVisibility(mediaOnly!=null?View.VISIBLE:View.GONE);
        int start=list.getFirstVisiblePosition();
        int anchorIndex=Math.max(1,start);
        View anchorView=list.getChildAt(anchorIndex-start);
        long anchor=rows.getCount()>=anchorIndex?rows.getItemId(anchorIndex-1):0;
        int offset=anchorView==null?0:anchorView.getTop();
        boolean bottom=rows.getCount()==0 || generation!=e.optLong("generation") ||
                (!detached && list.getLastVisiblePosition()>=rows.getCount() && start>0);
        long updatedGeneration=e.optLong("generation");
        topic=e.optLong("topic");
        historyPage=e.optLong("page");
        long focusId=e.optLong("focus");
        if(generation!=updatedGeneration){lastUnreadPage=-1;rows.unreadStart=0;}
        if(focusId>0 && e.optBoolean("unreadFocus")){
            // Native replays the cached screen on resume. Keep the current reading position.
            if(lastUnreadPage==historyPage)focusId=0;
            else {lastUnreadPage=historyPage;rows.unreadStart=focusId;}
        }
        if(focusId!=0 || generation!=updatedGeneration)rows.focus(focusId,list);
        if(generation!=updatedGeneration){
            reactionToken++;deleteToken++;scheduled.close();closeSearchPanels();
            if(stickerCatalog!=null){stickerCatalog.close();stickerCatalog=null;}
        }
        generation=updatedGeneration;
        long keyboardMessage=botKeyboard.message();
        botKeyboard.bind(e.optJSONObject("replyKeyboard"));
        if(keyboardMessage!=botKeyboard.message())showBotKeyboard=true;
        updateBotKeyboard();
        detached=e.optBoolean("detached");
        older.setVisibility(e.optBoolean("older")&&!e.optBoolean("loading")?View.VISIBLE:View.GONE);
        updateNavigation(e,chat.optInt("unread"));
        rows.set(e.optJSONArray("items"));
        selection.render(generation,chat);
        int focus=focusId>0?rows.index(focusId):-1;
        int found=rows.index(anchor);
        if(focus>=0)list.setSelectionFromTop(focus+1,ui.dp(60));
        else if(bottom && !detached)list.setSelection(rows.getCount());
        else if(found>=0)list.setSelectionFromTop(found+1,offset);
        scheduleRead();
    }

    void event(JSONObject e){
        switch(e.optString("event")){
            case "stickerCatalog":if(stickerCatalog!=null)stickerCatalog.event(e);break;
            case "selectionDeleteChoices":case "selectionResult":selection.event(e);break;
            case "chatSearch":if(search!=null)search.event(e);break;
            case "sharedMedia":if(sharedMedia!=null)sharedMedia.event(e);break;
            case "scheduledList":case "scheduledCancelResult":case "scheduledMoveResult":scheduled.event(e);break;
            case "scheduledUploadResult":
                if(e.optLong("generation")!=generation)return;
                if(e.optBoolean("ok") && !e.isNull("reply") && replyId==e.optLong("reply")
                        && replyId!=0 && editId==0)clearReply();
                host.notice(e.optBoolean("ok")?"Запланировано на "+SchedulePicker.label(host,e.optLong("sendAt"))
                    :"Не удалось запланировать отправку вложения");
                break;
            case "deleteChoices":deleteChoices(e);break;
            case "reactionPeople":showReactionPeople(e);break;
            case "reactionChoices":
                if(e.optLong("token")!=reactionToken || e.optLong("generation")!=generation)return;
                int reactionIndex=rows.index(e.optLong("message"));
                if(reactionIndex<0)return;
                long reactionMessage=e.optLong("message"), reactionGeneration=generation, requestToken=reactionToken;
                Reactions.show(host,e.optJSONObject("available"),rows.getItem(reactionIndex).optJSONArray("reactions"),(type,remove)->{
                    if(requestToken!=reactionToken || reactionGeneration!=generation || rows.index(reactionMessage)<0)return;
                    host.cmd("reaction","chat",id,"id",reactionMessage,"generation",reactionGeneration,"reaction",type,"remove",remove);
                });break;
            case "forwardChoices":forwardChoices(e);break;
            case "inlineAnswer":
                if(e.optLong("generation")==generation && host.showsConversation(this))InlineButtons.answer(host,list,e);
                break;
            case "forwardResult":host.notice(e.optBoolean("ok")?"Сообщение отправлено на пересылку":"Не удалось переслать сообщение");break;
            case "copied":
                host.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                    android.content.ClipData.newPlainText("Rusticsgram",e.optString("text")));
                if(android.os.Build.VERSION.SDK_INT<33)host.notice("Скопировано");
                break;
            case "typing":
                host.main.removeCallbacks(endTyping);
                status.setText(e.optBoolean("active")?"Печатает…":subtitle);
                host.main.postDelayed(endTyping,5500);break;
            case "sent":
                if(token!=e.optLong("token"))return;
                long sendAt=e.optLong("sendAt");
                if(e.optBoolean("ok")){
                    if(draft.getText().toString().equals(pending))draft.setText("");
                    clearReply();
                    if(sendAt!=0)host.notice("Запланировано на "+SchedulePicker.label(host,sendAt));
                    else if(!detached)list.setSelection(rows.getCount());
                }else if(sendAt!=0)host.notice("Не удалось запланировать сообщение");
                draft.setEnabled(true);reply.setEnabled(true);
                pending=null;
                action.setEnabled(true);break;
            case "emojiSets":
                if(e.optLong("generation")!=generation)return;
                JSONArray emojiSets=e.optJSONArray("items");
                if(emojiSets==null || emojiSets.length()==0){host.notice("Нет установленных наборов emoji");return;}
                String[] emojiSetLabels=new String[emojiSets.length()];
                for(int i=0;i<emojiSets.length();i++)emojiSetLabels[i]=emojiSets.optJSONObject(i).optString("title");
                long emojiGeneration=generation;
                new AlertDialog.Builder(host).setTitle("Наборы emoji").setItems(emojiSetLabels,(d,i)->{
                    if(generation!=emojiGeneration || !host.canAttach(this))return;
                    host.cmd("emojiSet","chat",id,"set",emojiSets.optJSONObject(i).optString("id"));
                }).show();
                break;
            case "emojiSet":
                if(e.optLong("generation")!=generation)return;
                JSONArray emojiItems=e.optJSONArray("items");
                if(emojiItems==null || emojiItems.length()==0){host.notice("В наборе нет emoji");return;}
                showCustomEmoji(emojiItems);
                break;
            case "stickerSets":
                if(e.optLong("generation")!=generation)return;
                JSONArray sets=e.optJSONArray("items");
                if(sets==null || sets.length()==0){host.notice("Нет установленных наборов стикеров");return;}
                String[] setLabels=new String[sets.length()];
                for(int i=0;i<sets.length();i++)setLabels[i]=sets.optJSONObject(i).optString("title");
                long setGeneration=generation;
                new AlertDialog.Builder(host).setTitle("Наборы стикеров").setItems(setLabels,(d,i)->{
                    if(generation!=setGeneration || !host.canAttach(this))return;
                    host.cmd("stickerSet","chat",id,"set",sets.optJSONObject(i).optString("id"));
                }).show();
                break;
            case "stickers":
                if(e.optLong("generation")!=generation)return;
                JSONArray items=e.optJSONArray("items");
                if(items.length()==0){host.notice("Нет недавних стикеров");return;}
                String[] labels=new String[items.length()];
                for(int i=0;i<items.length();i++){
                    JSONObject s=items.optJSONObject(i);
                    labels[i]=s.optString("emoji")+"   "+(s.optBoolean("animated")?"Анимированный стикер":"Стикер")+"  "+(i+1);
                }
                long stickerGeneration=generation;
                new AlertDialog.Builder(host).setTitle("Отправить стикер").setItems(labels,(d,i)->{
                    if(generation!=stickerGeneration || !host.canAttach(this))return;
                    JSONObject s=items.optJSONObject(i);
                    if(detached)host.cmd("latest");
                    host.cmd("sticker","chat",id,"file",s.optInt("file"),"width",s.optInt("width"),
                        "height",s.optInt("height"),"emoji",s.optString("emoji"),"reply",replyId);
                    clearReply();
                }).show();
        }
    }
}
