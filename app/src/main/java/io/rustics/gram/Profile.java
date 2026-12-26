package io.rustics.gram;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;

final class Profile {
    private final long chat;
    private final long token=android.os.SystemClock.elapsedRealtimeNanos();
    private final TextView name, username, status, description;
    private final Portrait photo;
    private final AlertDialog dialog;
    private final Button manage;

    Profile(MainActivity host, JSONObject model) {
        Ui ui=host.ui;
        chat=model.optLong("id");
        LinearLayout body=ui.col();
        ui.pad(body,24,16);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        photo=new Portrait(ui,false);
        photo.bind(model);
        body.addView(photo,ui.dp(80),ui.dp(80));
        name=ui.text(model.optString("title"),20,ui.ink,true);
        username=ui.text("",15,ui.muted,false);
        status=ui.text("",15,ui.muted,false);
        description=ui.text("",16,ui.ink,false);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        ui.pad(name,0,8);
        ui.pad(description,0,8);
        body.addView(name); body.addView(username); body.addView(status); body.addView(description);
        int slot=host.client.slot(),epoch=host.client.epoch();
        manage=ui.button("",false,()->{
            if(canManage() && host.connectionScope(slot,epoch))host.manageCommunity(this,chat);
        });
        manage.setVisibility(View.GONE);
        body.addView(manage,Ui.FILL,Ui.WRAP);
        ScrollView scroll=new ScrollView(host);
        scroll.addView(body);
        dialog=new AlertDialog.Builder(host).setTitle("Профиль").setView(scroll).setPositiveButton("Закрыть",null).create();
        if((host.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0
                && dialog.getWindow()!=null)
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        host.cmd("profile","chat",chat,"token",token);
    }

    void close(){dialog.dismiss();}

    private boolean canManage(){
        return dialog.isShowing() && manage.getVisibility()==View.VISIBLE;
    }

    void update(JSONObject event) {
        if(!dialog.isShowing() || event.optLong("chat")!=chat || event.optLong("token")!=token)return;
        if(event.has("name") && !event.optString("name").isEmpty())name.setText(event.optString("name"));
        if(event.has("avatar"))photo.bind(Native.obj("id",chat,"title",name.getText().toString(),"avatar",event.optString("avatar")));
        if(event.has("username")) {
            String value=event.optString("username");
            username.setText(value.isEmpty()?"":"@"+value);
        }
        if(event.has("status"))status.setText(event.optString("status"));
        if(event.has("description"))description.setText(event.optString("description"));
        if(event.has("manage")){
            boolean available=chat!=0 && event.optBoolean("manage");
            manage.setText(available?"Управление":"");
            manage.setVisibility(available?View.VISIBLE:View.GONE);
        }
    }
}
