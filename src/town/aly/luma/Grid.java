package town.aly.luma;

import static android.graphics.Paint.Align.*;

import static town.aly.luma.Studio.*;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;

final class Grid extends android.widget.FrameLayout {
    private final QuickTray tray;
    private final CanvasAccess access;
    private final Home home;
    private final Palette colors;
    private final Browser browser;
    private final Studio draw;
    private final boolean wide;
    private final float width, height;
    private float pitch, row, tile, firstY;
    private int heldIndex = -1;
    private boolean dragging;
    private float fromX, fromY, toX, toY;
    private long started, revealed;
    private float sourceX, sourceY;
    private int pageSign;
    int turnDirection;
    private int previousPage;
    private final Matrix lightTransform = new Matrix();
    private final LinearGradient light =
            new LinearGradient(
                    -.6f,
                    0,
                    .6f,
                    .32f,
                    new int[] {0x00ffffff, 0x18ffffff, 0x65ffffff, 0x1cffffff, 0x00ffffff},
                    new float[] {0, .29f, .50f, .76f, 1},
                    Shader.TileMode.CLAMP);
    private final Paint gleam = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean arriving;
    private final RectF shineBox = new RectF();

    private final TouchDrag touch = new TouchDrag();
    private final Slide pull = new Slide(0);
    private Pager pager;
    private boolean caught, committing;
    private int preview = -1;
    private float grabX, grabY;
    private final Path corners = new Path();
    private static final String[] SYMBOLS = {
        "gear-six-fill",
        "heart-fill",
        "clock-counter-clockwise-bold",
        "game-controller-fill",
        "magnifying-glass-bold",
        "squares-four-fill",
        "dots-nine-bold"
    };
    private static final int[] NIGHT_ICONS = {
        0xff9ab6d7, 0xffff617d, 0xffffb136, 0xff49e7ab, 0xff62c2ff, 0xffb28cff, 0xff9ab6d7
    };
    private static final int[] TINTS = {
        0xff6885a1, 0xffff4164, 0xfff49a0d, 0xff14ba86, 0xff1497f6, 0xff9964f5, 0xff6885a1
    };
    private static final String[] TOOLS = {
        "Menu", "Favorites", "Recently played", "All games", "Search", "Apps", "Smaller tiles"
    };

    private final View focus;
    private int oldStart = -1;
    private String oldTab = "";

