package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.LeadingMarginSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.widget.TextView;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import android.text.style.ForegroundColorSpan;
import org.json.JSONArray;
import org.json.JSONObject;

final class RichText {
    private RichText() {}

    static boolean safeUrl(String value) {
        if (value == null || value.length() > 8192) return false;
        for (int i = 0; i < value.length(); i++)
            if (Character.isISOControl(value.charAt(i)) || Character.isWhitespace(value.charAt(i))) return false;
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            return ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getPort() <= 65535;
        } catch (Exception e) { return false; }
    }

    static void openWebUrl(Context context,String url){
        if(!safeUrl(url))return;
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch(ActivityNotFoundException | SecurityException ignored){}
    }

    private static final class Link {
        final String url;
        Link(String url) { this.url = url; }
    }

    static class EmojiImage extends ReplacementSpan {
        final String id;
        private final RectF bounds=new RectF();
        private PorterDuffColorFilter tint;
        private int tintColor;
        final java.lang.ref.WeakReference<TextView> view;
        EmojiImage(TextView view,String id){this.view=new java.lang.ref.WeakReference<>(view);this.id=id;}
        @Override public int getSize(Paint paint,CharSequence text,int start,int end,Paint.FontMetricsInt fm){
            return Math.max(1,(int)Math.ceil(paint.getTextSize()));
        }
        @Override public void draw(Canvas canvas,CharSequence text,int start,int end,float x,int top,int y,int bottom,Paint paint){
            TextView target=view.get();
            EmojiThumb.Image image=target==null?null:EmojiThumb.get(target,id);
            if(image==null){canvas.drawText(text,start,end,x,y,paint);return;}
            float size=getSize(paint,text,start,end,null);
            float imageTop=y+(paint.ascent()+paint.descent()-size)/2;
            bounds.set(x,imageTop,x+size,imageTop+size);
            ColorFilter previous=paint.getColorFilter();
            if(image.repaint){
                if(tint==null || tintColor!=paint.getColor()){
                    tintColor=paint.getColor();
                    tint=new PorterDuffColorFilter(tintColor,PorterDuff.Mode.SRC_IN);
                }
                paint.setColorFilter(tint);
            }
            try{canvas.drawBitmap(image.current(),null,bounds,paint);}
            finally{if(image.repaint)paint.setColorFilter(previous);}
        }
    }
    static boolean hasEmoji(TextView view,String id){
        CharSequence value=view.getText();
        if(!(value instanceof Spanned))return false;
        Spanned text=(Spanned)value;
        for(EmojiImage image:text.getSpans(0,text.length(),EmojiImage.class))if(image.id.equals(id))return true;
        return false;
    }

    private static final class DeferredEmoji {
        final String id;
        DeferredEmoji(String id){this.id=id;}
    }

    private static void revealEmoji(TextView view,Spannable text){
        for(DeferredEmoji emoji:text.getSpans(0,text.length(),DeferredEmoji.class)){
            int start=text.getSpanStart(emoji),end=text.getSpanEnd(emoji);
            if(text.getSpans(start,end,Hidden.class).length!=0)continue;
            text.removeSpan(emoji);
            text.setSpan(new EmojiImage(view,emoji.id),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static final class Hidden extends ReplacementSpan {
        final int group;
        Hidden(int group) { this.group = group; }
        @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            return (int)Math.ceil(paint.measureText(text, start, end));
        }
        @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                                   float x, int top, int y, int bottom, Paint paint) {
            int color = paint.getColor();
            paint.setColor((color & 0x00ffffff) | 0x99000000);
            canvas.drawRoundRect(x, top + 2, x + paint.measureText(text, start, end), bottom - 2, 4, 4, paint);
            paint.setColor(color);
        }
    }

    private static void span(SpannableString text, Object span, int start, int end) {
        text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static final class QuoteMargin implements LeadingMarginSpan {
        final int margin,stroke,color;
        QuoteMargin(TextView view,Ui ui){
            float density=view.getResources().getDisplayMetrics().density;
            margin=Math.max(1,Math.round(12*density));
            stroke=Math.max(1,Math.round(3*density));
            color=ui==null?0xff007766:ui.accent;
        }
        @Override public int getLeadingMargin(boolean first){return margin;}
        @Override public void drawLeadingMargin(Canvas canvas,Paint paint,int x,int dir,int top,
                int baseline,int bottom,CharSequence text,int start,int end,boolean first,Layout layout){
            int previous=paint.getColor();
            paint.setColor(color);
            canvas.drawRect(Math.min(x,x+dir*stroke),top,Math.max(x,x+dir*stroke),bottom,paint);
            paint.setColor(previous);
        }
    }

    static ArrayList<int[]> expandableQuotes(JSONObject item){
        ArrayList<int[]> ranges=new ArrayList<>();
        String text=item.optString("text","");
        JSONArray entities=item.optJSONArray("entities");
        if(entities==null)return ranges;
        for(int i=0;i<entities.length();i++){
            JSONObject entity=entities.optJSONObject(i);
            JSONObject type=entity==null?null:entity.optJSONObject("type");
            if(type==null || !"textEntityTypeExpandableBlockQuote".equals(type.optString("@type")))continue;
            int start=entity.optInt("offset",-1),length=entity.optInt("length",0);
            if(start<0 || length<=0 || start>text.length() || length>text.length()-start)continue;
            int end=start+length;
            if((start>0 && Character.isLowSurrogate(text.charAt(start))) ||
                    (end<text.length() && Character.isLowSurrogate(text.charAt(end))))continue;
            ranges.add(new int[]{start,end});
        }
        Collections.sort(ranges,(a,b)->Integer.compare(a[0],b[0]));
        ArrayList<int[]> merged=new ArrayList<>();
        for(int[] range:ranges){
            if(!merged.isEmpty() && range[0]<merged.get(merged.size()-1)[1])
                merged.get(merged.size()-1)[1]=Math.max(merged.get(merged.size()-1)[1],range[1]);
            else merged.add(range);
        }
        return merged;
    }

    // Keep formatting, including spoilers, when a message is split around a quote.
    static JSONObject slice(JSONObject item,int start,int end){
        String value=item.optString("text","");
        JSONArray result=new JSONArray(),entities=item.optJSONArray("entities");
        if(entities!=null)for(int i=0;i<entities.length();i++){
            JSONObject entity=entities.optJSONObject(i);
            if(entity==null)continue;
            int offset=entity.optInt("offset",-1),length=entity.optInt("length",0);
            if(offset<0 || length<=0 || offset>value.length() || length>value.length()-offset)continue;
            int from=Math.max(start,offset),to=Math.min(end,offset+length);
            JSONObject type=entity.optJSONObject("type");
            if(from>=to || type==null)continue;
            if(from!=offset || to!=offset+length){
                String kind=type.optString("@type");
                if(kind.equals("textEntityTypeUrl") || kind.equals("textEntityTypeTextUrl")
                        || kind.equals("textEntityTypeCustomEmoji"))continue;
            }
            result.put(Native.obj("offset",from-start,"length",to-from,"type",type));
        }
        return Native.obj("text",value.substring(start,end),"entities",result);
    }

    static void bind(TextView view, JSONObject item, Ui ui) {
        String value = item == null ? "" : item.optString("text", "");
        SpannableString result = new SpannableString(value);
        JSONArray entities = item == null ? null : item.optJSONArray("entities");
        ArrayList<int[]> hidden = new ArrayList<>();
        if (entities != null) for (int i = 0; i < entities.length(); i++) {
            JSONObject entity = entities.optJSONObject(i);
            if (entity == null) continue;
            int start = entity.optInt("offset", -1), length = entity.optInt("length", 0);
            if (start < 0 || length <= 0 || start > value.length() || length > value.length() - start) continue;
            int end = start + length;
            // TDLib offsets count UTF-16 code units, as Android spans do.
            if ((start > 0 && Character.isLowSurrogate(value.charAt(start))) ||
                    (end < value.length() && Character.isLowSurrogate(value.charAt(end)))) continue;
            JSONObject type = entity.optJSONObject("type");
            if (type == null) continue;
            switch (type.optString("@type")) {
                case "textEntityTypeCustomEmoji":
                    String emojiId=type.optString("custom_emoji_id","");
                    if(!emojiId.isEmpty() && !emojiId.equals("0"))span(result,new DeferredEmoji(emojiId),start,end);
                    break;
                case "textEntityTypeBold": span(result, new StyleSpan(Typeface.BOLD), start, end); break;
                case "textEntityTypeItalic": span(result, new StyleSpan(Typeface.ITALIC), start, end); break;
                case "textEntityTypeCode":
                case "textEntityTypePre":
                case "textEntityTypePreCode": span(result, new TypefaceSpan("monospace"), start, end); break;
                case "textEntityTypeUnderline": span(result, new UnderlineSpan(), start, end); break;
                case "textEntityTypeStrikethrough": span(result, new StrikethroughSpan(), start, end); break;
                case "textEntityTypeBlockQuote":
                case "textEntityTypeExpandableBlockQuote":
                    span(result, new QuoteMargin(view,ui), start, end); break;
                case "textEntityTypeSpoiler": hidden.add(new int[]{start, end}); break;
                case "textEntityTypeUrl":
                case "textEntityTypeTextUrl":
                    String url = "textEntityTypeUrl".equals(type.optString("@type"))
                            ? value.substring(start, end) : type.optString("url", "");
                    if (safeUrl(url)) {
                        span(result, new Link(url), start, end);
                        if(ui!=null)span(result,new ForegroundColorSpan(ui.accent),start,end);
                        span(result, new UnderlineSpan(), start, end);
                    }
                    break;
            }
        }
        // Merge overlaps so nested spoilers cannot expose one another.
        Collections.sort(hidden,(a,b)->Integer.compare(a[0],b[0]));
        for (int i = 0; i < hidden.size();) {
            int start = hidden.get(i)[0], end = hidden.get(i++)[1];
            while (i < hidden.size() && hidden.get(i)[0] < end) end = Math.max(end, hidden.get(i++)[1]);
            // Short spans allow soft wrapping without drawing even color emoji under the mask.
            int group = start;
            while (start < end) {
                int next = start;
                while (next < end && next - start < 8 && value.charAt(next) != '\n')
                    next += Character.charCount(value.codePointAt(next));
                if (next != start) span(result, new Hidden(group), start, next);
                start = next == start ? start + 1 : next;
            }
        }
        revealEmoji(view,result);
        view.setContentDescription(hidden.isEmpty()?null:"Сообщение со скрытым текстом");
        // A static layout honors maxLines and ellipsizing for collapsed quotes.
        view.setText(result, TextView.BufferType.NORMAL);
    }

    /** Coordinates are local to the TextView. Call only for a completed tap. */
    private static boolean contains(Layout layout, Spannable text, Object span, float x, float y) {
        int start = text.getSpanStart(span), end = text.getSpanEnd(span);
        if (start < 0 || end <= start) return false;
        Path path = new Path();
        layout.getSelectionPath(start, end, path);
        Region region = new Region();
        region.setPath(path, new Region(0, 0, layout.getWidth(), layout.getHeight()));
        return region.contains((int)x, (int)y);
    }

    static boolean tap(TextView view, float x, float y) {
        CharSequence chars = view.getText();
        Layout layout = view.getLayout();
        if (!(chars instanceof Spanned) || layout == null) return false;
        x = x - view.getTotalPaddingLeft() + view.getScrollX();
        y = y - view.getTotalPaddingTop() + view.getScrollY();
        if (y < 0 || y >= layout.getHeight()) return false;
        int line = layout.getLineForVertical((int)y);
        if (x < layout.getLineLeft(line) || x >= layout.getLineRight(line)) return false;
        int offset = layout.getOffsetForHorizontal(line, x);
        Spannable text = chars instanceof Spannable?(Spannable)chars:new SpannableString(chars);
        Hidden[] spoilers = text.getSpans(offset, offset, Hidden.class);
        for (Hidden spoiler : spoilers) {
            if (contains(layout, text, spoiler, x, y)) {
                for (Hidden part : text.getSpans(0, text.length(), Hidden.class))
                    if (part.group == spoiler.group) text.removeSpan(part);
                revealEmoji(view,text);
                if(!(chars instanceof Spannable))view.setText(text,TextView.BufferType.NORMAL);
                if(text.getSpans(0,text.length(),Hidden.class).length==0)view.setContentDescription(null);
                view.invalidate();
                view.requestLayout();
                return true;
            }
        }
        for (Link link : text.getSpans(offset, offset, Link.class)) {
            if (!contains(layout, text, link, x, y)) continue;
            new AlertDialog.Builder(view.getContext()).setTitle("Открыть ссылку?")
                    .setMessage(link.url).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton("Открыть",(dialog,which)->openWebUrl(view.getContext(),link.url)).show();
            return true;
        }
        return false;
    }
}
