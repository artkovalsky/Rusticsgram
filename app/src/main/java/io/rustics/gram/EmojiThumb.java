package io.rustics.gram;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small process cache. All state except bitmap decoding is confined to the main thread. */
final class EmojiThumb {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService decoder=Executors.newSingleThreadExecutor();
    static final class Image {
        final boolean repaint;
        private final Bitmap poster;
        private final ReactionFrames strip;
        Image(Bitmap poster,ReactionFrames strip,boolean repaint){
            this.poster=poster;this.strip=strip;this.repaint=repaint;
        }
        Bitmap current(){return strip==null?poster:strip.current();}
    }

    private static final LruCache<String,Image> cache=new LruCache<String,Image>(2*1024*1024){
        protected int sizeOf(String key,Image image){return image.poster.getByteCount();}
    };
    private static final LinkedHashMap<String,Request> requests=new LinkedHashMap<>();
    private static final LruCache<String,Image> frames=new LruCache<String,Image>(3*1024*1024){
        protected int sizeOf(String key,Image image){return image.strip.bytes();}
    };
    private static final LruCache<String,Long> stillOnly=new LruCache<>(128);
    private static final LruCache<String,Long> missing=new LruCache<>(128);
    private static final long RETRY_MS=30000;
    private static long serial;
    private static int active, epoch=-1;
    private static Native client;
    private static final class Request {
        final String id; final long token; final int epoch;
        final boolean reaction,animate;
        boolean started, decoding, repaint, staticAsset;
        volatile boolean cancelled,posterOnly;
        final ArrayList<WeakReference<TextView>> views=new ArrayList<>();
        Request(String id,long token,int epoch,boolean reaction,boolean animate){
            this.id=id;this.token=token;this.epoch=epoch;
            this.reaction=reaction;this.animate=animate;
        }
        boolean motion(){return animate && !posterOnly;}
        boolean needed(){
            if(!animate)return true;
            boolean inline=false;
            for(WeakReference<TextView> ref:views){
                TextView view=ref.get();
                if(view instanceof ReactionText && ((ReactionText)view).holds(id))return true;
                if(view!=null && !(view instanceof ReactionText) && view.isAttachedToWindow()
                        && view.isShown() && RichText.hasEmoji(view,id)
                        && view.getLocalVisibleRect(new android.graphics.Rect()))inline=true;
            }
            // Text and reactions share a request by id. Once only text needs it,
            // keep the download but stop decoding animated frames.
            if(inline)posterOnly=true;
            return inline;
        }
        boolean visible(){
            boolean any=false;
            for(Iterator<WeakReference<TextView>> it=views.iterator();it.hasNext();){
                TextView v=it.next().get();
                if(v==null || !v.isAttachedToWindow() || !v.isShown() || !RichText.hasEmoji(v,id))it.remove(); else any=true;
            }
            return any;
        }
    }
    static void reset(){
        for(Request request:requests.values())request.cancelled=true;
        frames.evictAll();stillOnly.evictAll();
        epoch=-1; client=null; active=0; requests.clear(); cache.evictAll(); missing.evictAll(); serial++;
        ReactionText.refresh();
    }
    static void cancelInactive(){
        for(Request request:requests.values()){
            if(request.cancelled || request.needed())continue;
            request.cancelled=true;
            if(request.started && !request.decoding && client!=null)
                client.submit(Native.obj("cmd","cancelEmojiMotion","token",request.token));
        }
    }

