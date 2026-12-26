package io.rustics.gram;

import android.Manifest;
import android.app.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import org.json.*;
import java.util.ArrayList;

import static io.rustics.gram.Native.obj;
import static io.rustics.gram.Ui.*;

public class MainActivity extends Activity implements Native.Listener {
    private static long attachmentToken;
    private boolean imeVisible;
    Ui ui;
    final ConnectionDiagnostics diagnostics = new ConnectionDiagnostics(this);
    Native client;
    private AutoDownload downloads;
    private MediaCache cache;
    Calls calls;
    Voice voice;
    Media media;
    Attachments attachments;
    final MessageCards.Picker cardPicker=new MessageCards.Picker();
    final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private LinearLayout page;
    private MusicBar musicBar;
    private String screen = "", status = "", currentName = "";
    private SignIn signIn;
    private TextView error, connection, empty;
    private Button more;
    private EditText search;
    private Button messageSearch;
    private Ui.Rows rows;
    private ListView chatList;
    private Conversation conversation;
    private ForumTopics forum;
    private GlobalSearch globalSearch;
    private long roomTopic;
    private Comments comments;
    private Profile profile;
    private Community community;
    private boolean started, wantStories;
    private boolean openNotificationSettings;
    private long callTarget;
    private AlertDialog downloading;
    private int firstChat, firstOffset, filter;
    private JSONObject lastList;
    private LinearLayout tabs;
    private String folderTabState="";
    Recipients recipients;
    private final String[] categories={"Все","Непрочитанные","Личные","Группы","Каналы"};
    private String lastQuery = "";
    private final Runnable find = () -> {
        if (search != null && screen.equals("list")) {
            lastQuery=search.getText().toString().trim();
            cmd("find","value",lastQuery);
        }
    };