    Grid(Context context, Home home, boolean wide) {
        super(context);
        this.home = home;
        colors = home.palette;
        this.browser = home.browser;
        this.wide = wide;
        draw = new Studio(context);
        width = wide ? 1920 : 1280;
        height = wide ? 1080 : 960;
        tray = new QuickTray(home, draw, width, height);

        gleam.setShader(light);
        setWillNotDraw(false);
        focus =
                new View(context) {
                    @Override
                    protected void onDraw(Canvas canvas) {
                        canvas.translate(-getLeft(), -getTop());
                        canvas.scale(Grid.this.getWidth() / width, Grid.this.getHeight() / height);
                        cursor(canvas);
                    }
                };
        focus.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(focus);
        access = new CanvasAccess(this, width, height, this::describe);
        setDefaultFocusHighlightEnabled(false);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    int nearestShortcut() {
        return tray.closest(browser.items.isEmpty() ? width / 2 : x(browser.cursor));
    }

    int navColumns() {
        return browser.columns;
    }

    private void geometry() {
        if (home.dense) {
            pitch = wide ? 197 : 196;
            row = wide ? 173 : 177;
            tile = wide ? 130 : 137;
            firstY = wide ? 218 : 221;
            if (browser.overview()) firstY += 43;
        } else if (browser.overview()) {
            pitch = wide ? 340 : 287;
            row = wide ? 354 : 300;
            tile = wide ? 264 : 224;
            firstY = wide ? 327 : 304;
        } else {
            pitch = wide ? 247 : 236;
            row = wide ? 216 : 239;
            tile = wide ? 168 : 181;
            firstY = wide ? 233 : 267;
        }
    }

    private float firstY(int start) {
        if (!browser.overview()) return firstY;
        int used = (browser.items.size() - start + browser.columns - 1) / browser.columns;
        return firstY + Math.max(0, browser.rows - used) * row / 2;
    }

    private float lineStart(int start, int line) {
        int columns = browser.columns;
        int count =
                browser.overview()
                        ? Math.min(columns, browser.items.size() - start - line * columns)
                        : columns;
        return width / 2 - (count - 1) * pitch / 2;
    }

    private float x(int index) {
        int local = index % browser.capacity();
        return lineStart(index - local, local / browser.columns)
                + (local % browser.columns) * pitch;
    }

    private float y(int index) {
        int local = index % browser.capacity();
        return firstY(index - local) + local / browser.columns * row;
    }

    void assetsReady() {
        postInvalidateOnAnimation();
        focus.postInvalidateOnAnimation();
    }

    void selected() {
        if (!committing && !dragging) {
            pager = null;
            pull.grab();
            pull.position = 0;
            translateFocus(0, 0);
        }
        float oldTile = tile;
        geometry();
        boolean folder = !oldTab.equals(browser.tab);
        boolean jump = oldStart != browser.start() || folder || oldTile != tile;
        long now = SystemClock.uptimeMillis();
        float x = x(browser.cursor), y = y(browser.cursor);
        if (jump) {
            previousPage = oldStart < 0 ? 0 : oldStart / browser.capacity();
            pageSign =
                    turnDirection != 0
                            ? turnDirection
                            : folder || oldTile != tile
                                    ? 0
                                    : Integer.compare(browser.start(), oldStart);
            sourceX = oldStart < 0 ? width / 2 : browser.overview() ? x : toX;
            sourceY = oldStart < 0 ? height / 2 : browser.overview() ? y : toY;
            revealed = now;
            arriving = !committing && android.animation.ValueAnimator.areAnimatorsEnabled();
        }
        turnDirection = 0;
        // Begin the next hop where the cursor actually was, even during a fast reversal.
        float fraction = Motion.spring(Motion.progress(now - started, 198), 1.08f);
        fromX = jump ? x : fromX + (toX - fromX) * fraction;
        fromY = jump ? y : fromY + (toY - fromY) * fraction;
        toX = x;
        toY = y;
        started = committing || dragging ? now - 600 : now;
        oldStart = browser.start();
        oldTab = browser.tab;
        setAccessibilityPaneTitle(browser.title());
        describeFocus();
        requestLayout();
        focus.invalidate();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        c.scale(getWidth() / width, getHeight() / height);
        Bitmap field = wide ? home.art.wideField : home.art.field;
        if (field == null) c.drawColor(colors.canvas);
        else draw.bitmap(c, field, 0, 0, width, height, true);
        if (browser.library == null) {
            draw.center(c, "Library", width / 2, height / 2, 54, colors.ink);
            return;
        }
        header(c);
        if (arriving) {
            arriving = getDrawingTime() - revealed < (pageSign == 0 ? 377 : 190);
            if (arriving) postInvalidateOnAnimation();
        }
        boolean enabled = android.animation.ValueAnimator.areAnimatorsEnabled();
        long now = getDrawingTime();
        if (pull.animate(now, enabled)) postInvalidateOnAnimation();
        if (pager != null && pager.animate(now, enabled)) postInvalidateOnAnimation();
        float dx = pager == null ? 0 : pager.offset();
        float dy = pull.position;
        if (dy != 0) {
            c.save();
            c.clipRect(0, 130, width, height - 146);
            draw.pullHint(c, colors, width, 130, height - 146, dy, backHint());
            c.translate(0, dy);
        }
        if (pager == null) page(c, browser.start(), 0);
        else {
            page(c, pager.page() * browser.capacity(), dx);
            if (dx != 0) {
                int step = dx < 0 ? 1 : -1;
                page(c, pager.relative(step) * browser.capacity(), dx + step * width);
            }
        }
        // The focus child normally draws separately from the grid. A vertical pull must clip
        // the tile, its halo and its caption together, between the fixed toolbar and tray.
        focus.setAlpha(dy == 0 ? 1 : 0);
        if (dy != 0) cursor(c);
        if (!dragging) {
            float tx = dx;
            if (pager != null && pager.page() != browser.cursor / browser.capacity())
                tx += dx < 0 ? width : -width;
            translateFocus(tx, dy);
        }
        Entry item = browser.selected();
        if (item == null && !browser.inTray()) {
            draw.center(c, emptyHint(), width / 2, height * .44f, 36, colors.ink);
        }
        caption(c, item);
        if (dy != 0) c.restore();
        footer(c);
    }

    private String emptyHint() {
        return switch (browser.tab) {
            case "favorite" -> "Hold a game or app, or press Y → Add to favorites";
            case "systems", "all" -> "Check file access in Settings → Rescan library";
            case "apps" -> "No apps available";
            case "recent" -> "Games you open will appear here";
            case "search" -> "No games found";
            default -> "Press Y on a game or app to add it here";
        };
    }

    private String backHint() {
        if (browser.moving()) return "Cancel move";
        return browser.inTray() || home.tool >= 0 ? "Back" : "Library";
    }

    private void translateFocus(float dx, float dy) {
        focus.setTranslationX(dx * getWidth() / width);
        focus.setTranslationY(dy * getHeight() / height);
    }

    private void page(Canvas c, int start, float dx) {
        c.save();
        c.translate(dx, 0);
        int end = Math.min(browser.items.size(), start + browser.capacity());
        for (int i = start; i < end; i++) {
            if (i == browser.cursor && home.tool < 0 && !browser.inTray()) continue;
            if (dx != 0 && Math.abs(x(i) + dx - width / 2) > width / 2 + tile * .7f) continue;
            if (arriving) {
                c.save();
                enter(c, x(i), y(i));
            }
            game(c, i, 1);
            if (arriving) c.restore();
        }
        c.restore();
    }

    // Keep the animated region local to the cursor. The rest of the page stays in HWUI's display
    // list.
    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        float sx = getWidth() / width, sy = getHeight() / height;
        float margin = tile * .86f + (arriving ? 152 : 0);
        focus.layout(
                (int) ((Math.min(fromX, toX) - margin) * sx),
                (int) ((Math.min(fromY, toY) - margin) * sy),
                (int) ((Math.max(fromX, toX) + margin) * sx),
                (int) ((Math.max(fromY, toY) + margin) * sy));
    }

