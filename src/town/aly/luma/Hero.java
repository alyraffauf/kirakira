package town.aly.luma;

import static android.graphics.Paint.Align.*;

import static town.aly.luma.Studio.*;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;

/** Artwork stays still at rest. Publish a complete scene in a single frame. */
final class Hero extends SurfaceView
        implements SurfaceHolder.Callback, Choreographer.FrameCallback {
    private final Home home;
    private final Palette colors;
    private final Studio draw;
    private final boolean wide;
    private final float w, h;
    private float downX, downY;
    private long transitionStart, lastSwap;
    private boolean shown, zooming;
    private int strip;
    private volatile Snapshot previous;
    private SurfaceControl overlay;
    private Surface layer;
    private SurfaceControl.Transaction transaction;
    private final Choreographer vsync = Choreographer.getInstance();
    private volatile boolean live;
    private volatile Snapshot pending;
    private volatile Entry visible;

    Hero(Context context, Home home, boolean wide) {
        super(context);
        this.home = home;
        colors = home.palette;
        this.wide = wide;
        draw = new Studio(context);
        w = wide ? 1920 : 1280;
        h = wide ? 1080 : 960;

        getHolder().addCallback(this);
    }

    // Keep the artwork and labels in one snapshot, never a new title over the previous game.
    private final class Snapshot {
        final Entry item = home.browser.highlighted();
        final Artwork.Scene scene = home.art.current;
        final Bitmap tile = item == null ? null : home.art.tile(item),
                paper = wide ? home.art.wideWallpaper : home.art.wallpaper;
        final boolean online = home.online;
        final String subtitle = home.subtitle,
                clock = home.clock,
                date = home.date,
                progress = home.progress;
        final int earned = home.achievements.total();
        final String collection =
                home.browser.shelf.custom(home.browser.tab) || home.browser.tab.equals("search")
                        ? home.browser.title()
                        : "";
        final int battery = home.battery;
        final String empty =
                home.browser.library == null ? "Opening library…" : home.browser.title();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        live = true;
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        strip = (int) (height * (wide ? 116 : 106) / h);
        if (overlay != null) releaseOverlay();
        if (ValueAnimator.areAnimatorsEnabled()) {
            try {
                overlay =
                        new SurfaceControl.Builder()
                                .setName("Luma artwork")
                                .setParent(getSurfaceControl())
                                .setBufferSize(width, height - strip)
                                .setFormat(PixelFormat.RGB_565)
                                .setOpaque(true)
                                .setHidden(true)
                                .build();
                layer = new Surface(overlay);
                transaction = new SurfaceControl.Transaction();
                transaction.setLayer(overlay, 5).setPosition(overlay, 0, strip).apply();
            } catch (RuntimeException failure) {
                android.util.Log.w("Luma", "Direct artwork transitions unavailable", failure);
                releaseOverlay();
            }
        }
        bind();
    }

    private void releaseOverlay() {
        vsync.removeFrameCallback(this);
        previous = null;
        shown = zooming = false;
        if (overlay != null) {
            if (transaction != null) {
                transaction.reparent(overlay, null).apply();
                transaction.close();
                transaction = null;
            }
            overlay.release();
            overlay = null;
        }
        if (layer != null) {
            Surface old = layer;
            layer = null;
            if (home.loader.isShutdown()) old.release();
            else home.loader.execute(old::release);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        live = false;
        pending = null;
        visible = null;
        releaseOverlay();
    }

    @Override
    public void doFrame(long nanos) {
        if (overlay == null || !live) return;
        float t = Motion.progress(nanos / 1000000 - transitionStart, 374);
        float zoom = .039f * (1 - t) * (1 - t) * (1 - t);
        transaction
                .setPosition(overlay, -getWidth() * zoom * .5f, strip)
                .setScale(overlay, 1 + zoom, 1 + zoom)
                .apply();
        zooming = t < 1;
        if (zooming) vsync.postFrameCallback(this);
    }

    private void present(Snapshot snapshot) {
        if (!live || snapshot != pending) return;
        long now = SystemClock.uptimeMillis();
        boolean animate =
                visible != snapshot.item
                        && now - lastSwap > 290
                        && ValueAnimator.areAnimatorsEnabled();
        boolean changed = visible != snapshot.item;
        if (changed) lastSwap = now;
        visible = snapshot.item;
        if (overlay == null || (shown && (!changed || (!animate && !zooming)))) return;
        vsync.removeFrameCallback(this);
        if (!shown) transaction.setVisibility(overlay, true);
        shown = true;
        transitionStart = animate ? now : now - 400;
        doFrame(now * 1000000);
    }

    private boolean statusChanged(Snapshot data) {
        Snapshot previous = this.previous;
        return previous == null
                || previous.paper != data.paper
                || !previous.progress.equals(data.progress)
                || previous.earned != data.earned
                || previous.battery != data.battery
                || !previous.clock.equals(data.clock)
                || previous.online != data.online
                || !previous.collection.equals(data.collection);
    }

    void bind() {
        if (!live) return;
        Snapshot snapshot = new Snapshot();
        Entry item = snapshot.item;
        if (item != null
                && (item.hero != null || item.logo != null)
                && (snapshot.scene == null || snapshot.scene.item != item)) {
            pending = null;
            return;
        }
        pending = snapshot;
        Surface target = layer;
        int height = strip;
        home.loader.execute(
                () -> {
                    if (!live || snapshot != pending) return;
                    SurfaceHolder holder = getHolder();
                    if (statusChanged(snapshot) || target == null) {
                        Canvas c = holder.lockCanvas();
                        if (c == null) return;
                        try {
                            if (target != null) c.clipRect(0, 0, c.getWidth(), height);
                            c.scale(c.getWidth() / w, c.getHeight() / h);
                            c.drawColor(colors.canvas);
                            draw.bitmap(c, snapshot.paper, 0, 0, w, h, true);
                            status(c, snapshot);
                            if (target == null) content(c, snapshot);
                        } finally {
                            holder.unlockCanvasAndPost(c);
                        }
                        previous = snapshot;
                    }
                    if (target != null) {
                        Canvas canvas;
                        try {
                            canvas = target.lockCanvas(null);
                        } catch (RuntimeException failure) {
                            home.main.post(
                                    () -> {
                                        if (live && layer == target) {
                                            releaseOverlay();
                                            bind();
                                        }
                                    });
                            return;
                        }
                        try {
                            canvas.translate(0, -height);
                            canvas.scale(canvas.getWidth() / w, (canvas.getHeight() + height) / h);
                            canvas.drawColor(colors.canvas);
                            draw.bitmap(canvas, snapshot.paper, 0, 0, w, h, true);
                            content(canvas, snapshot);
                        } finally {
                            target.unlockCanvasAndPost(canvas);
                        }
                    }
                    home.main.post(() -> present(snapshot));
                });
    }

    private void content(Canvas c, Snapshot data) {
        Entry item = data.item;
        Artwork.Scene scene = data.scene;
        if (item == null) {
            draw.center(c, data.empty, w / 2, h * .52f, 68, colors.ink);
            return;
        }
        if (item.folder()) {
            if (scene != null && scene.backdrop != null)
                c.drawBitmap(scene.backdrop, 0, wide ? 178 : 169, null);
            else draw.glyphs.draw(c, "folder-open-fill", w / 2, h * .40f, 288, 0xff4398f4);
            float size = wide ? 84 : 70;
            float baseline = wide ? 804 : 724;
            String name = item.title;
            float extent = Math.min(w - 230, draw.measure(name, size, draw.bold));
            float start = (w - extent - size * 1.25f) / 2;
            if (scene != null && scene.backdrop != null) {
                draw.glyphs.draw(
                        c,
                        "folder-open",
                        start + size * .5f,
                        baseline - size * .35f,
                        size * 1.08f,
                        colors.color(0xff4c83af, 0xff72bcf7));
                draw.fit(c, name, start + size * 1.25f, baseline, size, extent, colors.ink, LEFT);
            } else draw.fit(c, name, w / 2, baseline, size, extent, colors.ink, CENTER);
            draw.label(
                    c,
                    data.subtitle,
                    w / 2,
                    wide ? 892 : 807,
                    wide ? 43 : 38,
                    colors.muted,
                    draw.regular,
                    CENTER);
            return;
        }
        if (scene != null && scene.backdrop != null) {
            float margin = wide ? 32 : 26;
            float t = wide ? 128 : 114;
            float radius = wide ? 59 : 46;
            Path mask = new Path();
            mask.addRoundRect(margin, t, w - margin, h - margin, radius, radius, Path.Direction.CW);
            c.save();
            c.clipPath(mask);
            draw.bitmap(c, scene.backdrop, margin, t, w - margin, h - margin, true);
            c.restore();
            draw.edge(
                    c,
                    margin,
                    t,
                    w - margin,
                    h - margin,
                    radius,
                    colors.color(0xddffffff, 0x36ffffff),
                    3);
        } else if (scene != null && scene.logo != null)
            draw.bitmap(c, scene.logo, 180, h * .23f, w - 180, h * .76f, false);
        else
            draw.bitmap(
                    c, data.tile, w / 2 - 218, h * .52f - 218, w / 2 + 218, h * .52f + 218, false);
    }

    private void status(Canvas c, Snapshot data) {
        float y = wide ? 70 : 60;
        int blue = data.online ? colors.blue : colors.muted;
        draw.glyphs.draw(c, "wifi-high-bold", 82, y, 53, blue);
        draw.label(c, data.online ? "Internet" : "Offline", 123, y + 14, 40, blue, draw.bold, LEFT);
        String count =
                data.progress.isEmpty()
                        ? String.valueOf(data.earned)
                        : data.progress.replace(" earned", "");
        if (!data.progress.isEmpty() || data.earned > 0) {
            draw.glyphs.draw(c, "trophy-fill", 339, y, 50, 0xffffac0a);
            draw.label(c, count, 380, y + 14, 40, colors.ink, draw.bold, LEFT);
        }
        if (!data.collection.isEmpty() && wide)
            draw.fit(c, data.collection, w / 2, y + 13, 39, 630, colors.muted, CENTER);
        draw.label(c, data.clock, w - 164, y + 14, 40, colors.ink, draw.bold, RIGHT);
        draw.label(c, data.date, w - 399, y + 14, 40, colors.ink, draw.regular, RIGHT);
        draw.edge(c, w - 126, y - 18, w - 63, y + 18, 10, colors.muted, 3);
        draw.box(c, w - 59, y - 7, w - 54, y + 7, 3, colors.muted);
        draw.box(
                c,
                w - 120,
                y - 12,
                w - 120 + data.battery * .51f,
                y + 12,
                5,
                data.battery < 15 ? 0xffff5963 : 0xff26b5ed);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (home.panels.open() || home.browser.moving() || home.browser.library == null)
            return true;
        float x = event.getX() * w / getWidth(), y = event.getY() * h / getHeight();
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = x;
            downY = y;
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            if (Math.abs(downX - x) > 110) home.move(x < downX ? 1 : -1);
            else if (downY - y > 100) home.panels.menu();
            else if (visible == null || visible != home.browser.highlighted()) return true;
            else if (event.getEventTime() - event.getDownTime() > 550) home.toggleLogo();
            else if (y < (wide ? 128 : 114)) home.tab(x < w / 2 ? Shelf.HOME : "settings");
            else home.details();
        }
        return true;
    }
}
