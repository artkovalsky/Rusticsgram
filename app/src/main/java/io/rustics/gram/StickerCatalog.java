package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import org.json.JSONArray;
import org.json.JSONObject;

/** A catalog belongs to the account, conversation and reply that opened it. */
final class StickerCatalog {
    private static long nextToken;
    private final MainActivity host;
    private final Conversation room;
    private final String kind;
    private final long generation, reply, topic;
    private final int account;
    private long token;
    private boolean closed;
    private AlertDialog dialog;
    private String action, section="installed", query="";
    private int offset, total;
    private JSONArray sets=new JSONArray(), items=new JSONArray();
    private JSONObject selected;
    private ImageView image;
    private TextView fallback;

    StickerCatalog(MainActivity host,Conversation room,boolean emoji){
        this.host=host;
        this.room=room;
        kind=emoji?"emoji":"regular";
        generation=room.attachmentGeneration();
        reply=room.attachmentReply();
        topic=room.catalogTopic();
        account=host.client.epoch();
    }

    private boolean current(){
        return !closed && account==host.client.epoch() && topic==room.catalogTopic()
            && room.sameAttachmentContext(generation,reply);
    }

    void open(){
        list("installed","",0);
    }

    private void request(String requested,String text,int start,String set,boolean install,boolean confirmed){
        if(!current())return;
        action=requested;
        token=++nextToken;
        host.cmd("stickerCatalog","action",action,"kind",kind,"chat",room.id,
            "generation",generation,"topic",topic,"token",token,"query",text,"offset",start,
            "set",set,"install",install,"confirmed",confirmed);
    }

    private void list(String name,String text,int start){
        if(!current())return;
        section=name;query=text;offset=start;
        selected=null;
        show(new AlertDialog.Builder(host).setTitle("Каталог наборов").setMessage("Загрузка…")
            .setNegativeButton("Закрыть",null));
        request(name,text,start,"",false,false);
    }

    private void preview(String id){
        if(!current())return;
        show(new AlertDialog.Builder(host).setTitle("Просмотр набора").setMessage("Загрузка…")
            .setNegativeButton("Закрыть",null));
        request("preview","",0,id,false,false);
    }

    private void show(AlertDialog.Builder builder){
        if(dialog!=null){dialog.setOnDismissListener(null);dialog.dismiss();}
        dialog=room.showDialog(builder);
        dialog.setOnDismissListener(d->{closed=true;dialog=null;});
    }

    void event(JSONObject event){
        if(!current() || event.optLong("token")!=token || event.optLong("generation")!=generation
            || event.optLong("topic")!=topic || !event.optString("action").equals(action)
            || event.optLong("chat")!=room.id || !kind.equals(event.optString("kind")))return;
        if(action.equals("asset")){
            String path=event.optString("path","");
            if(event.optBoolean("ok") && !path.isEmpty() && image!=null){
                try{
                    Bitmap bitmap=Media.decodeImage(new File(path),256);
                    if(bitmap!=null){
                        image.setImageBitmap(bitmap);image.setVisibility(View.VISIBLE);
                        fallback.setVisibility(View.GONE);
                    }
                }catch(Exception ignored){}
            }
            return;
        }
        if(!event.optBoolean("ok")){
            show(new AlertDialog.Builder(host).setTitle("Каталог наборов")
                .setMessage(event.optBoolean("offline")?"Нет подключения":"Не удалось загрузить наборы")
                .setPositiveButton("Обновить",(d,i)->list(section,query,offset))
                .setNegativeButton("Закрыть",null));
            return;
        }
        if(action.equals("preview")){
            selected=event.optJSONObject("set");
            items=event.optJSONArray("items");
            if(selected!=null)showPreview();
        }else if(action.equals("change")){
            if(selected!=null){
                try{selected.put("installed",event.optJSONObject("set").optBoolean("installed"));}
                catch(org.json.JSONException ignored){}
                showPreview();
            }
        }else{
            sets=event.optJSONArray("items");
            if(sets==null)sets=new JSONArray();
            total=event.optInt("total",sets.length());
            showList();
        }
    }