    // Stagger by distance from the folder that was opened, not by list order.
    private void enter(Canvas c, float x, float y) {
        long age = Math.max(0, getDrawingTime() - revealed);
        if (pageSign != 0) {
            float t = Motion.progress(age, 186);
            c.translate(pageSign * pitch * .38f * (1 - Motion.spring(t, .55f)), 0);
            return;
        }
        long delay = (long) Motion.wave(x, y, sourceX, sourceY);
        float t = Motion.progress(age - delay, 287);
        float s = Motion.spring(t, 1.24f);
        c.translate((sourceX - x) * .069f * (1 - s), ((sourceY - y) * .08f + 23) * (1 - s));
        c.scale(.62f + .38f * s, .62f + .38f * s, x, y);
    }

    private void cursor(Canvas c) {
        if (browser.selected() == null || home.tool >= 0 || browser.inTray()) return;
        long elapsed =
                !dragging && android.animation.ValueAnimator.areAnimatorsEnabled()
                        ? Math.max(0, getDrawingTime() - started)
                        : 600;
        float time = Motion.progress(elapsed, 198);
        float spring = Motion.spring(time, 1.08f);
        float x = fromX + (toX - fromX) * spring, y = fromY + (toY - fromY) * spring;
        float pop = Motion.progress(elapsed, 310);
        float scale = 1 + (home.glow ? .122f : .048f) * spring + .058f * Motion.peak(pop);
        c.save();
        if (arriving) enter(c, toX, toY);
        if (home.glow) {
            c.translate(0, -tile * .04f * spring);
            float radius = tile * .75f * scale;
            draw.bitmap(
                    c,
                    home.art.halo,
                    toX - radius,
                    toY - radius,
                    toX + radius,
                    toY + radius,
                    false);
        }
        game(c, browser.cursor, scale);
        float shine = Motion.progress(elapsed - 65, 357);
        if (shine > 0 && shine < 1) {
            float r = tile * .5f * scale;
            lightTransform.setScale(r, r);
            lightTransform.postTranslate(toX + r * (3.9f * Motion.smooth(shine) - 1.95f), toY);
            light.setLocalMatrix(lightTransform);
            shineBox.set(toX - r, toY - r, toX + r, toY + r);
            c.drawRoundRect(shineBox, r * .43f, r * .43f, gleam);
        }
        float half = tile * (.5f * scale + .078f + .03f * Motion.peak(pop));
        float stretch = .115f * Motion.peak(time);
        boolean horizontal = Math.abs(toX - fromX) > Math.abs(toY - fromY);
        if (fromX != toX || fromY != toY)
            c.scale(
                    1 + (horizontal ? stretch : -stretch * .45f),
                    1 + (horizontal ? -stretch * .45f : stretch),
                    x,
                    y);
        if (home.glow) {
            float bar = tile * (.102f + stretch * .85f);
            float center = y + tile * .666f;
            draw.box(
                    c,
                    x - bar,
                    center - 5,
                    x + bar,
                    center + 5,
                    5,
                    browser.moving() ? 0xff248fff : colors.color(0xff049c90, 0xff67ffe2));
        } else brackets(c, x, y, half, browser.moving() ? 0xff188bf6 : 0xff10dcaa);
        c.restore();
        if (shine < 1 || arriving) focus.postInvalidateOnAnimation();
    }

