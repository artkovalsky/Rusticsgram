package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class AppSettings {
    private static final String[] THEMES={"Системная", "Светлая", "Тёмная"};
    private static final String[] MODES={"system", "light", "dark"};
    private static final String[] SIZES={"Компактный", "Стандартный", "Крупный"};
    private static final int[] POINTS={14,16,19};

    static SharedPreferences preferences(Context context){
        return context.getSharedPreferences("private",Context.MODE_PRIVATE);
    }

    static int messageSize(Context context){
        return POINTS[sizeIndex(preferences(context))];
    }

    private static int sizeIndex(SharedPreferences prefs){
        return Math.max(0,Math.min(POINTS.length-1,prefs.getInt("chat.textSize",1)));
    }

    private final MainActivity host;
    private final Ui ui;
    private final SharedPreferences prefs;
    private AlertDialog dialog;
    private LinearLayout rows;

    AppSettings(MainActivity host){
        this.host=host;
        ui=host.ui;
        prefs=preferences(host);
    }

    void show(boolean signedIn){
        ScrollView scroll=new ScrollView(host);
        rows=ui.col();
        ui.pad(rows,12,8);
        scroll.addView(rows,FILL,WRAP);
        section("Оформление");
        row("Тема",THEMES[themeIndex()],this::chooseTheme);
        row("Текст сообщений",SIZES[sizeIndex(prefs)],()->chooseSize(signedIn));
        toggle("Узор в переписке","chat.pattern");
        section("Сообщения");
        toggle("Обрабатывать Markdown","markdown");
        section("Подключение");
        row("Диагностика подключения","Состояние TDLib, прокси и задержка",()->{
            dialog.dismiss();
            host.diagnostics.show();
        });
        if(signedIn)row("Уведомления и звонки","Способ доставки и разрешения Android",()->{
            dialog.dismiss();
            host.toggleAlerts();
        });
        row("MTProto-прокси","Сервер, порт и секрет",()->{
            dialog.dismiss();
            host.proxy();
        });
        row("О приложении","Rusticsgram "+BuildConfig.VERSION_NAME,this::about);
        dialog=new AlertDialog.Builder(host).setTitle("Настройки").setView(scroll)
                .setPositiveButton("Готово",null).show();
    }

    private void about(){
        ScrollView scroll=new ScrollView(host);
        LinearLayout content=ui.col();
        ui.pad(content,12,8);
        scroll.addView(content,FILL,WRAP);
        LinearLayout header=ui.box(LinearLayout.HORIZONTAL);
        ui.pad(header,12,8);
        ImageView rusty=new ImageView(host);
        rusty.setImageResource(R.mipmap.ic_launcher);
        header.addView(rusty,ui.dp(52),ui.dp(52));
        LinearLayout details=ui.col();
        ui.pad(details,12,0);
        details.addView(ui.text("Rusticsgram",20,ui.ink,true));
        details.addView(ui.text((Calls.available()?"Calls":"Lite")+" · "+BuildConfig.VERSION_NAME,14,ui.muted,false));
        header.addView(details,new LinearLayout.LayoutParams(0,WRAP,1));
        content.addView(header,FILL,WRAP);
        TextView description=ui.text("Неофициальный клиент Telegram для Android на Rust и TDLib.",15,ui.ink,false);
        ui.pad(description,12,8);
        content.addView(description,FILL,WRAP);
        section(content,"Участники проекта");
        link(content,"artkovalsky","Автор проекта","https://github.com/artkovalsky");
        link(content,"Kalarono","Разработчик · поиск, отправка и медиа","https://github.com/Kalarono");
        section(content,"Исходный код");
        link(content,"Rusticsgram на GitHub","Код и обсуждение ошибок","https://github.com/artkovalsky/Rusticsgram");
        new AlertDialog.Builder(host).setTitle("О приложении").setView(scroll)
                .setPositiveButton("Закрыть",null).show();
    }

    private void link(LinearLayout container,String name,String description,String url){
        LinearLayout row=addRow(container,name,description,ui.accent,()->host.openUrl(url));
        row.setContentDescription(name+", "+description+", открыть на GitHub");
    }

    private int themeIndex(){
        String mode=prefs.getString("theme","system");
        for(int i=1;i<MODES.length;i++)if(MODES[i].equals(mode))return i;
        return 0;
    }

    private void chooseTheme(){
        new AlertDialog.Builder(host).setTitle("Тема")
                .setSingleChoiceItems(THEMES,themeIndex(),(choice,index)->{
                    choice.dismiss();
                    if(index==themeIndex())return;
                    if(host.calls.active()){
                        host.notice("Тему можно сменить после завершения звонка");
                        return;
                    }
                    prefs.edit().putString("theme",MODES[index]).apply();
                    dialog.dismiss();
                    host.recreate();
                }).setNegativeButton("Отмена",null).show();
    }

    private void chooseSize(boolean signedIn){
        new AlertDialog.Builder(host).setTitle("Текст сообщений")
                .setSingleChoiceItems(SIZES,sizeIndex(prefs),(choice,index)->{
                    prefs.edit().putInt("chat.textSize",index).apply();
                    choice.dismiss();
                    dialog.dismiss();
                    show(signedIn);
                }).setNegativeButton("Отмена",null).show();
    }

    private void section(String title){
        section(rows,title);
    }

    private void section(LinearLayout container,String title){
        TextView heading=ui.text(title,13,ui.accent,true);
        ui.pad(heading,12,8);
        container.addView(heading,FILL,WRAP);
    }

    private void row(String title,String summary,Runnable action){
        addRow(rows,title,summary,ui.ink,action);
    }

    private LinearLayout addRow(LinearLayout container,String title,String summary,int color,Runnable action){
        LinearLayout row=ui.col();
        row.setMinimumHeight(ui.dp(56));
        ui.pad(row,12,8);
        ui.touch(row,android.graphics.Color.TRANSPARENT,12);
        row.setFocusable(true);
        row.setContentDescription(title+", "+summary);
        row.addView(ui.text(title,16,color,true),FILL,WRAP);
        row.addView(ui.text(summary,14,ui.muted,false),FILL,WRAP);
        row.setOnClickListener(v->action.run());
        container.addView(row,FILL,WRAP);
        return row;
    }

    private void toggle(String title,String key){
        Switch control=new Switch(host);
        control.setText(title);
        control.setTextSize(16);
        control.setTextColor(ui.ink);
        ui.pad(control,12,8);
        control.setMinimumHeight(ui.dp(52));
        control.setChecked(prefs.getBoolean(key,true));
        control.setOnCheckedChangeListener((button,checked)->prefs.edit().putBoolean(key,checked).apply());
        rows.addView(control,FILL,WRAP);
    }
}
