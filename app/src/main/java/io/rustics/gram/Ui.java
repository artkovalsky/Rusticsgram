package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputFilter;
import android.text.Layout;
import android.text.TextUtils;
import android.util.LongSparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.Locale;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.HashSet;
import org.json.*;

class Ui {
    final Activity ctx;
    final int surface, panel, ink, muted, accent, tint, divider, bubble, warning;
    final boolean dark;
    static final int FILL = -1, WRAP = -2;
    Ui(Activity context) {
        ctx = context;
        dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        boolean contrast = AppSettings.highContrast(ctx);
        surface = dark ? 0xFF101A22 : Color.WHITE;
        panel = dark ? 0xFF202F3A : Color.WHITE;
        ink = contrast ? (dark ? Color.WHITE : Color.BLACK) : (dark ? 0xFFF0F6FA : 0xFF152630);
        muted = contrast ? (dark ? 0xFFDCE8F0 : 0xFF344B58) : (dark ? 0xFFA3B6C2 : 0xFF566D79);
        accent = contrast ? (dark ? 0xFF8CFFEA : 0xFF005C50) : (dark ? 0xFF67DFCA : 0xFF007766);
        tint = dark ? 0xFF1F3E40 : 0xFFE0F4EF;
        divider = contrast ? (dark ? 0xFF718998 : 0xFF8799A3) : (dark ? 0xFF253641 : 0xFFE9EFF0);
        bubble = dark ? 0xFF145549 : 0xFFC9F4DF;
        warning = dark ? 0xFFFFB693 : 0xFFA4351A;
    }
    int dp(int n) { return Math.round(n * ctx.getResources().getDisplayMetrics().density); }
    LinearLayout box(int direction) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(direction);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    LinearLayout col() { return box(LinearLayout.VERTICAL); }
    LinearLayout row() { return box(LinearLayout.HORIZONTAL); }
    void pad(View v, int x, int y) { v.setPadding(dp(x),dp(y),dp(x),dp(y)); }
    void gap(LinearLayout p, int height) { p.addView(new View(ctx), FILL, dp(height)); }
    void flex(LinearLayout p, View v) {
        p.addView(v, p.getOrientation()==LinearLayout.HORIZONTAL ?
                new LinearLayout.LayoutParams(0, WRAP, 1) : new LinearLayout.LayoutParams(FILL, 0, 1));
    }
    GradientDrawable rounded(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }
    void touch(View v, int color, int radius) {
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x302E73FA), rounded(color,radius), rounded(Color.WHITE,radius)));
    }
    TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return t;
    }
    void line(TextView t) { t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END); }
    // At large font scales Android can stack the actions into a clipped
    // button bar. Keep the system font size and fit the actions side by side.
    void fitActions(AlertDialog dialog){
        for(int id:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}){
            Button button=dialog.getButton(id);
            if(button==null)continue;
            button.setAllCaps(false);
            button.setMinWidth(dp(48));
            button.setMinimumWidth(dp(48));
            button.setPadding(dp(6),button.getPaddingTop(),dp(6),button.getPaddingBottom());
        }
    }
    Button button(String label, boolean primary, Runnable click) {
        Button b = new Button(ctx, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setMinHeight(dp(50));
        b.setMinimumHeight(dp(50));
        b.setTextColor(primary ? Color.WHITE : accent);
        touch(b,primary ? 0xFF007766 : Color.TRANSPARENT,16);
        pad(b,12,8);
        b.setOnClickListener(v -> click.run());
        return b;
    }
    ImageButton icon(int resource, String desc, Runnable click) {
        ImageButton v = new ImageButton(ctx);
        v.setImageResource(resource);
        v.setContentDescription(desc);
        v.setMinimumWidth(dp(48));
        v.setMinimumHeight(dp(48));
        v.setColorFilter(ink);
        touch(v, Color.TRANSPARENT,24);
        pad(v,12,12);
        v.setOnClickListener(b -> click.run());
        return v;
    }
    EditText field(String hint, int input, int limit) {
        EditText v = new EditText(ctx);
        v.setHint(hint);
        v.setContentDescription(hint);
        v.setTextColor(ink);
        v.setHintTextColor(muted);
        v.setSingleLine(true);
        v.setInputType(input);
        v.setTextSize(16);
        v.setFilters(new InputFilter[] { new InputFilter.LengthFilter(limit) });
        v.setMinHeight(dp(50));
        v.setBackground(rounded(dark ? panel : 0xFFF0F4F5, 15));
        pad(v,14,10);
        v.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return v;
    }
    ListView list() {
        ListView list = new ListView(ctx);
        list.setDivider(new android.graphics.drawable.InsetDrawable(new ColorDrawable(divider),dp(82),0,0,0));
        list.setDividerHeight(1);
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setScrollingCacheEnabled(false);
        list.setClipToPadding(false);
        return list;
    }

    final class Rows extends BaseAdapter {
        long chatId;
        java.util.Set<Long> selected=java.util.Collections.emptySet();
        private final boolean messages;
        private JSONArray data = new JSONArray();
        // A refresh can bind a different holder for the same message. Remember
        // only expanded offsets in the current window (-1 is the reply quote).
        private final LongSparseArray<HashSet<Integer>> expanded=new LongSparseArray<>();
        private long chatListFolder=Long.MIN_VALUE;
        private final SimpleDateFormat hour = new SimpleDateFormat("HH:mm",Locale.getDefault());
        private final SimpleDateFormat day = new SimpleDateFormat("dd.MM",Locale.getDefault());
        private final SimpleDateFormat dayLabel = new SimpleDateFormat("d MMMM",Locale.getDefault());
        private final Runnable ready;
        long readOutbox, unreadStart;
        private long focusedId;
        private final Runnable clearFocus=()->{
            focusedId=0;
            notifyDataSetChanged();
        };
        void focus(long id,View list){
            list.removeCallbacks(clearFocus);
            focusedId=id;
            if(id!=0)list.postDelayed(clearFocus,2300);
        }
        OpenComments openComments;
        OpenComments openReactions;
        InlineButtons.Press openInline;
        float tapX=-1,tapY=-1;
        void captureTap(android.view.MotionEvent e){
            if(e.getActionMasked()==android.view.MotionEvent.ACTION_UP){tapX=e.getRawX();tapY=e.getRawY();}
            else if(e.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)tapX=tapY=-1;
        }
        boolean tap(View row){
            if(!(row.getTag() instanceof Holder) || tapX<0)return false;
            Holder holder=(Holder)row.getTag();
            float x=tapX,y=tapY;
            tapX=tapY=-1;
            if(holder.quoteBox!=null && holder.quoteBox.getVisibility()==View.VISIBLE &&
                    tapText(holder.quoteText,x,y))return true;
            if(tapText(holder.preview,x,y))return true;
            if(holder.richSegments!=null && holder.richSegments.getVisibility()==View.VISIBLE)
                for(TextView view:holder.richViews)if(tapText(view,x,y))return true;
            return false;
        }
        private boolean tapText(TextView target,float x,float y){
            if(target==null || target.getVisibility()!=View.VISIBLE)return false;
            int[] at=new int[2];target.getLocationOnScreen(at);
            x-=at[0];y-=at[1];
            return x>=0 && y>=0 && x<target.getWidth() && y<target.getHeight() && RichText.tap(target,x,y);
        }
        Rows(boolean messages) { this(messages,()->{}); }
        Rows(boolean messages,Runnable ready) { this.messages = messages;this.ready=ready; }
        @Override public int getViewTypeCount(){return messages?2:1;}
        @Override public int getItemViewType(int pos){return getItem(pos).optBoolean("ad")?1:0;}
        void set(JSONArray rows) {
            data=rows;
            for(int i=expanded.size()-1;i>=0;i--)
                if(index(expanded.keyAt(i))<0)expanded.removeAt(i);
            notifyDataSetChanged();
        }
        void setChatListContext(long folder,String query) {
            chatListFolder=query.isEmpty()?folder:Long.MIN_VALUE;
        }
        @Override public int getCount() {return data.length();}
        @Override public JSONObject getItem(int i) {return data.optJSONObject(i);}
        @Override public long getItemId(int i) {return getItem(i).optLong("id");}
        @Override public boolean hasStableIds() {return true;}
        int index(long id) {
            for(int i=0;i<getCount();i++) if(getItemId(i)==id) return i;
            return -1;
        }
        private final class Holder {
            final LinearLayout outer=messages?new LinearLayout(ctx){
                @Override protected void onMeasure(int widthSpec,int heightSpec){
                    int available=MeasureSpec.getSize(widthSpec);
                    if(MeasureSpec.getMode(widthSpec)!=MeasureSpec.UNSPECIFIED && available>0)
                        sizeMessageContent(available);
                    super.onMeasure(widthSpec,heightSpec);
                }
            }:row(),body=col();
            final TextView title,preview,time,count,dateChip,reactionText,commentLink,quoteLabel,quoteToggle;
            final QuotePart quoteText;
            final LinearLayout quoteBox,richSegments;
            final ArrayList<TextView> richViews=new ArrayList<>();
            final Portrait portrait;
            StickerThumb.Preview sticker;
            final GradientDrawable messageBg;
            final GradientDrawable emojiTimeBg;
            final int messageSize;
            InlineButtons keyboard;
            long boundId;
            int thumbWidth,thumbHeight;
            boolean compact,roundThumbnail;
            final float[] corners=new float[8];
            Holder(){
                outer.setTag(this);
                title=text("",messages?13:17,messages?accent:ink,true);
                line(title);
                messageSize=messages?AppSettings.messageSize(ctx):15;
                preview=text("",messageSize,messages?ink:muted,false);
                time=text("",12,muted,false);
                portrait=new Portrait(Ui.this,messages);
                if(messages){
                    outer.setOrientation(LinearLayout.VERTICAL);
                    outer.setGravity(Gravity.CENTER_VERTICAL);
                    count=null;
                    reactionText=new ReactionText(Ui.this,14,accent);
                    dateChip=text("",12,dark?ink:0xff35564f,true);
                    dateChip.setBackground(rounded(dark?0xeb263e48:0xe6ffffff,18));
                    pad(dateChip,12,4);
                    LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(WRAP,WRAP);
                    cp.gravity=Gravity.CENTER_HORIZONTAL;
                    cp.setMargins(0,dp(9),0,dp(10));
                    outer.addView(dateChip,cp);
                    messageBg=rounded(panel,17);
                    emojiTimeBg=rounded(dark?0xeb263e48:0xe6ffffff,9);
                    body.setBackground(messageBg);
                    pad(body,12,6);
                    preview.setLineSpacing(0,1.05f);
                    // A wrap-content column measures its width from non-MATCH_PARENT children.
                    // Let the message and its metadata size the bubble alongside the timestamp.
                    body.addView(title,WRAP,WRAP);
                    quoteBox=col();
                    quoteBox.setBackground(rounded(tint,8));
                    pad(quoteBox,8,5);
                    quoteLabel=text("",13,accent,true);
                    quoteText=new QuotePart(ink);
                    quoteText.setTextSize(Math.max(14,messageSize-1));
                    quoteToggle=quoteButton(quoteText,-1);
                    quoteBox.addView(quoteLabel,WRAP,WRAP);
                    quoteBox.addView(quoteText,WRAP,WRAP);
                    quoteBox.addView(quoteToggle,WRAP,WRAP);
                    body.addView(quoteBox,WRAP,WRAP);
                    body.addView(portrait,dp(218),dp(138));
                    body.addView(preview,WRAP,WRAP);
                    richSegments=col();
                    richSegments.setVisibility(View.GONE);
                    body.addView(richSegments,WRAP,WRAP);
                    body.addView(reactionText,WRAP,WRAP);
                    time.setGravity(Gravity.END);
                    LinearLayout.LayoutParams timeParams=new LinearLayout.LayoutParams(WRAP,WRAP);
                    timeParams.gravity=Gravity.END;
                    body.addView(time,timeParams);
                    commentLink=text("",14,accent,true);
                    commentLink.setGravity(Gravity.CENTER_VERTICAL);
                    commentLink.setMinimumHeight(dp(44));
                    commentLink.setFocusable(false);
                    touch(commentLink,Color.TRANSPARENT,12);
                    body.addView(commentLink,WRAP,WRAP);
                    outer.addView(body,WRAP,WRAP);
                    sizeMessageContent(ctx.getResources().getDisplayMetrics().widthPixels);
                }else{
                    quoteBox=null;quoteText=null;quoteLabel=null;quoteToggle=null;richSegments=null;
                    reactionText=null;
                    commentLink=null;
                    dateChip=null;
                    messageBg=null;
                    emojiTimeBg=null;
                    pad(outer,14,9);
                    outer.setMinimumHeight(dp(76));
                    outer.addView(portrait,dp(54),dp(54));
                    body.setPadding(dp(13),0,dp(8),0);
                    body.addView(title);
                    gap(body,4);
                    line(preview);
                    body.addView(preview);
                    flex(outer,body);
                    LinearLayout right=col();
                    right.setGravity(Gravity.END);
                    right.addView(time,WRAP,WRAP);
                    count=text("",13,Color.WHITE,true);
                    count.setMinWidth(dp(23));
                    count.setGravity(Gravity.CENTER);
                    pad(count,6,2);
                    count.setBackground(rounded(0xFF008574,18));
                    right.addView(new View(ctx),1,dp(5));
                    right.addView(count,WRAP,WRAP);
                    outer.addView(right,WRAP,WRAP);
                }
            }
            private void sizeMessageContent(int available){
                boolean wasCompact=compact;
                compact=available<=dp(400) || ctx.getResources().getConfiguration().fontScale>=1.3f;
                if(wasCompact!=compact){
                    title.setSingleLine(!compact);
                    title.setMaxLines(compact?3:1);
                    title.setEllipsize(TextUtils.TruncateAt.END);
                }
                int room=Math.max(1,available-dp(20)-dp(24));
                int width=Math.min(dp(430),Math.min(room,compact?room:Math.round(available*.74f)));
                if(preview.getMaxWidth()!=width){
                    preview.setMaxWidth(width);
                    title.setMaxWidth(width);
                    reactionText.setMaxWidth(width);
                    commentLink.setMaxWidth(width);
                    quoteText.setMaxWidth(Math.max(1,width-dp(16)));
                    quoteLabel.setMaxWidth(Math.max(1,width-dp(16)));
                    quoteToggle.setMaxWidth(Math.max(1,width-dp(16)));
                    for(TextView view:richViews)view.setMaxWidth(width);
                }
                sizeThumbnail(width);
                if(keyboard!=null){
                    ViewGroup.LayoutParams params=keyboard.getLayoutParams();
                    if(params!=null && params.width!=width){
                        params.width=width;
                        keyboard.setLayoutParams(params);
                    }
                    keyboard.resize(width);
                }
            }
            private void bindSegments(JSONObject item,boolean visible,int color){
                richViews.clear();
                richSegments.removeAllViews();
                ArrayList<int[]> quotes=visible?RichText.expandableQuotes(item):new ArrayList<>();
                richSegments.setVisibility(quotes.isEmpty()?View.GONE:View.VISIBLE);
                if(quotes.isEmpty())return;
                preview.setVisibility(View.GONE);
                String value=item.optString("text","");
                int cursor=0;
                for(int[] range:quotes){
                    int before=range[0];
                    if(before>cursor && value.charAt(before-1)=='\n')before--;
                    if(before>cursor)addSegment(item,cursor,before,false,color);
                    int end=range[1];
                    if(end>range[0] && value.charAt(end-1)=='\n')end--;
                    if(end>range[0])addSegment(item,range[0],end,true,color);
                    cursor=range[1];
                    if(cursor<value.length() && value.charAt(cursor)=='\n')cursor++;
                }
                if(cursor<value.length())addSegment(item,cursor,value.length(),false,color);
            }
            private void addSegment(JSONObject item,int start,int end,boolean quote,int color){
                TextView part=quote?new QuotePart(color):text("",messageSize,color,false);
                part.setLineSpacing(0,1.05f);
                part.setMaxWidth(preview.getMaxWidth());
                RichText.bind(part,RichText.slice(item,start,end),Ui.this);
                richViews.add(part);
                richSegments.addView(part,WRAP,WRAP);
                if(!quote)return;
                TextView toggle=quoteButton((QuotePart)part,start);
                toggle.setPadding(dp(12),0,dp(4),0);
                showQuote(part,toggle,start);
                richSegments.addView(toggle,WRAP,WRAP);
            }
            private TextView quoteButton(QuotePart part,int offset){
                TextView toggle=text("Показать полностью",13,accent,true);
                toggle.setVisibility(View.GONE);
                toggle.setMinHeight(dp(44));
                toggle.setGravity(Gravity.CENTER_VERTICAL);
                toggle.setFocusable(false);
                touch(toggle,Color.TRANSPARENT,8);
                toggle.setOnClickListener(v->{
                    HashSet<Integer> open=expanded.get(boundId);
                    if(open==null){open=new HashSet<>();expanded.put(boundId,open);}
                    if(!open.add(offset))open.remove(offset);
                    if(open.isEmpty())expanded.remove(boundId);
                    showQuote(part,toggle,offset);
                });
                part.toggle=toggle;
                return toggle;
            }
            private final class QuotePart extends TextView {
                TextView toggle;
                QuotePart(int color){
                    super(Ui.this.ctx);
                    setTextSize(messageSize);
                    setTextColor(color);
                }
                @Override protected void onMeasure(int widthSpec,int heightSpec){
                    super.onMeasure(widthSpec,heightSpec);
                    if(toggle!=null)updateToggle(this,toggle);
                }
            }
            private void showQuote(TextView part,TextView toggle,int offset){
                HashSet<Integer> open=expanded.get(boundId);
                boolean expand=open!=null && open.contains(offset);
                part.setMaxLines(expand?Integer.MAX_VALUE:3);
                part.setEllipsize(expand?null:TextUtils.TruncateAt.END);
                toggle.setText(expand?"Свернуть":"Показать полностью");
            }
            private void updateToggle(TextView part,TextView toggle){
                Layout layout=part.getLayout();
                if(layout==null)return;
                int lines=layout.getLineCount();
                boolean clipped=lines>0 && (layout.getEllipsisCount(lines-1)>0 ||
                        layout.getLineEnd(lines-1)<part.length());
                int visibility=lines>3 || clipped?View.VISIBLE:View.GONE;
                if(toggle.getVisibility()!=visibility)toggle.setVisibility(visibility);
            }
            private void sizeThumbnail(int width){
                ViewGroup.LayoutParams params=portrait.getLayoutParams();
                if(params==null)return;
                int w=Math.min(width,dp(218)),h=dp(138);
                if(compact && roundThumbnail){
                    w=h=Math.min(width,dp(180));
                }else if(compact && thumbWidth>0 && thumbHeight>0){
                    float aspect=Math.max(.25f,Math.min(4f,thumbWidth/(float)thumbHeight));
                    w=Math.min(width,dp(260));
                    h=Math.max(1,Math.round(w/aspect));
                    if(h>dp(220)){
                        h=dp(220);
                        w=Math.max(1,Math.round(h*aspect));
                    }
                }
                if(params.width!=w || params.height!=h){
                    params.width=w;params.height=h;
                    portrait.setLayoutParams(params);
                }
            }
        }
        @Override public View getView(int pos, View convert, ViewGroup parent) {
            if(getItemViewType(pos)==1){
                Sponsored ad=convert instanceof Sponsored?(Sponsored)convert:new Sponsored((MainActivity)ctx,ready);
                ad.bind(getItem(pos));
                return ad;
            }
            Holder h=convert==null?new Holder():(Holder)convert.getTag();
            JSONObject item=getItem(pos);
            long millis=item.optLong("date")*1000;
            Date date=new Date(millis);
            String label=item.optString("title");
            String body=item.optString("text");
            if (messages) {
                long id=item.optLong("id");
                boolean choosing=!selected.isEmpty(), checked=choosing && selected.contains(id);
                h.outer.setActivated(checked);
                if(checked)h.outer.setBackgroundColor(dark?0x6650D0B9:0x55008C75);
                else if(!choosing && id!=0 && focusedId==id)h.outer.setBackgroundColor(0x4437BBA2);
                else h.outer.setBackground(null);
                if(h.boundId!=id)h.outer.setTranslationX(0);
                h.boundId=id;
                boolean mine=item.optBoolean("out");
                JSONObject previous=pos>0?getItem(pos-1):null;
                boolean newDay=millis>0 && (previous==null || !day.format(date).equals(day.format(new Date(previous.optLong("date")*1000))));
                boolean firstUnread=id>0 && id==unreadStart;
                boolean grouped=!newDay && !firstUnread && previous!=null && !previous.optBoolean("ad") &&
                    mine==previous.optBoolean("out") && item.optString("sender").equals(previous.optString("sender")) &&
                    item.optLong("date")-previous.optLong("date")<=300;
                h.outer.setPadding(dp(10),dp(grouped?1:6),dp(10),dp(1));
                h.dateChip.setVisibility(newDay || firstUnread?View.VISIBLE:View.GONE);
                if(newDay || firstUnread){
                    String dayText=newDay?(android.text.format.DateUtils.isToday(millis)?"Сегодня":dayLabel.format(date)):"";
                    h.dateChip.setText(firstUnread?(newDay?dayText+" · ":"")+"Непрочитанные":dayText);
                }
                h.outer.setGravity((mine?Gravity.END:Gravity.START)|Gravity.CENTER_VERTICAL);
                java.util.Arrays.fill(h.corners,dp(17));
                int end=mine?4:6;
                h.corners[end]=h.corners[end+1]=dp(5);
                h.messageBg.setCornerRadii(h.corners);
                JSONArray entities=item.optJSONArray("entities");
                boolean canEnlarge=!item.optBoolean("spoiler") && !item.optBoolean("timed") &&
                    !item.optBoolean("ephemeral") && !body.isEmpty();
                int emojiCount=canEnlarge?(item.optBoolean("animatedEmoji")?1:EmojiRuns.count(body,entities)):0;
                boolean largeEmoji=emojiCount>0;
                JSONObject stickerMedia=item.optJSONObject("media");
                JSONObject stickerPreview=stickerMedia==null || chatId==0 || item.optBoolean("spoiler")
                        || item.optBoolean("timed") || item.optBoolean("ephemeral")?null:stickerMedia.optJSONObject("preview");
                boolean graphic=largeEmoji || stickerPreview!=null;
                h.messageBg.setColor(graphic?Color.TRANSPARENT:mine?bubble:panel);
                String sender=item.optString("sender");
                String forward=item.optString("forward");
                String heading=forward.isEmpty()?sender:(sender.isEmpty()?"":sender+"\n")+"Переслано от "+forward;
                h.title.setVisibility(heading.isEmpty() || (grouped && forward.isEmpty())?View.GONE:View.VISIBLE);
                h.title.setText(heading);
                JSONObject reply=item.optJSONObject("reply");
                h.quoteBox.setVisibility(reply==null?View.GONE:View.VISIBLE);
                if(reply==null){
                    h.quoteText.setText("");
                    h.quoteText.setContentDescription(null);
                    h.quoteToggle.setVisibility(View.GONE);
                }
                else {
                    JSONObject quote=reply.optJSONObject("quote");
                    boolean hasQuote=quote!=null && !quote.optString("text").isEmpty();
                    h.quoteLabel.setText(hasQuote && quote.optBoolean("manual")?"Цитата":hasQuote?"Ответ":"Ответ на сообщение");
                    h.quoteText.setVisibility(hasQuote?View.VISIBLE:View.GONE);
                    if(hasQuote){
                        h.showQuote(h.quoteText,h.quoteToggle,-1);
                        RichText.bind(h.quoteText,quote,Ui.this);
                    }else {
                        h.quoteText.setContentDescription(null);
                        h.quoteText.setText("");
                        h.quoteToggle.setVisibility(View.GONE);
                    }
                }
                if(stickerPreview!=null){
                    int side=stickerMedia.optBoolean("animatedEmoji")?80:160;
                    if(h.sticker==null){
                        h.sticker=new StickerThumb.Preview(Ui.this);
                        h.body.addView(h.sticker,h.body.indexOfChild(h.preview),
                                new LinearLayout.LayoutParams(dp(side),dp(side)));
                    }
                    h.sticker.setVisibility(View.VISIBLE);
                    ViewGroup.LayoutParams params=h.sticker.getLayoutParams();
                    if(params.width!=dp(side)){
                        params.width=dp(side);params.height=dp(side);
                        h.sticker.setLayoutParams(params);
                    }
                    JSONObject motion=stickerMedia.optBoolean("animatedEmoji")?null:stickerMedia.optJSONObject("motion");
                    h.sticker.bind(chatId,id,stickerPreview.optLong("file"),
                            motion==null?0:motion.optLong("file"),motion==null?"":motion.optString("format"),
                            largeEmoji?body:stickerMedia.optString("emoji"),body);
                }else if(h.sticker!=null){
                    h.sticker.setVisibility(View.GONE);
                    h.sticker.clear();
                }
                boolean photo=!item.optString("thumb").isEmpty() && !item.optBoolean("spoiler");
                h.thumbWidth=item.optInt("thumbWidth");
                h.thumbHeight=item.optInt("thumbHeight");
                h.roundThumbnail=stickerMedia!=null && "videoNote".equals(stickerMedia.optString("kind"));
                h.sizeThumbnail(h.preview.getMaxWidth());
                h.portrait.setVisibility(photo?View.VISIBLE:View.GONE);
                if(photo)h.portrait.bind(item);
                h.preview.setTextColor(item.optJSONObject("media")!=null ? accent : ink);
                h.preview.setVisibility(stickerPreview==null?View.VISIBLE:View.GONE);
                h.preview.setTextSize(largeEmoji?(emojiCount==1?54:emojiCount==2?42:34):h.messageSize);
                h.bindSegments(item,stickerPreview==null,item.optJSONObject("media")!=null?accent:ink);
                if(h.preview.getVisibility()!=View.VISIBLE){
                    h.preview.setContentDescription(null);
                    h.preview.setText("");
                }else if(entities!=null && entities.length()!=0)RichText.bind(h.preview,item,Ui.this);
                else {h.preview.setContentDescription(null);h.preview.setText(body);}
                String state=item.optBoolean("failed")?"Не отправлено · ":item.optBoolean("pending")?"Отправка · ":
                        item.optBoolean("edited")?"изм. · ":"";
                if(item.optBoolean("album")){
                    int progress=item.optInt("uploadProgress",-1);
                    if(item.optBoolean("pending") && !item.optBoolean("failed") && progress<100)
                        state=progress<0?"Загрузка · ":"Загрузка "+progress+"% · ";
                    else state="Альбом · "+state;
                }
                h.time.setBackground(graphic?h.emojiTimeBg:null);
                pad(h.time,graphic?6:0,graphic?2:0);
                h.time.setTextColor(item.optBoolean("failed")?warning:graphic?ink:mine?(dark?0xffabdfd3:0xff326e60):muted);
                String check=mine && !item.optBoolean("pending")?(readOutbox>=item.optLong("id")?"  ✓✓":"  ✓"):"";
                h.time.setText((checked?"☑ ":"")+(item.optBoolean("pinned")?"📌 ":"")+state+hour.format(date)+check);
                h.time.setContentDescription(checked?"Выбрано · "+h.time.getText():null);
                boolean canDiscuss=!choosing && openComments!=null && !item.isNull("comments");
                h.commentLink.setVisibility(canDiscuss?View.VISIBLE:View.GONE);
                if(canDiscuss){
                    int count=item.optInt("comments");
                    h.commentLink.setText(count>0?"Комментарии · "+count:"Комментарии");
                    h.commentLink.setOnClickListener(v->openComments.accept(item.optLong("id")));
                }else h.commentLink.setOnClickListener(null);
                CharSequence reactions=Reactions.summary(h.reactionText,item.optJSONArray("reactions"));
                h.reactionText.setText(reactions);
                h.reactionText.setVisibility(reactions.length()==0?View.GONE:View.VISIBLE);
                h.reactionText.setOnClickListener(choosing || openReactions==null || reactions.length()==0?null:
                        v->openReactions.accept(item.optLong("id")));
                h.reactionText.setClickable(!choosing && openReactions!=null && reactions.length()>0);
                h.reactionText.setMinimumHeight(openReactions==null?0:dp(44));
                JSONArray keyboard=choosing || item.optBoolean("ephemeral") || item.optBoolean("timed")
                        || item.optBoolean("pending")?null:item.optJSONArray("inlineKeyboard");
                if(openInline!=null && keyboard!=null && keyboard.length()>0 && h.keyboard==null){
                    int width=h.preview.getMaxWidth();
                    h.keyboard=new InlineButtons(Ui.this,openInline,width);
                    h.outer.addView(h.keyboard,width,WRAP);
                }
                if(h.keyboard!=null)h.keyboard.bind(id,keyboard);
            } else {
                h.portrait.bind(item);
                boolean secret=item.optInt("secret")!=0;
                h.title.setTextColor(secret?accent:ink);
                if(Boolean.TRUE.equals(ChatPins.state(item,chatListFolder)))label="📌  "+label;
                h.title.setText(item.optBoolean("bot")?label+" · Бот":label);
                h.preview.setText(body.isEmpty()?"Нет сообщений":body);
                h.time.setText(millis==0?"":android.text.format.DateUtils.isToday(millis)?hour.format(date):day.format(date));
                int unread=item.optInt("unread");
                h.time.setTextColor(unread>0?accent:muted);
                h.count.setVisibility(unread>0?View.VISIBLE:View.INVISIBLE);
                h.count.setText(unread>999?"999+":Integer.toString(unread));
            }
            return h.outer;
        }
    }

    interface OpenComments {
        void accept(long messageId);
    }
}