    private void brackets(Canvas c, float x, float y, float r, int tint) {
        corners.rewind();
        float rad = r * .32f, arm = r * .49f;
        corners.moveTo(-r + arm, -r);
        corners.lineTo(-r + rad, -r);
        corners.quadTo(-r, -r, -r, -r + rad);
        corners.lineTo(-r, -r + arm);
        c.save();
        c.translate(x, y);
        for (int i = 0; i < 4; i++) {
            c.drawPath(corners, draw.stroke(colors.color(0x80ffffff, 0x4012182c), r * .127f));
            c.drawPath(corners, draw.stroke(tint, r * .088f));
            c.rotate(90);
        }
        c.restore();
    }

    private float toolX(int i) {
        if (i == 0) return wide ? 150 : 100;
        if (i == 6) return width - (wide ? 150 : 100);
        return width / 2 + (i - 3) * (wide ? 205 : 146);
    }

    int nearestTool() {
        return browser.items.isEmpty() ? 0 : toolAt(x(browser.cursor));
    }

    private int toolAt(float x) {
        for (int i = 0; i < 6; i++) if (x < (toolX(i) + toolX(i + 1)) * .5f) return i;
        return 6;
    }

    private void header(Canvas c) {
        draw.hinge(c, width, colors);
        if (browser.moving()) {
            draw.center(c, "Move", width / 2, 80, 48, colors.ink);
            return;
        }
        for (int i = 0; i < 7; i++) {
            float x = toolX(i);
            String name = SYMBOLS[i];
            if (i == 0 && !browser.overview()) name = "arrow-left-bold";
            if (i == 6 && home.dense) name = "grid-four-fill";
            if (i == 0 || i == 6) {
                float edge = i == 0 ? (x + toolX(1)) * .5f : (x + toolX(5)) * .5f;
                c.drawRect(edge - 1, 32, edge + 1, 96, draw.fill(colors.hairline));
            }
            boolean current =
                    switch (i) {
                        case 1 -> browser.tab.equals("favorite");
                        case 2 -> browser.tab.equals("recent");
                        case 3 -> browser.tab.equals("all");
                        case 4 -> browser.tab.equals("search");
                        case 5 -> browser.tab.equals("apps");
                        default -> false;
                    };
            if (current)
                draw.box(c, x - 20, 108, x + 20, 114, 3, (colors.dark ? NIGHT_ICONS : TINTS)[i]);
            if (home.tool == i) {
                draw.box(c, x - 47, 17, x + 47, 111, 23, colors.tile);
                if (home.glow) draw.box(c, x - 45, 19, x + 45, 109, 26, colors.selection);
                else brackets(c, x, 64, 51, MINT);
            }
            draw.glyphs.draw(
                    c,
                    name,
                    x,
                    64,
                    i == 3 ? 82 : i == 0 || i == 6 ? 65 : 68,
                    (colors.dark ? NIGHT_ICONS : TINTS)[i]);
        }
    }