    @Override protected void attachBaseContext(android.content.Context base) {
        String mode=AppSettings.preferences(base).getString("theme","system");
        int scale=AppSettings.interfaceScale(base);
        if("light".equals(mode) || "dark".equals(mode) || scale!=100){
            android.content.res.Configuration config=new android.content.res.Configuration();
            config.fontScale=0;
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
            applyOverrideConfiguration(config);
        }
        super.attachBaseContext(base);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        openNotificationSettings=getIntent().hasCategory("android.intent.category.NOTIFICATION_PREFERENCES");
        ui = new Ui(this);
        client = Native.get(this);
        downloads = new AutoDownload(this);
        cache = new MediaCache(this,downloads);
        attachments = new Attachments(this);
        media = new Media(this,this::notice);
        voice = new Voice(this);
        calls = new Calls(this,new Calls.Sink(){
            public void send(JSONObject request) {cmd("call","request",request);}
            public void error(String text) {notice(text);}
        });
        root=new FrameLayout(this);
        root.setBackgroundColor(ui.surface);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, windowInsets) -> {
                android.graphics.Insets insets=windowInsets.getInsets(WindowInsets.Type.systemBars() |
                        WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(insets.left,insets.top,insets.right,insets.bottom);
                imeVisibility(windowInsets.isVisible(WindowInsets.Type.ime()));
                return WindowInsets.CONSUMED;
            });
            WindowInsetsController c=getWindow().getInsetsController();
            if(c!=null) {
                int light=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(ui.dark ? 0 : light,light);
            }
        }else{
            android.graphics.Rect visible=new android.graphics.Rect();
            root.getViewTreeObserver().addOnGlobalLayoutListener(()->{
                root.getWindowVisibleDisplayFrame(visible);
                imeVisibility(root.getRootView().getHeight()-visible.height()>ui.dp(100));
            });
        }
        if(Build.VERSION.SDK_INT>=33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::back);
        loading();
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        openNotificationSettings=intent.hasCategory("android.intent.category.NOTIFICATION_PREFERENCES");
        if(started && (conversation!=null || screen.equals("list")))showSettingsIfRequested();
    }
    private void showSettingsIfRequested(){
        if(openNotificationSettings){
            openNotificationSettings=false;
            toggleAlerts();
        }
    }
    @Override protected void onStart(){
        super.onStart();
        started=true;
        Portrait.scrolling(false);
        MotionSettings.scrolling(false);
        connect();
        downloads.start();
        calls.background(false);
        calls.resumeIncoming();
        if(calls.active())MusicService.pauseForOtherAudio();
        refreshPlayer();
    }
    void connect(){
        client.attach(this);
        if(Delivery.direct(this))Delivery.start(this);
    }
    @Override protected void onStop(){
        if(signIn!=null)signIn.close();
        cache.close();
        downloads.stop();
        closeCommunity();
        diagnostics.close();
        if(recipients!=null)recipients.dismiss();
        if(globalSearch!=null){globalSearch.close();globalSearch=null;}
        started=false;
        refreshPlayer();
        cardPicker.stopLocation();
        closeComments();
        closeProfile();
        Portrait.scrolling(true);
        MotionSettings.scrolling(true);
        calls.background(true);
        attachments.pause();
        pauseMedia();
        if (conversation!=null) conversation.pause();
        client.detach(this,calls);
        super.onStop();
    }
    @Override protected void onDestroy(){
        cardPicker.reset();
        attachments.reset();
        calls.stop();
        super.onDestroy();
    }
    private void pauseMedia() {
        voice.cancel();
        media.close();
        endDownload();
        wantStories=false;
    }
    @Override public void onBackPressed(){back();}
    void back(){
        if(conversation!=null){
            if(conversation.clearSelection())return;
            pauseMedia();
            conversation.pause();
            hideKeyboard();
            cmd("back");
        } else if(forum!=null){
            cmd("back");
        } else if(screen.equals("list") && search!=null && search.length()>0){
            search.setText("");
            hideKeyboard();
        } else moveTaskToBack(true);
    }

    void cmd(String command, Object... fields) {
        JSONObject data = obj(fields);
        try {data.put("cmd",command);
            if(command.equals("sendCard") || command.equals("sendPoll"))
                data.put("token",++attachmentToken);
            if(command.equals("text") || command.equals("edit") || command.equals("file") || command.equals("photo") || command.equals("album"))
                data.put("markdown",markdown());
            if(roomTopic!=0)data.put("topic",roomTopic);
        } catch(JSONException e){throw new AssertionError(e);}
        client.submit(data);
    }
    void notice(String t) {
        if(!started)return;
        if(error!=null) { error.setVisibility(View.VISIBLE); error.setText(t); }
        else Toast.makeText(this,t,Toast.LENGTH_SHORT).show();
    }
    void hideKeyboard(){
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(),0);
    }
    boolean imeVisible(){return imeVisible;}
    private void imeVisibility(boolean visible){
        if(imeVisible==visible)return;
        imeVisible=visible;
        if(conversation!=null)conversation.imeVisibility(visible);
    }
    private void refreshPlayer(){
        MusicService player=started && ("room".equals(screen) || "list".equals(screen)
                || "forum".equals(screen)) ? MusicService.current() : null;
        if(musicBar!=null && musicBar.player!=player){
            musicBar.close();
            musicBar=null;
        }
        if(player==null)return;
        if(musicBar==null)musicBar=new MusicBar(this,page,player);
        musicBar.update();
    }

    private void reset(String name,boolean secure){
        if(signIn!=null){signIn.close();signIn=null;}
        closeCommunity();
        diagnostics.close();
        if(musicBar!=null){musicBar.close();musicBar=null;}
        cardPicker.reset();
        if(recipients!=null)recipients.dismiss();
        if(globalSearch!=null){globalSearch.close();globalSearch=null;}
        closeComments();
        closeProfile();
        attachments.reset();
        if(voice!=null)voice.cancel();
        lastList=null;
        main.removeCallbacks(find);
        if (conversation!=null) conversation.pause();
        conversation=null;
        forum=null;
        roomTopic=0;
        if (secure) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        error=null;
        connection=null;
        search=null;
        chatList=null;
        rows=null;
        empty=null;
        more=null;
        root.removeAllViews();
        MotionSettings.scrolling(!started);
        screen=name;
        page=ui.col();
        page.setGravity(Gravity.TOP);
        root.addView(page,FILL,FILL);
        refreshPlayer();
    }
    private void loading(){
        reset("loading",true);
        page.setGravity(Gravity.CENTER);
        ImageView mascot=new ImageView(this);
        mascot.setImageResource(R.drawable.mascot);
        mascot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        page.addView(mascot,ui.dp(80),ui.dp(80));
        ui.gap(page,16);
        page.addView(new ProgressBar(this),ui.dp(34),ui.dp(34));
        ui.gap(page,16);
        page.addView(ui.text("Открываем Rusticsgram…",16,ui.muted,false));
    }
    private void failure(String message) {
        LinearLayout form=form("failure","Не удалось подключиться",message);
        form.addView(ui.button("Попробовать снова",true,()->switchTo(client.slot(),false)),FILL,WRAP);
        form.addView(ui.button("Аккаунты",false,this::accounts),FILL,WRAP);
    }

    static String phone(String value){
        String digits=value.trim().replaceAll("[\\s()–-]","");
        if(digits.startsWith("00"))digits="+"+digits.substring(2);
        if(digits.matches("8[0-9]{10}"))digits="+7"+digits.substring(1);
        if(!digits.startsWith("+"))digits="+"+digits;
        return digits.matches("[+][1-9][0-9]{5,14}")?digits:"";
    }

    private LinearLayout form(String key, String title, String subtitle){
        reset(key,true);
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        page.addView(scroll,FILL,FILL);
        LinearLayout outer=ui.col();
        outer.setGravity(Gravity.CENTER);
        scroll.addView(outer,FILL,WRAP);
        LinearLayout form=ui.col();
        int width=Math.min(getResources().getDisplayMetrics().widthPixels,ui.dp(460));
        outer.addView(form,width,WRAP);
        ui.pad(form,26,30);
        ImageView mark=new ImageView(this);
        mark.setImageResource(R.mipmap.ic_launcher);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        form.addView(mark,ui.dp(76),ui.dp(76));
        ui.gap(form,20);
        form.addView(ui.text(title,30,ui.ink,true));
        ui.gap(form,8);
        TextView sub=ui.text(subtitle,16,ui.muted,false);
        sub.setLineSpacing(0,1.14f);
        form.addView(sub);
        ui.gap(form,24);
        return form;
    }
    void fields(LinearLayout form,EditText... inputs){
        for(EditText v:inputs){form.addView(v,FILL,WRAP);ui.gap(form,12);}
        error=ui.text("",14,ui.warning,false);
        error.setVisibility(View.GONE);
        error.setPadding(0,0,0,ui.dp(12));
        form.addView(error);
    }

    boolean showsSignIn(SignIn pane){return started && signIn==pane && !isFinishing();}

    private void auth(JSONObject e){
        String stage=e.optString("stage");
        if(stage.equals("Ready")){
            downloads.refresh();
            if(!screen.equals("list") && conversation==null) inbox();
            showSettingsIfRequested();
            return;
        }
        long revision=e.optLong("revision");
        if(screen.equals(stage) && (signIn==null || (signIn.revision==revision && signIn.current())))return;
        if(stage.equals("WaitOtherDeviceConfirmation") || stage.equals("WaitRegistration")){
            boolean registration=stage.equals("WaitRegistration");
            LinearLayout panel=form(stage,registration?"Новый аккаунт":"Вход по QR-коду",registration?
                    "Введите имя и ознакомьтесь с условиями Telegram.":
                    "На другом устройстве откройте Telegram → Настройки → Устройства → Подключить устройство. Наведите камеру на код. Не показывайте его другим людям.");
            signIn=new SignIn(this,revision);
            signIn.alternate(panel,e);
            loginOptions(panel);
            return;
        }
        String title,sub,hint;
        int type=InputType.TYPE_CLASS_TEXT;
        switch(stage){
            case "WaitPhoneNumber":
                title="Номер телефона"; sub="Rusticsgram — неофициальный клиент Telegram. Введите номер с кодом страны для входа в аккаунт."; hint="+7 900 000 00 00";
                type=InputType.TYPE_CLASS_PHONE; break;
            case "WaitCode":
                title="Код подтверждения"; hint="Код";
                String method=e.optString("method");
                sub=method.endsWith("TelegramMessage")?"Откройте Telegram на другом устройстве и введите полученный код.":
                    method.endsWith("Sms")?"Введите код из SMS.":"Введите код, полученный от Telegram.";
                if(!method.contains("Word") && !method.contains("Phrase"))type=InputType.TYPE_CLASS_NUMBER;
                break;
            case "WaitEmailAddress":
                title="Электронная почта"; sub="Telegram запрашивает адрес для подтверждения входа.";
                hint="Адрес почты"; type|=InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS; break;
            case "WaitEmailCode":
                title="Проверьте почту"; sub="Код отправлен на "+e.optString("email");
                hint="Код из письма"; break;
            case "WaitPassword":
                title="Облачный пароль"; sub=e.optString("hint").isEmpty()?"Введите пароль двухэтапной проверки.":"Подсказка · "+e.optString("hint");
                hint="Пароль"; type|=InputType.TYPE_TEXT_VARIATION_PASSWORD; break;
            case "Closing": case "LoggingOut": loading(); return;
            default:
                LinearLayout unavailable=form(stage,"Нужен другой способ входа",
                        "Telegram запросил дополнительный шаг, который пока недоступен в этой сборке.");
                unavailable.addView(ui.button("Вернуться ко входу",true,()->switchTo(client.slot(),false)),FILL,WRAP);
                return;
        }
        LinearLayout form=form(stage,title,sub);
        SignIn prompt=signIn=new SignIn(this,revision);
        EditText input=ui.field(hint,type,256);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        fields(form,input);
        Runnable submit=()->{
            if(!prompt.current())return;
            String value=input.getText().toString();
            if(value.isEmpty()){notice("Заполните поле");return;}
            error.setVisibility(View.GONE);
            if(stage.equals("WaitPhoneNumber")){
                String number=phone(value);
                if(number.isEmpty()){notice("Проверьте номер и код страны");return;}
                prompt.confirmPhone(number);
            }else cmd("auth","value",value,"revision",revision);
        };
        input.setOnEditorActionListener((v,action,key)->{
            if(action==EditorInfo.IME_ACTION_DONE){submit.run();return true;} return false;
        });
        form.addView(ui.button(stage.equals("WaitPhoneNumber")?"Получить код":"Далее",true,submit),FILL,WRAP);
        if(stage.equals("WaitPhoneNumber"))form.addView(ui.button("Войти по QR-коду",false,prompt::requestQr),FILL,WRAP);
        if(stage.equals("WaitCode"))form.addView(ui.button("Запросить код ещё раз",false,()->{
            if(prompt.current())cmd("resend","revision",revision);
        }),FILL,WRAP);
        if(!stage.equals("WaitPhoneNumber"))form.addView(ui.button("Другой номер",false,
                ()->{if(prompt.current())switchTo(client.slot(),false);}),FILL,WRAP);
        loginOptions(form);
    }
    private void loginOptions(LinearLayout form){
        form.addView(ui.button("Настроить MTProto-прокси",false,this::proxy),FILL,WRAP);
        form.addView(ui.button("Диагностика подключения",false,diagnostics::show),FILL,WRAP);
        form.addView(ui.button("Выбрать аккаунт",false,this::accounts),FILL,WRAP);
    }

    void showCache(){
        if(started && screen.equals("list"))cache.show();
    }

    private void switchTo(int selected,boolean logout){
        cache.close();
        downloads.account(0);
        if(logout)AutoDownload.clear(this,client.slot());
        calls.stop();
        pauseMedia();
        hideKeyboard();
        status=currentName=lastQuery="";
        firstChat=firstOffset=filter=0;
        loading();
        client.change(selected,logout);
    }
    private void accounts(){
        int menuSlot=client.slot(),menuEpoch=client.epoch();
        ArrayList<String> entries=new ArrayList<>();
        for(int i=1;i<=3;i++)entries.add((i==client.slot()?"✓  ":"     ")+"Аккаунт "+i+
                (i==client.slot()&&!currentName.isEmpty()?" · "+currentName:""));
        entries.add("Настройки");
        if(screen.equals("list")){
            entries.add("Мой профиль");
            entries.add("Папки");
            entries.add("Фильтр чатов");
            entries.add("Новая группа или канал");
            entries.add("Выйти из аккаунта");
        }
        new AlertDialog.Builder(this).setTitle("Rusticsgram").setItems(entries.toArray(new String[0]),(d,i)->{
            if(i<3) {
                if(i+1!=client.slot()) switchTo(i+1,false);
            } else if(i==3)new AppSettings(this).show(screen.equals("list"));
            else if(i==4)profile(obj("id",0,"title",currentName.isEmpty()?"Мой профиль":currentName));
            else if(i==5)manageFolders();
            else if(i==6)chooseChatFilter();
            else if(i==7){
                if(screen.equals("list") && connectionScope(menuSlot,menuEpoch)){
                    closeCommunity();
                    community=new Community(this,0);
                }
            }
            else new AlertDialog.Builder(this).setTitle("Выйти из аккаунта?")
                .setMessage("Секретные чаты этого аккаунта на устройстве будут потеряны.")
                .setNegativeButton("Отмена",null).setPositiveButton("Выйти",(dd,w)->switchTo(client.slot(),true)).show();
        }).show();
    }
    boolean markdown(){return client.prefs.getBoolean("markdown",true);}
    void comments(long chat,long post){
        if(!started || conversation==null || conversation.id!=chat)return;
        closeComments();
        comments=new Comments(this,chat,post);
    }

    private void closeComments(){
        if(comments!=null){
            comments.close();
            comments=null;
        }
    }

    void profile(JSONObject chat){
        if(!started)return;
        closeProfile();
        profile=new Profile(this,chat);
    }

    private void closeProfile(){
        if(profile!=null){
            profile.close();
            profile=null;
        }
    }

    void manageCommunity(Profile source,long chat){
        if(!started || profile!=source || chat==0 ||
                ((conversation==null || conversation.id!=chat) && (forum==null || forum.chat!=chat)))return;
        closeProfile();
        closeCommunity();
        community=new Community(this,chat);
    }

    private void closeCommunity(){
        if(community!=null){
            community.close();
            community=null;
        }
    }
    private String pendingProvider;
    void toggleAlerts(){
        ArrayList<String> providers=Push.providers(this);
        String mode=Delivery.direct(this)?"Прямое подключение":client.alertsEnabled()?"Пока приложение запущено":"Выключены";
        String state=client.prefs.getString("push.status",mode);
        if(Delivery.direct(this) && !mode.equals(state))state+=" · работает прямая доставка";
        String[] options={"Прямое подключение","UnifiedPush · другие поставщики","Настройки Android","Выключить","microG / Google Play"};
        if(Push.legacy(this))state+=" · старый способ через gCompat-UP";
        new AlertDialog.Builder(this).setTitle("Уведомления · "+state).setItems(options,(dialog,i)->{
            if(i==4){
                if(!Push.hasGoogleServices(this)){
                    new AlertDialog.Builder(this).setTitle("Облачная доставка недоступна")
                        .setMessage("На устройстве нужны включённые Google Play services или microG с облачной доставкой сообщений. Можно выбрать прямое подключение.")
                        .setNegativeButton("Закрыть",null).show();
                    return;
                }
                new AlertDialog.Builder(this).setTitle("microG / Google Play")
                    .setMessage("Rusticsgram подключится к облачной доставке через системные сервисы. Зашифрованный тестовый сигнал пройдёт через шлюз UnifiedPush и Google. Им видны адрес и время доставки. Во время перехода со старого режима временно работает прямое подключение. После проверки сигнала и регистрации в Telegram прямая служба отключится.")
                    .setPositiveButton("Проверить",(d,w)->allowDelivery(Push.EMBEDDED))
                    .setNegativeButton("Отмена",null).show();
                return;
            }
            if(i==3){client.delivery(null);notice("Фоновая доставка выключена");return;}
            if(i==2){startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:"+getPackageName())));return;}
            if(i==0){
                new AlertDialog.Builder(this).setTitle("Прямое подключение")
                    .setMessage("Для активного аккаунта будет работать фоновая служба Telegram с постоянным уведомлением. Она поддерживает соединение даже после закрытия окна и расходует заряд.")
                    .setPositiveButton("Включить",(d,w)->allowDelivery("")).setNegativeButton("Отмена",null).show();
            }else if(providers.isEmpty()){
                new AlertDialog.Builder(this).setTitle("Нет поставщика UnifiedPush")
                    .setMessage("Установите и настройте поставщика с поддержкой Simple Push или выберите прямое подключение.")
                    .setPositiveButton("Список поставщиков",(d,w)->openUrl("https://unifiedpush.org/users/distributors/"))
                    .setNegativeButton("Закрыть",null).show();
            }else new AlertDialog.Builder(this).setTitle("Выберите поставщика UnifiedPush")
                .setItems(providers.toArray(new String[0]),(d,n)->allowDelivery(providers.get(n))).show();
        }).show();
    }
    private void allowDelivery(String provider){
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            pendingProvider=provider;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},96);
        }else client.delivery(provider);
    }
    boolean connectionScope(int slot,int epoch){
        return started && !isFinishing() && client!=null && client.currentConnection(slot,epoch);
    }
    void proxy(){diagnostics.editProxy();}
    private void inbox(){
        reset("list",false);
        LinearLayout bar=ui.row();
        ui.pad(bar,6,6);
        bar.addView(ui.icon(R.drawable.ic_menu,"Аккаунты и настройки",this::accounts));
        LinearLayout brand=ui.col();
        brand.addView(ui.text("Чаты",25,ui.ink,true));
        connection=ui.text("",12,ui.muted,false);
        brand.addView(connection);
        updateStatus();
        ui.flex(bar,brand);
        bar.addView(ui.icon(R.drawable.ic_bell,"Уведомления и звонки",this::toggleAlerts));
        bar.addView(ui.icon(R.drawable.ic_story,"Истории",()->
                new AlertDialog.Builder(this).setTitle("Истории")
                    .setItems(new String[]{"Посмотреть истории","Добавить фото"},(d,i)->{
                        if(i==0){wantStories=true;cmd("stories");}else attachments.checkStory();
                    }).show()));
        bar.addView(ui.icon(R.drawable.ic_search,"Найти чат",()->{
            if(search.getVisibility()==View.VISIBLE) {
                search.setText(""); search.setVisibility(View.GONE);hideKeyboard();
                messageSearch.setVisibility(View.GONE);
            }else{
                search.setVisibility(View.VISIBLE);search.requestFocus();
                messageSearch.setVisibility(View.VISIBLE);
                getSystemService(InputMethodManager.class).showSoftInput(search,InputMethodManager.SHOW_IMPLICIT);
            }
        }));
        page.addView(bar,FILL,WRAP);
        search=ui.field("Чаты или @имя в Telegram",InputType.TYPE_CLASS_TEXT,128);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v,action,key)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            main.removeCallbacks(find);
            lastQuery=v.getText().toString().trim();
            cmd(lastQuery.startsWith("@")?"public":"find","value",lastQuery);
            hideKeyboard();
            return true;
        });
        search.setText(lastQuery);
        search.setVisibility(lastQuery.isEmpty()?View.GONE:View.VISIBLE);
        search.addTextChangedListener(new Watch(){
            @Override public void afterTextChanged(Editable s) {main.removeCallbacks(find);main.postDelayed(find,250);}
        });
        messageSearch=new Button(this);
        messageSearch.setText("В сообщениях");
        messageSearch.setVisibility(lastQuery.isEmpty()?View.GONE:View.VISIBLE);
        messageSearch.setOnClickListener(v->{
            hideKeyboard();
            if(globalSearch!=null)globalSearch.close();
            globalSearch=new GlobalSearch(this);
            globalSearch.show(search.getText().toString().trim());
        });
        LinearLayout searchRow=ui.col();
        searchRow.addView(search,new LinearLayout.LayoutParams(FILL,WRAP));
        searchRow.addView(messageSearch,new LinearLayout.LayoutParams(WRAP,WRAP));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FILL,WRAP);
        lp.setMargins(ui.dp(14),0,ui.dp(14),ui.dp(8));
        page.addView(searchRow,lp);
        HorizontalScrollView strip=new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        tabs=ui.row();
        folderTabState="";
        ui.pad(tabs,7,0);
        strip.addView(tabs,WRAP,WRAP);
        folderTabs(lastList);
        page.addView(strip,FILL,WRAP);
        View rule=new View(this);rule.setBackgroundColor(ui.divider);
        page.addView(rule,FILL,1);
        empty=ui.text("Загружаем чаты…",16,ui.muted,false);
        empty.setGravity(Gravity.CENTER);
        ui.pad(empty,16,30);
        page.addView(empty,FILL,WRAP);
        chatList=ui.list();
        chatList.setOnTouchListener(new View.OnTouchListener(){
            float x,y;
            boolean horizontal,vertical;
            @Override public boolean onTouch(View view,android.view.MotionEvent event){
                switch(event.getActionMasked()){
                    case android.view.MotionEvent.ACTION_DOWN:
                        x=event.getX();y=event.getY();horizontal=vertical=false;return false;
                    case android.view.MotionEvent.ACTION_MOVE:
                        float dx=event.getX()-x,dy=event.getY()-y;
                        int slop=android.view.ViewConfiguration.get(MainActivity.this).getScaledTouchSlop();
                        if(!horizontal && !vertical && Math.max(Math.abs(dx),Math.abs(dy))>slop){
                            if(Math.abs(dx)>Math.abs(dy)*1.5f){
                                horizontal=true;
                                android.view.MotionEvent cancel=android.view.MotionEvent.obtain(event);
                                cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                                chatList.onTouchEvent(cancel);cancel.recycle();
                            }else vertical=true;
                        }
                        return horizontal;
                    case android.view.MotionEvent.ACTION_UP:
                        if(horizontal){
                            float distance=event.getX()-x;
                            if(Math.abs(distance)>ui.dp(72))swipeFolder(distance<0?1:-1);
                            horizontal=false;return true;
                        }
                        return false;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        boolean consumed=horizontal;horizontal=false;return consumed;
                    default:return horizontal;
                }
            }
        });
        rows=ui.new Rows(false);
        more=ui.button("Загрузить ещё",false,()->cmd("more"));
        more.setVisibility(View.GONE);
        chatList.addFooterView(more,null,false);
        chatList.setAdapter(rows);
        chatList.setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScroll(AbsListView view,int first,int count,int total){}
            @Override public void onScrollStateChanged(AbsListView view,int state){
                if(view==chatList)Portrait.scrolling(!started || state!=SCROLL_STATE_IDLE);
            }
        });
        chatList.setOnItemClickListener((l,v,i,id)->{
            Portrait.scrolling(false);
            if(i>=rows.getCount())return;
            firstChat=chatList.getFirstVisiblePosition();
            firstOffset=chatList.getChildCount()>0?chatList.getChildAt(0).getTop():0;
            hideKeyboard();
            cmd("open","id",rows.getItemId(i),"openUnread",AppSettings.openUnread(this));
        });
        chatList.setOnItemLongClickListener((l,v,i,id)->{
            if(i<0 || i>=rows.getCount())return false;
            JSONObject chat=rows.getItem(i);
            if(chat==null)return false;
            long chatId=chat.optLong("id");
            int epoch=client.epoch();
            long folder=lastList==null?Long.MIN_VALUE:lastList.optLong("folder",Long.MIN_VALUE);
            Boolean pinState=lastQuery.isEmpty()?ChatPins.state(chat,folder):null;
            boolean restore=ChatPins.position(chat,-1)!=null;
            String archive=restore?"Вернуть из архива":"В архив";
            String[] actions=pinState==null?new String[]{archive}:
                    new String[]{pinState?"Открепить чат":"Закрепить чат",archive};
            new AlertDialog.Builder(this).setItems(actions,(dialog,which)->{
                if(epoch!=client.epoch() || !started || !screen.equals("list"))return;
                JSONObject current=currentListChat(chatId);
                if(current==null)return;
                if(pinState!=null && which==0){
                    if(lastQuery.isEmpty() && ChatPins.canApply(lastList,current,folder,pinState))
                        cmd("pinChat","id",chatId,"folder",folder,"wasPinned",pinState);
                }else if((ChatPins.position(current,-1)!=null)==restore){
                    cmd("archiveChat","id",chatId,"restore",restore);
                }
            }).show();
            return true;
        });
        ui.flex(page,chatList);
    }
    private JSONObject currentListChat(long id){
        if(rows==null || id==0)return null;
        int index=rows.index(id);
        return index<0?null:rows.getItem(index);
    }
    private void folderTab(String title,long id,long selected,JSONObject counts){
        long unread=counts==null?0:counts.optLong(Long.toString(id));
        String label=unread==0?title:title+"  "+(unread>999?"999+":Long.toString(unread));
        TextView tab=ui.text(label,15,id==selected?ui.accent:ui.muted,true);
        if(unread>0)tab.setContentDescription(title+", непрочитанных чатов "+unread);
        ui.pad(tab,13,0);tab.setGravity(Gravity.CENTER);
        tab.setSelected(id==selected);
        tab.setTag(id);
        if(id==selected){
            android.graphics.drawable.GradientDrawable line=ui.rounded(ui.accent,3);
            tab.setBackground(new android.graphics.drawable.InsetDrawable(line,ui.dp(10),ui.dp(43),ui.dp(10),0));
            ui.pad(tab,13,0);
        }
        tab.setOnClickListener(v->{
            if(id==selected)return;
            firstChat=firstOffset=0;
            cmd("folder","id",id);
        });
        if(id>0)tab.setOnLongClickListener(v->{cmd("folderEdit","id",id);return true;});
        tabs.addView(tab,WRAP,ui.dp(46));
        if(id==selected)tab.post(()->tab.requestRectangleOnScreen(
                new android.graphics.Rect(0,0,tab.getWidth(),tab.getHeight()),false));
    }
    private void swipeFolder(int direction){
        if(lastList==null || !lastQuery.isEmpty())return;
        long selected=lastList.optLong("folder");
        for(int i=0;i<tabs.getChildCount();i++){
            View tab=tabs.getChildAt(i);
            if(tab.getTag() instanceof Long && ((Long)tab.getTag())==selected){
                int next=i+direction;
                if(next>=0 && next<tabs.getChildCount())tabs.getChildAt(next).performClick();
                return;
            }
        }
    }
    private void folderTabs(JSONObject e){
        long selected=e==null?0:e.optLong("folder");
        JSONArray folders=e==null?null:e.optJSONArray("folders");
        JSONObject counts=e==null?null:e.optJSONObject("folderCounts");
        int count=folders==null?0:folders.length();
        int main=e==null?0:Math.min(count,Math.max(0,e.optInt("mainPosition")));
        String state=selected+"/"+main+"/"+String.valueOf(folders)+"/"+String.valueOf(counts);
        if(folderTabState.equals(state))return;
        folderTabState=state;
        tabs.removeAllViews();
        for(int i=0;i<=count;i++){
            if(i==main)folderTab("Все",0,selected,counts);
            if(i<count){
                JSONObject folder=folders.optJSONObject(i);
                if(folder==null)continue;
                folderTab(folderName(folder),folder.optLong("id"),selected,counts);
            }
        }
        folderTab("Архив",-1,selected,counts);
    }
    private static String folderName(JSONObject folder){
        JSONObject name=folder.optJSONObject("name");
        JSONObject formatted=name==null?null:name.optJSONObject("text");
        return formatted==null?"Папка":formatted.optString("text","Папка");
    }

    private void manageFolders(){
        JSONArray folders=lastList==null?null:lastList.optJSONArray("folders");
        ArrayList<String> labels=new ArrayList<>();
        ArrayList<Long> ids=new ArrayList<>();
        labels.add("Новая папка");
        if(folders!=null)for(int i=0;i<folders.length();i++){
            JSONObject folder=folders.optJSONObject(i);
            if(folder==null || folder.optLong("id")<=0)continue;
            labels.add(folderName(folder));
            ids.add(folder.optLong("id"));
        }
        new AlertDialog.Builder(this).setTitle("Папки Telegram").setItems(labels.toArray(new String[0]),(dialog,index)->{
            if(index==0)cmd("folderNew");
            else cmd("folderEdit","id",ids.get(index-1));
        }).setNegativeButton("Закрыть",null).show();
    }

    void chooseChatFilter(){
        new AlertDialog.Builder(this).setTitle("Фильтр чатов")
                .setSingleChoiceItems(categories,filter,(dialog,index)->{
                    filter=index;
                    firstChat=firstOffset=0;
                    if(lastList!=null)list(lastList);
                    chatList.setSelection(0);
                    dialog.dismiss();
                }).setNegativeButton("Отмена",null).show();
    }
    static boolean matches(JSONObject item,int category){
        switch(category){
            case 1:return item.optInt("unread")>0;
            case 2:return item.optLong("user")>0;
            case 3:return item.optLong("user")==0 && !item.optBoolean("channel");
            case 4:return item.optBoolean("channel");
            default:return true;
        }
    }
    private void updateStatus(){
        if(connection==null)return;
        connection.setText(status);
        connection.setVisibility(status.isEmpty()?View.GONE:View.VISIBLE);
    }
    private void list(JSONObject e){
        boolean restore=!screen.equals("list");
        if(restore)inbox();
        if(!e.optString("query").equals(lastQuery)) {
            if(restore)cmd("find","value",lastQuery);
            return;
        }
        lastList=e;
        folderTabs(e);
        JSONArray items=e.optJSONArray("items");
        rows.setChatListContext(e.optLong("folder",Long.MIN_VALUE),e.optString("query"));
        if(filter==0)rows.set(items);
        else {
            JSONArray shown=new JSONArray();
            for(int i=0;i<items.length();i++)if(matches(items.optJSONObject(i),filter))shown.put(items.optJSONObject(i));
            rows.set(shown);
        }
        empty.setVisibility(rows.getCount()==0?View.VISIBLE:View.GONE);
        empty.setText(e.optBoolean("loading")?"Загружаем чаты…":
                !lastQuery.isEmpty()?"Нет совпадений":
                filter==1?"Среди загруженных чатов нет непрочитанных":
                filter!=0?"Среди загруженных чатов нет подходящих":
                e.optBoolean("more")?"Загрузите следующую страницу":"Чатов пока нет");
        more.setVisibility(e.optBoolean("more")?View.VISIBLE:View.GONE);
        if(restore && rows.getCount()>0)chatList.setSelectionFromTop(Math.min(firstChat,rows.getCount()-1),firstOffset);
    }
    abstract static class Watch implements TextWatcher {
        public void beforeTextChanged(CharSequence s,int start,int count,int after){}
        public void onTextChanged(CharSequence s,int start,int before,int count){}
    }

    void microphone(long user){
        if(calls.active()){notice("Сначала завершите звонок");return;}
        callTarget=user;
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) beginAudio();
        else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},93);
    }
    private void beginAudio(){
        if(!started || conversation==null || calls.active())return;
        MusicService.pauseForOtherAudio();
        if(callTarget!=0)calls.dial(callTarget);
        else if(conversation.canUpload("voice"))voice.start(conversation);
    }
    @Override public void onRequestPermissionsResult(int code,String[] perms,int[] results){
        super.onRequestPermissionsResult(code,perms,results);
        boolean granted=results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED;
        if(cardPicker.permission(code,granted))return;
        if(code==94)calls.permission(granted);
        else if(code==96){
            if(granted && pendingProvider!=null)client.delivery(pendingProvider);
            else if(!granted)notice("Уведомления отключены в Android");
            pendingProvider=null;
        }
        else if(code==95)notice(granted?"Уведомление о звонке включено":"Уведомления отключены в Android");
        else if(code==93 && granted)beginAudio();
        else if(code==93)notice("Нет доступа к микрофону");
    }
    @Override public boolean audioBusy(){return calls.active() || voice.recording() || media.hasAudio();}
    boolean canAttach(Conversation room){
        return showsConversation(room) && (room==null ? screen.equals("list") : room.canAttach());
    }
    boolean showsConversation(Conversation room){
        return started && !isFinishing() && !isDestroyed() && conversation==room;
    }

    boolean showsForum(ForumTopics pane){
        return started && forum==pane && !isFinishing();
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(cardPicker.result(requestCode,resultCode,data))return;
        if(attachments.albumResult(requestCode,resultCode,data))return;
        attachments.result(requestCode,resultCode==RESULT_OK && data!=null ? data.getData() : null);
    }
    boolean openUrl(String link){
        Uri uri=Uri.parse(link);
        if(!"https".equalsIgnoreCase(uri.getScheme()) && !"tg".equalsIgnoreCase(uri.getScheme())){notice("Ссылка не поддерживается");return false;}
        try {startActivity(new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE));return true;}
        catch(android.content.ActivityNotFoundException | SecurityException e){notice("Не найдено приложение для ссылки");return false;}
    }
    private void stories(JSONArray items){
        if(!wantStories)return;
        wantStories=false;
        if(items.length()==0){notice("Пока нет загруженных историй. Попробуйте позже");return;}
        String[] labels=new String[items.length()];
        for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);
            labels[i]=(row.optBoolean("unread")?"•  ":"")+row.optString("title")+"  ·  "+
                android.text.format.DateUtils.getRelativeTimeSpanString(row.optLong("date")*1000,System.currentTimeMillis(),60000);
        }
        new AlertDialog.Builder(this).setTitle("Истории").setItems(labels,(d,i)->{
            JSONObject row=items.optJSONObject(i);
            cmd("story","id",row.optLong("id"),"story",row.optLong("story"));
        }).show();
    }
    private void endDownload(){
        if(downloading!=null){downloading.dismiss();downloading=null;}
    }
    private void viewMedia(JSONObject e){
        endDownload();
        JSONObject src=e.optJSONObject("source");
        if(e.optString("kind").equals("document")){
            if(conversation!=null && conversation.id==src.optLong("chat"))
                attachments.save(e,conversation);
            return;
        }
        long chat=src.optLong("chat"), story=src.optLong("story");
        boolean[] viewed={false};
        media.show(e.optString("kind"),e.optString("path"),src.optString("caption"),
                src.optString("title"),src.optString("performer"),()->{
            viewed[0]=true;
            cmd("shown","chat",chat,"message",src.optLong("message"),"story",story);
        });
        if(story>0)media.onClosed=()->{if(viewed[0])cmd("hidden","chat",chat,"story",story);};
    }
    @Override public boolean retryUpload(JSONObject event, java.io.File file){
        String kind=event.optString("kind");
        if(conversation==null || conversation.id!=event.optLong("chat")
                || !conversation.sameAttachmentContext(event.optLong("generation"),event.optLong("reply"))
                || !conversation.attachmentOptionsAllowed() || !conversation.canUpload(kind))return false;
        notice("Не удалось запланировать отправку вложения");
        if("voice".equals(kind))return voice.retry(file,event.optInt("duration"),conversation);
        return attachments.retry(conversation,event,file);
    }
    @Override public void onEvent(JSONObject e){
        if(!started || isFinishing())return;
        if("failure".equals(e.optString("event")) || "initFailed".equals(e.optString("event")) ||
                ("auth".equals(e.optString("event")) &&
                !"Ready".equals(e.optString("stage")))){
            cache.close();
            downloads.account(0);
            if(calls.active())calls.stop();
            voice.cancel();
        }
        switch(e.optString("event")){
            case "failure": failure(e.optString("text"));break;
            case "initFailed": failure("Не удалось открыть сессию Telegram.");break;
            case "auth": auth(e);break;
            case "connection":
                switch(e.optString("state")){
                    case "connectionStateReady":status="";Portrait.connected();break;
                    case "connectionStateWaitingForNetwork":status="Нет сети";break;
                    case "connectionStateUpdating":status="Обновление…";break;
                    case "connectionStateConnectingToProxy":status="Подключение к прокси…";break;
                    default:status="Подключение…";
                }
                updateStatus();break;
            case "error": endDownload();notice(e.optString("text"));break;
            case "notice":notice(e.optString("text"));break;
            case "me":
                currentName=e.optString("name");
                downloads.account(e.optLong("id"));
                cache.refreshProfiles();
                break;
            case "cache":case "cacheError":cache.render(e);break;
            case "proxy":Toast.makeText(this,e.optBoolean("active")?"Прокси включён":"Прокси отключён",Toast.LENGTH_SHORT).show();break;
            case "proxyError":notice(ConnectionDiagnostics.reason(e.optString("reason")));break;
            case "connectionDiagnostics":diagnostics.event(e);break;
            case "savedProxies":diagnostics.saved.event(e);break;
            case "chats":list(e);break;
            case "globalSearch":if(globalSearch!=null)globalSearch.render(e);break;
            case "forum":
                long forumChat=e.optLong("chat");
                if(forum==null || forum.chat!=forumChat){
                    if(conversation!=null)pauseMedia();
                    reset("forum",false);
                    forum=new ForumTopics(this,page,forumChat);
                }
                forum.render(e);break;
            case "forumManage":
                if(forum!=null)forum.result(e);break;
            case "history":
                JSONObject chat=e.optJSONObject("chat");
                long topic=e.optLong("topic");
                if(conversation==null || conversation.id!=chat.optLong("id") || roomTopic!=topic){
                    reset("room",chat.optInt("secret")!=0);
                    roomTopic=topic;
                    conversation=new Conversation(this,page,chat);
                }
                conversation.render(e);break;
            case "chatSearch":case "sharedMedia":case "selectionResult":case "selectionDeleteChoices":
            case "sent":case "typing":case "stickers":case "copied":case "forwardChoices":case "forwardResult":
            case "reactionChoices":case "reactionPeople":case "deleteChoices":case "stickerSets":case "stickerCatalog":
            case "emojiSets":case "emojiSet":case "scheduledList":case "scheduledCancelResult":case "scheduledMoveResult":
            case "scheduledUploadResult":
                if(conversation!=null && conversation.id==e.optLong("chat"))conversation.event(e);
                break;
            case "inlineAnswer":
                if(e.optLong("token")!=0){
                    if(comments!=null)comments.event(e);
                }else if(conversation!=null && conversation.id==e.optLong("chat"))conversation.event(e);
                break;
            case "profile":
                if(profile!=null)profile.update(e);
                break;
            case "community":
                if(community!=null)community.event(e);
                break;
            case "commentThread":case "commentError":case "commentSent":case "commentPageError":
                if(comments!=null)comments.event(e);
                break;
            case "recipients":Recipients.event(this,e);break;
            case "folderEditor":
                if(screen.equals("list"))FolderEditor.show(this,e);
                break;
            case "call":
                calls.update(e.optJSONObject("value"));
                if(calls.active())MusicService.pauseForOtherAudio();
                break;
            case "pickStory":attachments.storyAllowed(e);break;
            case "export":attachments.exportFile(e.optLong("ticket"));break;
            case "storyPosted":notice("История опубликована");break;
            case "stories":stories(e.optJSONArray("items"));break;
            case "player":refreshPlayer();break;
            case "musicQueue":
                endDownload();
                if(conversation!=null && conversation.canPlayQueue(e) && !calls.active()){
                    media.close();
                    MusicService.start(this,e);
                }else{
                    MusicService.stopAll();
                    cmd("musicStop","session",e.optLong("session"));
                }
                break;
            case "loading":
                endDownload();
                downloading=new AlertDialog.Builder(this).setMessage("Загрузка медиа…")
                    .setNegativeButton("Отмена",(d,i)->cmd("cancel")).setOnCancelListener(d->cmd("cancel")).show();break;
            case "mediaCancelled":endDownload();break;
            case "media":viewMedia(e);break;
        }
    }
}
