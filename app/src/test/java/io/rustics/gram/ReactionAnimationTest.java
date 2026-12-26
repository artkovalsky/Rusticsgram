package io.rustics.gram;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.MediaMetadataRetriever;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowMediaMetadataRetriever;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.shadows.ShadowView;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ReactionAnimationTest {
    @Rule public TemporaryFolder files=new TemporaryFolder();
    private static final String ID="5700000000000000001";
    private ActivityController<ScreenTest.OfflineActivity> controller;
    private MainActivity host;
    private TextView view;
    private float scale;

    @Before public void setup(){
        controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        host=controller.get();
        scale=Settings.Global.getFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        Settings.Global.putFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        EmojiThumb.reset();
        ArrayList<JSONObject> types=new ArrayList<>();
        types.add(obj("@type","reactionTypeCustomEmoji","custom_emoji_id",ID));
        view=(TextView)Reactions.rows(host,types,new String[]{" ✓"}).getView(0,null,new ListView(host));
        host.setContentView(view);
        controller.visible().windowFocusChanged(true);
        ShadowLooper.idleMainLooper();
        Object info=ReflectionHelpers.getField(view,"mAttachInfo");
        ReflectionHelpers.setField(info,"mWindowVisibility",View.VISIBLE);
        view.layout(0,0,320,64);
    }

    @After public void finish(){
        AppSettings.preferences(host).edit().remove("accessibility.reduceMotion").apply();
        saver(false);
        Settings.Global.putFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,scale);
        controller.pause().stop().destroy();
        EmojiThumb.reset();
    }

    private static Bitmap image(TextView view,String id){
        EmojiThumb.Image image=EmojiThumb.get(view,id);
        return image==null?null:image.current();
    }

    private Object request(){
        Map<String,?> requests=ReflectionHelpers.getStaticField(EmojiThumb.class,"requests");
        return requests.get(ID);
    }

    private void deliver(File file,String format) throws Exception {
        deliver(file,format,false);
    }

    private void deliver(File file,String format,boolean repaint) throws Exception {
        Object request=request();
        assertNotNull(request);
        long token=ReflectionHelpers.getField(request,"token");
        EmojiThumb.deliver(obj("emoji",ID,"token",token,"path",file.getAbsolutePath(),"format",format,"repaint",repaint));
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(request()!=null && System.nanoTime()<end){
            Thread.sleep(10);
            ShadowLooper.idleMainLooper();
        }
        assertNull(request());
    }

    private void saver(boolean value){
        Shadow.<ShadowPowerManager>extract(host.getSystemService(PowerManager.class)).setIsPowerSaveMode(value);
        host.sendBroadcast(new Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
        ShadowLooper.idleMainLooper();
    }

    @Test public void scrollingAndReducedMotionKeepAStillImageAndReleaseTheSlot() throws Exception {
        assertNull(image(view,ID));
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        assertNotNull(image(view,ID));
        MotionSettings.scrolling(true);
        try {
            assertStill();
        } finally {MotionSettings.scrolling(false);}
        assertAnimated();
        AppSettings.preferences(host).edit().putBoolean("accessibility.reduceMotion",true).apply();
        assertStill();
        AppSettings.preferences(host).edit().remove("accessibility.reduceMotion").apply();
        assertAnimated();
        Settings.Global.putFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,0f);
        assertStill();
        Settings.Global.putFloat(host.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        assertAnimated();
        view.setText("👍");
        assertEquals(0,(int)ReflectionHelpers.getStaticField(ReactionText.class,"active"));
    }

    private void assertStill(){
        ShadowLooper.idleMainLooper();
        Bitmap still=image(view,ID);
        assertNotNull(still);
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        assertSame(still,image(view,ID));
        assertEquals(0,(int)ReflectionHelpers.getStaticField(ReactionText.class,"active"));
    }

    private void assertAnimated(){
        ShadowLooper.idleMainLooper();
        Bitmap frame=image(view,ID);
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        assertNotSame(frame,image(view,ID));
    }

    @Test public void savingPowerFromFirstDisplayDoesNotFetchMotionOrPoisonTheNextTry() throws Exception {
        saver(true);
        assertNull(image(view,ID));
        Object still=request();
        assertTrue((boolean)ReflectionHelpers.getField(still,"reaction"));
        assertFalse((boolean)ReflectionHelpers.getField(still,"animate"));
        long token=ReflectionHelpers.getField(still,"token");
        EmojiThumb.deliver(obj("emoji",ID,"token",token,"path",""));
        saver(false);
        assertNull(image(view,ID));
        assertTrue((boolean)ReflectionHelpers.getField(request(),"animate"));
        EmojiThumb.deliver(obj("emoji",ID,"token",token,"path","stale"));
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        assertAnimated();
        EmojiThumb.reset();
        assertEquals(0,(int)ReflectionHelpers.getStaticField(ReactionText.class,"active"));
    }

    @Test public void aFailedMotionRequestRetriesEvenIfAStillImageIsAlreadyCached() throws Exception {
        File poster=files.newFile("thumbnail.png");
        try(FileOutputStream output=new FileOutputStream(poster)){
            Bitmap bitmap=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.BLUE);
            bitmap.compress(Bitmap.CompressFormat.PNG,100,output);
        }
        assertNull(image(view,ID));
        long token=ReflectionHelpers.getField(request(),"token");
        EmojiThumb.deliver(obj("emoji",ID,"token",token,"path",""));
        assertNull(image(view,ID));
        assertFalse((boolean)ReflectionHelpers.getField(request(),"animate"));
        deliver(poster,"image");
        Bitmap fallback=image(view,ID);
        assertNotNull(fallback);
        ShadowLooper.idleMainLooper(29000,TimeUnit.MILLISECONDS);
        assertNull(request());
        ShadowView shadow=Shadow.extract(view);
        shadow.clearWasInvalidated();
        ShadowLooper.idleMainLooper(1001,TimeUnit.MILLISECONDS);
        assertTrue("a static row needs a repaint after the retry delay",shadow.wasInvalidated() || request()!=null);
        assertSame(fallback,image(view,ID));
        assertTrue((boolean)ReflectionHelpers.getField(request(),"animate"));
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        assertAnimated();
    }

    @Test public void onlyFourVisibleCustomEmojiReserveMotionAndHiddenRowsReleaseAll(){
        JSONArray reactions=new JSONArray();
        for(int i=1;i<=6;i++){
            reactions.put(obj("type",obj("@type","reactionTypeCustomEmoji","custom_emoji_id",String.valueOf(i)),
                    "total_count",i));
        }
        view.setText(Reactions.summary(view,reactions));
        for(int i=1;i<=6;i++)image(view,String.valueOf(i));
        assertEquals(4,(int)ReflectionHelpers.getStaticField(ReactionText.class,"active"));
        Map<String,?> requests=ReflectionHelpers.getStaticField(EmojiThumb.class,"requests");
        assertFalse((boolean)ReflectionHelpers.getField(requests.get("5"),"animate"));
        view.setVisibility(View.GONE);
        assertEquals(0,(int)ReflectionHelpers.getStaticField(ReactionText.class,"active"));
        assertTrue((boolean)ReflectionHelpers.getField(requests.get("1"),"cancelled"));
    }

    @Test public void updatingOnlyTheCounterKeepsTheInFlightAnimation() throws Exception {
        assertNull(image(view,ID));
        Object pending=request();
        JSONObject type=obj("@type","reactionTypeCustomEmoji","custom_emoji_id",ID);
        view.setText(Reactions.summary(view,new JSONArray().put(obj("type",type,"total_count",14))));
        assertFalse((boolean)ReflectionHelpers.getField(pending,"cancelled"));
        assertNull(image(view,ID));
        assertSame(pending,request());
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        assertAnimated();
        assertTrue(view.getText().toString().contains("14"));
    }

    private TextView joinFromMessageText(){
        TextView plain=new TextView(host);
        SpannableString text=new SpannableString("✨");
        text.setSpan(new RichText.EmojiImage(plain,ID),0,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        plain.setText(text);
        ((ViewGroup)view.getParent()).addView(plain);
        plain.layout(0,80,320,144);
        assertNull(image(plain,ID));
        return plain;
    }

    @Test public void stoppingMotionKeepsASharedDownloadForVisibleMessageText() throws Exception {
        assertNull(image(view,ID));
        Object pending=request();
        TextView plain=joinFromMessageText();
        saver(true);
        assertSame(pending,request());
        assertFalse((boolean)ReflectionHelpers.getField(pending,"cancelled"));
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        Bitmap poster=image(plain,ID);
        assertNotNull(poster);
        assertSame(poster,image(view,ID));
        assertNull(request());
        saver(false);
        assertSame(poster,image(view,ID));
        assertTrue("motion was not decoded in battery saver",(boolean)ReflectionHelpers.getField(request(),"animate"));
    }

    @Test public void reusedMessageTextDoesNotKeepAnAbandonedMotionDownload(){
        assertNull(image(view,ID));
        TextView plain=joinFromMessageText();
        plain.setText("другое сообщение");
        view.setVisibility(View.GONE);
        assertTrue((boolean)ReflectionHelpers.getField(request(),"cancelled"));
    }

    @Test public void videoEmojiUsesDifferentFramesAndKeepsAVisiblePoster() throws Exception {
        File file=files.newFile("custom.webm");
        // The extracted companion is itself an ordinary WebM without alpha.
        WebmAlpha mask=WebmAlpha.open(alphaVideo(false));
        byte[] bytes=new byte[(int)mask.getSize()];
        assertEquals(bytes.length,mask.readAt(0,bytes,0,bytes.length));
        try(FileOutputStream output=new FileOutputStream(file)){output.write(bytes);}
        assertNull(WebmAlpha.open(file));
        DataSource source=DataSource.toDataSource(file.getAbsolutePath());
        ShadowMediaMetadataRetriever.addMetadata(source,MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,"100");
        ShadowMediaMetadataRetriever.addMetadata(source,MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,"100");
        ShadowMediaMetadataRetriever.addMetadata(source,MediaMetadataRetriever.METADATA_KEY_DURATION,"500");
        for(int i=0;i<6;i++){
            Bitmap frame=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
            if(i!=0)frame.eraseColor(0xff000000|i);
            ShadowMediaMetadataRetriever.addScaledFrame(source,i*500000L/6,64,64,frame);
        }
        assertNull(image(view,ID));
        deliver(file,"stickerFormatWebm");
        Bitmap first=image(view,ID);
        assertNotNull(first);
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        Bitmap second=image(view,ID);
        assertNotEquals(first.getPixel(0,0),second.getPixel(0,0));
        saver(true);
        assertNotEquals(0,image(view,ID).getPixel(0,0));
    }

    @Test public void visibleReactionChangesFramesAndFreezesOnBatterySaver() throws Exception {
        assertNull(image(view,ID));
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        Bitmap first=image(view,ID);
        assertNotNull(first);
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        Bitmap second=image(view,ID);
        assertNotSame(first,second);
        assertNotEquals(first.getPixel(first.getWidth()/2,first.getHeight()/2),
                second.getPixel(second.getWidth()/2,second.getHeight()/2));
        saver(true);
        Bitmap still=image(view,ID);
        assertNotNull(still);
        ShadowLooper.idleMainLooper(300,TimeUnit.MILLISECONDS);
        assertSame(still,image(view,ID));
        saver(false);
        Bitmap resumed=image(view,ID);
        ShadowLooper.idleMainLooper(300,TimeUnit.MILLISECONDS);
        assertNotSame(resumed,image(view,ID));
        assertNull(request());
    }

    // Synthetic lossless VP9. The colour is constant. The opaque area grows
    // from 8 to 24 columns in the second frame, stored in BlockAdditional.
    private File alphaVideo(boolean maskAvailable) throws Exception {
        File file=files.newFile("alpha.webm");
        try(InputStream input=getClass().getResourceAsStream("alpha.webm");
            FileOutputStream output=new FileOutputStream(file)){
            assertNotNull(input);
            output.write(input.readAllBytes());
        }
        DataSource source=DataSource.toDataSource(file.getAbsolutePath());
        DataSource mask=DataSource.toDataSource(WebmAlpha.open(file));
        ShadowMediaMetadataRetriever.addMetadata(source,MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,"32");
        ShadowMediaMetadataRetriever.addMetadata(source,MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,"32");
        ShadowMediaMetadataRetriever.addMetadata(source,MediaMetadataRetriever.METADATA_KEY_DURATION,"500");
        for(int i=0;i<6;i++){
            Bitmap colour=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);
            colour.eraseColor(Color.RED);
            long us=i*500000L/6;
            ShadowMediaMetadataRetriever.addScaledFrame(source,us,64,64,colour);
            if(maskAvailable){
                Bitmap alpha=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);
                alpha.eraseColor(Color.BLACK);
                Paint white=new Paint();
                white.setColor(Color.WHITE);
                new Canvas(alpha).drawRect(0,0,i<3?8:24,32,white);
                ShadowMediaMetadataRetriever.addScaledFrame(mask,us,64,64,alpha);
            }
        }
        return file;
    }

    @Test public void separateWebmAlphaAnimatesAndStaysTransparentInBatterySaver() throws Exception {
        File file=alphaVideo(true);
        assertNull(image(view,ID));
        deliver(file,"stickerFormatWebm");
        Bitmap first=image(view,ID);
        assertEquals(Color.RED,first.getPixel(3,3));
        assertEquals(0,Color.alpha(first.getPixel(16,3)));
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        assertEquals(Color.RED,image(view,ID).getPixel(16,3));
        saver(true);
        assertEquals(0,Color.alpha(image(view,ID).getPixel(30,3)));
    }

    @Test public void missingWebmAlphaNeverCachesTheOpaqueColourPlane() throws Exception {
        File file=alphaVideo(false);
        assertNull(image(view,ID));
        deliver(file,"stickerFormatWebm");
        saver(true);
        assertNull(image(view,ID));
        assertFalse(ReflectionHelpers.getField(request(),"animate"));
    }

    @Test public void webmMaskRejectsMissingBlocksAndTruncatedInput() throws Exception {
        File file=alphaVideo(true);
        byte[] source;
        try(InputStream input=new java.io.FileInputStream(file)){source=input.readAllBytes();}
        int index=0;
        // Change the first BlockAddID from 1 (alpha) to an unsupported ID.
        while(index+2<source.length && !(source[index]==(byte)0xee
                && source[index+1]==(byte)0x81 && source[index+2]==1))index++;
        assertTrue(index+2<source.length);
        source[index+2]=2;
        try(FileOutputStream output=new FileOutputStream(file)){output.write(source);}
        assertThrows(java.io.IOException.class,()->WebmAlpha.open(file));
        assertNull(ReactionFrames.load(file.getPath(),"stickerFormatWebm",true,()->false));
        source[index+2]=1;
        try(FileOutputStream output=new FileOutputStream(file)){output.write(source,0,source.length-16);}
        assertThrows(java.io.IOException.class,()->WebmAlpha.open(file));
    }

    private Bitmap drawCounter(){
        Bitmap result=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(result));
        return result;
    }

    private int paintedColor(int color){
        Paint paint=new Paint();
        paint.setTextSize(64);
        paint.setColor(color);
        Bitmap result=Bitmap.createBitmap(96,128,Bitmap.Config.ARGB_8888);
        RichText.EmojiImage emoji=new RichText.EmojiImage(view,ID);
        int baseline=Math.round(64-(paint.ascent()+paint.descent())/2);
        emoji.draw(new Canvas(result),"✨",0,1,0,0,baseline,128,paint);
        assertNull("the rest of the text must keep its own paint",paint.getColorFilter());
        int pixel=result.getPixel(32,64);
        assertTrue(Color.alpha(pixel)>0);
        return pixel|0xff000000;
    }

    @Test public void onlyRepaintableEmojiFollowTheTextColorForFramesAndPoster() throws Exception {
        File file=StickerAnimationTest.animatedSticker(files);
        assertNull(image(view,ID));
        deliver(file,"stickerFormatTgs",true);
        assertEquals(Color.WHITE,paintedColor(Color.WHITE));
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        assertEquals(Color.CYAN,paintedColor(Color.CYAN));
        saver(true);
        assertEquals(Color.GREEN,paintedColor(Color.GREEN));
        saver(false);
        EmojiThumb.reset();
        assertNull(image(view,ID));
        deliver(file,"stickerFormatTgs",false);
        assertEquals(Color.RED,paintedColor(Color.WHITE));
    }

    @Test public void messageCounterPaintsTheAnimationWithoutChangingTheTextOrTheInlineEmoji() throws Exception {
        Ui.Rows rows=host.ui.new Rows(true);
        JSONObject type=obj("@type","reactionTypeCustomEmoji","custom_emoji_id",ID);
        JSONArray reactions=new JSONArray().put(obj("type",type,"total_count",12,"is_chosen",true));
        rows.set(new JSONArray().put(obj("id",1,"text","Привет","reactions",reactions)));
        View row=rows.getView(0,null,new ListView(host));
        view=ReflectionHelpers.getField(row.getTag(),"reactionText");
        host.setContentView(row);
        controller.visible().windowFocusChanged(true);
        ReflectionHelpers.setField(ReflectionHelpers.getField(row,"mAttachInfo"),"mWindowVisibility",View.VISIBLE);
        row.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.AT_MOST));
        row.layout(0,0,320,row.getMeasuredHeight());
        drawCounter();
        deliver(StickerAnimationTest.animatedSticker(files),"stickerFormatTgs");
        Bitmap first=drawCounter();
        TextView plain=ReflectionHelpers.getField(row.getTag(),"preview");
        Bitmap poster=image(plain,ID);
        assertNotNull(poster);
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        assertFalse(first.sameAs(drawCounter()));
        assertSame(poster,image(plain,ID));
        assertTrue(view.getText().toString().contains("12 ✓"));
        saver(true);
        Bitmap still=drawCounter();
        ShadowLooper.idleMainLooper(250,TimeUnit.MILLISECONDS);
        assertTrue(still.sameAs(drawCounter()));
    }
}