    private void game(Canvas c, int index, float zoom) {
        Entry item = browser.items.get(index);
        float x = x(index), y = y(index), r = tile * .5f * zoom;
        Bitmap base =
                home.glow && home.tool < 0 && !browser.inTray() && index == browser.cursor
                        ? home.art.litGlass
                        : home.art.glass;
        draw.icon(c, home.art, item, base, colors, x, y, r);
        if (item.favorite) draw.heart(c, x + r - 12, y - r + 14, 19, colors);
    }

    private void selectionTitle(Canvas c, Entry item, float baseline) {
        float size = browser.overview() ? 40 : wide ? 49 : 46;
        if (item.rom == null) {
            draw.fit(c, item.title, width / 2, baseline, size, width - 119, colors.ink, CENTER);
            return;
        }
        // Use the platform of the file even inside a personal folder or cross-system search.
        String system = item.system.label;
        float badge = draw.measure(system, 27, draw.heavy) + 32;
        float available = width - 118 - badge - 20;
        float titleWidth = Math.min(available, draw.measure(item.title, size, draw.bold));
        float x = (width - titleWidth - badge - 20) / 2;
        float middle = baseline - size * .36f;
        draw.box(
                c,
                x,
                middle - 22,
                x + badge,
                middle + 22,
                12,
                colors.color(0x1e405977, 0x27c3d4ee));
        draw.label(
                c,
                system,
                x + badge / 2,
                middle + 10,
                27,
                colors.color(0xff455870, 0xffd6e4fd),
                draw.heavy,
                CENTER);
        draw.fit(c, item.title, x + badge + 20, baseline, size, available, colors.ink, LEFT);
    }

    private void caption(Canvas c, Entry item) {
        float titleY = wide ? 862 : 702;
        if (home.tool >= 0) return;
        if (browser.inTray()) {
            Entry shortcut = browser.highlighted();
            selectionTitle(c, shortcut, browser.overview() ? height - 165 : titleY);
            return;
        }
        int pages = browser.pages();
        boolean pin = browser.overview() && item != null && !item.folder();
        if (item != null && !item.folder())
            selectionTitle(c, item, pin ? height - (pages > 1 ? 182 : 163) : titleY);
        float y = browser.overview() ? height - (pin ? 150 : 164) : titleY + (wide ? 42 : 50);
        if (pages > 20) {
            int current = browser.cursor / browser.capacity();
            if (pager != null) {
                current = pager.page();
                if (Math.abs(pager.offset()) > width / 2)
                    current = pager.relative(pager.offset() < 0 ? 1 : -1);
            }
            draw.center(c, (current + 1) + " / " + pages, width / 2, y + 10, 29, colors.muted);
        } else if (pages > 1) {
            int current = browser.cursor / browser.capacity();
            float dotStep = 26;
            float left = width / 2 - (pages - 1) * dotStep / 2;
            for (int i = 0; i < pages; i++)
                c.drawCircle(
                        left + i * dotStep, y, 5, draw.fill(colors.color(0x50485a71, 0x66afbdcc)));
            float end = left + current * dotStep;
            float head = end, tail = end;
            if (pager != null && pager.offset() != 0) {
                int step = pager.offset() < 0 ? 1 : -1;
                int next = pager.relative(step);
                float t = Math.abs(pager.offset()) / width;
                float position =
                        Math.abs(next - pager.page()) == 1
                                ? pager.page() + (next - pager.page()) * t
                                : t < .5f ? pager.page() : next;
                head = tail = left + position * dotStep;
            } else if (arriving && pageSign != 0 && Math.abs(previousPage - current) == 1) {
                float t = Motion.progress(getDrawingTime() - revealed, 186);
                head -=
                        (current - previousPage)
                                * dotStep
                                * (1 - Motion.smooth(Math.min(1, t * 1.5f)));
                tail -=
                        (current - previousPage)
                                * dotStep
                                * (1 - Motion.smooth(Math.max(0, (t - .33f) / .67f)));
            }
            draw.box(
                    c,
                    Math.min(head, tail) - 13,
                    y - 5,
                    Math.max(head, tail) + 13,
                    y + 5,
                    5,
                    colors.color(0xff1c9d8d, 0xff5de3c3));
        }
    }