    static Image get(TextView view,String id){
        Native n=Native.get(view.getContext());
        if(epoch!=n.epoch() || client!=n){reset();epoch=n.epoch();client=n;}
        Image bitmap=cache.get(id);
        if(!view.isAttachedToWindow() || !view.isShown())return bitmap;
        ReactionText reaction=view instanceof ReactionText?(ReactionText)view:null;
        Long still=stillOnly.get(id);
        boolean animate=reaction!=null && (still==null || android.os.SystemClock.uptimeMillis()>=still)
                && reaction.reserve(id);
        if(animate){
            Image strip=frames.get(id);
            if(strip!=null){
                reaction.scheduleFrame();
                return strip;
            }
        }else if(bitmap!=null)return bitmap;
        Long retryAt=missing.get(id);
        if(retryAt!=null){
            if(!animate && android.os.SystemClock.uptimeMillis()<retryAt)return null;
            missing.remove(id);
        }
        Request request=requests.get(id);
        if(request==null){
            if(requests.size()>=64)return bitmap;
            request=new Request(id,++serial,epoch,reaction!=null,animate);requests.put(id,request);
        }
        boolean found=false;
        for(WeakReference<TextView> ref:request.views)if(ref.get()==view){found=true;break;}
        if(!found)request.views.add(new WeakReference<>(view));
        pump();
        return bitmap;
    }
    private static void pump(){
        if(client==null)return;
        Iterator<Request> it=requests.values().iterator();
        while(it.hasNext() && active<2){
            Request r=it.next();
            if(r.started)continue;
            if(!r.visible()){it.remove();continue;}
            if(r.cancelled || !r.needed()){it.remove();invalidate(r);continue;}
            r.started=true;active++;
            boolean motion=r.motion();
            client.submit(Native.obj("cmd","emojiThumb","emoji",r.id,"token",r.token,
                    "reaction",r.reaction && !r.posterOnly,"animate",motion));
            main.postDelayed(()->{
                if(r.decoding || requests.get(r.id)!=r)return;
                if(motion && !r.cancelled)client.submit(Native.obj("cmd","cancelEmojiMotion","token",r.token));
                finish(r,null,null);
            },30000);
        }
    }
    static void deliver(JSONObject event){
        String id=event.optString("emoji"), path=event.optString("path");
        String format=event.optString("format");
        Request r=requests.get(id);
        if(r==null || !r.started || r.decoding || r.token!=event.optLong("token") || r.epoch!=epoch)return;
        if(event.optBoolean("cancelled") || !r.needed())r.cancelled=true;
        if(path.isEmpty() || r.cancelled || !r.visible()){finish(r,null,null);return;}
        r.repaint=event.optBoolean("repaint");
        r.staticAsset="image".equals(format) || "stickerFormatWebp".equals(format);
        r.decoding=true;
        decoder.execute(()->{
            Bitmap result=null;
            ReactionFrames strip=null;
            try{
                boolean webm="stickerFormatWebm".equals(format);
                if(r.motion())strip=ReactionFrames.load(path,format,true,()->r.cancelled || r.posterOnly);
                if(webm && strip==null && !r.motion() && !r.cancelled)
                    strip=ReactionFrames.load(path,format,false,()->r.cancelled);
                if(!r.cancelled){
                    // The plain video poster lacks the separate WebM alpha channel.
                    // On failure let the next static request try Telegram's thumbnail.
                    result=strip!=null?strip.poster():webm?null:decode(path,format);
                    if(strip!=null && (!r.motion() || result==null || !strip.animated()))strip=null;
                }
            }catch(RuntimeException | OutOfMemoryError ignored){}
            Bitmap poster=result;
            ReactionFrames motion=strip;
            main.post(()->finish(r,poster,motion));
        });
    }
    // Call on a background thread: file I/O and media decoding can be expensive.
    static Bitmap decode(String path,String format){
        return decode(path,format,131072,128);
    }

    static Bitmap decode(String path,String format,int byteLimit,int edge){
        try {
            File file=new File(path);
            if(!file.isFile() || file.length()<=0 || file.length()>byteLimit)return null;
            if("stickerFormatTgs".equals(format))return StickerMotion.poster(StickerMotion.readTgs(path),edge);
            if("stickerFormatWebm".equals(format))return decodeVideo(path,edge);
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(path,bounds);
            if(bounds.outWidth<=0 || bounds.outHeight<=0 || bounds.outWidth>4096 || bounds.outHeight>4096)return null;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=1;
            while(bounds.outWidth/opts.inSampleSize>edge || bounds.outHeight/opts.inSampleSize>edge)opts.inSampleSize*=2;
            return BitmapFactory.decodeFile(path,opts);
        } catch(Exception ignored) { return null; }
    }
    private static Bitmap decodeVideo(String path,int edge){
        if(android.os.Build.VERSION.SDK_INT<27)return null;
        android.media.MediaMetadataRetriever video=new android.media.MediaMetadataRetriever();
        try {
            video.setDataSource(path);
            int width=Integer.parseInt(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height=Integer.parseInt(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if(width<=0 || height<=0 || width>4096 || height>4096)return null;
            return video.getScaledFrameAtTime(0,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,edge,edge);
        } finally { try {video.release();}catch(Exception ignored){} }
    }
    private static void finish(Request r,Bitmap bitmap,ReactionFrames strip){
        if(requests.get(r.id)!=r || r.epoch!=epoch)return;
        requests.remove(r.id);active--;
        if(r.visible() && !r.cancelled){
            if(r.motion() && strip==null){
                if(r.staticAsset && bitmap!=null)stillOnly.put(r.id,Long.MAX_VALUE);
                else {
                    long retryAt=android.os.SystemClock.uptimeMillis()+RETRY_MS;
                    stillOnly.put(r.id,retryAt);
                    main.postDelayed(()->{
                        if(r.epoch!=epoch || !Long.valueOf(retryAt).equals(stillOnly.get(r.id)))return;
                        stillOnly.remove(r.id);
                        ReactionText.retry(r.id);
                    },RETRY_MS);
                }
                ReactionText.staticOnly(r.id);
            }
            if(strip!=null && r.motion())frames.put(r.id,new Image(bitmap,strip,r.repaint));
            if(bitmap==null && !r.animate){
                long retryAt=android.os.SystemClock.uptimeMillis()+RETRY_MS;
                missing.put(r.id,retryAt);
                main.postDelayed(()->{
                    if(r.epoch!=epoch || !Long.valueOf(retryAt).equals(missing.get(r.id)))return;
                    missing.remove(r.id);
                    for(WeakReference<TextView> ref:r.views){
                        TextView v=ref.get();
                        if(v!=null && v.isAttachedToWindow() && v.isShown() && RichText.hasEmoji(v,r.id))v.invalidate();
                    }
                },RETRY_MS);
            }else if(bitmap!=null)cache.put(r.id,new Image(bitmap,null,r.repaint));
        }
        invalidate(r);
        pump();
    }
    private static void invalidate(Request r){
        for(WeakReference<TextView> ref:r.views){TextView v=ref.get();if(v!=null && v.isAttachedToWindow())v.invalidate();}
    }
}
