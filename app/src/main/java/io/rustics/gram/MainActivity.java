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
    final Dialogs dialogs=new Dialogs(this);
    DeviceLock deviceLock;
    private ActionMode selectionMode;
    private Intent afterUnlock;
    private Intent secondaryTap;
    private int afterUnlockSlot;
    private final ArrayList<Runnable> protectedResults=new ArrayList<>();
    private static long attachmentToken;
    private boolean imeVisible;
    Ui ui;
    final ConnectionDiagnostics diagnostics = new ConnectionDiagnostics(this);
    final SettingsTransfer transfer=new SettingsTransfer(this);
    final CrashReport crashReport=new CrashReport(this);
    final Devices devices=new Devices(this);
    final Wallet wallet=new Wallet(this);
    final Privacy privacy=new Privacy(this);
    final OwnProfile ownProfile=new OwnProfile(this);
    final Saved saved=new Saved(this);
    final MessageLinks messageLinks=new MessageLinks(this);
    final ChatAlerts chatAlerts=new ChatAlerts(this);
    final Transfers transfers=new Transfers(this);
    private String incomingMessage;
    private int incomingSlot,incomingEpoch;
    private long incomingUser;
    Native client;
    AutoDownload downloads;
    final ResourcePolicy resourcePolicy=new ResourcePolicy(this);
    private View storyButton;
    private MediaCache cache;
    Calls calls;
    Voice voice;
    Media media;
    private ViewerSession viewer;
    Attachments attachments;
    final MessageCards.Picker cardPicker=new MessageCards.Picker();
    final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private ChatPane chatPane;
    private final Runnable fitPane=this::refreshChatPane;
    private LinearLayout page;
    private MusicBar musicBar;
    private String screen = "", status = "", currentName = "";
    long currentUser;
    final BotLogin botLogin=new BotLogin(this);
    private boolean loginResumed;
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
    private Conversation microphoneRoom;
    private int microphoneSlot, microphoneEpoch, microphoneRequest=-1;
    private static int nextMediaCode,nextProjection;
    private long callTarget, microphoneGeneration;
    private boolean videoTarget;
    private AlertDialog downloading;
    private int firstChat, firstOffset, filter;
    private JSONObject lastList;
    private LinearLayout tabs;
    private String folderTabState="";
    Recipients recipients;
    IncomingShares incomingShares;
    private String lastQuery = "";
    private final Runnable find = () -> {
        if (search != null && screen.equals("list")) {
            lastQuery=search.getText().toString().trim();
            cmd("find","value",lastQuery);
        }
    };

    @Override protected void attachBaseContext(android.content.Context base) {
        applyOverrideConfiguration(AppSettings.configuration(base));
        super.attachBaseContext(base);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(DeviceLock.enabled(this)?null:state);
        ui = new Ui(this);
        client = Native.get(this);
        downloads = new AutoDownload(this);
        cache = new MediaCache(this,downloads);
        attachments = new Attachments(this);
        media = new Media(this,this::notice);
        voice = new Voice(this);
        calls = client.calls();
        root=new FrameLayout(this);
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(started && conversation!=null)schedulePane();
        });
        root.setBackgroundColor(ui.surface);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, windowInsets) -> {
                android.graphics.Insets insets=windowInsets.getInsets(WindowInsets.Type.systemBars() |
                        WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(insets.left,insets.top,insets.right,insets.bottom);
                imeVisibility(windowInsets.isVisible(WindowInsets.Type.ime()));
                if(started && conversation!=null)schedulePane();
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
        incomingShares=new IncomingShares(this,source->source.prepare(getApplicationContext()));
        deviceLock=new DeviceLock(this,ui,root,this::resumeContent,this::hideContent);
        loading(state==null && !deviceLock.locked() && AppSettings.preferences(this).getBoolean(CourierView.SETTING,false));
        if(state==null)acceptIntent(getIntent());
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        acceptIntent(intent);
    }
    private void acceptIntent(Intent intent){
        if(deviceLock.locked()){
            afterUnlock=intent;
            afterUnlockSlot=client.slot();
            return;
        }
        receiveMessageLink(intent);
        secondaryTap=SecondaryAlerts.ACTION.equals(intent.getAction())?intent:null;
        if(secondaryTap!=null){
            incomingMessage=null;
            messageLinks.close();
            promptSecondary();
        }
        openNotificationSettings=intent.hasCategory("android.intent.category.NOTIFICATION_PREFERENCES");
        incomingShares.receive(intent);
        if(started && (conversation!=null || screen.equals("list")))showSettingsIfRequested();
    }
    private void promptSecondary(){
        if(!started || currentUser<=0 || secondaryTap==null)return;
        Intent tap=secondaryTap;
        secondaryTap=null;
        if(!client.secondary.matches(tap))return;
        int primary=client.slot(),epoch=client.epoch(),target=client.secondary.selected();
        long owner=currentUser;
        main.post(()->{
            if(!connectionScope(primary,epoch) || currentUser!=owner || !client.secondary.matches(tap))return;
            Dialogs.alert(this).setTitle(Texts.get(R.string.secondary_open))
                    .setMessage(Texts.get(R.string.ui_account)+target+"\n\n"+Texts.get(R.string.secondary_switch_hint))
                    .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                    .setPositiveButton(Texts.get(R.string.secondary_use),(d,w)->{
                        if(!connectionScope(primary,epoch) || currentUser!=owner || !client.secondary.matches(tap))return;
                        if(calls.active() || voice.recording()){notice(Texts.get(R.string.secondary_busy));return;}
                        switchTo(target,false);
                    }).show();
        });
    }
    private void showSettingsIfRequested(){
        if(openNotificationSettings){
            openNotificationSettings=false;
            toggleAlerts();
        }
    }
    private void receiveMessageLink(Intent intent){
        if(Intent.ACTION_SEND.equals(intent.getAction())){
            messageLinks.close();
            incomingMessage=null;
            return;
        }
        if(!Intent.ACTION_VIEW.equals(intent.getAction()))return;
        messageLinks.close();
        incomingMessage=null;
        String link=intent.getDataString();
        if(link==null || !MessageLinks.supported(link)){
            if(MessageLinks.external(link)){messageLinks.offerExternal(link);return;}
            notice(Texts.get(R.string.ui_link_not_supported));
            return;
        }
        incomingMessage=link;
        incomingSlot=client.slot();
        incomingEpoch=started?client.epoch():-1;
        incomingUser=currentUser;
        resolveIncomingMessage();
    }
    private void resolveIncomingMessage(){
        if(!started || incomingMessage==null)return;
        if(incomingEpoch<0)incomingEpoch=client.epoch();
        if(currentUser<=0)return;
        if(incomingUser==0)incomingUser=currentUser;
        String link=incomingMessage;
        // attach() can synchronously replay the profile before restoring the visible chat.
        main.post(()->{
            if(incomingMessage!=link)return;
            if(conversation==null && forum==null && !screen.equals("list"))return;
            incomingMessage=null;
            if(incomingUser==currentUser && connectionScope(incomingSlot,incomingEpoch))messageLinks.open(link);
        });
    }
    @Override protected void onStart(){
        super.onStart();
        if(!deviceLock.locked())startContent();
    }
    private void startContent(){
        if(started || isFinishing() || isDestroyed())return;
        if(afterUnlock!=null){
            Intent incoming=afterUnlock;
            afterUnlock=null;
            if(client.slot()==afterUnlockSlot)acceptIntent(incoming);
        }
        resourcePolicy.start();
        started=true;
        calls.attach(this);
        Portrait.scrolling(false);
        MotionSettings.scrolling(false);
        connect();
        refreshChatPane();
        resolveIncomingMessage();
        ownProfile.resume();
        promptSecondary();
        downloads.start();
        incomingShares.resume();
        calls.resumeIncoming();
        if(calls.active())MusicService.pauseForOtherAudio();
        refreshPlayer();
    }
    void connect(){
        client.attach(this);
        if(Delivery.direct(this))Delivery.start(this);
    }
    @Override protected void onResume(){
        super.onResume();
        loginResumed=true;
        deviceLock.resume();
    }
    private void resumeContent(){
        startContent();
        if(!started)return;
        calls.foreground(this,true);
        attachments.textResumed(true);
        if(!protectedResults.isEmpty()){
            ArrayList<Runnable> results=new ArrayList<>(protectedResults);
            protectedResults.clear();
            for(Runnable action:results)if(started && !deviceLock.locked())action.run();
        }
    }
    private void hideContent(){
        if(selectionMode!=null)selectionMode.finish();
        if(started){
            hideKeyboard();
            stopContent();
        }
        dialogs.dismissAll();
    }
    @Override public void onActionModeStarted(ActionMode mode){
        super.onActionModeStarted(mode);
        selectionMode=mode;
        if(deviceLock!=null && deviceLock.locked())mode.finish();
    }
    @Override public void onActionModeFinished(ActionMode mode){
        if(selectionMode==mode)selectionMode=null;
        super.onActionModeFinished(mode);
    }
    void lockSettingChanged(boolean enabled){
        if(enabled){
            dialogs.protectAll();
            VideoPicture.stopAll();
            Calls.clearIncoming(this);
        }
        client.enableAlerts(client.alertsEnabled());
        MusicService.refreshLanguage();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(DeviceLock.enabled(this)?new Bundle():state);
    }
    @Override protected void onRestoreInstanceState(Bundle state){
        if(!DeviceLock.enabled(this))super.onRestoreInstanceState(state);
    }
    @Override protected void onPause(){
        wallet.close();
        calls.foreground(this,false);
        loginResumed=false;
        botLogin.close();
        if(conversation!=null)conversation.closeInline();
        attachments.textResumed(false);
        if(viewer!=null)viewer.cancelCheck();
        if(conversation!=null){
            conversation.closePaidReaction();
            conversation.closeSecret();
            conversation.saveDraft();
        }
        deviceLock.pause();
        super.onPause();
    }
    @Override public void onTrimMemory(int level){
        resourcePolicy.trim(level);
        if(conversation!=null)conversation.saveDraft();
        super.onTrimMemory(level);
    }
    @Override public void onLowMemory(){
        resourcePolicy.trim(TRIM_MEMORY_RUNNING_CRITICAL);
        if(conversation!=null)conversation.saveDraft();
        super.onLowMemory();
    }
    @Override protected void onStop(){
        stopContent();
        super.onStop();
    }
    private void stopContent(){
        if(!started)return;
        secondaryTap=null;
        resourcePolicy.stop();
        incomingMessage=null;
        // Android pauses us for the permission dialog. A locked result is confirmed again on return.
        if(!deviceLock.locked())microphoneRoom=null;
        if(signIn!=null)signIn.close();
        ownProfile.pause();
        transfers.close();
        chatAlerts.close();
        saved.close();
        messageLinks.close();
        devices.close();
        privacy.close();
        cache.close();
        downloads.stop();
        incomingShares.stop();
        closeChatPane();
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
        calls.detach(this);
        attachments.pause();
        pauseMedia();
        if (conversation!=null) conversation.pause();
        client.detach(this);
    }
    @Override protected void onDestroy(){
        deviceLock.destroy();
        afterUnlock=null;
        protectedResults.clear();
        closeAccountSettings();
        cardPicker.reset();
        attachments.reset();
        calls.detach(this);
        super.onDestroy();
    }
    private void closeAccountSettings(){
        transfers.close();
        chatAlerts.close();
        saved.close();
        messageLinks.close();
        devices.close();
        privacy.close();
        ownProfile.close();
    }

    private void pauseMedia() {
        voice.cancel();
        media.close();
        endDownload();
        wantStories=false;
    }
    // Legacy dispatch only. API 33+ registers the same back() with OnBackInvokedDispatcher in onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){back();}
    void back(){
        if(deviceLock.locked()){moveTaskToBack(true);return;}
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
            if(!data.has("markdown") && (command.equals("text") || command.equals("edit") || command.equals("file") || command.equals("photo") || command.equals("video") || command.equals("album")))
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
        if(started && conversation!=null)schedulePane();
    }
    private void schedulePane(){
        main.removeCallbacks(fitPane);
        main.post(fitPane);
    }
    private void closeChatPane(){
        main.removeCallbacks(fitPane);
        if(chatPane!=null){chatPane.close();chatPane=null;}
    }
    void refreshChatPane(){
        if(!started || conversation==null || !conversation.canShowChatPane()
                || !ChatPane.fits(this,root,chatPane!=null)){
            closeChatPane();
            return;
        }
        if(chatPane!=null && chatPane.current())return;
        closeChatPane();
        chatPane=new ChatPane(this,root,page,conversation);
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
        wallet.close();
        botLogin.close();
        closeChatPane();
        microphoneRoom=null;
        if(viewer!=null)media.close();
        if(signIn!=null){signIn.close();signIn=null;}
        closeAccountSettings();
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
        deviceLock.protect(secure);
        error=null;
        connection=null;
        search=null;
        chatList=null;
        storyButton=null;
        wantStories=false;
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
    private void loading(){loading(false);}

    private void loading(boolean courier){
        reset("loading",true);
        page.setGravity(Gravity.CENTER);
        if(courier)page.addView(new CourierView(this),WRAP,WRAP);
        else{
            ImageView mascot=new ImageView(this);
            mascot.setImageResource(R.drawable.mascot);
            mascot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            page.addView(mascot,ui.dp(80),ui.dp(80));
        }
        ui.gap(page,16);
        page.addView(new ProgressBar(this),ui.dp(34),ui.dp(34));
        ui.gap(page,16);
        TextView caption=ui.text(Texts.get(R.string.ui_opening_rusticsgram),16,ui.muted,false);
        caption.setGravity(Gravity.CENTER);
        ui.pad(caption,16,0);
        page.addView(caption,FILL,WRAP);
    }
    private void failure(String message) {
        LinearLayout form=form("failure",Texts.get(R.string.ui_couldnt_connect),message);
        form.addView(ui.button(Texts.get(R.string.ui_try_again),true,()->switchTo(client.slot(),false)),FILL,WRAP);
        form.addView(ui.button(Texts.get(R.string.ui_accounts),false,this::accounts),FILL,WRAP);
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
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(View.GONE);
        error.setPadding(0,0,0,ui.dp(12));
        form.addView(error);
    }

    boolean showsSignIn(SignIn pane){return started && signIn==pane && !isFinishing();}

    private void auth(JSONObject e){
        String stage=e.optString("stage");
        if(!stage.equals("Ready") && !stage.equals("WaitTdlibParameters") && !stage.equals("WaitEncryptionKey"))
            incomingMessage=null;
        if(stage.equals("Ready")){
            downloads.refresh();
            if(!screen.equals("list") && conversation==null) inbox();
            resolveIncomingMessage();
            showSettingsIfRequested();
            return;
        }
        long revision=e.optLong("revision");
        if(screen.equals(stage) && (signIn==null || (signIn.revision==revision && signIn.current())))return;
        if(stage.equals("WaitOtherDeviceConfirmation") || stage.equals("WaitRegistration")){
            boolean registration=stage.equals("WaitRegistration");
            LinearLayout panel=form(stage,registration?Texts.get(R.string.ui_new_account):Texts.get(R.string.ui_log_in_by_qr_code),registration?
                    Texts.get(R.string.ui_enter_your_name_and_review_telegrams_terms):
                    Texts.get(R.string.ui_on_another_device_open_telegram_settings_devices));
            signIn=new SignIn(this,revision);
            signIn.alternate(panel,e);
            loginOptions(panel);
            return;
        }
        String title,sub,hint;
        int type=InputType.TYPE_CLASS_TEXT;
        switch(stage){
            case "WaitPhoneNumber":
                title=Texts.get(R.string.ui_phone_number); sub=Texts.get(R.string.ui_rusticsgram_is_an_unofficial_telegram_client_enter); hint="+7 900 000 00 00";
                type=InputType.TYPE_CLASS_PHONE; break;
            case "WaitCode":
                title=Texts.get(R.string.ui_verification_code); hint=Texts.get(R.string.ui_code);
                String method=e.optString("method");
                sub=method.endsWith("TelegramMessage")?Texts.get(R.string.ui_open_telegram_on_another_device_and_enter):
                    method.endsWith("Sms")?Texts.get(R.string.ui_enter_the_code_from_the_sms):Texts.get(R.string.ui_enter_the_code_from_telegram);
                if(!method.contains("Word") && !method.contains("Phrase"))type=InputType.TYPE_CLASS_NUMBER;
                break;
            case "WaitEmailAddress":
                title=Texts.get(R.string.ui_email); sub=Texts.get(R.string.ui_telegram_is_requesting_an_email_address_to);
                hint=Texts.get(R.string.ui_email_address); type|=InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS; break;
            case "WaitEmailCode":
                title=Texts.get(R.string.ui_check_your_email); sub=Texts.get(R.string.ui_code_sent_to)+e.optString("email");
                hint=Texts.get(R.string.ui_code_from_email); break;
            case "WaitPassword":
                title=Texts.get(R.string.ui_cloud_password); sub=e.optString("hint").isEmpty()?Texts.get(R.string.ui_enter_your_two_step_verification_password):Texts.get(R.string.ui_hint)+e.optString("hint");
                hint=Texts.get(R.string.ui_password); type|=InputType.TYPE_TEXT_VARIATION_PASSWORD; break;
            case "Closing": case "LoggingOut": loading(); return;
            default:
                LinearLayout unavailable=form(stage,Texts.get(R.string.ui_need_another_way_to_log_in),
                        Texts.get(R.string.ui_telegram_requested_an_additional_step_that_isnt));
                unavailable.addView(ui.button(Texts.get(R.string.ui_back_to_login),true,()->switchTo(client.slot(),false)),FILL,WRAP);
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
            if(value.isEmpty()){notice(Texts.get(R.string.ui_fill_in_the_field));return;}
            error.setVisibility(View.GONE);
            if(stage.equals("WaitPhoneNumber")){
                String number=phone(value);
                if(number.isEmpty()){notice(Texts.get(R.string.ui_check_the_phone_number_and_country_code));return;}
                prompt.confirmPhone(number);
            }else cmd("auth","value",value,"revision",revision);
        };
        input.setOnEditorActionListener((v,action,key)->{
            if(action==EditorInfo.IME_ACTION_DONE){submit.run();return true;} return false;
        });
        form.addView(ui.button(stage.equals("WaitPhoneNumber")?Texts.get(R.string.ui_get_code):Texts.get(R.string.ui_next),true,submit),FILL,WRAP);
        if(stage.equals("WaitPhoneNumber"))form.addView(ui.button(Texts.get(R.string.ui_log_in_by_qr_code_2),false,prompt::requestQr),FILL,WRAP);
        if(stage.equals("WaitCode"))form.addView(ui.button(Texts.get(R.string.ui_request_code_again),false,()->{
            if(prompt.current())cmd("resend","revision",revision);
        }),FILL,WRAP);
        if(!stage.equals("WaitPhoneNumber"))form.addView(ui.button(Texts.get(R.string.ui_another_number),false,
                ()->{if(prompt.current())switchTo(client.slot(),false);}),FILL,WRAP);
        loginOptions(form);
    }
    private void loginOptions(LinearLayout form){
        form.addView(ui.button(Texts.get(R.string.ui_configure_mtproto_proxy),false,this::proxy),FILL,WRAP);
        form.addView(ui.button(Texts.get(R.string.ui_connection_diagnostics),false,diagnostics::show),FILL,WRAP);
        form.addView(ui.button(Texts.get(R.string.ui_select_account),false,this::accounts),FILL,WRAP);
    }

    void showCache(){
        if(started && screen.equals("list"))cache.show();
    }

    private void switchTo(int selected,boolean logout){
        incomingMessage=null;
        secondaryTap=null;
        incomingShares.stop();
        cache.close();
        downloads.account(0);
        if(logout)AutoDownload.clear(this,client.slot());
        calls.stop();
        pauseMedia();
        hideKeyboard();
        status=currentName=lastQuery="";
        firstChat=firstOffset=filter=0;
        loading();
        currentUser=0;
        client.change(selected,logout);
    }
    private void accounts(){
        int menuSlot=client.slot(),menuEpoch=client.epoch();
        long menuOwner=currentUser;
        ArrayList<String> entries=new ArrayList<>();
        for(int i=1;i<=3;i++)entries.add((i==client.slot()?"✓  ":"     ")+Texts.get(R.string.ui_account)+i+
                (i==client.slot()&&!currentName.isEmpty()?" · "+currentName:""));
        entries.add(Texts.get(R.string.ui_settings));
        if(screen.equals("list")){
            entries.add(Texts.get(R.string.ui_my_profile));
            entries.add(Texts.get(R.string.ui_folders));
            entries.add(Texts.get(R.string.ui_chat_filter));
            entries.add(Texts.get(R.string.ui_new_group_or_channel));
            entries.add(Texts.get(R.string.saved_title));
            entries.add(Texts.get(R.string.transfers_title));
            entries.add(Texts.get(R.string.ui_log_out));
        }
        Dialogs.alert(this).setTitle("Rusticsgram").setItems(entries.toArray(new String[0]),(d,i)->{
            if(i<3) {
                if(i+1!=client.slot()) switchTo(i+1,false);
            } else if(i==3)new AppSettings(this).show(screen.equals("list"));
            else if(i==4)profile(obj("id",0,"title",currentName.isEmpty()?Texts.get(R.string.ui_my_profile):currentName));
            else if(i==5)manageFolders();
            else if(i==6)chooseChatFilter();
            else if(i==7){
                if(screen.equals("list") && connectionScope(menuSlot,menuEpoch)){
                    closeCommunity();
                    community=new Community(this,0);
                }
            }
            else if(i==8){
                if(screen.equals("list") && menuOwner==currentUser && connectionScope(menuSlot,menuEpoch))saved.show();
            }
            else if(i==9 && screen.equals("list") && menuOwner==currentUser && connectionScope(menuSlot,menuEpoch))
                transfers.show();
            else if(i==10 && screen.equals("list") && menuOwner==currentUser && connectionScope(menuSlot,menuEpoch))
                Dialogs.alert(this).setTitle(Texts.get(R.string.ui_log_out_of_account))
                .setMessage(Texts.get(R.string.ui_secret_chats_for_this_account_on_this))
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_log_out_2),(dd,w)->{
                    if(menuOwner==currentUser && connectionScope(menuSlot,menuEpoch))switchTo(menuSlot,true);
                }).show();
        }).show();
    }
    boolean markdown(){return client.prefs.getBoolean("markdown",true);}
    void comments(long chat,long post){
        if(!started || conversation==null || conversation.id!=chat)return;
        conversation.closeInline();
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
        if(conversation!=null)conversation.closeInline();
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
        String mode=Delivery.direct(this)?Texts.get(R.string.ui_direct_connection):client.alertsEnabled()?Texts.get(R.string.ui_while_the_app_is_running):Texts.get(R.string.ui_disabled);
        String state=Push.statusText(this,mode);
        if(Delivery.direct(this) && !mode.equals(state))state+=Texts.get(R.string.ui_direct_delivery_active);
        String[] options={Texts.get(R.string.ui_direct_connection),Texts.get(R.string.ui_unifiedpush_other_providers),Texts.get(R.string.ui_android_settings),Texts.get(R.string.ui_disable),"microG / Google Play",Texts.get(R.string.alert_action_mode)};
        long owner=currentUser;
        int slot=client.slot(),epoch=client.epoch();
        if(Push.legacy(this))state+=Texts.get(R.string.ui_legacy_gcompat_up_method);
        Dialogs.alert(this).setTitle(Texts.get(R.string.ui_notifications)+state).setItems(options,(dialog,i)->{
            if(i==5){
                if(owner>0 && owner==currentUser && connectionScope(slot,epoch))AlertCommand.chooseMode(this);
                return;
            }
            if(i==4){
                if(!Push.hasGoogleServices(this)){
                    Dialogs.alert(this).setTitle(Texts.get(R.string.ui_cloud_delivery_unavailable))
                        .setMessage(Texts.get(R.string.ui_enable_google_play_services_or_microg_with))
                        .setNegativeButton(Texts.get(R.string.ui_close),null).show();
                    return;
                }
                Dialogs.alert(this).setTitle("microG / Google Play")
                    .setMessage(Texts.get(R.string.ui_rusticsgram_will_connect_to_cloud_delivery_through))
                    .setPositiveButton(Texts.get(R.string.ui_check),(d,w)->allowDelivery(Push.EMBEDDED))
                    .setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
                return;
            }
            if(i==3){client.delivery(null);notice(Texts.get(R.string.ui_background_delivery_is_off));return;}
            if(i==2){startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:"+getPackageName())));return;}
            if(i==0){
                Dialogs.alert(this).setTitle(Texts.get(R.string.ui_direct_connection))
                    .setMessage(Texts.get(R.string.ui_a_background_telegram_service_will_run_for))
                    .setPositiveButton(Texts.get(R.string.ui_enable),(d,w)->allowDelivery("")).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
            }else if(providers.isEmpty()){
                Dialogs.alert(this).setTitle(Texts.get(R.string.ui_no_unifiedpush_provider))
                    .setMessage(Texts.get(R.string.ui_install_and_configure_a_provider_supporting_simple))
                    .setPositiveButton(Texts.get(R.string.ui_provider_list),(d,w)->openUrl("https://unifiedpush.org/users/distributors/"))
                    .setNegativeButton(Texts.get(R.string.ui_close),null).show();
            }else Dialogs.alert(this).setTitle(Texts.get(R.string.ui_choose_a_unifiedpush_provider))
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

    boolean walletScreen(int slot,int epoch,long owner){
        return owner>0 && currentUser==owner && connectionScope(slot,epoch) && loginResumed
                && !isDestroyed() && deviceLock!=null && !deviceLock.locked()
                && screen.equals("list") && conversation==null && forum==null && profile==null
                && comments==null && community==null && globalSearch==null;
    }
    void proxy(){diagnostics.editProxy();}
    private void inbox(){
        reset("list",false);
        LinearLayout heading=ui.row();
        heading.addView(ui.icon(R.drawable.ic_menu,Texts.get(R.string.ui_accounts_and_settings),this::accounts));
        LinearLayout brand=ui.col();
        TextView title=ui.text(Texts.get(R.string.ui_chats),25,ui.ink,true);
        if(Build.VERSION.SDK_INT>=28)title.setAccessibilityHeading(true);
        brand.addView(title);
        connection=ui.text("",12,ui.muted,false);
        brand.addView(connection);
        updateStatus();
        ui.flex(heading,brand);
        LinearLayout shortcuts=ui.row();
        shortcuts.addView(ui.icon(R.drawable.ic_bell,Texts.get(R.string.ui_notifications_and_calls),this::toggleAlerts));
        storyButton=ui.icon(R.drawable.ic_story,Texts.get(R.string.ui_stories),this::storyOptions);
        shortcuts.addView(storyButton);
        refreshStories();
        shortcuts.addView(ui.icon(R.drawable.ic_search,Texts.get(R.string.ui_find_chat),()->{
            if(search.getVisibility()==View.VISIBLE) {
                search.setText(""); search.setVisibility(View.GONE);hideKeyboard();
                messageSearch.setVisibility(View.GONE);
            }else{
                search.setVisibility(View.VISIBLE);search.requestFocus();
                messageSearch.setVisibility(View.VISIBLE);
                getSystemService(InputMethodManager.class).showSoftInput(search,InputMethodManager.SHOW_IMPLICIT);
            }
        }));
        LinearLayout bar=new LinearLayout(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                // Keep all four touch targets and the system font size, including after resizing.
                int room=MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight();
                int actions=storyButton!=null && storyButton.getVisibility()==View.GONE?3:4;
                boolean stack=room<ui.dp(actions*48+8)+title.getPaint().measureText(title.getText().toString());
                setOrientation(stack?VERTICAL:HORIZONTAL);
                LinearLayout.LayoutParams slot=(LinearLayout.LayoutParams)heading.getLayoutParams();
                slot.width=stack?FILL:0;
                slot.weight=stack?0:1;
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        bar.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        ui.pad(bar,6,6);
        ui.flex(bar,heading);
        bar.addView(shortcuts,WRAP,WRAP);
        page.addView(bar,FILL,WRAP);
        search=ui.field(Texts.get(R.string.ui_chats_or_username_on_telegram),InputType.TYPE_CLASS_TEXT,128);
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
        messageSearch.setText(Texts.get(R.string.ui_in_messages));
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
        empty=ui.text(Texts.get(R.string.ui_loading_chats),16,ui.muted,false);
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
        more=ui.button(Texts.get(R.string.ui_load_more),false,()->cmd("more"));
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
            String archive=restore?Texts.get(R.string.ui_unarchive):Texts.get(R.string.ui_move_to_archive);
            String[] actions=pinState==null?new String[]{archive}:
                    new String[]{pinState?Texts.get(R.string.ui_unpin_chat):Texts.get(R.string.ui_pin_chat),archive};
            Dialogs.alert(this).setItems(actions,(dialog,which)->{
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
        if(unread>0)tab.setContentDescription(title+Texts.get(R.string.ui_unread_chats)+unread);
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
            if(i==main)folderTab(Texts.get(R.string.ui_all),0,selected,counts);
            if(i<count){
                JSONObject folder=folders.optJSONObject(i);
                if(folder==null)continue;
                folderTab(folderName(folder),folder.optLong("id"),selected,counts);
            }
        }
        folderTab(Texts.get(R.string.ui_archive),-1,selected,counts);
    }
    private static String folderName(JSONObject folder){
        JSONObject name=folder.optJSONObject("name");
        JSONObject formatted=name==null?null:name.optJSONObject("text");
        return formatted==null?Texts.get(R.string.ui_folder):formatted.optString("text",Texts.get(R.string.ui_folder));
    }

    private void manageFolders(){
        JSONArray folders=lastList==null?null:lastList.optJSONArray("folders");
        ArrayList<String> labels=new ArrayList<>();
        ArrayList<Long> ids=new ArrayList<>();
        labels.add(Texts.get(R.string.ui_new_folder));
        if(folders!=null)for(int i=0;i<folders.length();i++){
            JSONObject folder=folders.optJSONObject(i);
            if(folder==null || folder.optLong("id")<=0)continue;
            labels.add(folderName(folder));
            ids.add(folder.optLong("id"));
        }
        Dialogs.alert(this).setTitle(Texts.get(R.string.ui_telegram_folders)).setItems(labels.toArray(new String[0]),(dialog,index)->{
            if(index==0)cmd("folderNew");
            else cmd("folderEdit","id",ids.get(index-1));
        }).setNegativeButton(Texts.get(R.string.ui_close),null).show();
    }

    void chooseChatFilter(){
        String[] categories={Texts.get(R.string.ui_all),Texts.get(R.string.ui_unread_2),Texts.get(R.string.ui_personal),Texts.get(R.string.ui_groups),Texts.get(R.string.ui_channels)};
        Dialogs.alert(this).setTitle(Texts.get(R.string.ui_chat_filter))
                .setSingleChoiceItems(categories,filter,(dialog,index)->{
                    filter=index;
                    firstChat=firstOffset=0;
                    if(lastList!=null)list(lastList);
                    chatList.setSelection(0);
                    dialog.dismiss();
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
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
        empty.setText(e.optBoolean("loading")?Texts.get(R.string.ui_loading_chats):
                !lastQuery.isEmpty()?Texts.get(R.string.ui_no_matches_2):
                filter==1?Texts.get(R.string.ui_no_unread_chats_among_the_loaded_chats):
                filter!=0?Texts.get(R.string.ui_no_matching_chats_among_those_loaded):
                e.optBoolean("more")?Texts.get(R.string.ui_load_the_next_page):Texts.get(R.string.ui_no_chats_yet));
        more.setVisibility(e.optBoolean("more")?View.VISIBLE:View.GONE);
        if(restore && rows.getCount()>0)chatList.setSelectionFromTop(Math.min(firstChat,rows.getCount()-1),firstOffset);
    }
    abstract static class Watch implements TextWatcher {
        public void beforeTextChanged(CharSequence s,int start,int count,int after){}
        public void onTextChanged(CharSequence s,int start,int before,int count){}
    }

    // Permission results can outlive a screen, chat or incoming call. Use a
    // separate range from the contact and location pickers on this Activity.
    static int mediaPermissionCode(){return 0x4000+(nextMediaCode++ & 0x3fff);}
    // Activity results use a separate range. AlbumPicker uses 0x5xxx, AttachmentQuality uses 0x6a00.
    static int projectionCode(){return 0x8000+(nextProjection++ & 0x3fff);}

    void microphone(long user){
        microphone(user,false);
    }
    void microphone(long user,boolean video){
        if(calls.active()){notice(Texts.get(R.string.ui_end_the_call_first));return;}
        if(conversation==null || !showsConversation(conversation) || microphoneRoom!=null
                || (user!=0 && !conversation.canCall(user)))return;
        microphoneRoom=conversation;
        microphoneGeneration=conversation.attachmentGeneration();
        microphoneSlot=client.slot();
        microphoneEpoch=client.epoch();
        callTarget=user;
        videoTarget=user!=0 && video;
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)beginAudio(false);
        else{
            microphoneRequest=mediaPermissionCode();
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},microphoneRequest);
        }
    }
    private void beginAudio(boolean confirm){
        Conversation room=microphoneRoom;
        microphoneRoom=null;
        if(room==null || !showsConversation(room) || !connectionScope(microphoneSlot,microphoneEpoch)
                || room.attachmentGeneration()!=microphoneGeneration || calls.active()
                || checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED
                || !(callTarget!=0?room.canCall(callTarget):room.canUpload("voice")))return;
        if(confirm){
            long target=callTarget, generation=microphoneGeneration;
            boolean video=videoTarget;
            int slot=microphoneSlot, epoch=microphoneEpoch;
            int title=video?R.string.video_call_confirm:target==0?R.string.ui_record_voice_message:R.string.ui_call_2;
            Dialogs.alert(this).setTitle(Texts.get(title))
                    .setMessage(room.destination()).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                    .setPositiveButton(Texts.get(target==0?R.string.ui_continue:R.string.ui_call_3),(d,w)->{
                        if(showsConversation(room) && connectionScope(slot,epoch)
                                && room.attachmentGeneration()==generation)microphone(target,video);
                    }).show();
            return;
        }
        MusicService.pauseForOtherAudio();
        if(callTarget!=0)calls.dial(callTarget,videoTarget);
        else voice.start(room);
    }
    @Override public void onRequestPermissionsResult(int code,String[] perms,int[] results){
        super.onRequestPermissionsResult(code,perms,results);
        if(deviceLock.locked()){
            protectedResults.add(()->permissionResult(code,perms,results,true));
            return;
        }
        permissionResult(code,perms,results,false);
    }
    private void permissionResult(int code,String[] perms,int[] results,boolean afterLock){
        boolean granted=results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED;
        if(cardPicker.permission(code,granted))return;
        if(attachments.cameraPermission(code,granted && perms.length>0 && Manifest.permission.CAMERA.equals(perms[0])))return;
        if(code==96){
            if(granted && pendingProvider!=null)client.delivery(pendingProvider);
            else if(!granted)notice(Texts.get(R.string.ui_notifications_are_disabled_in_android));
            pendingProvider=null;
        }
        else if(code==95)notice(granted?Texts.get(R.string.ui_call_notification_enabled):Texts.get(R.string.ui_notifications_are_disabled_in_android));
        else if(code>=0x4000 && code<=0x7fff){
            boolean microphone=granted && perms.length>0 && Manifest.permission.RECORD_AUDIO.equals(perms[0]);
            if(code==microphoneRequest && microphoneRoom!=null){
                if(microphone)beginAudio(afterLock);
                else{
                    microphoneRoom=null;
                    notice(Texts.get(R.string.ui_microphone_access_denied));
                }
            }else calls.permission(this,code,microphone,results.length==0);
        }
    }
    @Override public boolean audioBusy(){return calls.active() || voice.recording() || media.hasAudio();}
    boolean canAttach(Conversation room){
        return showsConversation(room) && (room==null ? screen.equals("list") : room.canAttach());
    }
    boolean showsConversation(Conversation room){
        return started && !isFinishing() && !isDestroyed() && conversation==room;
    }

    BotMini.Page miniPage(){return new MiniPage(this);}

    boolean groupCallScreen(long owner,long chat,long generation){
        return currentUser==owner && conversation!=null && conversation.id==chat
                && conversation.attachmentGeneration()==generation && conversation.attachmentTopic()==0
                && showsConversation(conversation) && screen.equals("room") && !deviceLock.locked()
                && profile==null && comments==null && community==null && !voice.recording();
    }

    boolean botShareScreen(Conversation room){
        return showsConversation(room) && screen.equals("room") && !deviceLock.locked()
            && profile==null && comments==null && community==null
            && !calls.active() && !voice.recording();
    }

    long botLoginGeneration(){return conversation==null?0:conversation.attachmentGeneration();}
    String botLoginName(){return currentName;}

    boolean botLoginScreen(boolean commentsOpen){
        return started && loginResumed && !isFinishing() && !isDestroyed() && !deviceLock.locked()
            && screen.equals("room") && conversation!=null && profile==null && community==null
            && (comments!=null)==commentsOpen && !calls.active() && !voice.recording();
    }

    boolean showsForum(ForumTopics pane){
        return started && forum==pane && !isFinishing();
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(deviceLock.result(requestCode,resultCode))return;
        // A projection grant goes only to the requesting call, never to the deferred picker queue.
        if(requestCode>=0x8000 && requestCode<0xc000){
            calls.groupResult(this,requestCode,resultCode,data);
            return;
        }
        if(deviceLock.locked()){
            protectedResults.add(()->activityResult(requestCode,resultCode,data));
            return;
        }
        activityResult(requestCode,resultCode,data);
    }
    private void activityResult(int requestCode,int resultCode,Intent data){
        if(ownProfile.result(requestCode,resultCode,data) || transfer.result(requestCode,resultCode,data)
                || crashReport.result(requestCode,resultCode,data))return;
        if(cardPicker.result(requestCode,resultCode,data))return;
        if(attachments.pickerResult(requestCode,resultCode,data))return;
        attachments.result(requestCode,resultCode==RESULT_OK && data!=null ? data.getData() : null);
    }
    boolean openUrl(String link){
        if(messageLinks.open(link))return true;
        if(MessageLinks.external(link))return messageLinks.openExternal(link);
        Uri uri=Uri.parse(link);
        if(!"https".equalsIgnoreCase(uri.getScheme()) && !"tg".equalsIgnoreCase(uri.getScheme())){notice(Texts.get(R.string.ui_link_not_supported));return false;}
        try {startActivity(new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE));return true;}
        catch(android.content.ActivityNotFoundException | SecurityException e){notice(Texts.get(R.string.ui_no_app_found_to_open_the_link));return false;}
    }
    private static String storyTime(long date,long now){
        // DateUtils formats relative times in the system locale, which can differ from the app.
        long age=now-date;
        if(age<=-60 || age>=7*86400)
            return java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                    java.text.DateFormat.SHORT,Texts.locale()).format(new java.util.Date(date*1000));
        if(age<60)return Texts.get(R.string.story_just_now);
        if(age<3600)return Texts.quantity(R.plurals.story_minutes_ago,age/60);
        if(age<86400)return Texts.quantity(R.plurals.story_hours_ago,age/3600);
        return Texts.quantity(R.plurals.story_days_ago,age/86400);
    }
    void refreshStories(){
        boolean hidden=ResourcePolicy.storiesOff(this);
        if(hidden)wantStories=false;
        if(storyButton!=null)storyButton.setVisibility(hidden?View.GONE:View.VISIBLE);
    }

    private void storyOptions(){
        if(ResourcePolicy.storiesOff(this))return;
        Dialogs.alert(this).setTitle(Texts.get(R.string.ui_stories))
                .setItems(new String[]{Texts.get(R.string.ui_view_stories),Texts.get(R.string.ui_add_story)},(d,i)->{
                    if(!started || !screen.equals("list") || ResourcePolicy.storiesOff(this))return;
                    if(i==0){wantStories=true;cmd("stories");}else attachments.checkStory();
                }).show();
    }

    private void stories(JSONArray items){
        if(!wantStories || ResourcePolicy.storiesOff(this))return;
        wantStories=false;
        if(items.length()==0){notice(Texts.get(R.string.ui_no_stories_loaded_yet_try_again_later));return;}
        String[] labels=new String[items.length()];
        long now=System.currentTimeMillis()/1000;
        for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);
            labels[i]=(row.optBoolean("unread")?"•  ":"")+row.optString("title")+"  ·  "+
                storyTime(row.optLong("date"),now);
        }
        Dialogs.alert(this).setTitle(Texts.get(R.string.ui_stories)).setItems(labels,(d,i)->{
            if(!started || !screen.equals("list") || ResourcePolicy.storiesOff(this))return;
            JSONObject row=items.optJSONObject(i);
            cmd("story","id",row.optLong("id"),"story",row.optLong("story"));
        }).show();
    }
    private void endDownload(){
        if(downloading!=null){downloading.dismiss();downloading=null;}
    }
    boolean ordinarySource(Conversation room,JSONObject source){
        if(room==null || !showsConversation(room) || room.id!=source.optLong("chat")
                || room.attachmentGeneration()!=source.optLong("generation")
                || room.attachmentTopic()!=source.optLong("topic"))return false;
        JSONObject row=room.currentItem(source.optLong("message"));
        if(row==null || row.optBoolean("ephemeral") || row.optBoolean("timed"))return false;
        JSONObject media=row.optJSONObject("media");
        return !source.has("file") || (media!=null && media.optLong("file")==source.optLong("file"));
    }
    void checkMedia(Conversation room){
        if(viewer!=null)viewer.check(room);
    }
    private void viewMedia(JSONObject e){
        endDownload();
        JSONObject src=e.optJSONObject("source");
        if(src==null || (src.optLong("story")==0 && !ordinarySource(conversation,src)))return;
        if(e.optString("kind").equals("document")){
            if(conversation!=null && conversation.id==src.optLong("chat"))
                attachments.openDocument(e,conversation);
            return;
        }
        long chat=src.optLong("chat"), story=src.optLong("story");
        boolean[] viewed={false};
        ViewerSession session=story>0?null:new ViewerSession(this,conversation,e);
        media.show(e.optString("kind"),e.optString("path"),src.optString("caption"),
                src.optString("title"),src.optString("performer"),()->{
            viewed[0]=true;
            cmd("shown","chat",chat,"message",src.optLong("message"),"story",story);
        },session);
        if(!media.visible())return;
        if(story>0)media.onClosed=()->{if(viewed[0])cmd("hidden","chat",chat,"story",story);};
        else{
            viewer=session;
            media.onClosed=()->{session.cancelCheck();if(viewer==session)viewer=null;};
        }
    }
    @Override public boolean retryUpload(JSONObject event, java.io.File file){
        String kind=event.optString("kind");
        if(conversation==null || conversation.id!=event.optLong("chat")
                || !conversation.sameAttachmentContext(event.optLong("generation"),event.optLong("reply"))
                || !conversation.attachmentOptionsAllowed() || !conversation.canUpload(kind))return false;
        notice(Texts.get(R.string.ui_couldnt_schedule_the_attachment));
        if("voice".equals(kind))return voice.retry(file,event.optInt("duration"),conversation);
        return attachments.retry(conversation,event,file);
    }
    @Override public void onEvent(JSONObject e){
        if(!started || isFinishing())return;
        if("inlineAnswer".equals(e.optString("event")) && e.has("login")){
            botLogin.receive(e);return;
        }
        if("failure".equals(e.optString("event")) || "initFailed".equals(e.optString("event")))
            incomingShares.stop();
        if("failure".equals(e.optString("event")) || "initFailed".equals(e.optString("event")) ||
                ("auth".equals(e.optString("event")) &&
                !"Ready".equals(e.optString("stage")))){
            wallet.close();
            if(conversation!=null)conversation.closeInline();
            botLogin.accountChanged();
            cache.close();
            downloads.account(0);
            closeAccountSettings();
            currentUser=0;
            if(calls.active())calls.stop();
            voice.cancel();
        }
        switch(e.optString("event")){
            case "failure": failure(e.optString("text"));break;
            case "initFailed": failure(Texts.get(R.string.ui_couldnt_open_the_telegram_session));break;
            case "auth": auth(e);incomingShares.auth(e.optString("stage"));break;
            case "connection":
                switch(e.optString("state")){
                    case "connectionStateReady":status="";Portrait.connected();break;
                    case "connectionStateWaitingForNetwork":status=Texts.get(R.string.ui_no_network);break;
                    case "connectionStateUpdating":status=Texts.get(R.string.ui_updating);break;
                    case "connectionStateConnectingToProxy":status=Texts.get(R.string.ui_connecting_to_proxy_2);break;
                    default:status=Texts.get(R.string.ui_connecting_3);
                }
                updateStatus();break;
            case "error": endDownload();notice(e.optString("text"));break;
            case "notice":notice(e.optString("text"));break;
            case "me":
                if(currentUser!=e.optLong("id")){
                    wallet.close();
                    if(conversation!=null)conversation.closeInline();
                    botLogin.accountChanged();closeAccountSettings();
                }
                currentName=e.optString("name");
                currentUser=e.optLong("id");
                promptSecondary();
                resolveIncomingMessage();
                downloads.account(currentUser);
                if(conversation!=null)conversation.bindRoom();
                refreshChatPane();
                cache.refreshProfiles();
                incomingShares.account(e.optLong("id"),currentName);
                break;
            case "devices":devices.event(e);break;
            case "wallet":wallet.event(e);break;
            case "saved":saved.event(e);break;
            case "messageLink":messageLinks.event(e);break;
            case "chatAlerts":chatAlerts.event(e);break;
            case "transfers":transfers.event(e);break;
            case "privacy":privacy.event(e);break;
            case "ownProfile":ownProfile.event(e);break;
            case "cache":case "cacheError":cache.render(e);break;
            case "proxy":Toast.makeText(this,e.optBoolean("active")?Texts.get(R.string.ui_proxy_enabled):Texts.get(R.string.ui_proxy_disabled),Toast.LENGTH_SHORT).show();break;
            case "proxyError":notice(ConnectionDiagnostics.reason(e.optString("reason")));break;
            case "connectionDiagnostics":diagnostics.event(e);break;
            case "savedProxies":diagnostics.saved.event(e);break;
            case "chats":list(e);break;
            case "chatPane":if(chatPane!=null)chatPane.render(e);break;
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
                conversation.render(e);
                refreshChatPane();
                break;
            case "botMini":case "botInline":case "roomData":case "secretMedia":case "chatSearch":case "sharedMedia":case "selectionResult":case "selectionDeleteChoices":
            case "sent":case "stickerSent":case "typing":case "stickers":case "copied":case "forwardChoices":case "forwardResult":
            case "paidReaction":case "reactionChoices":case "reactionPeople":case "deleteChoices":case "stickerSets":case "stickerCatalog":
            case "emojiSets":case "emojiSet":case "scheduledList":case "scheduledCancelResult":case "scheduledMoveResult":
            case "scheduledUploadResult":
                if(conversation!=null && conversation.id==e.optLong("chat"))conversation.event(e);
                break;
            case "botShare":
                if(conversation!=null && conversation.id==e.optLong("chat"))conversation.botShareEvent(e);
                else if(e.optLong("token")>0)cmd("botShareCancel","token",e.optLong("token"));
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
                if(calls.active() && conversation!=null)conversation.closeSecret();
                if(calls.active())MusicService.pauseForOtherAudio();
                break;
            case "pickStory":attachments.storyAllowed(e);break;
            case "export":attachments.exportFile(e.optLong("ticket"));break;
            case "storyPosted":notice(Texts.get(R.string.ui_story_published));break;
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
                AlertDialog.Builder progress=Dialogs.alert(this).setMessage(Texts.get(R.string.ui_loading_media))
                    .setNegativeButton(Texts.get(R.string.ui_cancel),(d,i)->cmd("cancel")).setOnCancelListener(d->cmd("cancel"));
                if(e.optBoolean("transfers"))progress.setNeutralButton(Texts.get(R.string.transfers_title),null);
                downloading=progress.show();
                if(e.optBoolean("transfers"))downloading.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->transfers.show());
                break;
            case "mediaCancelled":endDownload();break;
            case "picture":
                if("stop".equals(e.optString("state")))VideoPicture.revoke(e.optLong("token"));
                if(viewer!=null)viewer.result(e);
                break;
            case "media":viewMedia(e);break;
        }
    }
}
