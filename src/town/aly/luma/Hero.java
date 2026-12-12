package town.aly.luma;

import static android.graphics.Paint.Align.*;

import static town.aly.luma.Studio.*;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.FrameLayout;

import java.util.List;

/** Artwork stays still at rest. Publish a complete scene in a single frame. */
final class Hero extends SurfaceView
        implements SurfaceHolder.Callback, Choreographer.FrameCallback {
    private final Home home;
    private final Palette colors;
    private final Studio draw;
    private final boolean wide;
    private final float w, h;
    final FrameLayout frame;
    private final TouchLayer touchLayer;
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

        frame = new FrameLayout(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        frame.addView(this);
        touchLayer = new TouchLayer(context);
        frame.addView(touchLayer);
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
                item != null
                                && (home.browser.shelf.custom(home.browser.tab)
                                        || home.browser.tab.equals("search"))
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
                !touchLayer.active
                        && visible != snapshot.item
                        && now - lastSwap > 290
                        && ValueAnimator.areAnimatorsEnabled();
        boolean changed = visible != snapshot.item;
        if (changed) lastSwap = now;
        visible = snapshot.item;
        refreshPreview();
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
        content(c, draw, data.item, data.scene, data.tile, data.subtitle, data.empty);
    }

    private void content(
            Canvas c,
            Studio draw,
            Entry item,
            Artwork.Scene scene,
            Bitmap tile,
            String subtitle,
            String empty) {
        if (item == null) {
            draw.fit(c, empty, w / 2, h * .52f, 68, w - 160, colors.ink, CENTER);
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
                    subtitle,
                    w / 2,
                    wide ? 892 : 807,
                    wide ? 43 : 38,
                    colors.muted,
                    draw.regular,
                    CENTER);
            return;
        }
        if (scene != null && scene.backdrop != null) {
            scene.drawPoster(c, draw, colors, wide);
        } else if (scene != null && scene.logo != null)
            draw.bitmap(c, scene.logo, 180, h * .23f, w - 180, h * .76f, false);
        else draw.bitmap(c, tile, w / 2 - 218, h * .52f - 218, w / 2 + 218, h * .52f + 218, false);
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

    void controlsChanged() {
        touchLayer.access.changed();
    }

    void selectionChanged() {
        if (!touchLayer.committing) touchLayer.reset();
    }

    void refreshPreview() {
        if (touchLayer.active) touchLayer.invalidate();
    }

    // The static artwork surface stays intact. Only touch motion draws these cached scenes on
    // the hardware canvas, without blocking the main thread on a Surface buffer or a decode.
    private final class TouchLayer extends View {
        private final Studio painter;
        private final TouchDrag touch = new TouchDrag();
        private final Slide pull = new Slide(0);
        private Pager pager;
        private boolean active, committing, held, caught;
        private List<Entry> entries;
        private boolean tray;

        private final CanvasAccess access;

        TouchLayer(Context context) {
            super(context);
            painter = new Studio(context);
            access = new CanvasAccess(this, w, h, this::describe);
        }

        @Override
        public CanvasAccess getAccessibilityNodeProvider() {
            return access;
        }

        @Override
        protected boolean dispatchHoverEvent(MotionEvent event) {
            return access.hover(event) || super.dispatchHoverEvent(event);
        }

        private void describe(CanvasAccess out) {
            Browser b = home.browser;
            if (home.panels.open() || b.library == null || b.moving()) return;
            float top = wide ? 128 : 114;
            out.add("home", "Home", 0, 0, w / 2, top, () -> home.tab(Shelf.HOME))
                    .extra("Menu", home.panels::menu);
            int total = home.progress.isEmpty() ? home.achievements.total() : 0;
            out.add(
                    "settings",
                    "Settings, "
                            + home.date
                            + ", "
                            + home.clock
                            + ", battery "
                            + home.battery
                            + " percent, "
                            + (home.online ? "online" : "offline")
                            + (total > 0 ? ", " + total + " achievements on account" : ""),
                    w / 2,
                    0,
                    w,
                    top,
                    home.panels::settings);
            Entry item = b.highlighted();
            if (item == null) {
                out.add("empty", b.title(), 0, top, w, h, null);
                return;
            }
            String label = CanvasAccess.label(item);
            if (!home.progress.isEmpty()) label += ", " + home.progress.replace(" / ", " of ");
            String action =
                    item.folder()
                            ? "Open "
                            : item.rom == null ? "App info for " : "Game details for ";
            CanvasAccess.Control artwork =
                    out.add("art/" + item.key, action + label, 0, top, w, h, home::details);
            if (item.hero != null && item.logo != null)
                artwork.hold(item.hideLogo ? "Show logo" : "Hide logo", home::toggleLogo);
            List<Entry> titles = b.inTray() ? b.tray : b.items;
            if (titles.size() > 1)
                out.pages(
                        step -> {
                            if (b.inTray())
                                home.focusTray(Math.floorMod(b.quick + step, titles.size()));
                            else {
                                home.tool = -1;
                                b.go(Math.floorMod(b.cursor + step, titles.size()));
                                home.changed();
                            }
                        });
        }

        private void reset() {
            touch.stop();
            held = false;
            pager = null;
            entries = null;
            pull.grab();
            pull.position = 0;
            if (active) {
                active = false;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            if (!active) return;
            boolean enabled = ValueAnimator.areAnimatorsEnabled();
            boolean moving = pull.animate(getDrawingTime(), enabled);
            if (pager != null) moving |= pager.animate(getDrawingTime(), enabled);
            if (!moving && !held && visible == home.browser.highlighted()) {
                reset();
                return;
            }
            if (moving) postInvalidateOnAnimation();
            c.scale(getWidth() / w, getHeight() / h);
            float top = wide ? 116 : 106;
            c.clipRect(0, top, w, h);
            Bitmap paper = wide ? home.art.wideWallpaper : home.art.wallpaper;
            if (paper == null) c.drawColor(colors.canvas);
            else painter.bitmap(c, paper, 0, 0, w, h, true);
            if (pull.position != 0) {
                painter.pullHint(c, colors, w, top, h, pull.position, "Library");
                c.translate(0, pull.position);
            }
            if (pager == null) scene(c, home.browser.highlighted(), 0);
            else {
                float dx = pager.offset();
                scene(c, entries.get(pager.page()), dx);
                if (dx != 0) {
                    int step = dx < 0 ? 1 : -1;
                    scene(c, entries.get(pager.relative(step)), dx + step * w);
                }
            }
        }

        private void scene(Canvas c, Entry item, float dx) {
            c.save();
            c.translate(dx, 0);
            c.clipRect(0, 0, w, h);
            if (item == null)
                painter.fit(
                        c, home.browser.title(), w / 2, h * .52f, 68, w - 160, colors.ink, CENTER);
            else {
                String subtitle =
                        item.folder() ? item.count + (item.count == 1 ? " title" : " titles") : "";
                content(
                        c,
                        painter,
                        item,
                        home.art.preview(item),
                        home.art.tile(item),
                        subtitle,
                        "");
            }
            c.restore();
        }

        private void swipe() {
            Browser b = home.browser;
            if (pager == null) {
                tray = b.inTray();
                entries = tray ? b.tray : b.items;
                if (entries.size() < 2) return;
                pager = new Pager(entries.size(), tray ? b.quick : b.cursor, w);
            }
            pager.dragBy(touch.stepX);
            if (touch.ended) {
                int target = pager.finish(touch.cancelled, touch.speedX, touch.time);
                if (target != (tray ? b.quick : b.cursor)) {
                    committing = true;
                    if (tray) home.focusTray(target);
                    else {
                        home.tool = -1;
                        b.go(target);
                        home.changed();
                    }
                    committing = false;
                }
            }
            active = true;
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (home.panels.open() || home.browser.moving() || home.browser.library == null) {
                reset();
                return true;
            }
            if (!touch.read(this, event, w, h)) return true;
            held = !touch.ended;
            if (touch.down) {
                caught = pager != null && pager.grab();
                if (pull.grab()) caught = true;
                return true;
            }
            if (touch.horizontal || (caught && pager != null)) {
                if (pull.position != 0) pull.settle(0, touch.time);
                swipe();
            } else if (touch.vertical || caught) {
                pull.drag(touch.stepY, -h, 0);
                active = true;
                if (touch.ended) {
                    pull.settle(0, touch.time);
                    if (!touch.cancelled && pull.position < -115) home.panels.menu();
                }
                invalidate();
            } else if (touch.ended
                    && !touch.cancelled
                    && visible != null
                    && visible == home.browser.highlighted()) {
                if (touch.time - event.getDownTime() > 550) home.toggleLogo();
                else if (touch.startY < (wide ? 128 : 114))
                    home.tab(touch.startX < w / 2 ? Shelf.HOME : "settings");
                else home.details();
            }
            return true;
        }
    }
}
