package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

final class InlineButtons extends LinearLayout {
    interface Press {
        void button(long message,int row,int column,JSONObject value);
    }

    private final Ui ui;
    private final Press press;
    private int width;
    private String previous="";
    private long message;
    private JSONArray current;

    InlineButtons(Ui ui,Press press,int width){
        super(ui.ctx);
        this.ui=ui;
        this.press=press;
        this.width=width;
        setOrientation(VERTICAL);
    }

    void bind(long id,JSONArray keyboard){
        message=id;
        current=keyboard;
        if(keyboard==null || keyboard.length()==0){
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        String signature=keyboard.toString();
        if(previous.equals(signature))return;
        previous=signature;
        removeAllViews();
        float fontScale=getResources().getConfiguration().fontScale;
        int maxColumns=Math.max(1,width/ui.dp(Math.round(52*Math.max(1f,fontScale))));
        for(int i=0;i<keyboard.length();i++){
            JSONArray line=keyboard.optJSONArray(i);
            if(line==null)continue;
            LinearLayout strip=null;
            for(int j=0;j<line.length();j++){
                JSONObject entry=line.optJSONObject(j);
                if(entry==null)continue;
                if(strip==null || strip.getChildCount()==maxColumns){
                    strip=ui.row();
                    addView(strip,Ui.FILL,Ui.WRAP);
                }
                int row=i,column=j;
                Button button=ui.button(entry.optString("text"),false,
                        ()->press.button(message,row,column,entry));
                button.setTextSize(13);
                button.setMaxLines(2);
                button.setEllipsize(TextUtils.TruncateAt.END);
                button.setFocusable(false);
                boolean enabled=supported(entry);
                button.setEnabled(enabled);
                if(!enabled)button.setTextColor(ui.muted);
                ui.pad(button,4,4);
                ui.touch(button,ui.tint,10);
                LayoutParams cell=new LayoutParams(0,Ui.WRAP,1);
                cell.setMargins(ui.dp(2),ui.dp(4),ui.dp(2),0);
                strip.addView(button,cell);
            }
        }
    }

    void resize(int width){
        if(this.width==width)return;
        this.width=width;
        previous="";
        if(current!=null)bind(message,current);
    }

    private static boolean supported(JSONObject entry){
        if(!(entry.opt("value") instanceof String))return false;
        String value=entry.optString("value");
        switch(entry.optString("type")){
            case "inlineKeyboardButtonTypeUrl":return RichText.safeUrl(value);
            case "inlineKeyboardButtonTypeCallback":return true;
            case "inlineKeyboardButtonTypeCopyText":return !value.isEmpty();
            default:return false;
        }
    }

    static void answer(MainActivity host,View owner,JSONObject event){
        if(!owner.isShown() || !owner.isAttachedToWindow())return;
        if(event.has("copy")){
            host.getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText("Rusticsgram",event.optString("copy")));
            if(android.os.Build.VERSION.SDK_INT<33)host.notice("Скопировано");
            return;
        }
        String text=event.optString("text"), url=event.optString("url");
        if(RichText.safeUrl(url)){
            new AlertDialog.Builder(host).setTitle("Открыть ссылку?")
                    .setMessage(text.isEmpty()?url:text+"\n\n"+url)
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Открыть",(dialog,which)->{
                        if(owner.isShown() && owner.isAttachedToWindow())RichText.openWebUrl(host,url);
                    }).show();
        }else if(!text.isEmpty() && event.optBoolean("alert")){
            new AlertDialog.Builder(host).setTitle("Ответ бота").setMessage(text)
                    .setPositiveButton(android.R.string.ok,null).show();
        }else if(!text.isEmpty()){
            Toast.makeText(host,text,Toast.LENGTH_SHORT).show();
        }else if(!url.isEmpty()){
            host.notice("Ссылка не поддерживается");
        }
    }
}
