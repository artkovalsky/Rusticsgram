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
    private final String[] themes={Texts.get(R.string.ui_system), Texts.get(R.string.ui_light), Texts.get(R.string.ui_dark)};
    private static final String[] MODES={"system", "light", "dark"};
    private static final int[] RESOURCE_NAMES={R.string.resources_standard,R.string.resources_auto,R.string.resources_ultra};
    private final String[] sizes={Texts.get(R.string.ui_compact), Texts.get(R.string.ui_standard), Texts.get(R.string.ui_large)};
    private static final String[] LANGUAGES={"ru","en"};
    private static final String[] REACTIONS={"","👍","❤","🔥","👏","🎉","😁","🤔","😢","🙏","👎"};
    private static final int[] REACTION_LABELS={R.string.qr_off,R.string.qr_like,R.string.qr_heart,
            R.string.qr_fire,R.string.qr_clap,R.string.qr_party,R.string.qr_smile,R.string.qr_think,
            R.string.qr_sad,R.string.qr_thanks,R.string.qr_dislike};
    private static final int[] POINTS={14,16,19};
    private static final int[] SCALES={90,100,110,120};
    private static final String[] SCALE_LABELS={"90%","100%","110%","120%"};

    static android.content.res.Configuration configuration(Context base){
        String mode=AppSettings.preferences(base).getString("theme","system");
        int scale=AppSettings.interfaceScale(base);
        Texts.configure(base);
        android.content.res.Configuration config=new android.content.res.Configuration();
        config.fontScale=base.getResources().getConfiguration().fontScale;
        config.setLocale(Texts.locale());
        if("light".equals(mode) || "dark".equals(mode)){
            config.uiMode="dark".equals(mode) ? android.content.res.Configuration.UI_MODE_NIGHT_YES
                    : android.content.res.Configuration.UI_MODE_NIGHT_NO;
        }
        if(scale!=100){
            android.content.res.Configuration system=base.getResources().getConfiguration();
            float width=system.screenWidthDp;
            float factor=scale/100f;
            // Keep controls usable on narrow screens.
            if(width>0)factor=Math.min(factor,Math.max(1f,width/260f));
            config.densityDpi=Math.max(1,Math.round(base.getResources().getDisplayMetrics().densityDpi*factor));
        }
        return config;
    }

    static SharedPreferences preferences(Context context){
        return context.getSharedPreferences("private",Context.MODE_PRIVATE);
    }

    static int selectedSlot(Context context){return preferences(context).getInt("slot",1);}

    static String quickReaction(Context context){
        return REACTIONS[reactionIndex(preferences(context))];
    }

    private static int reactionIndex(SharedPreferences prefs){
        String value=prefs.getString("chat.quickReaction","");
        for(int i=1;i<REACTIONS.length;i++)if(REACTIONS[i].equals(value))return i;
        return 0;
    }

    private static String reactionLabel(int index){
        return (index==0?"":REACTIONS[index]+"  ")+Texts.get(REACTION_LABELS[index]);
    }

    static int messageSize(Context context){
        return POINTS[sizeIndex(preferences(context))];
    }

    static boolean reduceMotion(Context context){
        return preferences(context).getBoolean("accessibility.reduceMotion",false);
    }

    static boolean openUnread(Context context){
        return preferences(context).getBoolean("chat.openUnread",true);
    }

    static boolean highContrast(Context context){
        return preferences(context).getBoolean("accessibility.highContrast",false);
    }

    static int interfaceScale(Context context){
        return SCALES[scaleIndex(preferences(context))];
    }

    private static int scaleIndex(SharedPreferences prefs){
        int scale=prefs.getInt("ui.scale",100);
        for(int i=0;i<SCALES.length;i++)if(SCALES[i]==scale)return i;
        return 1;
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
        section(Texts.get(R.string.ui_appearance));
        row(Texts.get(R.string.ui_language),languageNames()[languageIndex()],this::chooseLanguage);
        row(Texts.get(R.string.ui_theme),themes[themeIndex()],this::chooseTheme);
        row(Texts.get(R.string.ui_interface_scale),SCALE_LABELS[scaleIndex(prefs)],this::chooseScale);
        row(Texts.get(R.string.ui_message_text),sizes[sizeIndex(prefs)],()->chooseSize(signedIn));
        toggle(Texts.get(R.string.ui_chat_pattern),"chat.pattern");
        toggle(Texts.get(R.string.pane_title),ChatPane.SETTING,false);
        hint(Texts.get(R.string.pane_hint));
        section(Texts.get(R.string.ui_accessibility));
        toggle(Texts.get(R.string.ui_high_contrast),"accessibility.highContrast",false);
        hint(Texts.get(R.string.ui_increases_contrast_for_text_icons_and_dividers));
        toggle(Texts.get(R.string.ui_reduce_motion),"accessibility.reduceMotion",false);
        hint(Texts.get(R.string.ui_stops_sticker_and_emoji_animations_in_reactions));
        section(Texts.get(R.string.ui_messages));
        row(Texts.get(R.string.qr_title),reactionLabel(reactionIndex(prefs)),()->chooseQuickReaction(signedIn));
        hint(Texts.get(R.string.qr_hint));
        toggle(Texts.get(R.string.ui_open_at_first_unread_message),"chat.openUnread",true);
        hint(Texts.get(R.string.ui_shows_the_first_unread_message_when_you));
        toggle(Texts.get(R.string.ui_render_markdown),"markdown");
        if(signedIn){
            section(Texts.get(R.string.ui_profile));
            accountRow(R.string.own_profile_title,R.string.own_profile_summary,host.ownProfile::show);
            long walletOwner=host.currentUser;
            accountRow(R.string.wallet_title,R.string.wallet_summary,()->{
                if(host.currentUser==walletOwner)host.wallet.show();
            });
            accountRow(R.string.privacy_title,R.string.privacy_summary,host.privacy::show);
            accountRow(R.string.devices_title,R.string.devices_summary,host.devices::show);
        }
        row(Texts.get(R.string.lock_title),Texts.get(DeviceLock.enabled(host)?R.string.lock_on:R.string.lock_off),()->{
            dialog.dismiss();
            host.deviceLock.change();
        });
        section(Texts.get(R.string.ui_connection));
        int mode=ResourcePolicy.mode(host);
        row(Texts.get(R.string.resources_title),Texts.get(RESOURCE_NAMES[mode]),()->chooseResources(signedIn));
        if(mode==0)hint(Texts.get(R.string.resources_standard_hint));
        else{
            if(mode==1)hint(Texts.get(R.string.resources_auto_hint));
            hint(Texts.get(R.string.resources_ultra_hint));
            hint(Texts.get(R.string.resources_history));
        }
        toggle(Texts.get(R.string.resources_hide),ResourcePolicy.HIDE_STORIES,false);
        hint(Texts.get(R.string.resources_hidden_hint));
        if(signedIn)row(Texts.get(R.string.ui_data_and_storage),Texts.get(R.string.ui_cache_and_media_auto_download),()->{
            dialog.dismiss();
            host.showCache();
        });
        row(Texts.get(R.string.ui_connection_diagnostics),Texts.get(R.string.ui_tdlib_status_proxy_and_latency),()->{
            dialog.dismiss();
            host.diagnostics.show();
        });
        row(Texts.get(R.string.update_title),Texts.get(R.string.update_summary),()->{
            dialog.dismiss();
            host.startActivity(new android.content.Intent(host,ReleaseUpdates.class));
        });
        if(signedIn)row(Texts.get(R.string.ui_notifications_and_calls),Texts.get(R.string.ui_delivery_method_and_android_permissions),()->{
            dialog.dismiss();
            host.toggleAlerts();
        });
        if(signedIn)row(Texts.get(R.string.secondary_title),host.client.secondary.status(),()->{
            dialog.dismiss();
            chooseSecondary();
        });
        row(Texts.get(R.string.ui_mtproto_proxy),Texts.get(R.string.ui_server_port_and_secret),()->{
            dialog.dismiss();
            host.proxy();
        });
        section(Texts.get(R.string.ui_other));
        row(Texts.get(R.string.transfer_settings_title),Texts.get(R.string.transfer_settings_summary),()->{
            dialog.dismiss();
            host.transfer.show();
        });
        row(Texts.get(R.string.crash_report_title),Texts.get(R.string.crash_report_summary),()->{
            dialog.dismiss();
            host.crashReport.show();
        });
        row(Texts.get(R.string.ui_about),"Rusticsgram "+BuildConfig.VERSION_NAME,this::about);
        dialog=Dialogs.alert(host).setTitle(Texts.get(R.string.ui_settings)).setView(scroll)
                .setPositiveButton(Texts.get(R.string.ui_done),null).show();
    }

    private void accountRow(int title,int summary,Runnable action){
        int slot=host.client.slot(),epoch=host.client.epoch();
        row(Texts.get(title),Texts.get(summary),()->{
            if(!host.connectionScope(slot,epoch))return;
            if(host.currentUser<=0){
                host.notice(Texts.get(R.string.ui_waiting_for_account_data));
                return;
            }
            dialog.dismiss();
            action.run();
        });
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
        rusty.setContentDescription(Texts.get(R.string.rusty_icon));
        rusty.setOnClickListener(RustyGame.entry(host));
        header.addView(rusty,ui.dp(52),ui.dp(52));
        LinearLayout details=ui.col();
        ui.pad(details,12,0);
        details.addView(ui.text("Rusticsgram",20,ui.ink,true));
        details.addView(ui.text((Calls.available()?"Calls":"Lite")+" · "+BuildConfig.VERSION_NAME,14,ui.muted,false));
        header.addView(details,new LinearLayout.LayoutParams(0,WRAP,1));
        content.addView(header,FILL,WRAP);
        TextView description=ui.text(Texts.get(R.string.ui_an_unofficial_telegram_client_for_android_built),15,ui.ink,false);
        ui.pad(description,12,8);
        content.addView(description,FILL,WRAP);
        section(content,Texts.get(R.string.ui_project_contributors));
        link(content,"artkovalsky",Texts.get(R.string.ui_project_author),"https://github.com/artkovalsky");
        link(content,"Kalarono",Texts.get(R.string.ui_developer_search_sending_and_media),"https://github.com/Kalarono");
        section(content,Texts.get(R.string.ui_source_code));
        link(content,Texts.get(R.string.ui_rusticsgram_on_github),Texts.get(R.string.ui_code_and_bug_discussions),"https://github.com/artkovalsky/Rusticsgram");
        addRow(ui,content,Texts.get(R.string.courier_title),Texts.get(R.string.courier_summary),ui.ink,this::courier);
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_about)).setView(scroll)
                .setPositiveButton(Texts.get(R.string.ui_close),null).show();
    }

    private void courier(){
        boolean enabled=prefs.getBoolean(CourierView.SETTING,false);
        ScrollView scroll=new ScrollView(host);
        LinearLayout content=ui.col();
        content.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        ui.pad(content,20,8);
        scroll.addView(content,FILL,WRAP);
        CourierView art=new CourierView(host);
        content.addView(art,WRAP,WRAP);
        ui.gap(content,8);
        content.addView(ui.text(Texts.get(R.string.courier_description),15,ui.ink,false),FILL,WRAP);
        if(!MotionSettings.disabled(host))
            content.addView(ui.button(Texts.get(R.string.courier_replay),false,art::replay),FILL,WRAP);
        AlertDialog choice=Dialogs.alert(host).setTitle(Texts.get(R.string.courier_title)).setView(scroll)
                .setPositiveButton(Texts.get(enabled?R.string.courier_restore:R.string.ui_enable),
                        (d,w)->prefs.edit().putBoolean(CourierView.SETTING,!enabled).apply())
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
        ui.fitActions(choice);
    }

    private void link(LinearLayout container,String name,String description,String url){
        LinearLayout row=addRow(ui,container,name,description,ui.accent,()->host.openUrl(url));
        row.setContentDescription(name+", "+description+Texts.get(R.string.ui_open_on_github));
    }

    private int themeIndex(){
        String mode=prefs.getString("theme","system");
        for(int i=1;i<MODES.length;i++)if(MODES[i].equals(mode))return i;
        return 0;
    }

    private String[] languageNames(){
        return new String[]{Texts.get(R.string.language_russian),Texts.get(R.string.language_english)};
    }

    private int languageIndex(){
        return "en".equals(Texts.code())?1:0;
    }

    private void chooseLanguage(){
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_language))
                .setSingleChoiceItems(languageNames(),languageIndex(),(choice,index)->{
                    choice.dismiss();
                    if(index==languageIndex())return;
                    if(host.calls.active()){
                        host.notice(Texts.get(R.string.ui_you_can_change_the_language_after_the));
                        return;
                    }
                    String code=LANGUAGES[index];
                    prefs.edit().putString("ui.language",code).apply();
                    Texts.configure(host);
                    MusicService.refreshLanguage();
                    host.cmd("language","value",code);
                    dialog.dismiss();
                    host.recreate();
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void chooseTheme(){
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_theme))
                .setSingleChoiceItems(themes,themeIndex(),(choice,index)->{
                    choice.dismiss();
                    if(index==themeIndex())return;
                    if(host.calls.active()){
                        host.notice(Texts.get(R.string.ui_you_can_change_the_theme_after_the));
                        return;
                    }
                    prefs.edit().putString("theme",MODES[index]).apply();
                    dialog.dismiss();
                    host.recreate();
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void chooseQuickReaction(boolean signedIn){
        String[] labels=new String[REACTIONS.length];
        for(int i=0;i<labels.length;i++)labels[i]=reactionLabel(i);
        Dialogs.alert(host).setTitle(Texts.get(R.string.qr_title))
                .setSingleChoiceItems(labels,reactionIndex(prefs),(choice,index)->{
                    prefs.edit().putString("chat.quickReaction",REACTIONS[index]).apply();
                    choice.dismiss();
                    dialog.dismiss();
                    show(signedIn);
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void chooseSecondary(){
        int slot=host.client.slot(),epoch=host.client.epoch();
        long owner=host.currentUser;
        if(owner<=0 || !host.connectionScope(slot,epoch))return;
        SecondaryProfile extra=host.client.secondary;
        java.util.ArrayList<Integer> accounts=new java.util.ArrayList<>();
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        accounts.add(0);
        labels.add(Texts.get(R.string.ui_disable));
        for(int i=1;i<=3;i++)if(i!=slot && extra.known(i)){
            accounts.add(i);
            labels.add(Texts.get(R.string.ui_account)+i);
        }
        AlertDialog.Builder picker=Dialogs.alert(host).setTitle(Texts.get(R.string.secondary_title))
                .setNegativeButton(Texts.get(R.string.ui_cancel),null);
        if(accounts.size()==1 && extra.selected()==0){
            picker.setMessage(Texts.get(R.string.secondary_require)).show();
            return;
        }
        picker.setSingleChoiceItems(labels.toArray(new String[0]),accounts.indexOf(extra.selected()),(dialog,index)->{
            dialog.dismiss();
            if(host.currentUser!=owner || !host.connectionScope(slot,epoch))return;
            int account=accounts.get(index);
            if(account==0){extra.forget();return;}
            if(!Delivery.direct(host) || !host.client.alertsEnabled()){
                Dialogs.alert(host).setTitle(Texts.get(R.string.secondary_title))
                        .setMessage(Texts.get(R.string.secondary_direct))
                        .setPositiveButton(Texts.get(R.string.ui_notifications_and_calls),(d,w)->{
                            if(host.currentUser==owner && host.connectionScope(slot,epoch))host.toggleAlerts();
                        }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
                return;
            }
            Dialogs.alert(host).setTitle(labels.get(index)).setMessage(Texts.get(R.string.secondary_limits))
                    .setPositiveButton(Texts.get(R.string.ui_enable),(d,w)->{
                        if(host.currentUser!=owner || !host.connectionScope(slot,epoch))return;
                        if(!Delivery.direct(host) || !host.client.alertsEnabled())host.notice(Texts.get(R.string.secondary_direct));
                        else if(!extra.select(account))host.notice(Texts.get(R.string.secondary_require));
                        else host.notice(extra.status());
                    }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
        }).show();
    }

    private void chooseResources(boolean signedIn){
        String[] names=new String[RESOURCE_NAMES.length];
        for(int i=0;i<names.length;i++)names[i]=Texts.get(RESOURCE_NAMES[i]);
        Dialogs.alert(host).setTitle(Texts.get(R.string.resources_title))
                .setSingleChoiceItems(names,ResourcePolicy.mode(host),(choice,index)->{
                    prefs.edit().putString(ResourcePolicy.MODE,ResourcePolicy.MODES[index]).apply();
                    choice.dismiss();
                    dialog.dismiss();
                    show(signedIn);
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void chooseSize(boolean signedIn){
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_message_text))
                .setSingleChoiceItems(sizes,sizeIndex(prefs),(choice,index)->{
                    prefs.edit().putInt("chat.textSize",index).apply();
                    choice.dismiss();
                    dialog.dismiss();
                    show(signedIn);
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void chooseScale(){
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_interface_scale))
                .setSingleChoiceItems(SCALE_LABELS,scaleIndex(prefs),(choice,index)->{
                    choice.dismiss();
                    if(index==scaleIndex(prefs))return;
                    if(host.calls.active()){
                        host.notice(Texts.get(R.string.ui_you_can_change_the_scale_after_the));
                        return;
                    }
                    prefs.edit().putInt("ui.scale",SCALES[index]).apply();
                    dialog.dismiss();
                    host.recreate();
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void section(String title){
        section(rows,title);
    }

    private void section(LinearLayout container,String title){
        TextView heading=ui.text(title,13,ui.accent,true);
        if(android.os.Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        ui.pad(heading,12,8);
        container.addView(heading,FILL,WRAP);
    }

    private void hint(String text){
        TextView summary=ui.text(text,14,ui.muted,false);
        summary.setPadding(ui.dp(12),0,ui.dp(12),ui.dp(8));
        rows.addView(summary,FILL,WRAP);
    }

    private void row(String title,String summary,Runnable action){
        addRow(ui,rows,title,summary,ui.ink,action);
    }

    static LinearLayout addRow(Ui ui,LinearLayout container,String title,String summary,int color,Runnable action){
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
        toggle(title,key,true);
    }

    private void toggle(String title,String key,boolean defaultValue){
        Switch control=new Switch(host);
        control.setText(title);
        control.setSingleLine(false);
        control.setSwitchPadding(ui.dp(8));
        control.setTextSize(16);
        control.setTextColor(ui.ink);
        ui.pad(control,12,8);
        control.setMinimumHeight(ui.dp(52));
        control.setChecked(prefs.getBoolean(key,defaultValue));
        control.setOnCheckedChangeListener((button,checked)->{
            if(key.equals("accessibility.highContrast")){
                if(host.calls.active()){
                    button.setChecked(!checked);
                    host.notice(Texts.get(R.string.ui_you_can_change_contrast_after_the_call));
                    return;
                }
                prefs.edit().putBoolean(key,checked).apply();
                dialog.dismiss();
                host.recreate();
            }else{
                prefs.edit().putBoolean(key,checked).apply();
                if(key.equals(ChatPane.SETTING))host.refreshChatPane();
            }
        });
        rows.addView(control,FILL,WRAP);
    }
}
