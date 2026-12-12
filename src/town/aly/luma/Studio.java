package town.aly.luma;

import android.content.Context;
import android.graphics.*;
import android.text.TextPaint;
import android.text.TextUtils;

/** Drawing primitives in display pixels, shared by both panels. */
final class Studio {
    static final int MINT = 0xff19dcad, INK = 0xff283241, WHITE = 0xfff7fcff;
    final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    final Typeface regular, bold, heavy;
    private final Path path = new Path();
    private final RectF rect = new RectF();

    final Glyphs glyphs;

    Studio(Context context) {
        glyphs = new Glyphs(context);

        regular = font(context, 450);
        bold = font(context, 560);
        heavy = font(context, 675);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
    }

    private Typeface font(Context context, int weight) {
        return new Typeface.Builder(context.getAssets(), "inter.ttf")
                .setFontVariationSettings("'opsz' 28, 'wght' " + weight)
                .setWeight(weight)
                .build();
    }

    Paint fill(int color) {
        pen.setShader(null);
        pen.setColor(color);
        pen.setStyle(Paint.Style.FILL);
        return pen;
    }

    Paint stroke(int color, float width) {
        fill(color).setStyle(Paint.Style.STROKE);
        pen.setStrokeWidth(width);
        return pen;
    }

    void box(Canvas c, float l, float t, float r, float b, float radius, int color) {
        c.drawRoundRect(l, t, r, b, radius, radius, fill(color));
    }

    void edge(Canvas c, float l, float t, float r, float b, float radius, int color, float line) {
        c.drawRoundRect(l, t, r, b, radius, radius, stroke(color, line));
    }

    void label(
            Canvas c,
            String value,
            float x,
            float y,
            float size,
            int color,
            Typeface face,
            Paint.Align align) {
        text.setTextAlign(align);
        text.setTypeface(face);
        text.setLetterSpacing(-.012f);
        text.setTextSize(size);
        text.setColor(color);
        c.drawText(value, x, y, text);
    }

    void heart(Canvas c, float x, float y, float r, Palette colors) {
        c.drawCircle(x, y, r, fill(colors.color(0xf4ffffff, 0xf4202430)));
        glyphs.draw(c, "heart-fill", x, y, r * 1.45f, 0xfff63960);
    }

    void center(Canvas c, String value, float x, float y, float size, int color) {
        label(c, value, x, y, size, color, bold, Paint.Align.CENTER);
    }

    float measure(String value, float size, Typeface font) {
        text.setTypeface(font);
        text.setLetterSpacing(-.012f);
        text.setTextSize(size);
        return text.measureText(value);
    }

    void fit(
            Canvas c,
            String value,
            float x,
            float y,
            float size,
            float max,
            int color,
            Paint.Align align) {
        float width = measure(value, size, bold);
        if (width > max) {
            size *= Math.max(.70f, max / width);
            text.setLetterSpacing(-.012f);
            text.setTextSize(size);
            value = TextUtils.ellipsize(value, text, max, TextUtils.TruncateAt.END).toString();
        }
        label(c, value, x, y, size, color, bold, align);
    }

    void bitmap(Canvas c, Bitmap b, float l, float t, float r, float bottom, boolean crop) {
        if (b == null) return;
        float sx = (r - l) / b.getWidth(), sy = (bottom - t) / b.getHeight();
        float scale = crop ? Math.max(sx, sy) : Math.min(sx, sy);
        float w = b.getWidth() * scale, h = b.getHeight() * scale;
        rect.set(
                (l + r - w) * .5f,
                (t + bottom - h) * .5f,
                (l + r + w) * .5f,
                (t + bottom + h) * .5f);
        c.drawBitmap(b, null, rect, fill(WHITE));
    }

    void pullHint(
            Canvas c, Palette colors, float width, float top, float bottom, float dy, String back) {
        float y = dy > 0 ? top + dy - 64 : bottom + dy + 64;
        String label = dy > 0 ? back : "Menu";
        int color = Math.abs(dy) > 115 ? colors.color(0xff007966, 0xff61e6c5) : colors.muted;
        float x = (width - measure(label, 39, bold) - 67) / 2;
        glyphs.draw(c, dy > 0 ? "arrow-left-bold" : "gear-six-fill", x + 25, y, 52, color);
        label(c, label, x + 67, y + 14, 39, color, bold, Paint.Align.LEFT);
    }

    void hinge(Canvas c, float width, Palette colors) {
        c.drawRect(0, 0, width, 128, fill(colors.color(0x9dffffff, 0x990b0e17)));
        c.drawRect(0, 127, width, 130, fill(colors.hairline));
        c.drawRect(0, 124, width, 127, fill(colors.color(0xe6ffffff, 0x13ffffff)));
    }

    void icon(
            Canvas c,
            Artwork art,
            Entry item,
            Bitmap base,
            Palette colors,
            float x,
            float y,
            float r) {
        float s = r * 1.25f;
        if (base != null) bitmap(c, base, x - s, y - s, x + s, y + s, false);
        else box(c, x - r, y - r, x + r, y + r, r * .43f, colors.tile);
        Bitmap b = art.tile(item);
        float inset = item.folder() ? 0 : r * .068f;
        if (b != null)
            bitmap(c, b, x - r + inset, y - r + inset, x + r - inset, y + r - inset, false);
    }

    Bitmap tile(Entry e, Bitmap cover, Palette palette) {
        Bitmap b = Bitmap.createBitmap(244, 244, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);

        path.rewind();
        rect.set(0, 0, 244, 244);
        path.addRoundRect(rect, 48, 48, Path.Direction.CW);
        c.save();
        c.clipPath(path);
        if (cover != null) {
            // Keep the whole cover readable on wide SNES boxes.
            boolean square =
                    e.rom != null
                            && cover.getWidth() <= 1.23f * cover.getHeight()
                            && cover.getHeight() < 1.2f * cover.getWidth();
            if (!square && e.rom != null) c.drawColor(palette.color(0xffedf0f4, 0xff222a39));
            bitmap(c, cover, 0, 0, 244, 244, square);
        } else {
            c.drawColor(palette.color(0xff6b7c91, 0xff344158));
            glyphs.draw(c, "game-controller", 122, 91, 79, WHITE);
            fit(c, e.title, 122, 171, 26, 204, WHITE, Paint.Align.CENTER);
        }
        c.restore();

        b.prepareToDraw();
        return b;
    }
}
