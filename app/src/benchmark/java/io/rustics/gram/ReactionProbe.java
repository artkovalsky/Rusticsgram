package io.rustics.gram;

import android.graphics.Color;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.ViewGroup;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Offline device probe for custom reaction animation and its reduced-motion fallback. */
final class ReactionProbe {
    private static final String TAG = "RusticsBench";
    private static final String ID = "5700000000000000001";
    private final BenchmarkActivity host;
    private final File fixture;
    private ReactionText view;
    private boolean done;
    private boolean reducedMotionWasSet;
    private boolean reducedMotion;
    private long started;
    private android.graphics.Bitmap first;
    private android.graphics.Bitmap still;

    private ReactionProbe(BenchmarkActivity host) {
        this.host = host;
        fixture = new File(host.getCacheDir(), "reaction-probe-alpha.webm");
    }

    static void run(BenchmarkActivity host) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.i(TAG, "reactionProbe FAIL must run on UI thread");
            return;
        }
        new ReactionProbe(host).start();
    }

    private void start() {
        try {
            if (Settings.Global.getFloat(host.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) {
                throw new IllegalStateException("system animator scale is zero");
            }
            copyFixture();
            view = new ReactionText(host.ui, 16, Color.WHITE);
            JSONObject type = obj("@type", "reactionTypeCustomEmoji", "custom_emoji_id", ID);
            view.setText(Reactions.summary(view,
                    new JSONArray().put(obj("type", type, "total_count", 1, "is_chosen", true))));
            host.setContentView(view, new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            view.setMinHeight(64);
            view.invalidate();
            started = android.os.SystemClock.elapsedRealtime();
            host.main.postDelayed(this::animated, 100);
        } catch (Throwable error) {
            finish(false, error.toString());
        }
    }

    private void copyFixture() throws Exception {
        if (fixture.isFile() && fixture.length() > 0) return;
        File parent = fixture.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs()))
            throw new java.io.IOException("cache directory");
        try (InputStream input = host.getAssets().open("io/rustics/gram/alpha.webm");
             FileOutputStream output = new FileOutputStream(fixture)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
        if (fixture.length() == 0) throw new java.io.IOException("empty alpha.webm asset");
    }

    private void animated() {
        if (done || host.isDestroyed()) return;
        EmojiThumb.Image image = EmojiThumb.get(view, ID);
        android.graphics.Bitmap frame = image == null ? null : image.current();
        if (frame == null) {
            deliverIfRequested();
            if (android.os.SystemClock.elapsedRealtime() - started > 9000) {
                finish(false, "animated reaction image timeout");
            } else host.main.postDelayed(this::animated, 100);
            return;
        }
        if (first == null) {
            first = frame;
            host.main.postDelayed(this::animated, 250);
            return;
        }
        if (frame.sameAs(first)) {
            deliverIfRequested();
            if (android.os.SystemClock.elapsedRealtime() - started > 9000) {
                finish(false, "WebM frame did not advance");
            } else host.main.postDelayed(this::animated, 100);
            return;
        }
        // The fixture changes only the alpha plane, from 1/4 to 3/4 opaque.
        if (!transparentEdge(first) || !transparentEdge(frame)) {
            finish(false, "WebM transparency lost");
            return;
        }
        Log.i(TAG, "reactionProbe animated custom reaction advanced, transparency OK");
        reducedMotionWasSet = AppSettings.reduceMotion(host);
        reducedMotion = true;
        AppSettings.preferences(host).edit().putBoolean("accessibility.reduceMotion", true).apply();
        MotionSettings.refresh();
        started = android.os.SystemClock.elapsedRealtime();
        host.main.postDelayed(this::staticFallback, 100);
    }

    private void staticFallback() {
        if (done || host.isDestroyed()) return;
        EmojiThumb.Image image = EmojiThumb.get(view, ID);
        android.graphics.Bitmap frame = image == null ? null : image.current();
        if (frame == null) {
            deliverIfRequested();
            if (android.os.SystemClock.elapsedRealtime() - started > 9000) {
                finish(false, "static fallback timeout");
            } else host.main.postDelayed(this::staticFallback, 100);
            return;
        }
        if (still == null) {
            still = frame;
            host.main.postDelayed(this::staticFallback, 300);
        } else if (frame != still || !transparentEdge(frame) || !MotionSettings.blocked()) {
            finish(false, "reduced-motion frame changed");
        } else {
            Log.i(TAG, "reactionProbe reduced-motion static frame held");
            finish(true, "WebM animation and static fallback OK");
        }
    }

    private static boolean transparentEdge(android.graphics.Bitmap bitmap) {
        int y=bitmap.getHeight()/2;
        return Color.alpha(bitmap.getPixel(bitmap.getWidth()/8,y))>200
                && Color.alpha(bitmap.getPixel(bitmap.getWidth()*7/8,y))<55;
    }

    private void deliverIfRequested() {
        Object request = requests().get(ID);
        if (request == null) return;
        try {
            java.lang.reflect.Field tokenField = request.getClass().getDeclaredField("token");
            tokenField.setAccessible(true);
            long token = tokenField.getLong(request);
            EmojiThumb.deliver(obj("emoji", ID, "token", token, "path", fixture.getAbsolutePath(),
                    "format", "stickerFormatWebm"));
        } catch (ReflectiveOperationException error) {
            finish(false, "request token: " + error);
        }
    }

    @SuppressWarnings("unchecked")
    private static LinkedHashMap<String, ?> requests() {
        try {
            java.lang.reflect.Field field = EmojiThumb.class.getDeclaredField("requests");
            field.setAccessible(true);
            return (LinkedHashMap<String, ?>) field.get(null);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("EmojiThumb requests", error);
        }
    }

    private void finish(boolean success, String reason) {
        if (done) return;
        done = true;
        if (reducedMotion) {
            AppSettings.preferences(host).edit()
                    .putBoolean("accessibility.reduceMotion", reducedMotionWasSet).apply();
            MotionSettings.refresh();
        }
        if (view != null && view.getParent() instanceof ViewGroup)
            ((ViewGroup) view.getParent()).removeView(view);
        EmojiThumb.reset();
        if (fixture.exists()) fixture.delete();
        Log.i(TAG, "reactionProbe " + (success ? "DONE " : "FAIL ") + reason);
    }
}
