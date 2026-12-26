package io.rustics.gram;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

final class ForumTopics {
    final long chat;
    private final MainActivity host;
    private final Ui ui;
    private final TextView title, status, next;
    private final ListView list;
    private final BaseAdapter adapter;
    private JSONArray items = new JSONArray();
    private long generation;
    private boolean retry;

    ForumTopics(MainActivity host, LinearLayout page, long chat){
        this.host=host;
        this.chat=chat;
        ui=host.ui;
        LinearLayout header=ui.row();
        header.addView(ui.icon(R.drawable.ic_back,"Назад",host::back));
        title=ui.text("",18,ui.ink,true);
        title.setMinimumHeight(ui.dp(48));
        title.setGravity(android.view.Gravity.CENTER_VERTICAL);
        title.setOnClickListener(v->{
            if(host.showsForum(this))host.profile(Native.obj("id",chat,"title",title.getText().toString()));
        });
        boolean compact=host.getResources().getConfiguration().screenWidthDp<=400 ||
                host.getResources().getConfiguration().fontScale>=1.3f;
        if(compact){
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
        }else ui.line(title);
        ui.flex(header,title);
        TextView refresh=ui.button("Обновить",false,()->request(true));
        if(!compact)header.addView(refresh);
        page.addView(header);
        if(compact){
            LinearLayout.LayoutParams action=new LinearLayout.LayoutParams(Ui.WRAP,Ui.WRAP);
            action.gravity=Gravity.END;
            page.addView(refresh,action);
        }
        status=ui.text("",15,ui.muted,false);
        ui.pad(status,16,12);
        page.addView(status);
        list=new ListView(host);
        next=ui.button("Ещё темы",false,()->request(retry));
        list.addFooterView(next,null,false);
        adapter=new BaseAdapter(){
            @Override public int getCount(){return items.length();}
            @Override public JSONObject getItem(int position){return items.optJSONObject(position);}
            @Override public long getItemId(int position){return getItem(position).optLong("id");}
            @Override public boolean hasStableIds(){return true;}
            @Override public View getView(int position,View convert,ViewGroup parent){
                TextView row=convert instanceof TextView ? (TextView)convert : ui.text("",16,ui.ink,true);
                ui.pad(row,16,14);
                row.setMinHeight(ui.dp(54));
                JSONObject topic=getItem(position);
                String label=topic.optString("title");
                if(topic.optBoolean("pinned"))label="📌 "+label;
                if(topic.optBoolean("closed"))label+=" · закрыта";
                int unread=topic.optInt("unread");
                if(unread>0)label+=" · "+unread;
                String icon=topic.optString("icon");
                if(icon.isEmpty() || icon.equals("0"))row.setText(label);
                else {
                    SpannableString withIcon=new SpannableString("● "+label);
                    withIcon.setSpan(new RichText.EmojiImage(row,icon),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    row.setText(withIcon);
                }
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,row,position,id)->{
            if(position<items.length() && host.showsForum(this)){
                host.cmd("forumOpen","chat",chat,"generation",generation,"id",id,
                        "openUnread",AppSettings.openUnread(host));
            }
        });
        ui.flex(page,list);
    }

    private void request(boolean refresh){
        if(host.showsForum(this))host.cmd("forumPage","chat",chat,"generation",generation,"refresh",refresh);
    }

    void render(JSONObject event){
        generation=event.optLong("generation");
        title.setText(event.optString("title"));
        title.setContentDescription("Открыть профиль · "+title.getText());
        items=event.optJSONArray("items");
        if(items==null)items=new JSONArray();
        retry=event.optBoolean("failed");
        boolean loading=event.optBoolean("loading");
        status.setVisibility(items.length()==0||retry?View.VISIBLE:View.GONE);
        status.setText(retry?"Не удалось загрузить темы":loading?"Загружаем темы…":"Тем пока нет");
        next.setText(retry?"Повторить":"Ещё темы");
        next.setVisibility(retry||event.optBoolean("more")?View.VISIBLE:View.GONE);
        next.setEnabled(!loading);
        adapter.notifyDataSetChanged();
    }
}