    private String toolLabel(int index) {
        if (index == 0 && !browser.overview()) return "Library";
        if (index == 6 && home.dense) return "Larger tiles";
        return TOOLS[index];
    }

    @Override
    public CanvasAccess getAccessibilityNodeProvider() {
        return access;
    }

    @Override
    protected boolean dispatchHoverEvent(MotionEvent event) {
        return access.hover(event) || super.dispatchHoverEvent(event);
    }

    void describeFocus() {
        access.changed();
        access.announceSelection();
    }

    private void describe(CanvasAccess out) {
        if (home.panels.open()) return;
        if (browser.library == null) {
            out.add("loading", "Opening library", 0, 0, width, height, null);
            return;
        }
        boolean moving = browser.moving();
        if (!moving)
            for (int i = 0; i < TOOLS.length; i++) {
                int index = i;
                float left = i == 0 ? 0 : (toolX(i - 1) + toolX(i)) / 2;
                float right = i == TOOLS.length - 1 ? width : (toolX(i) + toolX(i + 1)) / 2;
                String name = toolLabel(i);
                out.add("tool/" + name, name, left, 0, right, 130, () -> home.shortcut(index))
                        .selected(home.tool == i);
            }
        int start = browser.start(),
                end = Math.min(browser.items.size(), start + browser.capacity());
        if (end == 0 && !browser.inTray())
            out.add(
                    "empty",
                    browser.title() + ". " + emptyHint(),
                    0,
                    150,
                    width,
                    height - 150,
                    null);
        float radius = tile * .5f;
        for (int i = start; i < end; i++) {
            int index = i;
            Entry e = browser.items.get(i);
            float cx = x(i), cy = y(i);
            if (moving) {
                out.add(
                        "place/" + i,
                        "Move "
                                + browser.selected().title
                                + " to position "
                                + (i + 1)
                                + ", "
                                + e.title,
                        cx - radius,
                        cy - radius,
                        cx + radius,
                        cy + radius,
                        () -> home.pick(index));
            } else {
                entry(out, e, false, index, cx, cy, radius);
            }
        }
        if (browser.pages() > 1) {
            out.pages(home::page);
            if (home.tool < 0 && !browser.inTray()) {
                String position =
                        ", page " + (start / browser.capacity() + 1) + " of " + browser.pages();
                float y = browser.overview() ? height - 164 : wide ? 904 : 752;
                out.add(
                        "previous",
                        "Previous page" + position,
                        0,
                        y - 36,
                        width / 2,
                        y + 36,
                        () -> home.page(-1));
                out.add(
                        "next",
                        "Next page" + position,
                        width / 2,
                        y - 36,
                        width,
                        y + 36,
                        () -> home.page(1));
            }
        }
        if (moving) {
            out.add(
                    "cancel",
                    "Cancel move",
                    0,
                    height - 126,
                    width / 2,
                    height,
                    () -> home.drop(false));
            out.add(
                    "save",
                    "Place " + browser.selected().title,
                    width / 2,
                    height - 126,
                    width,
                    height,
                    () -> home.drop(true));
        } else if (home.tool >= 0) {
            out.add(
                    "exitTools",
                    "Return to grid",
                    0,
                    height - 126,
                    width,
                    height,
                    () -> home.toolbar(-1));
        } else if (browser.tray.isEmpty() && browser.selected() != null) {
            out.add(
                    "add",
                    "Shortcut options",
                    width / 2 - 68,
                    height - 133,
                    width / 2 + 68,
                    height,
                    home.panels::organize);
        } else
            for (int i = 0; i < browser.tray.size(); i++) {
                entry(out, browser.tray.get(i), true, i, tray.x(i), tray.y, tray.step / 2);
            }
    }

