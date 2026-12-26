package io.rustics.gram;

import android.app.Activity;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.view.TextureView;
import android.provider.Settings;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import com.airbnb.lottie.LottieDrawable;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.shadows.ShadowValueAnimator;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class StickerAnimationTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void visibleAnimatedStickersPlayOnlyWhenTheScreenIsIdleAndActive() {
        String tgs = "stickerFormatTgs";
        assertTrue(StickerAnimationPolicy.eligible(false, true, true, false, 42, tgs));
        assertFalse(StickerAnimationPolicy.eligible(true, true, true, false, 42, tgs));
        assertFalse(StickerAnimationPolicy.eligible(false, false, true, false, 42, tgs));
        assertFalse(StickerAnimationPolicy.eligible(false, true, false, false, 42, tgs));
        assertFalse(StickerAnimationPolicy.eligible(false, true, true, true, 42, tgs));
    }

    @Test public void playbackLimitsConcurrentAnimationsAndVideoDecoders() {
        assertTrue(StickerAnimationPolicy.hasCapacity("stickerFormatTgs", 1, 0));
        assertFalse(StickerAnimationPolicy.hasCapacity("stickerFormatTgs", 2, 0));
        assertTrue(StickerAnimationPolicy.hasCapacity("stickerFormatWebm", 0, 0));
        assertFalse(StickerAnimationPolicy.hasCapacity("stickerFormatWebm", 1, 1));
    }

    @Test public void inlineWebmIsSilentAndReleasesItsDecoderIfNoFrameAppears() throws Exception {
        File video=files.newFile("sticker.webm");
        try (FileOutputStream stream=new FileOutputStream(video)) { stream.write(1); }
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(video.getAbsolutePath()),
                new ShadowMediaPlayer.MediaInfo(60000,0));
        ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup();
        Activity activity=controller.get();
        int[] failed={0};
        StickerMotion view=new StickerMotion(activity, ignored->failed[0]++);
        activity.setContentView(view);
        SurfaceTexture surface=new SurfaceTexture(0);
        Bitmap poster=Bitmap.createBitmap(2,2,Bitmap.Config.ARGB_8888);
        try {
            view.playWebm(video.getAbsolutePath(),poster);
            TextureView texture=(TextureView)view.getChildAt(0);
            assertFalse(texture.isOpaque());
            texture.getSurfaceTextureListener().onSurfaceTextureAvailable(surface,100,100);
            ShadowLooper.idleMainLooper();
            MediaPlayer player=ReflectionHelpers.getField(view,"player");
            ShadowMediaPlayer shadow=Shadow.extract(player);
            assertTrue(player.isPlaying());
            assertTrue(player.isLooping());
            assertEquals(0f,shadow.getLeftVolume(),0f);
            assertEquals(0f,shadow.getRightVolume(),0f);
            assertNull(Shadow.<ShadowAudioManager>extract(activity.getSystemService(AudioManager.class))
                    .getLastAudioFocusRequest());
            assertEquals(0,failed[0]);
            ShadowLooper.idleMainLooper(11,TimeUnit.SECONDS);
            assertEquals("Stalled decoder must give the slot back",1,failed[0]);
            assertEquals(ShadowMediaPlayer.State.END,shadow.getState());
        } finally {
            view.stop();
            controller.pause().stop().destroy();
            surface.release();
            poster.recycle();
            ShadowMediaPlayer.resetStaticState();
        }
    }

    private static final class Transport implements StickerThumb.Transport {
        final ArrayList<Long> files = new ArrayList<>();
        final ArrayList<Long> tokens = new ArrayList<>();
        @Override public int epoch(Context context) { return 7; }
        @Override public void request(Context context, long chat, long message, long file, long token) {
            files.add(file);
            tokens.add(token);
        }
    }

    private static void advance() {
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS);
    }

    private static Bitmap bitmap(StickerThumb.Preview view) {
        ImageView image = (ImageView) view.getChildAt(1);
        return image.getDrawable() instanceof BitmapDrawable ? ((BitmapDrawable) image.getDrawable()).getBitmap() : null;
    }

    private static String visibility(StickerThumb.Preview view) {
        Rect rect = new Rect();
        return "attached=" + view.isAttachedToWindow() + ", shown=" + view.isShown() +
                ", window=" + view.getWindowVisibility() + ", focus=" + view.hasWindowFocus() +
                ", size=" + view.getWidth() + "x" + view.getHeight() +
                ", visible=" + view.getLocalVisibleRect(rect) + ":" + rect;
    }

    @Test @Config(sdk = {23, 34})
    public void previewDefersWorkWhileScrollingAndReusesTheDecodedImageOnRebind() throws Exception {
        File poster = files.newFile("poster.png");
        Bitmap fixture = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        fixture.eraseColor(0xffcc3355);
        try (FileOutputStream out = new FileOutputStream(poster)) {
            assertTrue(fixture.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = controller.get();
        Transport transport = new Transport();
        StickerThumb.Preview view = new StickerThumb.Preview(new Ui(activity), transport);
        StickerThumb.reset();
        StickerThumb.scrolling(true);
        try {
            view.bind(10, 20, 30, 0, "", "", "Sticker");
            activity.setContentView(view);
            controller.visible().windowFocusChanged(true);
            View decor = activity.getWindow().getDecorView();
            int width = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY);
            decor.measure(width, width);
            decor.layout(0, 0, 400, 400);
            advance();
            assertEquals(0, transport.files.size());

            // Robolectric's window root remains GONE after visible(), even with focus.
            Object attachInfo = ReflectionHelpers.getField(view, "mAttachInfo");
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE);
            StickerThumb.scrolling(false);
            advance();
            assertEquals(visibility(view), 1, transport.files.size());
            assertEquals(Long.valueOf(30), transport.files.get(0));
            view.bind(10, 20, 30, 0, "", "", "Sticker");
            advance();
            assertEquals(1, transport.files.size());

            long token = transport.tokens.get(0);
            StickerThumb.scrolling(true);
            StickerThumb.deliver(Native.obj("token", token, "path", poster.getAbsolutePath(),
                    "format", "thumbnailFormatPng"));
            advance();
            assertNull(bitmap(view));
            StickerThumb.scrolling(false);
            for (int i = 0; i < 100 && bitmap(view) == null; i++) {
                advance();
                Thread.sleep(10);
            }
            Bitmap decoded = bitmap(view);
            assertTrue(decoded != null);

            view.bind(10, 20, 30, 0, "", "", "Sticker");
            advance();
            assertSame(decoded, bitmap(view));
            assertEquals(1, transport.files.size());

            view.bind(10, 21, 31, 0, "", "", "Next sticker");
            assertNull(bitmap(view));
            StickerThumb.deliver(Native.obj("token", token, "path", poster.getAbsolutePath(),
                    "format", "thumbnailFormatPng"));
            advance();
            assertEquals(2, transport.files.size());
            assertEquals(Long.valueOf(31), transport.files.get(1));
            assertNull(bitmap(view));
        } finally {
            StickerThumb.reset();
            StickerThumb.scrolling(false);
            controller.pause().stop().destroy();
        }
    }

    static File animatedSticker(TemporaryFolder files) throws Exception {
        File file = files.newFile("animated.tgs");
        String json = "{\"v\":\"5.7.4\",\"fr\":30,\"ip\":0,\"op\":30,\"w\":64,\"h\":64," +
                "\"nm\":\"test\",\"ddd\":0,\"assets\":[],\"layers\":[{" +
                "\"ddd\":0,\"ind\":1,\"ty\":4,\"nm\":\"circle\",\"sr\":1,\"ks\":{" +
                "\"o\":{\"a\":1,\"k\":[{\"t\":0,\"s\":[100],\"e\":[50]," +
                "\"o\":{\"x\":[0.33],\"y\":[0]},\"i\":{\"x\":[0.67],\"y\":[1]}}," +
                "{\"t\":30,\"s\":[50]}]},\"r\":{\"a\":0,\"k\":0}," +
                "\"p\":{\"a\":0,\"k\":[32,32,0]},\"a\":{\"a\":0,\"k\":[0,0,0]}," +
                "\"s\":{\"a\":0,\"k\":[100,100,100]}},\"ao\":0,\"shapes\":[" +
                "{\"ty\":\"el\",\"p\":{\"a\":0,\"k\":[0,0]},\"s\":{\"a\":0,\"k\":[32,32]}}," +
                "{\"ty\":\"fl\",\"c\":{\"a\":0,\"k\":[1,0,0,1]},\"o\":{\"a\":0,\"k\":100},\"r\":1}]," +
                "\"ip\":0,\"op\":30,\"st\":0,\"bm\":0}]}";
        try (GZIPOutputStream out = new GZIPOutputStream(new FileOutputStream(file))) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }

    private static LottieDrawable animation(StickerThumb.Preview view) {
        if (view.getChildCount() != 3 || !(view.getChildAt(2) instanceof StickerMotion)) return null;
        ViewGroup player = (ViewGroup) view.getChildAt(2);
        if (player.getChildCount() == 0 || !(player.getChildAt(0) instanceof ImageView)) return null;
        Object drawable = ((ImageView) player.getChildAt(0)).getDrawable();
        return drawable instanceof LottieDrawable ? (LottieDrawable) drawable : null;
    }

    private static void waitForAnimation(StickerThumb.Preview view) throws Exception {
        for (int i = 0; i < 100 && animation(view) == null; i++) {
            advance();
            Thread.sleep(10);
        }
        assertTrue("TGS playback did not start, " + visibility(view), animation(view) != null);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void tgsPlaybackStopsOnScrollVisibilityAndWindowFocusLoss() throws Exception {
        File sticker = animatedSticker(files);
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        Activity activity = controller.get();
        float animationScale = Settings.Global.getFloat(activity.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        Settings.Global.putFloat(activity.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        Transport transport = new Transport();
        StickerThumb.Preview view = new StickerThumb.Preview(new Ui(activity), transport);
        StickerThumb.reset();
        StickerThumb.scrolling(false);
        try {
            view.bind(10, 20, 30, 30, "stickerFormatTgs", "", "Sticker");
            activity.setContentView(view);
            controller.visible().windowFocusChanged(true);
            View decor = activity.getWindow().getDecorView();
            int width = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY);
            decor.measure(width, width);
            decor.layout(0, 0, 400, 400);
            advance();
            Object attachInfo = ReflectionHelpers.getField(view, "mAttachInfo");
            ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE);
            StickerThumb.scrolling(false);
            advance();
            assertEquals(visibility(view), 1, transport.files.size());
            StickerThumb.deliver(Native.obj("token", transport.tokens.get(0),
                    "path", sticker.getAbsolutePath(), "format", "stickerFormatTgs"));
            waitForAnimation(view);
            LottieDrawable first = animation(view);
            assertEquals("A transparent animation cannot cover its own poster", View.INVISIBLE,
                    view.getChildAt(1).getVisibility());
            // Robolectric caps infinite ValueAnimator repeats at one to keep its looper finite.
            Object animator = ReflectionHelpers.getField(first, "animator");
            ShadowValueAnimator shadow = Shadow.extract(animator);
            assertEquals(ValueAnimator.INFINITE, shadow.getActualRepeatCount());
            assertTrue("Lottie must start and advance", first.isAnimating() || first.getProgress() > 0f);
            assertEquals(1, transport.files.size());

            StickerThumb.scrolling(true);
            assertNull(animation(view));
            assertEquals(View.VISIBLE, view.getChildAt(1).getVisibility());
            assertNotNull(bitmap(view));
            assertFalse(first.isAnimating());
            StickerThumb.scrolling(false);
            waitForAnimation(view);
            LottieDrawable second = animation(view);
            assertNotSame(first, second);

            view.setVisibility(View.GONE);
            assertNull(animation(view));
            assertFalse(second.isAnimating());
            view.setVisibility(View.VISIBLE);
            waitForAnimation(view);
            LottieDrawable third = animation(view);

            AppSettings.preferences(activity).edit().putBoolean("accessibility.reduceMotion",true).apply();
            advance();
            assertNull(animation(view));
            assertFalse(third.isAnimating());
            assertNotNull(bitmap(view));
            AppSettings.preferences(activity).edit().remove("accessibility.reduceMotion").apply();
            waitForAnimation(view);
            LottieDrawable fourth = animation(view);

            controller.pause().stop().windowFocusChanged(false);
            assertNull(animation(view));
            assertFalse(fourth.isAnimating());
            assertEquals(1, transport.files.size());
        } finally {
            StickerThumb.reset();
            StickerThumb.scrolling(false);
            Settings.Global.putFloat(activity.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, animationScale);
            controller.destroy();
        }
    }
}
