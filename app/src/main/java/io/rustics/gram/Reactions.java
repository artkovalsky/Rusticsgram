package io.rustics.gram;

import android.app.AlertDialog;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.AbsListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

final class Reactions {
    interface Choice { void choose(JSONObject type, boolean remove); }
    static String label(JSONObject type) {
        if(type==null)return "";
        switch(type.optString("@type")) {
            case "reactionTypeEmoji": return type.optString("emoji");
            case "reactionTypeCustomEmoji": return "✨";
            case "reactionTypePaid": return "⭐";
            default: return "";
        }
    }
    private static boolean same(JSONObject a, JSONObject b) {
        if(a==null || b==null || !a.optString("@type").equals(b.optString("@type")))return false;
        return a.optString("emoji").equals(b.optString("emoji")) && a.optString("custom_emoji_id").equals(b.optString("custom_emoji_id"));
    }
    private static void appendEmoji(SpannableStringBuilder text,TextView view,JSONObject type) {
        int start=text.length();
        text.append(label(type));
        if(type==null || !"reactionTypeCustomEmoji".equals(type.optString("@type")))return;
        String id=type.optString("custom_emoji_id");
        if(!id.isEmpty() && !"0".equals(id))text.setSpan(new RichText.EmojiImage(view,id),start,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
    static CharSequence summary(TextView view,JSONArray reactions) {
        if(reactions==null || reactions.length()==0)return "";
        SpannableStringBuilder text=new SpannableStringBuilder();
        for(int i=0;i<reactions.length();i++) {
            JSONObject r=reactions.optJSONObject(i); if(r==null)continue;
            JSONObject type=r.optJSONObject("type"); if(label(type).isEmpty())continue;
            if(text.length()>0)text.append("  ");
            appendEmoji(text,view,type);
            text.append(' ').append(String.valueOf(r.optInt("total_count")));
            if(r.optBoolean("is_chosen"))text.append(" ✓");
        }
        return text;
    }
    static BaseAdapter rows(MainActivity host,ArrayList<JSONObject> types,String[] suffixes) {
        return new BaseAdapter() {
            public int getCount(){return types.size();}
            public JSONObject getItem(int position){return types.get(position);}
            public long getItemId(int position){return position;}
            public View getView(int position,View convertView,ViewGroup parent){
                TextView view=(TextView)convertView;
                if(view==null){
                    view=new ReactionText(host.ui,18,host.ui.ink);
                    host.ui.pad(view,22,10);
                    view.setGravity(Gravity.CENTER_VERTICAL);
                    view.setMinHeight(host.ui.dp(48));
                }
                SpannableStringBuilder text=new SpannableStringBuilder();
                appendEmoji(text,view,getItem(position));
                view.setText(text.append(suffixes[position]));
                return view;
            }
        };
    }
    static void showList(AlertDialog.Builder builder){
        AlertDialog dialog=builder.show();
        dialog.getListView().setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScroll(AbsListView list,int first,int count,int total){}
            @Override public void onScrollStateChanged(AbsListView list,int state){
                ReactionText.scrolling(list,state!=SCROLL_STATE_IDLE);
            }
        });
    }
    static void show(MainActivity host, JSONObject available, JSONArray current, Choice choice) {
        ArrayList<JSONObject> types=new ArrayList<>();
        ArrayList<Boolean> selected=new ArrayList<>();
        if(current!=null)for(int i=0;i<current.length();i++) {
            JSONObject r=current.optJSONObject(i); if(r==null || !r.optBoolean("is_chosen"))continue;
            JSONObject t=r.optJSONObject("type");
            if(t!=null && !t.optString("@type").equals("reactionTypePaid")) {types.add(t);selected.add(true);}
        }
        for(String key:new String[]{"top_reactions","recent_reactions","popular_reactions"}) {
            JSONArray list=available.optJSONArray(key); if(list==null)continue;
            for(int i=0;i<list.length();i++) {
                JSONObject r=list.optJSONObject(i), t=r==null?null:r.optJSONObject("type");
                if(t==null || r.optBoolean("needs_premium") || label(t).isEmpty() || t.optString("@type").equals("reactionTypePaid"))continue;
                boolean found=false; for(JSONObject old:types)if(same(old,t)){found=true;break;}
                if(!found){types.add(t);selected.add(false);}
            }
        }
        if(types.isEmpty()){host.notice("Нет доступных реакций");return;}
        String[] suffixes=new String[types.size()];
        for(int i=0;i<suffixes.length;i++)suffixes[i]=selected.get(i)?"  ✓":"";
        showList(new AlertDialog.Builder(host).setTitle("Реакция").setAdapter(rows(host,types,suffixes),
                (d,i)->choice.choose(types.get(i),selected.get(i))).setNegativeButton("Отмена",null));
    }
}
