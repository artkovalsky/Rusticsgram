package io.rustics.gram;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashMap;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class MediaCache {
    private static long next;
    private static final String[][] TYPES={
        {"photo","Фото и живые фото"},{"video","Видео"},{"gif","GIF"},{"audio","Музыка"},
        {"voice","Голосовые сообщения"},{"round","Видеосообщения"},{"document","Документы"},
        {"sticker","Стикеры"},{"preview","Миниатюры и аватары"},{"story","Истории"},{"other","Прочее"}
    };
    private final MainActivity host;
    private final Ui ui;
    private final AutoDownload downloads;
    private final HashMap<String,CheckBox> choices=new HashMap<>();
    private AlertDialog dialog,child;
    private LinearLayout rows,profiles;
    private Button clear;
    private long token,snapshot;
    private int epoch,slot;
    private JSONObject data;
    private boolean loading;

    MediaCache(MainActivity host,AutoDownload downloads){
        this.host=host;
        this.ui=host.ui;
        this.downloads=downloads;
    }

    void show(){
        close();
        slot=host.client.slot();
        epoch=host.client.epoch();
        ScrollView scroll=new ScrollView(host);
        rows=ui.col();
        ui.pad(rows,16,8);
        scroll.addView(rows,FILL,WRAP);
        dialog=new AlertDialog.Builder(host).setTitle("Данные и память").setView(scroll)
                .setPositiveButton("Готово",null).show();
        dialog.setOnDismissListener(d->{if(d==dialog)close();});
        read();
    }

    void close(){
        if(dialog==null)return;
        if(child!=null)child.dismiss();
        child=null;
        dialog.dismiss();
        dialog=null;
        rows=profiles=null;
        choices.clear();
        data=null;
        clear=null;
        if(epoch==host.client.epoch() && slot==host.client.slot())host.cmd("cacheClose","token",token);
        token=0;
    }

    private boolean active(){
        return dialog!=null && dialog.isShowing() && epoch==host.client.epoch() && slot==host.client.slot();
    }

    private void read(){
        if(!active())return;
        token=++next;
        snapshot=0;
        busy("Считаем объём кэша…");
        host.cmd("cacheOpen","token",token);
    }

    private void busy(String text){
        loading=true;
        profiles=null;
        rows.removeAllViews();
        choices.clear();
        clear=null;
        text(text,16,ui.ink,false);
    }

    void render(JSONObject event){
        if(!active() || token!=event.optLong("token") || !loading)return;
        if("cacheError".equals(event.optString("event"))){
            loading=false;
            rows.removeAllViews();
            text(event.optString("text"),16,ui.warning,false);
            rows.addView(ui.button("Повторить",false,this::read),FILL,WRAP);
            networks();
            return;
        }
        if(event.optLong("snapshot")<=snapshot)return;
        loading=false;
        snapshot=event.optLong("snapshot");
        data=event;
        rows.removeAllViews();
        text("Кэш медиа · аккаунт "+slot,14,ui.accent,true);
        text(bytes(data.optLong("total")),26,ui.ink,true);
        JSONObject items=event.optJSONObject("items");
        if(items!=null)for(String[] type:TYPES){
            JSONObject usage=items.optJSONObject(type[0]);
            if(usage==null)continue;
            String title=type[1]+"\n"+bytes(usage.optLong("bytes"))+" · "+files(usage.optLong("count"));
            if(type[0].equals("other")){
                text(title+"\nНе входит в ручную очистку",14,ui.muted,false);
                continue;
            }
            CheckBox box=new CheckBox(host);
            SpannableString label=new SpannableString(title);
            int detail=title.indexOf('\n')+1;
            label.setSpan(new ForegroundColorSpan(ui.muted),detail,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            label.setSpan(new RelativeSizeSpan(.9f),detail,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            box.setText(label);
            box.setButtonTintList(ColorStateList.valueOf(ui.accent));
            box.setTextColor(ui.ink);
            box.setTextSize(15);
            box.setMinHeight(ui.dp(56));
            ui.pad(box,4,6);
            box.setOnCheckedChangeListener((b,on)->selection(false));
            choices.put(type[0],box);
            rows.addView(box,FILL,WRAP);
        }
        if(!choices.isEmpty()){
            clear=ui.button("Очистить выбранное",false,()->selection(true));
            rows.addView(clear,FILL,WRAP);
            selection(false);
        }
        limits();
        networks();
    }

    private void text(String label,int size,int color,boolean bold){
        TextView view=ui.text(label,size,color,bold);
        ui.pad(view,8,6);
        rows.addView(view,FILL,WRAP);
    }

    private void selection(boolean confirm){
        if(!active() || loading || clear==null)return;
        long size=0;
        JSONArray types=new JSONArray();
        StringBuilder names=new StringBuilder();
        for(String[] type:TYPES){
            CheckBox box=choices.get(type[0]);
            if(box==null || !box.isChecked())continue;
            size+=data.optJSONObject("items").optJSONObject(type[0]).optLong("bytes");
            types.put(type[0]);
            names.append("\n• ").append(type[1]);
        }
        boolean any=types.length()>0;
        String total=bytes(size);
        clear.setEnabled(any);
        clear.setTextColor(any?ui.warning:ui.muted);
        clear.setText(any?"Очистить · "+total:"Очистить выбранное");
        if(confirm && any)confirm(types,total,names);
    }

    private void confirm(JSONArray types,String total,CharSequence names){
        String message="Аккаунт "+slot+" · "+total+"\n"+names+
                "\n\nУдалятся локальные копии из кэша Telegram. Сообщения и отдельно сохранённые файлы останутся. Для повторной загрузки нужен доступ к сообщению.";
        long current=token,version=snapshot;
        child=new AlertDialog.Builder(host).setTitle("Очистить кэш?").setMessage(message)
                .setNegativeButton("Отмена",null).setPositiveButton("Очистить",(d,w)->{
                    if(!active() || d!=child || current!=token || version!=snapshot || loading)return;
                    busy("Очищаем кэш…");
                    host.cmd("cacheClear","token",token,"snapshot",snapshot,"types",types,"confirmed",true);
                }).show();
        ui.fitActions(child);
        child.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ui.warning);
    }

    private void limits(){
        text("Автоматическая очистка",14,ui.accent,true);
        limit("Лимит кэша","size",new long[]{0,262144,524288,1048576,2097152},
                new String[]{"По умолчанию · 100 МиБ","256 МиБ","512 МиБ","1 ГиБ","2 ГиБ"});
        limit("Срок хранения","age",new long[]{0,86400,259200,604800,2592000},
                new String[]{"По умолчанию · 23 часа","1 день","3 дня","7 дней","30 дней"});
        text("TDLib периодически удаляет старые файлы. Срок отсчитывается от последнего доступа. Размер кэша может временно превышать лимит.",14,ui.muted,false);
    }

    private void limit(String title,String field,long[] values,String[] labels){
        long value=data.optLong(field);
        int index=-1;
        for(int i=0;i<values.length;i++)if(value==values[i])index=i;
        String summary=index>=0?labels[index]:value+(field.equals("age")?" с":" КиБ");
        final int selected=index;
        AppSettings.addRow(ui,rows,title,summary,ui.ink,()->{
            if(!active() || loading)return;
            child=new AlertDialog.Builder(host).setTitle(title).setNegativeButton("Отмена",null)
                    .setSingleChoiceItems(labels,selected,(d,i)->{
                        d.dismiss();
                        if(!active() || d!=child || loading || selected==i)return;
                        busy("Сохраняем лимит…");
                        host.cmd("cacheLimit","token",token,"snapshot",snapshot,"field",field,"value",values[i]);
                    }).show();
        });
    }

    private void networks(){
        text("Автозагрузка вложений",14,ui.accent,true);
        profiles=ui.col();
        rows.addView(profiles,FILL,WRAP);
        refreshProfiles();
        text("Только для входящих сообщений на экране. В роуминге, через VPN и в сетях Wi-Fi с лимитом трафика автозагрузка отключена. Миниатюры и открытие по нажатию работают отдельно.",14,ui.muted,false);
    }

    void refreshProfiles(){
        if(!active() || profiles==null)return;
        profiles.removeAllViews();
        for(boolean wifi:new boolean[]{true,false}){
            AppSettings.addRow(ui,profiles,wifi?"Wi-Fi":"Мобильная сеть",downloads.summary(wifi),ui.ink,
                    ()->downloads.edit(wifi,this::refreshProfiles));
        }
    }

    private static String files(long count){
        long last=count%10, pair=count%100;
        if(pair>=11 && pair<=14)return count+" файлов";
        return count+(last==1?" файл":last>=2 && last<=4?" файла":" файлов");
    }

    static String bytes(long value){
        if(value<1024)return value+" Б";
        long unit=1024;
        String suffix=" КиБ";
        if(value>=1024*1024){unit=1024*1024;suffix=" МиБ";}
        if(value>=1024L*1024*1024){unit=1024L*1024*1024;suffix=" ГиБ";}
        return (value%unit==0?Long.toString(value/unit):String.format(Locale.getDefault(),"%.1f",(double)value/unit))+suffix;
    }
}