    private void entry(
            CanvasAccess out, Entry item, boolean pin, int index, float cx, float cy, float r) {
        boolean picked =
                home.tool < 0
                        && (pin
                                ? browser.quick == index
                                : !browser.inTray() && browser.cursor == index);
        Runnable preview =
                () -> {
                    if (pin) home.focusTray(index);
                    else {
                        home.tool = -1;
                        browser.quick = -1;
                        browser.go(index);
                        home.changed();
                    }
                };
        String label = (pin ? "Tray, " : "") + CanvasAccess.label(item);
        CanvasAccess.Control control =
                out.add(
                                (pin ? "pin/" : "tile/") + item.key,
                                label,
                                cx - r,
                                cy - r,
                                cx + r,
                                cy + r,
                                () -> {
                                    preview.run();
                                    home.launch();
                                })
                        .selected(picked)
                        .preview(preview)
                        .hold(
                                "Options",
                                () -> {
                                    preview.run();
                                    home.panels.organize();
                                });
        if (!item.folder())
            control.extra(
                    item.rom == null ? "App info" : "Game details",
                    () -> {
                        preview.run();
                        home.details();
                    });
    }

    private void footer(Canvas c) {
        if (home.tool >= 0) {
            draw.center(c, toolLabel(home.tool), width / 2, height - 58, 44, colors.ink);
            return;
        }
        if (browser.inTray()) {
            float fraction =
                    android.animation.ValueAnimator.areAnimatorsEnabled()
                            ? Motion.progress(getDrawingTime() - started, 236)
                            : 1;
            tray.render(c, fraction);
            if (fraction < 1) postInvalidateOnAnimation();
            return;
        }
        float cy = height - 72;
        if (browser.moving()) {
            key(c, width / 2 - 118, cy, "B", "Cancel");
            key(c, width / 2 + 118, cy, "A", "Place");
        } else tray.render(c, 1);
    }

    private void key(Canvas c, float x, float y, String key, String title) {
        int color = colors.ink;
        draw.text.setTypeface(draw.regular);
        draw.text.setTextSize(30);
        float l = x - (draw.text.measureText(title) + 55) / 2;
        c.drawCircle(l + 20, y, 19, draw.fill(colors.color(0xff63718a, 0xff435367)));
        draw.center(c, key, l + 20, y + 9, 25, WHITE);
        draw.label(c, title, l + 54, y + 10, 30, color, draw.regular, LEFT);
    }

    private int indexAt(float x, float y) {
        if (pitch == 0) return -1;
        int line = Math.round((y - firstY(browser.start())) / row);
        int column = Math.round((x - lineStart(browser.start(), line)) / pitch);
        if (column < 0 || column >= browser.columns || line < 0 || line >= browser.rows) return -1;
        int index = browser.start() + line * browser.columns + column;
        if (index >= browser.items.size()
                || Math.abs(x - x(index)) > tile * .61f
                || Math.abs(y - y(index)) > tile * .65f) return -1;
        return index;
    }

    private int heldShortcut = -1;
    private boolean consumedHold;
    private final Runnable hold = () -> longPress();

    private void longPress() {
        if (home.panels.open() || !isAttachedToWindow()) return;
        if (heldShortcut >= 0 && heldShortcut < browser.tray.size()) {
            if (home.tool >= 0 || browser.moving()) return;
            consumedHold = true;
            home.focusTray(heldShortcut);
            home.panels.organize();
            return;
        }
        if (browser.inTray()) home.focusTray(-1);
        if (home.tool >= 0) home.toolbar(-1);
        if (heldIndex < 0
                || heldIndex >= browser.items.size()
                || home.panels.open()
                || !isAttachedToWindow()) return;
        browser.go(heldIndex);
        home.changed();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (browser.sortable() && browser.items.size() > 1) {
            dragging = true;
            grabX = x(browser.cursor);
            grabY = y(browser.cursor);
            home.arrange();
        } else home.panels.organize();
        heldIndex = -1;
    }