    private void showList(){
        boolean more=section.equals("trending") && offset+sets.length()<total && sets.length()>0;
        String[] labels=new String[sets.length()+(more?1:0)];
        for(int i=0;i<sets.length();i++)labels[i]=sets.optJSONObject(i).optString("title");
        if(more)labels[sets.length()]="Далее";
        String title=section.equals("installed")?"Установленные наборы":
            section.equals("trending")?"Новые наборы":"Результаты поиска";
        AlertDialog.Builder b=new AlertDialog.Builder(host).setTitle(title)
            .setPositiveButton("Поиск",(d,i)->search())
            .setNeutralButton(section.equals("trending")?"Установленные":"Новые",(d,i)->{
                if(current())list(section.equals("trending")?"installed":"trending","",0);
            }).setNegativeButton("Закрыть",null);
        if(labels.length==0)b.setMessage("Наборы не найдены");
        else b.setItems(labels,(d,i)->{
            if(!current())return;
            if(i==sets.length())list("trending","",offset+sets.length());
            else preview(sets.optJSONObject(i).optString("id"));
        });
        show(b);
    }

    private void search(){
        if(!current())return;
        android.widget.EditText input=new android.widget.EditText(host);
        input.setSingleLine(true);
        input.setHint("Название набора");
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        input.setText(query);
        show(new AlertDialog.Builder(host).setTitle("Поиск наборов").setView(input)
            .setPositiveButton("Найти",(d,i)->{
                String text=input.getText().toString().trim();
                if(current() && !text.isEmpty())list("search",text,0);
            }).setNegativeButton("Назад",(d,i)->showList()));
    }

    private void showPreview(){
        if(!current() || selected==null)return;
        action="";
        if(items==null)items=new JSONArray();
        String[] labels=new String[items.length()];
        for(int i=0;i<items.length();i++){
            String emoji=items.optJSONObject(i).optString("emoji","");
            labels[i]=(emoji.isEmpty()?"✨":emoji)+" · "+(i+1);
        }
        boolean installed=selected.optBoolean("installed");
        String id=selected.optString("id");
        AlertDialog.Builder b=new AlertDialog.Builder(host).setTitle(selected.optString("title"))
            .setPositiveButton(installed?"Удалить набор":"Установить набор",(d,i)->confirm(id,!installed))
            .setNeutralButton("Назад",(d,i)->list(section,query,offset))
            .setNegativeButton("Закрыть",null);
        if(labels.length==0)b.setMessage("В наборе нет элементов");
        else b.setItems(labels,(d,i)->{
            if(!current())return;
            showItem(items.optJSONObject(i));
        });
        show(b);
    }

    private void showItem(JSONObject item){
        if(!current() || item==null || selected==null)return;
        LinearLayout body=new LinearLayout(host);
        body.setGravity(Gravity.CENTER);
        body.setOrientation(LinearLayout.VERTICAL);
        int height=(int)(192*host.getResources().getDisplayMetrics().density+0.5f);
        image=new ImageView(host);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setVisibility(View.GONE);
        body.addView(image,new LinearLayout.LayoutParams(-1,height));
        fallback=new TextView(host);
        String emoji=item.optString("emoji","");
        fallback.setText(emoji.isEmpty()?"✨":emoji);
        fallback.setTextSize(40);
        fallback.setGravity(Gravity.CENTER);
        body.addView(fallback,new LinearLayout.LayoutParams(-1,height));
        boolean custom=kind.equals("emoji");
        show(new AlertDialog.Builder(host).setTitle("Просмотр").setView(body)
            .setPositiveButton(custom?"Вставить":"Отправить",(d,i)->{
                if(current() && room.canSelectCatalogItem(custom))room.selectCatalogItem(item,custom);
            }).setNegativeButton("Назад",(d,i)->showPreview()));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(room.canSelectCatalogItem(custom));
        action="asset";token=++nextToken;
        host.cmd("stickerCatalog","action","asset","kind",kind,"chat",room.id,
            "generation",generation,"topic",topic,"token",token,"set",selected.optString("id"),"file",item.optInt("file"));
    }

    private void confirm(String id,boolean install){
        if(!current() || selected==null || !id.equals(selected.optString("id")))return;
        show(new AlertDialog.Builder(host).setTitle(install?"Установить набор?":"Удалить набор?")
            .setMessage(selected.optString("title"))
            .setPositiveButton(install?"Установить":"Удалить",(d,i)->{
                if(!current() || selected==null || !id.equals(selected.optString("id")))return;
                show(new AlertDialog.Builder(host).setTitle("Изменение набора").setMessage("Подождите…")
                    .setNegativeButton("Закрыть",null));
                request("change","",0,id,install,true);
            }).setNegativeButton("Отмена",(d,i)->showPreview()));
    }

    void close(){
        closed=true;
        if(dialog!=null){dialog.setOnDismissListener(null);dialog.dismiss();dialog=null;}
    }
}
