package io.rustics.gram;

import android.graphics.Rect;
import android.text.Spanned;
import android.view.View;
import android.view.ViewParent;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.WeakHashMap;

/** Only reaction labels animate. A recycled row must release its share of the frame budget. */
final class ReactionText extends TextView {
    private static final int LIMIT=4;
    private static final WeakHashMap<ReactionText,Boolean> views=new WeakHashMap<>();
    private static final WeakHashMap<ViewParent,Boolean> movingLists=new WeakHashMap<>();
    private static final Runnable changed=ReactionText::refresh;
    private static boolean scrolling;
    private static int active;
    private final HashSet<String> playing=new HashSet<>();
    private final Rect visible=new Rect();
    private boolean scheduled;
    private final Runnable tick=()->{
        scheduled=false;
        if(!playing.isEmpty() && available())invalidate();
        else release();
    };

    ReactionText(Ui ui,int size,int color){
        super(ui.ctx);
        setTextSize(size);
        setTextColor(color);
    }

    private boolean available(){
        return !scrolling && !MotionSettings.blocked() && !movingLists.containsKey(getParent()) && isAttachedToWindow()
                && isShown() && hasWindowFocus() && getWindowVisibility()==VISIBLE
                && getLocalVisibleRect(visible);
    }

    boolean reserve(String id){
        if(!available())return false;
        if(playing.contains(id))return true;
        if(active>=LIMIT)return false;
        playing.add(id);
        active++;
        return true;
    }

    boolean holds(String id){return playing.contains(id) && available();}

    void scheduleFrame(){
        if(!scheduled){scheduled=true;postDelayed(tick,84);}
    }

    private void release(){
        if(playing==null || playing.isEmpty())return;
        active-=playing.size();
        playing.clear();
        released();
    }

    private void released(){
        if(playing.isEmpty()){
            removeCallbacks(tick);
            scheduled=false;
        }
        EmojiThumb.cancelInactive();
        wake();
    }

    static void staticOnly(String id){
        boolean removed=false;
        for(ReactionText view:views.keySet()){
            if(view.playing.remove(id)){active--;removed=true;}
        }
        if(removed)wake();
    }

    private static void wake(){
        for(ReactionText view:views.keySet())view.invalidate();
    }

    static void retry(String id){
        for(ReactionText view:views.keySet())
            if(view.available() && RichText.hasEmoji(view,id))view.invalidate();
    }

    static void refresh(){
        for(ReactionText view:new ArrayList<>(views.keySet()))view.release();
        wake();
    }

    static void scrolling(boolean moving){
        if(moving==scrolling)return;
        scrolling=moving;
        refresh();
    }

    static void scrolling(ViewParent list,boolean moving){
        if(moving)movingLists.put(list,true);
        else movingLists.remove(list);
        for(ReactionText view:views.keySet())if(view.getParent()==list){
            if(moving)view.release();
            view.invalidate();
        }
    }

    private void watch(CharSequence text){
        boolean custom=text instanceof Spanned && ((Spanned)text)
                .nextSpanTransition(-1,text.length(),RichText.EmojiImage.class)<text.length();
        if(custom){
            views.put(this,true);
            MotionSettings.watch(getContext(),changed);
        }else if(views.remove(this)!=null && views.isEmpty())MotionSettings.unwatch(changed);
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        watch(getText());
    }

    @Override protected void onDetachedFromWindow(){
        release();
        watch(null);
        super.onDetachedFromWindow();
    }

    @Override protected void onTextChanged(CharSequence value,int start,int before,int count){
        super.onTextChanged(value,start,before,count);
        if(playing!=null && !playing.isEmpty()){
            int previous=playing.size();
            java.util.Iterator<String> ids=playing.iterator();
            while(ids.hasNext())if(!RichText.hasEmoji(this,ids.next()))ids.remove();
            if(previous!=playing.size()){
                active-=previous-playing.size();
                released();
            }
        }
        if(isAttachedToWindow())watch(value);
    }

    @Override protected void onVisibilityChanged(View changed,int visibility){
        super.onVisibilityChanged(changed,visibility);
        if(visibility!=VISIBLE)release();
    }

    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        if(visibility!=VISIBLE)release();
        else invalidate();
    }

    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused)release();
        else if(views.containsKey(this)){MotionSettings.refresh();invalidate();}
    }
}