    private void turnPage() {
        if (pager == null)
            pager = new Pager(browser.pages(), browser.cursor / browser.capacity(), width);
        pager.dragBy(touch.stepX);
        if (pager.offset() != 0) {
            int next = pager.relative(pager.offset() < 0 ? 1 : -1);
            if (preview != next) {
                home.art.previewPage(browser, next);
                preview = next;
            }
        }
        arriving = false;
        if (touch.ended) {
            int target = pager.finish(touch.cancelled, touch.speedX, touch.time);
            int step = target - browser.cursor / browser.capacity();
            if (step != 0) {
                committing = true;
                home.page(step);
                committing = false;
            }
        }
        invalidate();
    }

    private void pullMenu() {
        boolean back =
                browser.inTray() || home.tool >= 0 || browser.moving() || !browser.overview();
        pull.drag(touch.stepY, browser.moving() ? 0 : -height, back ? height : 0);
        if (touch.ended) {
            float dy = pull.position;
            pull.settle(0, touch.time);
            if (!touch.cancelled) {
                if (dy > 115) home.back();
                else if (dy < -115) home.panels.menu();
            }
        }
        invalidate();
    }

    private void reorder(float x, float y) {
        int index = indexAt(x, y);
        if (!touch.cancelled && index >= 0 && index != browser.cursor) {
            browser.go(index);
            home.changed();
        }
        if (touch.ended) {
            dragging = false;
            translateFocus(0, 0);
            boolean stationary = Math.abs(touch.dx) < 27 && Math.abs(touch.dy) < 27;
            home.drop(!touch.cancelled && index >= 0 && !stationary);
            if (!touch.cancelled && stationary) home.panels.organize();
        } else {
            translateFocus(
                    grabX + touch.dx - this.x(browser.cursor),
                    grabY + touch.dy - this.y(browser.cursor));
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (home.panels.open() || browser.library == null) {
            removeCallbacks(hold);
            touch.stop();
            return true;
        }
        if (!touch.read(this, event, width, height)) return true;
        float x = event.getX() * width / getWidth(), y = event.getY() * height / getHeight();
        if (touch.down) {
            consumedHold = false;
            preview = -1;
            caught = pager != null && pager.grab();
            if (pull.grab()) caught = true;
            heldShortcut = home.tool < 0 && !browser.moving() ? tray.hit(x, y) : -1;
            heldIndex = indexAt(x, y);
            if (!caught && (heldIndex >= 0 || heldShortcut >= 0) && !browser.moving())
                postDelayed(hold, TouchDrag.HOLD_MS);
            return true;
        }
        if (touch.ended || touch.horizontal || touch.vertical) removeCallbacks(hold);
        if (consumedHold) return true;
        if (dragging) {
            reorder(x, y);
            return true;
        }
        if (touch.horizontal || (caught && pager != null && pager.offset() != 0)) {
            if (pull.position != 0) pull.settle(0, touch.time);
            turnPage();
            return true;
        }
        if (touch.vertical || caught) {
            pullMenu();
            return true;
        }
        if (!touch.ended || touch.cancelled) return true;
        if (y > height - 133) {
            if (home.tool >= 0) home.toolbar(-1);
            else if (browser.moving()) {
                if (x < width / 2) home.drop(false);
                else home.drop(true);
            } else if (browser.tray.isEmpty()) {
                if (Math.abs(x - width / 2) < 68 && browser.selected() != null)
                    home.panels.organize();
            } else {
                int hit = tray.hit(x, y);
                if (hit >= 0 && hit == heldShortcut) {
                    home.focusTray(hit);
                    home.launch();
                } else if (browser.inTray()) home.focusTray(-1);
            }
        } else if (y < 132) {
            if (browser.moving()) {
                home.back();
                return true;
            }
            home.shortcut(toolAt(x));
        } else {
            int hit = indexAt(x, y);
            if (hit >= 0 && hit == heldIndex) home.pick(hit);
        }
        return true;
    }
}
