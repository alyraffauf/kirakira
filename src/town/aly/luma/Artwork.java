package town.aly.luma;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.*;
import android.util.LruCache;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

final class Artwork {
    static final class Scene {
        final Entry item;
        final Bitmap backdrop, logo;
        private final Paint poster;
        private final RectF bounds;

        void drawPoster(Canvas c, Studio draw, Palette colors, boolean wide) {
            float radius = wide ? 59 : 46;
            c.drawRoundRect(bounds, radius, radius, poster);
            draw.edge(
                    c,
                    bounds.left,
                    bounds.top,
                    bounds.right,
                    bounds.bottom,
                    radius,
                    colors.color(0xddffffff, 0x36ffffff),
                    3);
        }

        Scene(Entry item, boolean wide, boolean hideLogo, Palette palette) {
            this.item = item;
            if (item.folder()) {
                bounds = null;
                poster = null;
                logo = null;
                backdrop = gallery(item, wide, palette);
                return;
            }
            Bitmap source = decode(item.hero, 1920);
            Bitmap mark = hideLogo ? null : decode(item.logo, 900);
            if (source == null) {
                bounds = null;
                poster = null;
                logo = mark;
                backdrop = null;
                return;
            }
            // Prepare a native-size texture off the render thread, including the legibility mask.
            int w = wide ? 1920 : 1280, h = wide ? 1080 : 960;
            Bitmap image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(image);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            float scale = Math.max((float) w / source.getWidth(), (float) h / source.getHeight());
            float dx = (w - source.getWidth() * scale) / 2,
                    dy = (h - source.getHeight() * scale) / 2;
            c.drawBitmap(source, null, new RectF(dx, dy, w - dx, h - dy), p);
            source.recycle();
            c.drawBitmap(wide ? Masks.WIDE : Masks.SMALL, null, new Rect(0, 0, w, h), p);
            if (mark != null) {
                float left = wide ? 98 : 65, max = wide ? 760 : 645;
                scale = Math.min(max / mark.getWidth(), 420f / mark.getHeight());
                float x = left + (max - mark.getWidth() * scale) * .5f;
                float y = h * .26f + (420 - mark.getHeight() * scale) * .5f;
                RectF area =
                        new RectF(x, y, x + mark.getWidth() * scale, y + mark.getHeight() * scale);
                if (dark(mark)) {
                    // Pale halo behind dark lettering, computed once instead of a live blur.
                    Paint blur = new Paint();
                    blur.setMaskFilter(new BlurMaskFilter(9, BlurMaskFilter.Blur.NORMAL));
                    int[] offset = new int[2];
                    Bitmap alpha = mark.extractAlpha(blur, offset);
                    p.setColor(0xdcffffff);
                    RectF shadow =
                            new RectF(
                                    x + offset[0] * scale,
                                    y + offset[1] * scale,
                                    x + (alpha.getWidth() + offset[0]) * scale,
                                    y + (alpha.getHeight() + offset[1]) * scale);
                    c.drawBitmap(alpha, null, shadow, p);
                    c.drawBitmap(alpha, null, shadow, p);
                    alpha.recycle();
                    p.setColor(Color.WHITE);
                }
                c.drawBitmap(mark, null, area, p);
                mark.recycle();
            }
            image.setHasAlpha(false);
            backdrop = image;
            logo = null;
            // Reuse one rounded bitmap fill on both canvases. Building a new path clip on
            // each drag frame forces the Duo's GPU to rasterize a full-size mask repeatedly.
            float margin = wide ? 32 : 26;
            bounds = new RectF(margin, wide ? 128 : 114, w - margin, h - margin);
            BitmapShader shader =
                    new BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix crop = new Matrix();
            float zoom = Math.max(bounds.width() / w, bounds.height() / h);
            crop.setScale(zoom, zoom);
            crop.postTranslate(bounds.centerX() - w * zoom / 2, bounds.centerY() - h * zoom / 2);
            shader.setLocalMatrix(crop);
            poster = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            poster.setShader(shader);
        }

