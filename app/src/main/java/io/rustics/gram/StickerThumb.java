package io.rustics.gram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.airbnb.lottie.LottieComposition;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Attached previews share bounded downloads, decoding, and at most two playback slots. */
final class StickerThumb {
    interface Transport {
        int epoch(Context context);
        void request(Context context, long chat, long message, long file, long token);
    }

    private static final Transport nativeTransport = new Transport() {
        @Override public int epoch(Context context) { return Native.get(context).epoch(); }
        @Override public void request(Context context, long chat, long message, long file, long token) {
            Native.get(context).submit(Native.obj("cmd", "stickerThumb", "chat", chat,
                    "id", message, "file", file, "token", token));
        }
    };
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private static final LruCache<Long, Bitmap> images = new LruCache<Long, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(Long key, Bitmap value) { return value.getByteCount(); }
    };
    private static final LruCache<Long, LottieComposition> compositions = new LruCache<>(3);
    private static final LruCache<Long, Boolean> videos = new LruCache<>(4);
    private static final LruCache<Long, Source> sources = new LruCache<>(48);
    private static final LruCache<Long, Long> retryAfter = new LruCache<>(64);
    private static final LruCache<Long, Long> motionFailed = new LruCache<>(64);
    private static final LinkedHashMap<Long, Request> pending = new LinkedHashMap<>();
    private static final HashMap<Long, Decode> decoding = new HashMap<>();
    private static final WeakHashMap<Preview, Boolean> views = new WeakHashMap<>();
    private static final LinkedHashSet<Preview> slots = new LinkedHashSet<>();
    private static long serial;
    private static int epoch = -1;
    private static volatile int generation;
    private static volatile boolean moving;
    private static final Runnable motionChanged = () -> {
        reconcile();
        wake();
    };

    private static final class Source {
        final String path, format;
        Source(String path, String format) { this.path = path; this.format = format; }
    }

    private static final class Request {
        final long token, file;
        final int generation;
        Request(long token, long file) {
            this.token = token; this.file = file; this.generation = StickerThumb.generation;
        }
    }

    private static final class Decode {
        final long file;
        final Source source;
        final int generation;
        final LottieComposition cached;
        final boolean poster;
        volatile boolean cancelled;
        Decode(long file, Source source, boolean poster) {
            this.file = file; this.source = source; this.poster = poster;
            this.generation = StickerThumb.generation;
            this.cached = compositions.get(file);
        }
    }

    static final class Preview extends FrameLayout {
        private final Transport transport;
        private final ImageView image;
        private final TextView fallback;
        private final Rect visibleRect = new Rect();
        private final Runnable load = this::load;
        private long chat, message, file, motionFile;
        private String motionFormat = "";
        private int boundEpoch = -1;
        private StickerMotion motion;

        Preview(Ui ui) {
            this(ui, nativeTransport);
        }

        Preview(Ui ui, Transport transport) {
            super(ui.ctx);
            this.transport = transport;
            fallback = ui.text("", 42, ui.muted, false);
            fallback.setGravity(Gravity.CENTER);
            fallback.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(fallback, Ui.FILL, Ui.FILL);
            image = new ImageView(ui.ctx);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(image, Ui.FILL, Ui.FILL);
        }

        void bind(long chat, long message, long file, long motionFile, String motionFormat,
                  String emoji, String description) {
            int currentEpoch = transport.epoch(getContext());
            if (epoch != currentEpoch) { reset(); epoch = currentEpoch; }
            if (this.chat != chat || this.message != message || this.file != file ||
                    this.motionFile != motionFile || !this.motionFormat.equals(motionFormat) ||
                    boundEpoch != epoch) {
                removeCallbacks(load);
                stopMotion();
                slots.remove(this);
                this.chat = chat; this.message = message; this.file = file;
                this.motionFile = motionFile; this.motionFormat = motionFormat;
                boundEpoch = epoch;
                show(images.get(file));
            }
            fallback.setText(emoji.isEmpty() ? "Стикер" : emoji);
            fallback.setTextSize(emoji.isEmpty() ? 15 : 42);
            setContentDescription(description);
            if (isAttachedToWindow()) register(this);
            schedule();
        }

        void clear() {
            removeCallbacks(load);
            slots.remove(this);
            stopMotion();
            chat = message = file = motionFile = 0;
            motionFormat = "";
            boundEpoch = -1;
            show(null);
            setContentDescription(null);
            cancelUnused();
            reconcile();
        }

        private void show(Bitmap value) {
            image.setImageBitmap(value);
            fallback.setVisibility(value == null ? VISIBLE : GONE);
        }

        private boolean onScreen() {
            if (!isAttachedToWindow() || !isShown() || getWindowVisibility() != VISIBLE ||
                    !hasWindowFocus() || getWidth() <= 0 || getHeight() <= 0 ||
                    !getLocalVisibleRect(visibleRect)) return false;
            return visibleRect.width() >= getWidth() / 2 && visibleRect.height() >= getHeight() / 2;
        }

        private boolean playable() {
            return boundEpoch == epoch && images.get(file) != null &&
                    StickerAnimationPolicy.eligible(moving, getWindowVisibility() == VISIBLE && hasWindowFocus(),
                            onScreen(), MotionSettings.blocked(), motionFile, motionFormat) &&
                    !blocked(motionFailed, motionFile) && !blocked(retryAfter, motionFile);
        }

        private void schedule() {
            removeCallbacks(load);
            if (file != 0 && isAttachedToWindow()) postDelayed(load, 150);
        }

        private void load() {
            if (moving || file == 0 || boundEpoch != epoch || !onScreen()) return;
            Bitmap bitmap = images.get(file);
            if (bitmap != null) show(bitmap);
            else {
                Source source = source(this, file);
                if (source != null) decode(file, source, true);
            }
            reconcile();
        }

        private void startMotion() {
            if (motion != null) return;
            Source source = source(this, motionFile);
            if (source == null) return;
            if (!motionFormat.equals(source.format)) { failMotion(this); return; }
            boolean tgs = "stickerFormatTgs".equals(motionFormat);
            LottieComposition composition = tgs ? compositions.get(motionFile) : null;
            if (tgs ? composition == null : videos.get(motionFile) == null) {
                decode(motionFile, source, false);
                return;
            }
            // Transparent frames must show the chat background, never a second copy of the sticker.
            image.setVisibility(INVISIBLE);
            motion = new StickerMotion(getContext(), failed -> motionFailed(this, failed));
            addView(motion, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            try {
                if (tgs) motion.playTgs(composition);
                else motion.playWebm(source.path, images.get(file));
            } catch (RuntimeException e) { failMotion(this); }
        }

        private void stopMotion() {
            if (motion == null) return;
            StickerMotion old = motion;
            motion = null;
            old.stop();
            removeView(old);
            image.setVisibility(VISIBLE);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            register(this);
            schedule();
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(load);
            slots.remove(this);
            stopMotion();
            views.remove(this);
            unregisterIfEmpty();
            cancelUnused();
            reconcile();
            super.onDetachedFromWindow();
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (image == null) return;
            if (!focused) { slots.remove(this); stopMotion(); queueReconcile(); }
            else { MotionSettings.refresh(); schedule(); }
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (image == null) return;
            if (visibility != VISIBLE) { slots.remove(this); stopMotion(); queueReconcile(); }
            else schedule();
        }

        @Override protected void onVisibilityChanged(android.view.View changed, int visibility) {
            super.onVisibilityChanged(changed, visibility);
            if (image == null) return;
            if (visibility != VISIBLE) { slots.remove(this); stopMotion(); queueReconcile(); }
            else schedule();
        }

        @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            schedule();
        }
    }

    private static void register(Preview view) {
        views.put(view, Boolean.TRUE);
        MotionSettings.watch(view.getContext(), motionChanged);
    }

    private static void unregisterIfEmpty() {
        if (views.isEmpty()) MotionSettings.unwatch(motionChanged);
    }

    private static boolean blocked(LruCache<Long, Long> failures, long file) {
        Long until = failures.get(file);
        return until != null && until > SystemClock.uptimeMillis();
    }

    private static Source source(Preview view, long file) {
        if (file <= 0 || moving || !view.onScreen() || blocked(retryAfter, file)) return null;
        Source source = sources.get(file);
        if (source != null) return source;
        for (Request request : pending.values()) if (request.file == file) return null;
        if (pending.size() >= 4) return null;
        Request request = new Request(++serial, file);
        pending.put(request.token, request);
        view.transport.request(view.getContext(), view.chat, view.message, file, request.token);
        main.postDelayed(() -> {
            if (pending.get(request.token) == request) {
                pending.remove(request.token);
                retryAfter.put(file, SystemClock.uptimeMillis() + 15000);
                wake();
            }
        }, 30000);
        return null;
    }

    static void deliver(JSONObject event) {
        Request request = pending.remove(event.optLong("token"));
        if (request == null || request.generation != generation) return;
        String path = event.optString("path"), format = event.optString("format");
        if (path.isEmpty()) retryAfter.put(request.file, SystemClock.uptimeMillis() + 15000);
        else sources.put(request.file, new Source(path, format));
        wake();
    }

    private static void decode(long file, Source source, boolean poster) {
        if (decoding.containsKey(file) || decoding.size() >= 4 || moving) return;
        Decode work = new Decode(file, source, poster);
        decoding.put(file, work);
        decoder.execute(() -> {
            Bitmap bitmap = null;
            LottieComposition composition = work.cached;
            boolean video = false;
            if (!work.cancelled && !moving && work.generation == generation) {
                try {
                    if ("stickerFormatTgs".equals(source.format)) {
                        if (composition == null) composition = StickerMotion.readTgs(source.path);
                        if (poster) bitmap = StickerMotion.poster(composition, 192);
                    } else if ("stickerFormatWebm".equals(source.format)) {
                        video = StickerMotion.validWebm(source.path);
                        if (video && poster) {
                            bitmap = EmojiThumb.decode(source.path, source.format, 262144, 192);
                            if (bitmap == null && Build.VERSION.SDK_INT < 27) bitmap = webmPoster(source.path);
                        }
                    } else if (poster) {
                        bitmap = EmojiThumb.decode(source.path, source.format, 262144, 192);
                    }
                } catch (RuntimeException ignored) {}
            }
            Bitmap result = bitmap;
            LottieComposition parsed = composition;
            boolean validVideo = video;
            main.post(() -> {
                if (decoding.get(file) != work) return;
                decoding.remove(file);
                if (work.generation != generation || work.cancelled) { wake(); return; }
                if (parsed != null) compositions.put(file, parsed);
                if (validVideo) videos.put(file, Boolean.TRUE);
                if (result != null) images.put(file, result);
                if ((poster && result == null) ||
                        ("stickerFormatTgs".equals(source.format) && parsed == null) ||
                        ("stickerFormatWebm".equals(source.format) && !validVideo)) {
                    sources.remove(file);
                    retryAfter.put(file, SystemClock.uptimeMillis() + 15000);
                }
                wake();
            });
        });
    }

    private static Bitmap webmPoster(String path) {
        android.media.MediaMetadataRetriever video = new android.media.MediaMetadataRetriever();
        try {
            java.io.File file = new java.io.File(path);
            if (!file.isFile() || file.length() <= 0 || file.length() > 262144) return null;
            video.setDataSource(path);
            int width = Integer.parseInt(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if (width <= 0 || height <= 0 || width > 1024 || height > 1024) return null;
            Bitmap frame = video.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null || (frame.getWidth() <= 192 && frame.getHeight() <= 192)) return frame;
            float scale = 192f / Math.max(frame.getWidth(), frame.getHeight());
            Bitmap scaled = Bitmap.createScaledBitmap(frame, Math.max(1, Math.round(frame.getWidth() * scale)),
                    Math.max(1, Math.round(frame.getHeight() * scale)), true);
            if (scaled != frame) frame.recycle();
            return scaled;
        } catch (RuntimeException ignored) { return null; }
        finally { try { video.release(); } catch (Exception ignored) {} }
    }

    private static void failMotion(Preview view) {
        motionFailed.put(view.motionFile, SystemClock.uptimeMillis() + 60000);
        slots.remove(view);
        view.stopMotion();
        main.post(StickerThumb::reconcile);
    }

    private static void motionFailed(Preview view, StickerMotion motion) {
        if (view.motion == motion) failMotion(view);
    }

    private static void reconcile() {
        LinkedHashSet<Preview> selected = new LinkedHashSet<>();
        int video = 0;
        // Keep existing players while they remain visible.
        ArrayList<Preview> candidates = new ArrayList<>(slots);
        for (Preview view : views.keySet()) if (view != null && !slots.contains(view)) candidates.add(view);
        for (Preview view : candidates) {
            if (!view.playable() || !StickerAnimationPolicy.hasCapacity(view.motionFormat, selected.size(), video))
                continue;
            selected.add(view);
            if ("stickerFormatWebm".equals(view.motionFormat)) video++;
        }
        for (Preview view : slots) if (!selected.contains(view)) view.stopMotion();
        slots.clear();
        slots.addAll(selected);
        for (Preview view : new ArrayList<>(slots)) view.startMotion();
    }

    private static final Runnable refresh = () -> {
        cancelUnused();
        reconcile();
    };
    private static void queueReconcile() {
        main.removeCallbacks(refresh);
        main.post(refresh);
    }

    private static void cancelUnused() {
        for (Decode work : decoding.values()) {
            boolean used = false;
            for (Preview view : views.keySet()) {
                if (view != null && view.onScreen() &&
                        (view.file == work.file || view.motionFile == work.file)) {
                    used = true; break;
                }
            }
            if (!used) work.cancelled = true;
        }
    }

    private static void wake() {
        for (Preview view : views.keySet()) if (view != null) view.schedule();
    }

    static void scrolling(boolean active) {
        moving = active;
        if (active) {
            for (Preview view : slots) view.stopMotion();
            slots.clear();
            for (Decode work : decoding.values()) work.cancelled = true;
            for (Preview view : views.keySet()) if (view != null) view.removeCallbacks(view.load);
        } else wake();
    }

    static void reset() {
        generation++;
        epoch = -1;
        for (Preview view : new ArrayList<>(views.keySet())) if (view != null) {
            view.removeCallbacks(view.load);
            view.stopMotion();
            view.chat = view.message = view.file = view.motionFile = 0;
            view.boundEpoch = -1;
            view.motionFormat = "";
            view.show(null);
            view.fallback.setText("");
            view.setContentDescription(null);
        }
        slots.clear();
        views.clear();
        unregisterIfEmpty();
        pending.clear();
        for (Decode work : decoding.values()) work.cancelled = true;
        decoding.clear();
        images.evictAll();
        compositions.evictAll();
        videos.evictAll();
        sources.evictAll();
        retryAfter.evictAll();
        motionFailed.evictAll();
    }
}