        // A single transparent strip keeps the four neighbors and the selected banner together.
        private static Bitmap gallery(Entry folder, boolean wide, Palette palette) {
            int w = wide ? 1920 : 1280, h = wide ? 510 : 430;
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            int count = folder.previews.size();
            float centerWidth = wide ? 696 : 518;
            float centerHeight = wide ? 408 : 345;
            if (count == 0) centerWidth *= 1.12f;
            for (int i = count - 1; i >= -1; i--) {
                boolean main = i == -1;
                int rank = main ? 0 : 1 + i / 2;
                float size = wide ? (rank == 1 ? 298 : 211) : (rank == 1 ? 202 : 126);
                float gap = wide ? 34 : 22;
                float off =
                        main
                                ? 0
                                : centerWidth / 2
                                        + gap
                                        + size / 2
                                        + (rank == 2 ? gap + (wide ? 298 : 202) : 0);
                float offset = count == 1 ? (wide ? 166 : 112) : count == 3 ? (wide ? 122 : 74) : 0;
                float x = w / 2f + offset + (i % 2 == 0 ? -off : off);
                float width = main ? centerWidth : size, height = main ? centerHeight : size;
                File file = main ? folder.hero : folder.previews.get(i);
                Bitmap b = decode(file, (int) width * 2);
                if (b == null) continue;
                RectF rect =
                        new RectF(x - width / 2, (h - height) / 2, x + width / 2, (h + height) / 2);
                float corner = height * .138f;
                p.setColor(Color.WHITE);
                p.setShadowLayer(17, 0, 12, palette.color(0x40445874, 0x78000000));
                c.drawRoundRect(rect, corner, corner, p);
                p.clearShadowLayer();
                float scale = Math.max(width / b.getWidth(), height / b.getHeight());
                Matrix matrix = new Matrix();
                matrix.setScale(scale, scale);
                matrix.postTranslate(
                        x - b.getWidth() * scale / 2, h / 2f - b.getHeight() * scale / 2);
                BitmapShader shader =
                        new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                shader.setLocalMatrix(matrix);
                p.setShader(shader);
                p.setAlpha(main ? 255 : rank == 1 ? 238 : 179);
                c.drawRoundRect(rect, corner, corner, p);
                p.setShader(null);
                p.setColor(palette.color(0xbfffffff, 0x40ffffff));
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(3);
                c.drawRoundRect(rect, corner, corner, p);
                p.setStyle(Paint.Style.FILL);
                b.recycle();
            }
            return out;
        }

        private static boolean dark(Bitmap logo) {
            int count = 0, dark = 0;
            for (int x = 1; x < logo.getWidth(); x += 9)
                for (int y = 1; y < logo.getHeight(); y += 9) {
                    int color = logo.getPixel(x, y);
                    if (Color.alpha(color) < 160) continue;
                    count++;
                    if (Color.red(color) + Color.green(color) + Color.blue(color) < 240) dark++;
                }
            return dark > count * .60;
        }

        // Immutable and identical for every scene on a given display.
        private static final class Masks {
            static final Bitmap WIDE = makeShade(1920, 1080), SMALL = makeShade(1280, 960);
        }

        private static Bitmap makeShade(int w, int h) {
            Bitmap shade = Bitmap.createBitmap(w / 5, h / 5, Bitmap.Config.ARGB_8888);
            Canvas mask = new Canvas(shade);
            mask.scale(.2f, .2f);
            Paint paint = new Paint();
            paint.setShader(
                    new LinearGradient(
                            0,
                            0,
                            w * .8f,
                            0,
                            new int[] {0x4a071020, 0x15071020, 0x00071020},
                            null,
                            Shader.TileMode.CLAMP));
            mask.drawPaint(paint);
            paint.setShader(
                    new LinearGradient(
                            0,
                            0,
                            0,
                            h,
                            new int[] {0x28030a17, 0x00030a17, 0x00030a17, 0x10070c1f, 0x24090d1b},
                            new float[] {0, .19f, .53f, .91f, 1},
                            Shader.TileMode.CLAMP));
            mask.drawPaint(paint);
            return shade;
        }

        int size() {
            return bytes(backdrop) + bytes(logo) + 1;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService tiles = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor scenes =
            new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
    private final LruCache<Entry, Scene> cache =
            new LruCache<>(36 * 1024 * 1024) {
                @Override
                protected int sizeOf(Entry e, Scene scene) {
                    return scene.size();
                }
            };
    private final LruCache<Entry, Bitmap> icons = new LruCache<>(84);
    private final Set<Entry> pending = new HashSet<>();
    private final Set<Entry> visibleTiles = new HashSet<>();
    private final Context context;
    private final Studio studio;
    private final Runnable repaint, pageChanged, sceneReady;
    private Entry wanted;
    private boolean closed;
    Bitmap wallpaper, wideWallpaper, field, wideField, glass, litGlass, halo;
    private final Porcelain material;
    private final Palette palette;

    Scene current;

    Artwork(
            Context context,
            Palette palette,
            Runnable repaint,
            Runnable pageChanged,
            Runnable sceneReady) {
        this.palette = palette;
        material = new Porcelain(palette);
        this.context = context.getApplicationContext();
        this.repaint = repaint;
        this.pageChanged = pageChanged;
        this.sceneReady = sceneReady;
        studio = new Studio(context);
        // Do not queue thumbnail decoding behind the background artwork.
        scenes.execute(
                () -> {
                    Porcelain background = new Porcelain(palette);
                    Bitmap tile = background.glass(false),
                            lit = background.glass(true),
                            pool = background.halo();
                    Bitmap lower = background.backdrop(1280, 960, false);
                    Bitmap upper = background.backdrop(1920, 1080, true);
                    main.post(
                            () -> {
                                glass = tile;
                                litGlass = lit;
                                halo = pool;
                                field = lower;
                                wideWallpaper = upper;
                                changed();
                            });
                    Bitmap top = background.backdrop(1280, 960, true);
                    Bitmap bottom = background.backdrop(1920, 1080, false);
                    main.post(
                            () -> {
                                wallpaper = top;
                                wideField = bottom;
                                changed();
                            });
                });
    }

    private void changed() {
        if (!closed) repaint.run();
    }

    private static int bytes(Bitmap b) {
        return b == null ? 0 : b.getAllocationByteCount();
    }

    static Bitmap decode(File file, int max) {
        if (file == null) return null;
        try {
            return ImageDecoder.decodeBitmap(
                    ImageDecoder.createSource(file),
                    (decoder, info, source) -> {
                        int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                        if (Math.max(w, h) > max) {
                            float scale = (float) max / Math.max(w, h);
                            decoder.setTargetSize(
                                    Math.max(1, Math.round(w * scale)),
                                    Math.max(1, Math.round(h * scale)));
                        }
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
        } catch (IOException | RuntimeException ignored) {
            return null; // A corrupt or still-syncing asset shouldn't take down Home.
        }
    }

    Bitmap tile(Entry item) {
        return icons.get(item);
    }

    void loadPage(Browser browser, int stride) {
        visibleTiles.clear();
        for (Entry shortcut : browser.tray) {
            visibleTiles.add(shortcut);
            loadTile(shortcut);
        }
        int count = browser.items.size(), start = browser.start(), size = browser.capacity();
        for (int i = start; i < Math.min(count, start + size); i++) {
            Entry game = browser.items.get(i);
            visibleTiles.add(game);
            loadTile(game);
        }
        // Spread texture uploads over several moves before crossing a page boundary.
        if (count <= size) return;
        int step = stride < 0 ? -1 : 1;
        for (int i = 1; i <= size; i++) {
            int index = Math.floorMod(browser.cursor + step * i, count);
            Entry game = browser.items.get(index);
            if (!visibleTiles.contains(game)) loadTile(game);
        }
    }

    void previewPage(Browser browser, int page) {
        int start = page * browser.capacity();
        int end = Math.min(browser.items.size(), start + browser.capacity());
        for (int i = start; i < end; i++) {
            Entry entry = browser.items.get(i);
            visibleTiles.add(entry);
            loadTile(entry);
        }
    }

    // Decode the current page first, then both neighbors before a finger can expose them.
    void loadApps(List<Entry> apps, AppPages pages) {
        visibleTiles.clear();
        for (int n = 0; n < Math.min(3, pages.pages); n++) {
            int start = pages.relative(n == 2 ? -1 : n) * AppPages.SIZE;
            int end = Math.min(apps.size(), start + AppPages.SIZE);
            for (int i = start; i < end; i++) {
                Entry app = apps.get(i);
                visibleTiles.add(app);
                loadTile(app);
            }
        }
    }

    void loadTile(Entry item) {
        if (closed || icons.get(item) != null || !pending.add(item)) return;
        tiles.execute(
                () -> {
                    Bitmap cover = decode(item.cover, item.folder() ? 680 : 350);
                    if (item.app != null) {
                        try {
                            Drawable drawable =
                                    context.getPackageManager().getActivityIcon(item.app);
                            cover = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888);
                            drawable.setBounds(0, 0, 224, 224);
                            drawable.draw(new Canvas(cover));
                        } catch (Exception ignored) {
                            cover = null;
                        }
                    }
                    Bitmap icon =
                            item.folder()
                                    ? material.system(studio, item, cover)
                                    : studio.tile(item, cover, palette);
                    main.post(
                            () -> {
                                pending.remove(item);
                                icons.put(item, icon);
                                if (!closed) {
                                    if (wanted != null && item == wanted && current == null)
                                        changed();
                                    else if (item == neighbor || visibleTiles.contains(item))
                                        pageChanged.run();
                                }
                            });
                });
    }

    private boolean wide;
    // All queue bookkeeping belongs to the UI thread. Keep the visible selection and one
    // predicted neighbor. An in-flight neighbor becomes the main request without decoding twice.
    private final Map<Entry, Runnable> loading = new HashMap<>();
    private Entry predicted, neighbor;

    Scene preview(Entry entry) {
        if (entry == wanted && current != null) return current;
        if (entry != neighbor) {
            neighbor = entry;
            loadTile(entry);
            preload(entry);
        }
        return cache.get(entry);
    }

    void forget(Entry item) {
        cache.remove(item);
        Runnable job = loading.remove(item);
        if (job != null) scenes.remove(job);
    }

    void select(Entry item, Entry next, boolean wideDisplay) {
        if (wide != wideDisplay) {
            releaseScenes();
            wide = wideDisplay;
        }
        wanted = item;
        neighbor = null;
        predicted = next;
        loading.entrySet()
                .removeIf(
                        pair ->
                                pair.getKey() != item
                                        && pair.getKey() != next
                                        && scenes.remove(pair.getValue()));
        current = item == null ? null : cache.get(item);
        preload(item);
        preload(next);
    }

    private void preload(Entry item) {
        if (closed
                || item == null
                || (item.hero == null && item.logo == null)
                || loading.containsKey(item)
                || cache.get(item) != null) return;
        boolean hideLogo = item.hideLogo;
        boolean wideDisplay = wide;
        Runnable job =
                new Runnable() {
                    @Override
                    public void run() {
                        Scene ready = new Scene(item, wideDisplay, hideLogo, palette);
                        main.post(
                                () -> {
                                    if (!loading.remove(item, this)
                                            || closed
                                            || (item != wanted
                                                    && item != predicted
                                                    && item != neighbor)) return;
                                    cache.put(item, ready);
                                    if (item == wanted) {
                                        current = ready;
                                        sceneReady.run();
                                    } else if (item == neighbor) pageChanged.run();
                                });
                    }
                };
        loading.put(item, job);
        scenes.execute(job);
    }

    void releaseScenes() {
        scenes.getQueue().clear();
        loading.clear();
        cache.evictAll();
        current = null;
        wanted = null;
        predicted = neighbor = null;
        visibleTiles.clear();
        icons.trimToSize(26);
    }

    void close() {
        closed = true;
        scenes.shutdownNow();
        tiles.shutdownNow();
        releaseScenes();
    }
}
